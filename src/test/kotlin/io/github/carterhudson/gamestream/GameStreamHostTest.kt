package io.github.carterhudson.gamestream

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GameStreamHostTest {
    private val responses = mutableMapOf(
        "/serverinfo" to """
            <?xml version="1.0" encoding="utf-8"?>
            <root status_code="200">
              <hostname>Gaming PC</hostname>
              <appversion>7.1.431.-1</appversion>
              <uniqueid>A1B2</uniqueid>
              <state>SUNSHINE_SERVER_BUSY</state>
              <currentgame>881448767</currentgame>
            </root>
        """.trimIndent(),
        "/cancel" to """<root status_code="200"><cancel>1</cancel></root>""",
        "/applist" to """
            <?xml version="1.0" encoding="utf-8"?>
            <root status_code="200">
              <App><IsHdrSupported>1</IsHdrSupported><AppTitle>Baldur&apos;s Gate 3</AppTitle><ID>863402217</ID></App>
              <App><IsHdrSupported>0</IsHdrSupported><AppTitle>Desktop</AppTitle><ID>881448767</ID></App>
            </root>
        """.trimIndent(),
        "/appasset" to "PNG bytes",
    )
    @Volatile
    private var lastQuery = ""
    private val server = startServer()

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun `server info reports the running app`() = runTest {
        assertEquals(
            expected = ServerInfo(
                hostname = "Gaming PC",
                appVersion = "7.1.431.-1",
                uniqueId = "A1B2",
                busy = true,
                currentGameId = 881448767,
            ),
            actual = host().serverInfo(),
        )
    }

    @Test
    fun `no running app is null`() = runTest {
        responses["/serverinfo"] =
            """<root status_code="200"><state>SUNSHINE_SERVER_FREE</state><currentgame>0</currentgame></root>"""
        val info = host().serverInfo()
        assertEquals(expected = null, actual = info.currentGameId)
        assertEquals(expected = false, actual = info.busy)
    }

    @Test
    fun `quit is confirmed`() = runTest {
        assertTrue(host().quit())
    }

    @Test
    fun `apps are listed in the host's order`() = runTest {
        assertEquals(
            expected = listOf(
                App(id = 863402217, name = "Baldur's Gate 3", hdrSupported = true),
                App(id = 881448767, name = "Desktop", hdrSupported = false),
            ),
            actual = host().apps(),
        )
    }

    @Test
    fun `box art is the host's image`() = runTest {
        assertEquals(expected = "PNG bytes", actual = host().boxArt(863402217).decodeToString())
        assertEquals(expected = "appid=863402217&AssetType=2&AssetIdx=0", actual = lastQuery.substringAfter('&'))
    }

    @Test
    fun `missing box art throws`() = runTest {
        responses.remove("/appasset")
        assertFailsWith<IOException> { host().boxArt(1) }
    }

    @Test
    fun `an error status throws`() = runTest {
        responses["/serverinfo"] = """<root status_code="401" status_message="The client is not authorized"/>"""
        val error = assertFailsWith<GameStreamException> { host().serverInfo() }
        assertEquals(expected = 401, actual = error.statusCode)
        assertEquals(expected = "The client is not authorized", actual = error.message)
    }

    @Test
    fun `another server certificate is rejected`() = runTest {
        assertFailsWith<IOException> { host(pinned = resource("other.pem")).serverInfo() }
    }

    @Test
    fun `Moonlight Qt config yields a working host`() = runTest {
        val file = Files.createTempFile("Moonlight", ".conf")
        fun qt(pem: String) = "\"@ByteArray(${pem.replace("\n", "\\n")})\""
        file.writeText(
            """
            [General]
            certificate=${qt(resource("client.pem"))}
            key=${qt(resource("client.key"))}

            [hosts]
            1\hostname=Gaming PC
            1\localaddress=127.0.0.1
            1\localport=${server.address.port + 5}
            1\srvcert=${qt(resource("server.pem"))}
            1\apps\1\hidden=false
            1\apps\1\id=863402217
            1\apps\2\hidden=true
            1\apps\2\id=2147483506
            1\apps\size=2
            size=1
            """.trimIndent(),
        )
        val config = assertNotNull(MoonlightQtConfig.read(file))
        assertEquals(expected = "Gaming PC", actual = config.hostName)
        assertEquals(expected = server.address.port, actual = config.httpsPort)
        assertEquals(expected = setOf(2147483506), actual = config.hiddenAppIds)
        assertEquals(expected = "Gaming PC", actual = config.host().serverInfo().hostname)
    }

    private fun host(pinned: String = resource("server.pem")) = GameStreamHost(
        address = "127.0.0.1",
        httpsPort = server.address.port,
        clientCertificatePem = resource("client.pem"),
        clientKeyPem = resource("client.key"),
        serverCertificatePem = pinned,
    )

    /** An HTTPS server that, like Sunshine, demands the paired client's certificate. */
    private fun startServer(): HttpsServer {
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(
                "server",
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pemBody(resource("server.key")))),
                CharArray(0),
                arrayOf(certificate(resource("server.pem"))),
            )
        }
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(keyStore, CharArray(0)) }
            .keyManagers
        val client = certificate(resource("client.pem"))
        val trustClient = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.firstOrNull() != client) throw CertificateException("Unpaired client")
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS").apply { init(keyManagers, arrayOf(trustClient), null) }
        return HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = object : HttpsConfigurator(context) {
                override fun configure(params: HttpsParameters) {
                    params.needClientAuth = true
                }
            }
            createContext("/") { exchange ->
                lastQuery = exchange.requestURI.query.orEmpty()
                val body = responses[exchange.requestURI.path]
                    ?.takeIf { lastQuery.substringBefore('&') == "uniqueid=0123456789ABCDEF" }
                    .orEmpty()
                    .toByteArray()
                exchange.sendResponseHeaders(if (body.isEmpty()) 404 else 200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
    }

    private fun resource(name: String): String =
        checkNotNull(javaClass.getResource("/$name")) { name }.readText()

    private fun certificate(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate

    private fun pemBody(pem: String): ByteArray =
        Base64.getMimeDecoder().decode(pem.lines().filterNot { it.startsWith("-----") }.joinToString(""))
}
