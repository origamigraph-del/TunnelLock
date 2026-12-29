package app.tunnellock.vpn

import android.content.Context
import app.tunnellock.data.AppLog
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * libawgexec.so (native/awg) as a process of its own: it serves a SOCKS5 proxy on
 * 127.0.0.1, for TCP and UDP, that Xray sends the apps' traffic to. The proxy wants a
 * random login, so no other app on the phone can use it. Behind it is an AmneziaWG
 * connection ([AwgTunnel]) or an OpenVPN process ([OpenVpnProxy]).
 *
 * The config, keys included, goes to the process over a pipe: it is never in a file, on
 * the command line or in the log. The process ends when that pipe closes, so it cannot
 * outlive TunnelLock. If it ends by itself it is started again on the same port; until
 * then Xray has nowhere to send anything, so nothing gets out.
 */
class ProxyProcess(private val context: Context, private val tag: String) {

    /** Where Xray finds the proxy. */
    data class Bridge(val port: Int, val user: String, val password: String)

    private companion object {
        const val START_TIMEOUT_S = 10L
        const val RESTART_MS = 2_000L
    }

    private class Run(val config: (listen: String, user: String, password: String) -> String, val onRestart: () -> Unit) {
        val user = "tunnellock"
        val password = randomToken()
        @Volatile var ended = false
        @Volatile var process: Process? = null
        val answered = CountDownLatch(1)
    }

    private val lock = Any()
    private var current: Run? = null

    /**
     * Starts the process and waits until its proxy listens. The server need not have answered yet.
     * [onRestart] is called when it ended by itself and runs again.
     */
    fun start(onRestart: () -> Unit = {}, config: (listen: String, user: String, password: String) -> String): Bridge {
        stop()
        val run = Run(config, onRestart)
        synchronized(lock) { current = run }
        val listening = CompletableFuture<Int>()
        try {
            val process = launch(run, port = 0)
            thread(name = "proxy-process", isDaemon = true) { follow(run, process, listening) }
            val port = listening.get(START_TIMEOUT_S, TimeUnit.SECONDS)
            return Bridge(port, run.user, run.password)
        } catch (e: Exception) {
            end(run)
            throw IOException((e.cause ?: e).message ?: "it did not answer")
        }
    }

    /** Waits until the server has answered; false if it has not within [timeoutMs]. */
    fun awaitHandshake(timeoutMs: Long): Boolean =
        synchronized(lock) { current }?.answered?.await(timeoutMs, TimeUnit.MILLISECONDS) == true

    /** One more line for the process, after its config. */
    fun send(line: String) {
        val process = synchronized(lock) { current }?.process ?: throw IOException("it is not running")
        synchronized(process) {
            process.outputStream.write((line + "\n").toByteArray())
            process.outputStream.flush()
        }
    }

    /** Ends the process. Safe to call when not running. */
    fun stop() {
        synchronized(lock) { current }?.let(::end)
    }

    private fun end(run: Run) {
        run.ended = true
        synchronized(lock) { if (current === run) current = null }
        run.process?.destroy()
    }

    private fun launch(run: Run, port: Int): Process {
        val exe = File(context.applicationInfo.nativeLibraryDir, "libawgexec.so")
        if (!exe.exists()) throw IOException("$tag is not part of this build")
        val config = run.config("127.0.0.1:$port", run.user, run.password)
        val process = ProcessBuilder(exe.absolutePath).redirectErrorStream(true).start()
        // The config comes before anything [send] adds.
        synchronized(process) {
            run.process = process
            // Stopped while it was starting.
            if (run.ended) process.destroy()
            // Kept open: closing it ends the process.
            process.outputStream.write(config.toByteArray())
            process.outputStream.flush()
        }
        return process
    }

    /** Reads what the process says, and starts it again should it end by itself. */
    private fun follow(run: Run, first: Process, listening: CompletableFuture<Int>) {
        var process = first
        while (true) {
            runCatching { process.inputStream.bufferedReader().use { read(run, it, listening) } }
            // Not started at all: that is for the caller to report.
            listening.completeExceptionally(IOException("it ended at once"))
            if (listening.isCompletedExceptionally) return
            if (run.ended) return
            AppLog.w(tag, "the process ended by itself; starting it again")
            process.destroy()
            while (true) {
                Thread.sleep(RESTART_MS)
                if (run.ended) return
                process = runCatching { launch(run, listening.get()) }
                    .onFailure { AppLog.w(tag, "not started: ${it.message}") }
                    .getOrNull() ?: continue
                run.onRestart()
                break
            }
        }
    }

    private fun read(run: Run, output: BufferedReader, listening: CompletableFuture<Int>) {
        var last = ""
        var crashed = false
        output.forEachLine { line ->
            val text = line.substringAfter(' ', "")
            when (line.substringBefore(' ')) {
                "LISTEN" -> text.substringAfterLast(':').toIntOrNull()?.let { listening.complete(it) }
                "HANDSHAKE" -> {
                    AppLog.i(tag, "the server answered")
                    run.answered.countDown()
                }
                "ERROR" -> {
                    AppLog.w(tag, "stopped: $text")
                    listening.completeExceptionally(IOException(text))
                }
                // Repeated every few seconds while there is no network.
                "LOG" -> if (line != last && !run.ended) AppLog.i(tag, text)
                // The linker or a crash: the first line says what it was.
                else -> if (!crashed && line.isNotBlank()) {
                    crashed = true
                    AppLog.w(tag, line.take(200))
                }
            }
            last = line
        }
    }
}

private fun randomToken(): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also { SecureRandom().nextBytes(it) })
