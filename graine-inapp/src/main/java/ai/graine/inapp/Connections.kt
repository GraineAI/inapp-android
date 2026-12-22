package ai.graine.inapp

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/** Which connection a request goes on ([Connections]). */
internal enum class Line {
    /** One made a moment ago ([Connections.REUSE_MS]), else a new one. Every request but the two below. */
    RECENT,
    /** Whatever the platform still has, else a new one: what a tapped call asks first — a tap waits for no handshake it need not. */
    KEPT,
    /** A new one, always: for a request whose twin got no answer. */
    NEW,
}

/**
 * THE CONNECTION A REQUEST GOES ON.
 *
 * The platform keeps a finished request's connection and gives it to the next
 * one: five of them, five minutes each. One that has rested may be dead without
 * the phone knowing — the network in between let go of it and told nobody. A
 * request put on it is sent and never answered, which is not heard of until its
 * time runs out eight seconds later, and the next request gets the next of the
 * five. (22 December 2026: a chat opened two minutes after its app took 33
 * seconds, three dead connections one after the other. A new one answered in
 * one. Measured on that network the same day, fifteen seconds' rest was enough.)
 *
 * So the platform is told which it may use. It gives a kept connection only to a
 * request with the very TLS factory the connection was made with. Here a host's
 * requests share one for [REUSE_MS]; the next has a factory of its own, the same
 * TLS by another name, and what was made with the one before is never asked for
 * again — the platform lets go of it in its own time.
 *
 * And a request that got no answer takes every connection made before it along
 * ([lost]), on every host: one dead is reason to doubt them all.
 *
 * Over plain http — a developer's own server — the platform decides, as always.
 */
internal class Connections(
    /** The wall clock: it goes on while the phone sleeps, as a connection's rest does. */
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** The platform's own TLS by another name: nothing of it is changed. */
    private class Named(private val tls: SSLSocketFactory) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = tls.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = tls.supportedCipherSuites
        override fun createSocket(): Socket = tls.createSocket()
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket = tls.createSocket(s, host, port, autoClose)
        override fun createSocket(host: String?, port: Int): Socket = tls.createSocket(host, port)
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            tls.createSocket(host, port, localHost, localPort)
        override fun createSocket(host: InetAddress?, port: Int): Socket = tls.createSocket(host, port)
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            tls.createSocket(address, port, localAddress, localPort)
    }

    /** One host's connections of a while: the factory they are made with, whose TLS it is, and when the first was. */
    private class Batch(val name: SSLSocketFactory, val tls: SSLSocketFactory, val since: Long, val number: Int)

    private val batches = HashMap<String, Batch>()
    private var made = 0

    /** A connection to [url], not opened yet, and the newest batch there was when it was asked for ([lost]). */
    private fun open(url: String, line: Line): Pair<HttpURLConnection, Int> {
        val connection = URL(url).openConnection() as HttpURLConnection
        synchronized(batches) {
            // An app may run another network stack in the platform's place, and one that takes no factory keeps its own rule.
            if (connection is HttpsURLConnection) runCatching {
                val tls = connection.sslSocketFactory
                val host = "${connection.url.host.lowercase()}:${connection.url.port}"
                val now = clock()
                val current = batches[host]?.takeIf {
                    it.tls === tls && when (line) {
                        Line.RECENT -> now - it.since in 0 until REUSE_MS
                        Line.KEPT -> true
                        Line.NEW -> false
                    }
                }
                connection.sslSocketFactory = (current ?: Batch(Named(tls), tls, now, ++made).also { batches[host] = it }).name
            }
            return connection to made
        }
    }

    /** A request got no answer: no connection made up to [newest] is used again. One made since — for its twin — is. */
    private fun lost(newest: Int) = synchronized(batches) { batches.values.removeAll { it.number <= newest } }

    /**
     * One request to the end of its answer, which hands the connection back to
     * the platform. No Origin header: an app is `app://` on the agent's Allowed
     * domains. Throws on a network error.
     */
    fun send(method: String, url: String, json: String?, connectMs: Int, readMs: Int, line: Line = Line.RECENT): HttpReply {
        val (connection, newest) = open(url, line)
        try {
            connection.requestMethod = method
            connection.connectTimeout = connectMs
            connection.readTimeout = readMs
            if (json == null) {
                connection.useCaches = false
            } else {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            return HttpReply(code, body, connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull())
        } catch (e: SocketTimeoutException) {
            // No answer. (A host that refuses or is not found has said so: it is no reason to doubt the others'.)
            lost(newest)
            throw e
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /**
         * How long a host's connections are used again. The requests of one
         * moment — the app opening, a conversation starting — share theirs; an
         * older one costs less to make again (a tenth of a second) than to trust.
         */
        const val REUSE_MS = 10_000L

        /** The process's: the platform's connections are the process's too. */
        val shared = Connections()
    }
}

/**
 * ASKED ONCE MORE WHEN NO ANSWER COMES — for what a conversation waits on and
 * may be sent twice: a ticket nobody uses lapses by itself. A request the
 * network lost is not heard of for eight seconds, and all that while the
 * customer reads "Connecting". So with no answer in [afterMs] the same goes once
 * more, on a connection of its own, and the first answer is the one, whatever it
 * says; the other's is nobody's. One that fails before then is not sent again:
 * the phone has no network, and said so. A call's credential is asked for by the
 * same rule (RtcCallSession.askOnceMore).
 *
 * Blocks until the answer, as a request does.
 */
internal class AskTwice(private val http: HttpPost, private val afterMs: Long = AFTER_MS, private val onAgain: () -> Unit = {}) {
    /** [tapped]: for a call the customer has tapped, whose first request takes the connection there is ([Line.KEPT]). */
    fun post(url: String, json: String, tapped: Boolean = false): HttpReply {
        val answers = LinkedBlockingQueue<Result<HttpReply>>()
        fun ask(send: () -> HttpReply) =
            Thread({ answers.put(runCatching(send)) }, "graine-ticket").apply { isDaemon = true }.start()
        ask { if (tapped) http.postAtTap(url, json) else http.post(url, json) }
        answers.poll(afterMs, TimeUnit.MILLISECONDS)?.let { return it.getOrThrow() }
        onAgain()
        ask { http.postAfresh(url, json) }
        val first = answers.take()
        return (if (first.isSuccess) first else answers.take()).getOrThrow()
    }

    companion object {
        /** As a call's credential: a ticket is answered in well under a second. */
        const val AFTER_MS = 1_500L
    }
}
