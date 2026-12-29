package app.tunnellock.vpn

import android.os.SystemClock
import app.tunnellock.core.model.ServerProfile
import app.tunnellock.core.parser.SshLink
import app.tunnellock.core.socks.SocksDatagram
import app.tunnellock.data.AppLog
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** What the user entered for an SSH server. */
data class SshLogin(val username: String, val password: String?, val privateKey: String?, val keyPassphrase: String?)

/**
 * An SSH account as the tunnel. TunnelLock holds the SSH connection (plain, inside TLS,
 * or after an HTTP upgrade for WebSocket servers) and serves a SOCKS5 proxy on
 * 127.0.0.1 that Xray sends the apps' traffic to; every connection becomes an SSH
 * "direct-tcpip" channel, opened by the server. SSH carries TCP only: of UDP just DNS
 * gets through, each question over a TCP connection to the same resolver, and apps fall
 * back to TCP for the rest.
 *
 * The proxy wants a random login, so no other app on the phone can use it. The
 * server's host key is remembered on the first connection (or pinned by the link) and
 * a different one is refused: TLS and WebSocket only disguise the connection, SSH's
 * own key check is what proves the server.
 */
class SshTunnel(private val hostKeys: HostKeys, private val onProblem: (IOException) -> Unit) {

    interface HostKeys {
        fun get(server: String): String?
        fun put(server: String, fingerprint: String)
    }

    class LoginException(message: String) : IOException(message)
    class HostKeyException(message: String) : IOException(message)

    /** Where Xray finds the proxy. */
    data class Bridge(val port: Int, val user: String, val password: String)

    private companion object {
        const val TAG = "SSH"
        const val CONNECT_TIMEOUT_MS = 20_000
        const val RETRY_MS = 3_000L

        /** A rejected login or a changed host key will not change in seconds. */
        const val RETRY_AFTER_REFUSAL_MS = 60_000L
        const val KEEPALIVE_MS = 15_000

        const val DNS_TIMEOUT_MS = 10_000
        const val DNS_IDLE_MS = 3_000L

        val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ssh-timer").apply { isDaemon = true } }

        /** TCP, TLS, the upgrade and SSH each get [CONNECT_TIMEOUT_MS]. */
        const val ATTEMPT_LIMIT_MS = 90_000L

        /** Server data waiting for an app that does not read; more and that connection is dropped. */
        const val MAX_QUEUED_BYTES = 4L * 1024 * 1024
    }

    private val lock = Any()
    private val workers = Executors.newCachedThreadPool { r -> Thread(r, "ssh-bridge").apply { isDaemon = true } }
    @Volatile private var server: ServerSocket? = null

    // Guarded by [lock]. A new start (or stop) begins a new generation: late results of an
    // older one are thrown away.
    private var generation = 0
    private var profile: ServerProfile? = null
    private var login: SshLogin? = null
    private var session: Session? = null
    private var attempt: CompletableFuture<Session>? = null
    private var lastFailure = 0L
    private var lastError: IOException? = null

    /** The socket of the connection attempt in progress, so [stop] can cut it short. */
    @Volatile private var dialing: Socket? = null

    /** Starts the proxy for [profile]; the SSH connection is made by [connect] or the first request. */
    fun start(profile: ServerProfile, login: SshLogin): Bridge {
        stop()
        val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        val user = "tunnellock"
        val password = randomToken()
        synchronized(lock) {
            generation++
            this.profile = profile
            this.login = login
            lastFailure = 0L
            lastError = null
        }
        server = socket
        thread(name = "ssh-accept", isDaemon = true) { accept(socket, user, password) }
        return Bridge(socket.localPort, user, password)
    }

    /** Connects now, so a wrong login or a changed host key is reported right away. */
    fun connect() {
        session()
    }

    /** Ends everything at once, also a connection attempt still waiting for the server. */
    fun stop() {
        runCatching { server?.close() }
        server = null
        val (old, pending) = synchronized(lock) {
            generation++
            profile = null
            login = null
            val current = session to attempt
            session = null
            attempt = null
            current
        }
        pending?.completeExceptionally(IOException("SSH tunnel stopped"))
        runCatching { dialing?.close() }
        runCatching { old?.disconnect() }
    }

    // ---- SSH --------------------------------------------------------------------

    /**
     * The SSH connection, connecting if needed. While the server is down many requests
     * arrive at once: they share one attempt, and after a failure get the same error for
     * a few seconds instead of each trying again.
     */
    private fun session(): Session {
        val pending = synchronized(lock) {
            session?.takeIf { it.isConnected }?.let { return it }
            attempt ?: run {
                val p = profile ?: throw IOException("SSH tunnel stopped")
                val l = login ?: throw IOException("SSH tunnel stopped")
                val refused = lastError is LoginException || lastError is HostKeyException
                if (SystemClock.elapsedRealtime() - lastFailure < if (refused) RETRY_AFTER_REFUSAL_MS else RETRY_MS) {
                    throw lastError ?: IOException("SSH not connected")
                }
                val gen = generation
                CompletableFuture<Session>().also { future ->
                    attempt = future
                    workers.execute { dial(future, gen, p, l) }
                }
            }
        }
        return try {
            pending.get(ATTEMPT_LIMIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw e.cause as? IOException ?: IOException(e.cause?.message ?: "SSH failed")
        } catch (e: TimeoutException) {
            throw IOException("SSH connection timed out")
        } catch (e: InterruptedException) {
            throw IOException("interrupted")
        }
    }

    private fun dial(future: CompletableFuture<Session>, gen: Int, p: ServerProfile, l: SshLogin) {
        val result = runCatching { open(p, l) }
        dialing = null
        val error = result.exceptionOrNull()?.let { explain(it) }
        val current = synchronized(lock) {
            if (attempt === future) attempt = null
            (gen == generation).also { current ->
                if (current && error == null) {
                    session = result.getOrNull()
                    lastError = null
                } else if (current) {
                    lastFailure = SystemClock.elapsedRealtime()
                    lastError = error
                }
            }
        }
        if (error != null) {
            AppLog.w(TAG, "connecting failed: ${error.message}")
            if (current && (error is LoginException || error is HostKeyException)) onProblem(error)
            future.completeExceptionally(error)
        } else if (!current) {
            runCatching { result.getOrNull()?.disconnect() }
            future.completeExceptionally(IOException("SSH tunnel stopped"))
        } else {
            AppLog.i(TAG, "connected to ${p.displayAddress} (${p.stream.network})")
            future.complete(result.getOrThrow())
        }
    }

    private fun open(p: ServerProfile, l: SshLogin): Session {
        val jsch = JSch()
        l.privateKey?.takeIf { it.isNotBlank() }?.let { key ->
            jsch.addIdentity("key", key.trim().toByteArray(), null, l.keyPassphrase?.takeIf { it.isNotEmpty() }?.toByteArray())
        }
        jsch.setHostKeyRepository(PinnedHostKey(SshLink.hostKeyId(p), p.hostKey))
        val s = jsch.getSession(l.username, p.address, p.port)
        l.password?.takeIf { it.isNotEmpty() }?.let { s.setPassword(it) }
        s.setUserInfo(Answers(l.password))
        s.setConfig("StrictHostKeyChecking", "yes")
        s.setConfig("PreferredAuthentications", "publickey,keyboard-interactive,password")
        s.setSocketFactory(Transport(p))
        s.setServerAliveInterval(KEEPALIVE_MS)
        s.setServerAliveCountMax(3)
        s.connect(CONNECT_TIMEOUT_MS)
        return s
    }

    private fun explain(e: Throwable): IOException {
        val message = e.message.orEmpty()
        return when {
            listOf("Auth fail", "Auth cancel", "USERAUTH fail", "Too many authentication failures").any { it in message } ->
                LoginException("the server rejected the username, password or key")
            "invalid privatekey" in message ->
                LoginException("the private key could not be read (its format or passphrase)")
            "HostKey has been changed" in message ->
                HostKeyException("the server's host key changed: a different server answered")
            e is IOException && e !is java.net.SocketException -> e
            else -> IOException(message.ifEmpty { e.javaClass.simpleName })
        }
    }

    /** Remembers the host key of the first connection, or checks the one the link pins. */
    private inner class PinnedHostKey(private val server: String, private val pinned: String?) : HostKeyRepository {
        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HostKeyRepository.CHANGED
            val seen = fingerprint(key)
            val expected = pinned?.trimEnd('=') ?: hostKeys.get(server)
            return when {
                expected == null -> {
                    hostKeys.put(server, seen)
                    AppLog.i(TAG, "remembering the host key of $server: $seen")
                    HostKeyRepository.OK
                }
                expected == seen -> HostKeyRepository.OK
                else -> {
                    AppLog.w(TAG, "host key of $server changed: expected $expected, got $seen")
                    HostKeyRepository.CHANGED
                }
            }
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID() = "tunnellock"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    /**
     * The password is given once (setPassword): no prompt may hand it out again, so a
     * wrong password costs one try, not the server's whole allowance (and a ban).
     */
    private class Answers(private val password: String?) : UserInfo, UIKeyboardInteractive {
        private var answered = false

        override fun getPassphrase(): String? = null
        override fun getPassword(): String? = password
        override fun promptPassword(message: String?) = false
        override fun promptPassphrase(message: String?) = false
        override fun promptYesNo(message: String?) = false
        override fun showMessage(message: String?) = Unit
        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompt: Array<out String>?,
            echo: BooleanArray?,
        ): Array<String>? {
            if (answered || password.isNullOrEmpty() || prompt.isNullOrEmpty()) return null
            if (prompt.any { !it.contains("password", ignoreCase = true) }) return null
            answered = true
            return Array(prompt.size) { password }
        }
    }

    /**
     * How the SSH connection reaches the server. TLS here is camouflage (servers behind
     * stunnel or a CDN usually have no certificate a phone would trust); the host key
     * check above is what proves the server.
     */
    private inner class Transport(private val p: ServerProfile) : SocketFactory {
        override fun createSocket(host: String, port: Int): Socket {
            val plain = Socket()
            dialing = plain
            plain.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            plain.tcpNoDelay = true
            val tls = p.stream.network == "tls" || p.stream.network == "wss"
            val socket = if (tls) wrapTls(plain, host, port) else plain
            if (p.stream.network == "ws" || p.stream.network == "wss") upgrade(socket, host)
            return socket
        }

        override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
        override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()

        private fun wrapTls(plain: Socket, host: String, port: Int): Socket {
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf<TrustManager>(AnyCertificate), SecureRandom())
            val name = p.stream.sni ?: p.stream.host ?: host
            val ssl = context.socketFactory.createSocket(plain, name, port, true) as SSLSocket
            if (!looksLikeIp(name)) {
                runCatching { ssl.sslParameters = ssl.sslParameters.apply { serverNames = listOf(SNIHostName(name)) } }
            }
            ssl.soTimeout = CONNECT_TIMEOUT_MS
            ssl.startHandshake()
            ssl.soTimeout = 0
            return ssl
        }

        /** HTTP upgrade, then the stream carries SSH as it is (what SSH-over-WebSocket servers expect). */
        private fun upgrade(socket: Socket, host: String) {
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) })
            val request = "GET ${p.stream.path ?: "/"} HTTP/1.1\r\n" +
                "Host: ${p.stream.host ?: host}\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\n" +
                "Sec-WebSocket-Version: 13\r\n" +
                "User-Agent: Mozilla/5.0\r\n\r\n"
            socket.soTimeout = CONNECT_TIMEOUT_MS
            socket.getOutputStream().apply {
                write(request.toByteArray(Charsets.US_ASCII))
                flush()
            }
            // Byte by byte, so nothing after the headers (the server's SSH greeting) is taken.
            val input = socket.getInputStream()
            val headers = StringBuilder()
            while (!headers.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) throw IOException("the server closed the connection during the WebSocket upgrade")
                headers.append(b.toChar())
                if (headers.length > 16_384) throw IOException("WebSocket upgrade answer too long")
            }
            val status = headers.lineSequence().first().split(' ').getOrNull(1).orEmpty()
            if (status != "101" && !status.startsWith("2")) {
                throw IOException("WebSocket upgrade refused: ${headers.lineSequence().first().take(80)}")
            }
            socket.soTimeout = 0
        }
    }

    private object AnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    // ---- SOCKS5 proxy for Xray --------------------------------------------------

    private fun accept(socket: ServerSocket, user: String, password: String) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                break
            }
            workers.execute { serve(client, user, password) }
        }
    }

    private fun serve(client: Socket, user: String, password: String) {
        var channel: ChannelDirectTCPIP? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = 15_000
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()
            // Greeting: only username/password (RFC 1929).
            if (input.readUnsignedByte() != 5) return
            val methods = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
            if (methods.none { it.toInt() == 2 }) {
                output.write(byteArrayOf(5, 0xFF.toByte()))
                return
            }
            output.write(byteArrayOf(5, 2))
            if (input.readUnsignedByte() != 1) return
            val u = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
            val pw = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
            val allowed = MessageDigest.isEqual(u, user.toByteArray()) && MessageDigest.isEqual(pw, password.toByteArray())
            output.write(byteArrayOf(1, if (allowed) 0 else 1))
            if (!allowed) return
            // Request: CONNECT, or UDP ASSOCIATE for DNS alone (SSH cannot carry UDP).
            if (input.readUnsignedByte() != 5) return
            val command = input.readUnsignedByte()
            input.readUnsignedByte()
            val host = when (input.readUnsignedByte()) {
                1 -> InetAddress.getByAddress(ByteArray(4).also { input.readFully(it) }).hostAddress
                3 -> String(ByteArray(input.readUnsignedByte()).also { input.readFully(it) }, Charsets.US_ASCII)
                4 -> InetAddress.getByAddress(ByteArray(16).also { input.readFully(it) }).hostAddress
                else -> return reply(output, 8)
            } ?: return reply(output, 4)
            val port = input.readUnsignedShort()
            if (command == 3) return associate(output)
            if (command != 1) return reply(output, 7)
            val downstream = Downstream(client)
            channel = try {
                (session().openChannel("direct-tcpip") as ChannelDirectTCPIP).apply {
                    setHost(host)
                    setPort(port)
                    setOrgIPAddress("127.0.0.1")
                    setOrgPort(client.port)
                    setOutputStream(downstream)
                }
            } catch (e: Exception) {
                return reply(output, 1)
            }
            val toServer = channel.outputStream
            try {
                channel.connect(15_000)
            } catch (e: Exception) {
                return reply(output, 5)
            }
            // The reply first, then the server's data (some servers speak first).
            reply(output, 0)
            downstream.release()
            client.soTimeout = 0
            val buffer = ByteArray(16_384)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                toServer.write(buffer, 0, n)
                toServer.flush()
            }
            // Xray is done sending: tell the server and let the answer finish.
            runCatching { toServer.close() }
            val until = SystemClock.elapsedRealtime() + 60_000
            while (!channel.isClosed && !client.isClosed && SystemClock.elapsedRealtime() < until) Thread.sleep(100)
        } catch (e: Exception) {
            // The client or the server went away.
        } finally {
            runCatching { channel?.disconnect() }
            runCatching { client.close() }
        }
    }

    /**
     * UDP, for DNS only: each question is asked over TCP through the server. An app with
     * this server as its own needs it: its DNS comes here too, never to the main server.
     * Anything else ends it at once, so the app sees that UDP does not work and uses TCP.
     * It also ends soon after the last answer: every question tends to open a new one.
     */
    private fun associate(output: OutputStream) {
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { socket ->
            val port = socket.localPort
            output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, (port shr 8).toByte(), port.toByte()))
            socket.soTimeout = 1_000
            val packet = DatagramPacket(ByteArray(65_535), 65_535)
            val asked = AtomicInteger()
            val lastUse = AtomicLong(SystemClock.elapsedRealtime())
            var asker: SocketAddress? = null
            while (asked.get() > 0 || SystemClock.elapsedRealtime() - lastUse.get() < DNS_IDLE_MS) {
                packet.length = packet.data.size
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                // Only whoever sent first may use it.
                val from = packet.socketAddress
                if (asker == null) asker = from
                if (from != asker) continue
                val query = SocksDatagram.parse(packet.data, packet.length)
                if (query == null || query.port != 53 || query.payload.isEmpty()) return
                asked.incrementAndGet()
                workers.execute {
                    runCatching {
                        val answer = query.answer(askOverTcp(query))
                        socket.send(DatagramPacket(answer, answer.size, from))
                    }
                    lastUse.set(SystemClock.elapsedRealtime())
                    asked.decrementAndGet()
                }
            }
        }
    }

    private fun askOverTcp(query: SocksDatagram): ByteArray {
        val channel = session().openChannel("direct-tcpip") as ChannelDirectTCPIP
        try {
            channel.setHost(query.host)
            channel.setPort(query.port)
            channel.setOrgIPAddress("127.0.0.1")
            channel.setOrgPort(0)
            val answers = DataInputStream(channel.inputStream)
            val questions = channel.outputStream
            channel.connect(DNS_TIMEOUT_MS)
            // An answer that never comes must not hold this thread: closing the channel ends the read.
            val limit = timer.schedule({ channel.disconnect() }, DNS_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            try {
                val size = query.payload.size
                questions.write(byteArrayOf((size shr 8).toByte(), size.toByte()) + query.payload)
                questions.flush()
                return ByteArray(answers.readUnsignedShort()).also { answers.readFully(it) }
            } finally {
                limit.cancel(false)
            }
        } finally {
            channel.disconnect()
        }
    }

    /**
     * The server's data for one connection, written to Xray by its own thread. JSch hands
     * every channel's data over on one thread: an app that stops reading must not hold up
     * all the others, so its data waits in a queue, and past a limit only it is dropped.
     */
    private inner class Downstream(private val socket: Socket) : OutputStream() {
        private val queue = LinkedBlockingQueue<ByteArray>()
        private val queued = AtomicLong()
        @Volatile private var closed = false

        /** Starts writing (after the SOCKS reply). */
        fun release() {
            workers.execute(::drain)
        }

        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed) throw IOException("connection closed")
            if (queued.addAndGet(len.toLong()) > MAX_QUEUED_BYTES) {
                closed = true
                runCatching { socket.close() }
                throw IOException("the app stopped reading")
            }
            queue.put(b.copyOfRange(off, off + len))
        }

        /** The server is done: what is queued still goes out, then the connection closes. */
        override fun close() {
            if (closed) return
            closed = true
            queue.put(END)
        }

        private fun drain() {
            try {
                val out = socket.getOutputStream()
                while (true) {
                    val chunk = queue.take()
                    if (chunk === END) break
                    out.write(chunk)
                    queued.addAndGet(-chunk.size.toLong())
                }
            } catch (e: Exception) {
                // Xray went away.
            } finally {
                runCatching { socket.close() }
            }
        }
    }

    private val END = ByteArray(0)

    private fun reply(output: OutputStream, code: Int) {
        runCatching { output.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)) }
    }

    private fun randomToken(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also { SecureRandom().nextBytes(it) })
}

/** The server's host key as OpenSSH prints it. */
internal fun fingerprint(key: ByteArray): String =
    "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

private fun looksLikeIp(value: String) = value.all { it.isDigit() || it == '.' } || value.contains(':')
