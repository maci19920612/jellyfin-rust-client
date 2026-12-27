package dev.jellyfinrust.client.testing

import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** A WebSocket server for one connection after another: it records what it is sent, and [send] writes to the one that stands. [refuse]: it answers 404. */
class SocketServer(private val refuse: Boolean = false) : AutoCloseable {
    private val listener = ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
    val url = "http://127.0.0.1:${listener.localPort}"

    /** The request line and headers of every connection. */
    val requests = CopyOnWriteArrayList<List<String>>()

    /** The text messages of the client. */
    val received = LinkedBlockingQueue<String>()

    @Volatile
    private var client: Socket? = null

    init {
        thread(isDaemon = true) {
            while (!listener.isClosed) {
                val socket = runCatching { listener.accept() }.getOrNull() ?: break
                runCatching { serve(socket) }
                socket.close()
            }
        }
    }

    private fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        val head = generateSequence { readLine(input).takeIf { it.isNotEmpty() } }.toList()
        if (refuse) {
            requests += head
            return socket.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
        }
        val key = head.first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(':').trim()
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        socket.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
        client = socket
        requests += head
        while (true) {
            val opcode = input.readUnsignedByte() and 0x0f
            var length = input.readUnsignedByte() and 0x7f // a client's frames are masked
            if (length == 126) length = input.readUnsignedShort()
            val mask = ByteArray(4).also(input::readFully)
            val data = ByteArray(length).also(input::readFully)
            for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
            if (opcode == 8) return
            if (opcode == 1) received += data.decodeToString()
        }
    }

    private fun readLine(input: DataInputStream): String = buildString {
        while (true) {
            val c = input.readUnsignedByte().toChar()
            if (c == '\n') return@buildString
            if (c != '\r') append(c)
        }
    }

    /** Sends a text message shorter than 64 KB. */
    fun send(text: String) {
        val data = text.toByteArray()
        val head = if (data.size < 126) byteArrayOf(0x81.toByte(), data.size.toByte()) else byteArrayOf(0x81.toByte(), 126, (data.size shr 8).toByte(), data.size.toByte())
        client!!.getOutputStream().write(head + data)
    }

    fun drop() = client!!.close()

    override fun close() {
        listener.close()
        client?.close()
    }
}
