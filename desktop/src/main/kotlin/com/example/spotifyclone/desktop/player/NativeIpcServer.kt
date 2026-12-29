package com.example.spotifyclone.desktop.player

import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

object NativeIpcServer {
    private var serverSocket: ServerSocket? = null
    val port = AtomicInteger(0)
    
    private var clientSocket: Socket? = null
    private var outWriter: PrintWriter? = null
    
    private var timeUpdateCallback: ((Int) -> Unit)? = null
    private var onEofCallback: (() -> Unit)? = null

    fun start(onTimeUpdate: (Int) -> Unit, onEof: () -> Unit) {
        if (serverSocket != null) return
        timeUpdateCallback = onTimeUpdate
        onEofCallback = onEof
        
        try {
            serverSocket = ServerSocket(0)
            port.set(serverSocket!!.localPort)
            
            GlobalScope.launch(Dispatchers.IO) {
                while (true) {
                    val socket = serverSocket?.accept() ?: break
                    handleClient(socket)
                }
            }
        } catch (e: Exception) {
            System.err.println("NativeIpcServer error: ${e.message}")
        }
    }

    private fun handleClient(socket: Socket) {
        // Disconnect old client if any
        disconnectClient()
        
        clientSocket = socket
        try {
            outWriter = PrintWriter(socket.getOutputStream(), true)
            val reader = socket.getInputStream().bufferedReader()
            
            while (true) {
                val line = reader.readLine() ?: break
                if (line.startsWith("TIME:")) {
                    val time = line.substring(5).toIntOrNull()
                    if (time != null) {
                        timeUpdateCallback?.invoke(time)
                    }
                } else if (line == "EOF") {
                    onEofCallback?.invoke()
                }
            }
        } catch (e: Exception) {
            // Client disconnected
        } finally {
            disconnectClient()
        }
    }

    fun sendCommand(cmd: String) {
        outWriter?.println(cmd)
    }

    fun disconnectClient() {
        try { outWriter?.close() } catch (e: Exception) {}
        try { clientSocket?.close() } catch (e: Exception) {}
        outWriter = null
        clientSocket = null
    }

    fun stop() {
        disconnectClient()
        try { serverSocket?.close() } catch (e: Exception) {}
        serverSocket = null
    }
}
