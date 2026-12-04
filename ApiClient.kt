package com.nethesab.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

data class ServerResponse(
    val success: Boolean,
    val statusCode: Int = 0,
    val message: String = "",
    val userName: String = "",
    val usedMb: Double = 0.0,
    val limitMb: Double = 0.0,
    val blocked: Boolean = false,
    val status: String = ""  // فیلد وضعیت برای شناسایی ادمین
)

// کلاس داده برای اطلاعات کاربران در پنل مدیریت
data class AdminUser(
    val id: Int,
    val name: String,
    val mac: String,
    val pin: String,
    val limitMb: Double,
    val usedMb: Double,
    val blocked: Boolean,
    val lastSeen: String,
    val lastIp: String,
    val apps: List<AdminAppUsage>
)

data class AdminAppUsage(
    val name: String,
    val mb: Double
)

object ApiClient {

    suspend fun discoverServerIp(): String? = withContext(Dispatchers.IO) {
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket()
            socket.broadcast = true
            socket.soTimeout = 1000

            val sendData = "NET_HESAB_DISCOVER".toByteArray()
            val targets = listOf("192.168.1.255", "255.255.255.255")
            for (target in targets) {
                try {
                    val sendPacket = DatagramPacket(
                        sendData,
                        sendData.size,
                        InetAddress.getByName(target),
                        8888
                    )
                    socket.send(sendPacket)
                } catch (_: Exception) {}
            }

            val recvBuf = ByteArray(1024)
            val recvPacket = DatagramPacket(recvBuf, recvBuf.size)
            socket.receive(recvPacket)

            val msg = String(recvPacket.data, 0, recvPacket.length).trim()
            if (msg == "NET_HESAB_SERVER") {
                recvPacket.address.hostAddress
            } else {
                null
            }
        } catch (e: Exception) {
            null
        } finally {
            socket?.close()
        }
    }

    suspend fun login(serverIp: String, deviceId: String, pin: String): ServerResponse =
        withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("device_id", deviceId)
                    put("pin", pin)
                }
                val (code, body) = postJson("http://$serverIp:8000/api/login", payload)
                val json = JSONObject(body)
                if (code == 200) {
                    val status = json.optString("status", "")
                    ServerResponse(
                        success = true,
                        statusCode = code,
                        userName = json.optString("name", "کاربر"),
                        usedMb = json.optDouble("used_mb", 0.0),
                        limitMb = json.optDouble("limit_mb", 0.0),
                        blocked = json.optBoolean("blocked", false),
                        status = status
                    )
                } else {
                    ServerResponse(false, statusCode = code, message = json.optString("detail", "خطا در ورود"))
                }
            } catch (e: Exception) {
                ServerResponse(false, statusCode = 0, message = "سرور در دسترس نیست")
            }
        }

    suspend fun reportUsage(
        serverIp: String,
        deviceId: String,
        pin: String,
        apps: List<AppUsageItem>
    ): ServerResponse = withContext(Dispatchers.IO) {
        try {
            val appsArray = JSONArray()
            for (app in apps) {
                appsArray.put(JSONObject().apply {
                    put("name", app.name)
                    put("bytes", app.bytes)
                })
            }
            val payload = JSONObject().apply {
                put("device_id", deviceId)
                put("pin", pin)
                put("apps", appsArray)
            }
            val (code, body) = postJson("http://$serverIp:8000/api/report", payload)
            val json = JSONObject(body)
            if (code == 200) {
                ServerResponse(
                    success = true,
                    statusCode = code,
                    usedMb = json.optDouble("used_mb", 0.0),
                    limitMb = json.optDouble("limit_mb", 0.0),
                    blocked = json.optBoolean("blocked", false)
                )
            } else {
                ServerResponse(false, statusCode = code, message = json.optString("detail", "خطا در ارسال گزارش"))
            }
        } catch (e: Exception) {
            ServerResponse(false, statusCode = 0, message = "عدم ارتباط با سرور")
        }
    }

    // --- بخش پنل مدیریت اختصاصی اندروید ---

    suspend fun fetchAdminDashboard(serverIp: String, adminPin: String): List<AdminUser>? =
        withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("admin_pin", adminPin)
                }
                val (code, body) = postJson("http://$serverIp:8000/api/admin/dashboard", payload)
                if (code == 200) {
                    val usersList = mutableListOf<AdminUser>()
                    val jsonArray = JSONArray(body)
                    for (i in 0 until jsonArray.length()) {
                        val o = jsonArray.getJSONObject(i)

                        val appArray = o.getJSONArray("apps")
                        val apps = mutableListOf<AdminAppUsage>()
                        for (j in 0 until appArray.length()) {
                            val appObj = appArray.getJSONObject(j)
                            apps.add(AdminAppUsage(appObj.getString("name"), appObj.getDouble("mb")))
                        }

                        usersList.add(
                            AdminUser(
                                id = o.getInt("id"),
                                name = o.getString("name"),
                                mac = o.getString("mac"),
                                pin = o.getString("pin"),
                                limitMb = o.getDouble("limit_mb"),
                                usedMb = o.getDouble("used_mb"),
                                blocked = o.getBoolean("blocked"),
                                lastSeen = o.getString("last_seen"),
                                lastIp = o.optString("last_ip", ""),
                                apps = apps
                            )
                        )
                    }
                    usersList
                } else null
            } catch (e: Exception) {
                null
            }
        }

    suspend fun adminCreateUser(serverIp: String, adminPin: String, name: String, mac: String, pin: String, limitGb: Double): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("admin_pin", adminPin)
                    put("name", name)
                    put("mac", mac)
                    put("pin", pin)
                    put("limit_gb", limitGb)
                }
                val (code, body) = postJson("http://$serverIp:8000/api/admin/users/create", payload)
                val json = JSONObject(body)
                if (code == 200) {
                    Pair(true, "کاربر با موفقیت اضافه شد")
                } else {
                    Pair(false, json.optString("detail", "خطا در اضافه کردن کاربر"))
                }
            } catch (e: Exception) {
                Pair(false, "عدم ارتباط با سرور")
            }
        }

    suspend fun adminDeleteUser(serverIp: String, adminPin: String, userId: Int): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("admin_pin", adminPin)
                    put("target_user_id", userId)
                }
                val (code, _) = postJson("http://$serverIp:8000/api/admin/users/delete", payload)
                code == 200
            } catch (e: Exception) {
                false
            }
        }

    suspend fun adminToggleUserStatus(serverIp: String, adminPin: String, userId: Int): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val payload = JSONObject().apply {
                    put("admin_pin", adminPin)
                    put("target_user_id", userId)
                }
                val (code, _) = postJson("http://$serverIp:8000/api/admin/users/toggle_status", payload)
                code == 200
            } catch (e: Exception) {
                false
            }
        }

    suspend fun pullReport(serverIp: String, userId: Int): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            try {
                val (code, body) = postJson("http://$serverIp:8000/api/users/$userId/pull", JSONObject())
                val json = JSONObject(body)
                if (code == 200) {
                    val status = json.getString("status")
                    val message = json.getString("message")
                    Pair(status != "timeout", message)
                } else {
                    Pair(false, "خطا در برقراری ارتباط")
                }
            } catch (e: Exception) {
                Pair(false, "سرور پاسخگو نیست")
            }
        }

    private fun postJson(urlStr: String, payload: JSONObject): Pair<Int, String> {
        val url = URL(urlStr)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 3000
            readTimeout = 3500
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
        conn.disconnect()
        return Pair(code, text)
    }
}