package com.nethesab.app

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread

object LocalServer {
    @Volatile
    private var running = false
    private var httpSocket: ServerSocket? = null
    private var udpSocket: DatagramSocket? = null

    fun start(context: Context) {
        if (running) return
        running = true
        val db = DatabaseHelper(context.applicationContext)

        thread(isDaemon = true, name = "NetHesaB-UDP") {
            try {
                udpSocket = DatagramSocket(8888).apply { reuseAddress = true }
                val buf = ByteArray(1024)
                while (running) {
                    val packet = DatagramPacket(buf, buf.size)
                    udpSocket?.receive(packet)
                    val msg = String(packet.data, 0, packet.length).trim()
                    if (msg == "NET_HESAB_DISCOVER") {
                        val reply = "NET_HESAB_SERVER".toByteArray()
                        udpSocket?.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                    }
                }
            } catch (_: Exception) {
            }
        }

        thread(isDaemon = true, name = "NetHesaB-HTTP") {
            try {
                httpSocket = ServerSocket(8000).apply { reuseAddress = true }
                while (running) {
                    val client = httpSocket?.accept() ?: break
                    thread(isDaemon = true) { handleClient(client, db) }
                }
            } catch (_: Exception) {
                running = false
            }
        }

        thread(isDaemon = true, name = "NetHesaB-PeerSync") {
            while (running) {
                try {
                    syncWithLaptopOnce(db)
                } catch (_: Exception) {}
                try { Thread.sleep(15000) } catch (_: Exception) {}
            }
        }
    }

    fun syncWithLaptopOnce(db: DatabaseHelper): Boolean {
        val laptopIp = discoverLaptopIp() ?: return false
        return try {
            val payload = db.exportSyncPayload().toString()
            val url = URL("http://$laptopIp:8000/api/sync")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 3000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode == 200) {
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                db.mergeSyncResponse(resp)
                conn.disconnect()
                true
            } else {
                conn.disconnect()
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun discoverLaptopIp(): String? {
        var sock: DatagramSocket? = null
        return try {
            sock = DatagramSocket().apply {
                broadcast = true
                soTimeout = 1000
            }
            val data = "NET_HESAB_LAPTOP_DISCOVER".toByteArray()
            for (target in listOf("192.168.1.255", "255.255.255.255")) {
                try {
                    sock.send(DatagramPacket(data, data.size, InetAddress.getByName(target), 8888))
                } catch (_: Exception) {}
            }
            val buf = ByteArray(256)
            val pkt = DatagramPacket(buf, buf.size)
            sock.receive(pkt)
            val msg = String(pkt.data, 0, pkt.length).trim()
            if (msg == "NET_HESAB_LAPTOP") pkt.address.hostAddress else null
        } catch (_: Exception) {
            null
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }

    fun stop() {
        running = false
        try { httpSocket?.close() } catch (_: Exception) {}
        try { udpSocket?.close() } catch (_: Exception) {}
        httpSocket = null
        udpSocket = null
    }

    fun sendPullSignal(targetIp: String?) {
        thread(isDaemon = true) {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket().apply { broadcast = true }
                val data = "NET_HESAB_PULL".toByteArray()
                val targets = mutableListOf<String>()
                if (!targetIp.isNullOrEmpty()) targets.add(targetIp)
                targets.add("127.0.0.1")
                targets.add("192.168.1.255")
                targets.add("255.255.255.255")
                for (ip in targets) {
                    try {
                        sock.send(DatagramPacket(data, data.size, InetAddress.getByName(ip), 8889))
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {
            } finally {
                try { sock?.close() } catch (_: Exception) {}
            }
        }
    }

    private fun handleClient(socket: Socket, db: DatabaseHelper) {
        try {
            socket.soTimeout = 5000
            val input = BufferedInputStream(socket.getInputStream())
            val headerBytes = ArrayList<Byte>()
            var prev3 = 0; var prev2 = 0; var prev1 = 0
            while (true) {
                val b = input.read()
                if (b == -1) break
                headerBytes.add(b.toByte())
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                prev3 = prev2; prev2 = prev1; prev1 = b
            }

            val headerStr = String(headerBytes.toByteArray(), Charsets.UTF_8)
            val lines = headerStr.split("\r\n")
            if (lines.isEmpty()) return

            val requestParts = lines[0].split(" ")
            if (requestParts.size < 2) return
            val path = requestParts[1]

            var contentLength = 0
            for (line in lines) {
                if (line.lowercase().startsWith("content-length:")) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val r = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (r == -1) break
                readTotal += r
            }
            val bodyStr = String(bodyBytes, 0, readTotal, Charsets.UTF_8)
            val clientIp = socket.inetAddress.hostAddress

            val unblocked = db.checkMonthlyReset()
            for (mac in unblocked) {
                thread(isDaemon = true) { ModemController.allowMac(mac) }
            }

            val (code, respJson) = when (path) {
                "/api/login" -> handleLogin(bodyStr, clientIp, db)
                "/api/report" -> handleReport(bodyStr, clientIp, db)
                else -> Pair(404, JSONObject().put("detail", "Not Found").toString())
            }

            val respBytes = respJson.toByteArray(Charsets.UTF_8)
            val statusText = when (code) {
                200 -> "OK"
                401 -> "Unauthorized"
                403 -> "Forbidden"
                else -> "Error"
            }
            val httpResp = "HTTP/1.1 $code $statusText\r\n" +
                    "Content-Type: application/json; charset=UTF-8\r\n" +
                    "Content-Length: ${respBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"

            val out = socket.getOutputStream()
            out.write(httpResp.toByteArray(Charsets.UTF_8))
            out.write(respBytes)
            out.flush()
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun handleLogin(body: String, clientIp: String?, db: DatabaseHelper): Pair<Int, String> {
        val json = JSONObject(body)
        val pin = json.optString("pin", "").trim()
        val deviceId = json.optString("device_id", "")

        val user = db.getUserByPin(pin)
            ?: return Pair(401, JSONObject().put("detail", "رمز اشتباه است").toString())

        if (!user.deviceId.isNullOrEmpty() && user.deviceId != deviceId) {
            return Pair(403, JSONObject().put("detail", "این رمز روی دستگاه دیگری قفل شده است").toString())
        }

        val isFirstLogin = user.deviceId.isNullOrEmpty()
        db.updateLogin(user.id, deviceId, clientIp)

        val isBlocked = user.blocked || (user.usedBytes >= user.limitBytes)
        if (!isBlocked && isFirstLogin) {
            thread(isDaemon = true) { ModemController.allowMac(user.mac) }
        }

        val res = JSONObject().apply {
            put("status", if (isBlocked) "blocked" else "ok")
            put("name", user.name)
            put("limit_mb", Math.round((user.limitBytes / (1024.0 * 1024.0)) * 100.0) / 100.0)
            put("used_mb", Math.round((user.usedBytes / (1024.0 * 1024.0)) * 100.0) / 100.0)
            put("blocked", isBlocked)
        }
        return Pair(200, res.toString())
    }

    private fun handleReport(body: String, clientIp: String?, db: DatabaseHelper): Pair<Int, String> {
        val json = JSONObject(body)
        val pin = json.optString("pin", "").trim()
        val deviceId = json.optString("device_id", "")
        val appsArr = json.optJSONArray("apps")

        val user = db.getUserByPinAndDevice(pin, deviceId)
            ?: return Pair(401, JSONObject().put("detail", "دسترسی نامعتبر").toString())

        val appsList = mutableListOf<Pair<String, Long>>()
        if (appsArr != null) {
            for (i in 0 until appsArr.length()) {
                val item = appsArr.getJSONObject(i)
                appsList.add(Pair(item.optString("name", "سایر"), item.optLong("bytes", 0L)))
            }
        }

        val (totalBytes, newBlocked) = db.updateReport(user.id, appsList, clientIp)
        if (newBlocked && !user.blocked) {
            thread(isDaemon = true) { ModemController.blockMac(user.mac) }
        }

        val res = JSONObject().apply {
            put("used_mb", Math.round((totalBytes / (1024.0 * 1024.0)) * 100.0) / 100.0)
            put("limit_mb", Math.round((user.limitBytes / (1024.0 * 1024.0)) * 100.0) / 100.0)
            put("blocked", newBlocked)
        }
        return Pair(200, res.toString())
    }
}