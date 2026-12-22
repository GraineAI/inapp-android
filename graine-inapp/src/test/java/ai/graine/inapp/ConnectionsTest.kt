package ai.graine.inapp

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

/**
 * WHICH CONNECTION A REQUEST GOES ON ([Connections]), with real ones: a small
 * TLS server on this machine that says which of its connections it answered on,
 * and can go silent on every one it has, as a network that let go of them does.
 */
class ConnectionsTest {
    /** Answers each request with the number of the connection it came on. */
    private class Server(sockets: ServerSocket) {
        val port = sockets.localPort
        private val listening = sockets
        private val made = AtomicInteger()
        /** Connections up to this one are dead: what is sent on them is never answered. */
        @Volatile var deadUpTo = 0
        val count get() = made.get()
        /** Requests that must be there together before any is answered, so each has a connection of its own. */
        @Volatile var together: CyclicBarrier? = null
        private val open = Collections.synchronizedList(mutableListOf<Socket>())

        init {
            thread(isDaemon = true) {
                while (true) {
                    val s = try { listening.accept() } catch (_: IOException) { break }
                    open += s
                    val n = made.incrementAndGet()
                    thread(isDaemon = true) { runCatching { serve(s, n) } }
                }
            }
        }

        private fun serve(s: Socket, n: Int) {
            val input = s.getInputStream().buffered()
            while (true) {
                val head = head(input) ?: return
                val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                repeat(length) { input.read() }
                if (n <= deadUpTo) { Thread.sleep(60_000); return }
                together?.await(5, TimeUnit.SECONDS)
                val body = "$n"
                s.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray())
                    flush()
                }
            }
        }

        private fun head(input: InputStream): String? {
            val b = StringBuilder()
            while (!b.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) return null; b.append(c.toChar()) }
            return b.toString()
        }

        fun stop() { runCatching { listening.close() }; synchronized(open) { open.forEach { runCatching { it.close() } } } }
    }

    companion object {
        private lateinit var tls: SSLContext

        /** A certificate of its own, made here by the JDK's keytool. */
        @BeforeClass @JvmStatic fun certificate() {
            val store = File.createTempFile("graine-tls", ".p12").apply { delete(); deleteOnExit() }
            val made = ProcessBuilder(
                File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "test", "-keyalg", "EC", "-groupname", "secp256r1",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", store.path, "-storepass", "changeit",
            ).redirectErrorStream(true).start()
            val said = made.inputStream.bufferedReader().readText()
            assertEquals(said, 0, made.waitFor())
            val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "changeit".toCharArray()) } }
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "changeit".toCharArray()) }
            val trusted = KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("test", keys.getCertificate("test")) }
            val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
            tls = SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
        }
    }

    private lateinit var platformTls: SSLSocketFactory
    private lateinit var platformNames: HostnameVerifier
    private lateinit var server: Server
    private var now = 1_000_000L
    private val connections = Connections { now }

    private fun tlsServer() = Server(tls.serverSocketFactory.createServerSocket(0, 50, InetAddress.getByName("127.0.0.1")))

    @Before fun up() {
        platformTls = HttpsURLConnection.getDefaultSSLSocketFactory()
        platformNames = HttpsURLConnection.getDefaultHostnameVerifier()
        // The app's own TLS, whatever it is: what a connection comes with is what is used.
        HttpsURLConnection.setDefaultSSLSocketFactory(tls.socketFactory)
        server = tlsServer()
    }

    @After fun down() {
        HttpsURLConnection.setDefaultSSLSocketFactory(platformTls)
        HttpsURLConnection.setDefaultHostnameVerifier(platformNames)
        server.stop()
    }

    private fun Server.url(host: String = "localhost") = "https://$host:$port/api/embed/ticket"

    /** One POST: the number of the connection it was answered on. */
    private fun ask(line: Line = Line.RECENT, to: String = server.url(), over: Connections = connections, readMs: Int = 3_000): Int =
        over.send("POST", to, """{"mode":"text"}""", 3_000, readMs, line).also { assertEquals(200, it.code) }.body.toInt()

    /** [n] requests at once, each on a connection of its own, all kept afterwards. */
    private fun openTogether(n: Int, line: Line = Line.RECENT): Set<Int> {
        server.together = CyclicBarrier(n)
        val got = Collections.synchronizedSet(mutableSetOf<Int>())
        (1..n).map { thread { got += ask(line) } }.forEach { it.join(5_000) }
        server.together = null
        assertEquals(n, got.size)
        return got
    }

    @Test fun theRequestsOfOneMomentShareTheirConnection() {
        val first = ask()
        now += Connections.REUSE_MS - 1
        assertEquals("the same one", first, ask())
        assertEquals("a GET's too", first, connections.send("GET", server.url(), null, 3_000, 3_000).body.toInt())
        assertEquals(1, server.count)
    }

    @Test fun aConnectionThatHasRestedIsNotUsedAgain() {
        val first = ask()
        now += Connections.REUSE_MS
        val second = ask()
        assertNotEquals("a new one", first, second)
        now += 1_000
        assertEquals("which the next shares", second, ask())
        assertEquals(2, server.count)
        // The phone's clock put back: how long it has rested cannot be told.
        now -= 3_600_000
        assertNotEquals(second, ask())
    }

    @Test fun aTappedCallTakesTheConnectionThereIsWhateverItsAge() {
        val first = ask()
        now += 4 * 60_000
        assertEquals("no handshake at the tap", first, ask(Line.KEPT))
        assertEquals(1, server.count)
        assertNotEquals("and the next request makes its own, as ever", first, ask())
    }

    @Test fun aRequestThatGotNoAnswerTakesTheOthersAlong() {
        // The platform keeps several, and each would have cost the next request its eight seconds.
        openTogether(4)
        server.deadUpTo = server.count
        assertThrows(SocketTimeoutException::class.java) { ask(readMs = 200) }
        assertEquals("the very next is answered, on a new one", 5, ask(readMs = 1_000))
        assertEquals(5, ask())
        // A tapped call's too: it takes what there is, and the dead are not there any more.
        assertEquals(5, ask(Line.KEPT))
    }

    @Test fun oneMadeNewIsNewWhateverIsKept() {
        openTogether(3)
        server.deadUpTo = server.count
        assertEquals("not another of the dead", 4, ask(Line.NEW, readMs = 1_000))
        assertEquals("and the next shares it", 4, ask())
        assertEquals("each time", 5, ask(Line.NEW))
    }

    @Test fun theLateEndOfALostRequestLeavesItsTwinsConnectionAlone() {
        val dead = ask()
        server.deadUpTo = dead
        val lost = CountDownLatch(1)
        val waiting = CountDownLatch(1)
        thread { waiting.countDown(); runCatching { ask(readMs = 700) }; lost.countDown() }
        assertTrue(waiting.await(2, TimeUnit.SECONDS))
        Thread.sleep(150)
        val twin = ask(Line.NEW)
        assertNotEquals(dead, twin)
        assertTrue(lost.await(5, TimeUnit.SECONDS))
        assertEquals("its connection is good, and used", twin, ask())
    }

    @Test fun oneDeadIsReasonToDoubtEveryHosts() {
        val other = tlsServer()
        try {
            assertEquals(1, ask(to = other.url()))
            ask()
            server.deadUpTo = 1
            assertThrows(SocketTimeoutException::class.java) { ask(readMs = 200) }
            assertEquals("the other host's is not trusted either", 2, ask(to = other.url()))
        } finally {
            other.stop()
        }
    }

    @Test fun aHostThatRefusesIsNoReasonToDoubtTheOthers() {
        val first = ask()
        val gone = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertThrows(ConnectException::class.java) { ask(to = "https://localhost:$gone/api/embed/ticket") }
        assertEquals("one agent's server is down, another's is not", first, ask())
    }

    @Test fun eachHostHasItsOwn() {
        val other = tlsServer()
        try {
            val here = ask()
            assertEquals(1, ask(to = other.url()))
            assertEquals("asking one leaves the other's", here, ask())
            // One host's moment is not the other's.
            now += Connections.REUSE_MS - 10
            ask(Line.NEW)
            now += 20
            assertEquals(2, ask(to = other.url()))
            assertEquals("made ten milliseconds before the moment was over", 2, ask())
        } finally {
            other.stop()
        }
    }

    @Test fun theAppsOwnTlsIsWhatIsUsedAndAChangedOneAtOnce() {
        val first = ask()
        // An app may set its own at any time (a corporate proxy's certificate): what was made with the old is not used for it.
        val counted = AtomicInteger()
        HttpsURLConnection.setDefaultSSLSocketFactory(object : SSLSocketFactory() {
            private val its = tls.socketFactory
            override fun getDefaultCipherSuites() = its.defaultCipherSuites
            override fun getSupportedCipherSuites() = its.supportedCipherSuites
            override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket { counted.incrementAndGet(); return its.createSocket(s, host, port, autoClose) }
            override fun createSocket(): Socket { counted.incrementAndGet(); return its.createSocket() }
            override fun createSocket(host: String?, port: Int): Socket { counted.incrementAndGet(); return its.createSocket(host, port) }
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket { counted.incrementAndGet(); return its.createSocket(host, port, localHost, localPort) }
            override fun createSocket(host: InetAddress?, port: Int): Socket { counted.incrementAndGet(); return its.createSocket(host, port) }
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket { counted.incrementAndGet(); return its.createSocket(address, port, localAddress, localPort) }
        })
        assertNotEquals(first, ask())
        assertEquals("made by it", 1, counted.get())
        // And what it does not trust is not trusted: the name on the certificate is checked as ever.
        HttpsURLConnection.setDefaultSSLSocketFactory(platformTls)
        assertThrows(IOException::class.java) { ask() }
    }

    @Test fun aDevelopersPlainServerIsAskedAsAlways() {
        val plain = Server(ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")))
        try {
            val url = "http://localhost:${plain.port}/api/embed/session"
            assertEquals(1, ask(to = url))
            assertEquals(1, ask(to = url))
            assertEquals(1, ask(Line.KEPT, to = url))
        } finally {
            plain.stop()
        }
    }

    @Test fun thePlatformsHttpAsksForTheLineEachRequestIsFor() {
        val url = server.url()
        val first = PlatformHttp.post(url, "{}").body.toInt()
        assertEquals(first, PlatformHttp.post(url, "{}").body.toInt())
        assertEquals(first, PlatformHttp.postAtTap(url, "{}").body.toInt())
        val fresh = PlatformHttp.postAfresh(url, "{}").body.toInt()
        assertNotEquals(first, fresh)
        assertEquals("the direct mint's too", fresh, PlatformDirectHttp.postAtTap(url, "{}", 1_500).body.toInt())
        assertEquals(fresh, PlatformDirectHttp.get(url, 1_500).body.toInt())
    }

    // ── asked once more when no answer comes ─────────────────────────────────

    private class Asked(
        val first: () -> HttpReply,
        val second: () -> HttpReply = { error("not asked again") },
    ) : HttpPost {
        val how: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun post(url: String, json: String): HttpReply { how += "recent"; return first() }
        override fun postAtTap(url: String, json: String): HttpReply { how += "kept"; return first() }
        override fun postAfresh(url: String, json: String): HttpReply { how += "new"; return second() }
    }

    private fun twice(http: Asked, afterMs: Long = 60, tapped: Boolean = false) = AskTwice(http, afterMs).post("https://www.graine.ai/api/embed/ticket", "{}", tapped)

    @Test fun anAnswerInTimeIsTheAnswerWhateverItSays() {
        for (code in listOf(200, 401, 403, 429, 500, 503)) {
            val http = Asked({ HttpReply(code, "x") })
            assertEquals(code, twice(http).code)
            assertEquals(listOf("recent"), http.how)
        }
        val tap = Asked({ HttpReply(200, "x") })
        twice(tap, tapped = true)
        assertEquals("a tap waits for no handshake it need not", listOf("kept"), tap.how)
    }

    @Test fun withNoAnswerItIsAskedOnceMoreAndTheFirstAnswerCounts() {
        val never = CountDownLatch(1)
        val http = Asked({ never.await(); HttpReply(200, "late") }, { HttpReply(200, "second") })
        assertEquals("second", twice(http).body)
        assertEquals(listOf("recent", "new"), http.how)
        never.countDown()
        // The first was only slow: its answer is as good, and it is there before the second's.
        val slow = Asked({ Thread.sleep(150); HttpReply(200, "first") }, { Thread.sleep(2_000); HttpReply(200, "second") })
        assertEquals("first", twice(slow).body)
        // And one that fails while the other is on its way decides nothing.
        val one = Asked({ Thread.sleep(200); HttpReply(200, "first") }, { throw IOException("reset") })
        assertEquals("first", twice(one).body)
        val other = Asked({ Thread.sleep(100); throw SocketTimeoutException() }, { Thread.sleep(200); HttpReply(200, "second") })
        assertEquals("second", twice(other).body)
    }

    @Test fun oneThatFailsAtOnceIsNotSentAgain() {
        val gone = IOException("no network")
        val http = Asked({ throw gone })
        assertSame(gone, assertThrows(IOException::class.java) { twice(http, afterMs = 2_000) })
        assertEquals(listOf("recent"), http.how)
        val both = Asked({ Thread.sleep(100); throw SocketTimeoutException("first") }, { Thread.sleep(150); throw SocketTimeoutException("second") })
        assertEquals("the last to fail says why", "second", assertThrows(SocketTimeoutException::class.java) { twice(both) }.message)
    }
}
