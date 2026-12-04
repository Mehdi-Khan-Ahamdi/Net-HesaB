package com.nethesab.app

import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

object ModemController {
    private const val MODEM_IP = "192.168.1.1"
    private const val MODEM_USER = "admin"
    private const val MODEM_PASS = "admin"

    fun allowMac(mac: String) {
        sendCommands(listOf("wlan acladdr add ${mac.lowercase()}", "wlan restart"))
    }

    fun blockMac(mac: String) {
        sendCommands(listOf("wlan acladdr del ${mac.lowercase()}", "wlan restart"))
    }

    private fun sendCommands(commands: List<String>) {
        var socket: Socket? = null
        try {
            socket = Socket()
            socket.connect(InetSocketAddress(MODEM_IP, 23), 3000)
            socket.soTimeout = 3000
            val out = OutputStreamWriter(socket.getOutputStream())
            Thread.sleep(400)
            out.write("$MODEM_USER\r\n")
            out.flush()
            Thread.sleep(400)
            out.write("$MODEM_PASS\r\n")
            out.flush()
            Thread.sleep(500)
            for (cmd in commands) {
                out.write("$cmd\r\n")
                out.flush()
                Thread.sleep(500)
            }
            out.write("exit\r\n")
            out.flush()
        } catch (_: Exception) {
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }
}