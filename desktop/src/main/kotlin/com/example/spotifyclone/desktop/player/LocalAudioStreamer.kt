package com.example.spotifyclone.desktop.player

import com.example.spotifyclone.desktop.data.EncryptedAudioCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

object LocalAudioStreamer {
    private var serverSocket: ServerSocket? = null
    private val port = AtomicInteger(0)

    fun start() {
        if (serverSocket != null) return
        
        try {
            serverSocket = ServerSocket(0) // Bind to any available port
            port.set(serverSocket!!.localPort)
            
            GlobalScope.launch(Dispatchers.IO) {
                while (true) {
                    val socket = serverSocket?.accept() ?: break
                    handleClient(socket)
                }
            }
        } catch (e: Exception) {
            System.err.println("Failed to start LocalAudioStreamer: ${e.message}")
        }
    }
    
    fun stop() {
        try {
            serverSocket?.close()
            serverSocket = null
        } catch (e: Exception) {}
    }

    fun getStreamUrl(trackId: String): String {
        return "http://127.0.0.1:${port.get()}/$trackId.mp3"
    }

    private fun handleClient(socket: Socket) {
        GlobalScope.launch(Dispatchers.IO) {
            socket.use { s ->
                try {
                    val reader = s.getInputStream().bufferedReader()
                    val requestLine = reader.readLine() ?: return@launch
                    val parts = requestLine.split(" ")
                    if (parts.size < 2) return@launch
                    
                    val path = parts[1] // e.g. "/trackId.mp3"
                    val trackId = path.removePrefix("/").removeSuffix(".mp3")
                    
                    val decryptedStream: InputStream? = EncryptedAudioCache.getDecryptedStream(trackId)
                    
                    val out = s.getOutputStream()
                    if (decryptedStream == null) {
                        val response = "HTTP/1.1 404 Not Found\r\n\r\n"
                        out.write(response.toByteArray())
                        out.flush()
                        return@launch
                    }
                    
                    val responseHeader = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: audio/mpeg\r\n" +
                            "Connection: close\r\n\r\n"
                    
                    out.write(responseHeader.toByteArray())
                    out.flush()
                    
                    decryptedStream.use { input ->
                        input.copyTo(out)
                    }
                    out.flush()
                } catch (e: Exception) {
                    // Client disconnected or pipe broken
                }
            }
        }
    }
}
