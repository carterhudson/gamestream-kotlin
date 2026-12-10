package io.github.carterhudson.gamestream

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.w3c.dom.Element
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

private const val CONNECT_TIMEOUT_MS = 3_000
private const val READ_TIMEOUT_MS = 3_000

/** The host waits for the app to close before it answers a quit. */
private const val QUIT_TIMEOUT_MS = 20_000

/**
 * A Sunshine or GameStream host that this client has already paired with. Requests go over HTTPS, presenting the
 * client certificate from pairing and trusting only the host certificate pinned then. Only that connection reports
 * the running app; the host's plain HTTP port always says none is running.
 *
 * [address] is a host name or IP address. [httpsPort] is the host's HTTPS port: Sunshine serves it five below its
 * HTTP port (47989 by default). [clientKeyPem] is an unencrypted PKCS#8 RSA key. Bad PEM fails here, with an
 * [IllegalArgumentException] or a [java.security.GeneralSecurityException].
 *
 * Every request fails with an [IOException] when the host cannot be reached, presents another certificate, or
 * answers with an error ([GameStreamException]).
 */
public class GameStreamHost(
    private val address: String,
    private val httpsPort: Int = 47984,
    clientCertificatePem: String,
    clientKeyPem: String,
    serverCertificatePem: String,
    private val uniqueId: String = "0123456789ABCDEF",
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val sslContext: SSLContext = sslContext(
        clientCertificate = clientCertificatePem.toCertificate(),
        clientKey = clientKeyPem.pemBody(),
        serverCertificate = serverCertificatePem.toCertificate(),
    )

    /** The host's name, version and state, including the app it is running. */
    public suspend fun serverInfo(): ServerInfo {
        val root = request(
            path = "serverinfo",
            readTimeoutMs = READ_TIMEOUT_MS,
        )
        val state = root.text("state").orEmpty()
        return ServerInfo(
            hostname = root.text("hostname").orEmpty(),
            appVersion = root.text("appversion"),
            uniqueId = root.text("uniqueid"),
            busy = state.endsWith("_BUSY"),
            currentGameId = root.text("currentgame")?.toIntOrNull()?.takeIf { it != 0 },
        )
    }

    /** The apps the host offers, in the host's order. */
    public suspend fun apps(): List<App> {
        val apps = request(
            path = "applist",
            readTimeoutMs = READ_TIMEOUT_MS,
        ).getElementsByTagName("App")
        return (0 until apps.length).mapNotNull { index ->
            val app = apps.item(index) as Element
            App(
                id = app.text("ID")?.toIntOrNull() ?: return@mapNotNull null,
                name = app.text("AppTitle").orEmpty(),
                hdrSupported = app.text("IsHdrSupported") == "1",
            )
        }
    }

    /** The box art for app [appId], as the image file the host stores (PNG from Sunshine). */
    public suspend fun boxArt(appId: Int): ByteArray = fetch(
        path = "appasset",
        query = "&appid=$appId&AssetType=2&AssetIdx=0",
        readTimeoutMs = READ_TIMEOUT_MS,
    ) { it }

    /** Closes the running app on the host, as Moonlight's Quit session does. True when the host confirms it. */
    public suspend fun quit(): Boolean = request(
        path = "cancel",
        readTimeoutMs = QUIT_TIMEOUT_MS,
    ).text("cancel") == "1"

    /** An XML request: the root element, after checking the status the host put in it. */
    private suspend fun request(
        path: String,
        readTimeoutMs: Int,
    ): Element = fetch(
        path = path,
        query = "",
        readTimeoutMs = readTimeoutMs,
    ) { bytes ->
        val root = parseXml(bytes)
        val status = root.getAttribute("status_code").toIntOrNull() ?: 200
        if (status != 200) {
            throw GameStreamException(
                statusCode = status,
                message = root.getAttribute("status_message").ifEmpty { "Host answered $status" },
            )
        }
        root
    }

    /** Gets [path] with [query] appended after the client's id, and hands the body to [read]. */
    private suspend fun <T> fetch(
        path: String,
        query: String,
        readTimeoutMs: Int,
        read: (ByteArray) -> T,
    ): T = runInterruptible(ioDispatcher) {
        val id = URLEncoder.encode(uniqueId, Charsets.UTF_8)
        val connection = URI("https://${hostPart()}:$httpsPort/$path?uniqueid=$id$query").toURL()
            .openConnection() as HttpsURLConnection
        connection.sslSocketFactory = sslContext.socketFactory
        // The host's certificate is pinned in the trust manager. It is self-signed and names no host, so the usual
        // name check cannot apply and adds nothing on top of the pin.
        connection.setHostnameVerifier { _, _ -> true }
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = readTimeoutMs
        // Disconnect without closing the stream first: closing it would hand the socket to the JDK's keep-alive
        // pool, and the host leaves a kept-alive socket stale, so the next request on it waits out the read timeout.
        val bytes = try {
            connection.inputStream.readBytes()
        } finally {
            connection.disconnect()
        }
        read(bytes)
    }

    /** IPv6 addresses need brackets in a URL. */
    private fun hostPart(): String = if (':' in address && !address.startsWith("[")) "[$address]" else address
}

private fun sslContext(
    clientCertificate: X509Certificate,
    clientKey: ByteArray,
    serverCertificate: X509Certificate,
): SSLContext {
    val keyStore = KeyStore.getInstance("PKCS12").apply {
        load(null, null)
        setKeyEntry(
            "client",
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(clientKey)),
            CharArray(0),
            arrayOf(clientCertificate),
        )
    }
    val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        .apply { init(keyStore, CharArray(0)) }
        .keyManagers
    return SSLContext.getInstance("TLS").apply {
        init(keyManagers, arrayOf(PinnedTrust(serverCertificate)), null)
    }
}

/** Trusts the one certificate pinned for the host when it paired, and nothing else. */
private class PinnedTrust(private val pinned: X509Certificate) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        if (chain.firstOrNull() != pinned) throw CertificateException("Not the paired host's certificate")
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String): Unit =
        throw CertificateException("Client side only")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private fun parseXml(bytes: ByteArray): Element {
    val factory = DocumentBuilderFactory.newInstance().apply {
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        isExpandEntityReferences = false
    }
    return try {
        factory.newDocumentBuilder().parse(bytes.inputStream()).documentElement
    } catch (exception: org.xml.sax.SAXException) {
        throw IOException("Host sent malformed XML", exception)
    }
}

private fun Element.text(tag: String): String? =
    getElementsByTagName(tag).item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

private fun String.toCertificate(): X509Certificate =
    CertificateFactory.getInstance("X.509").generateCertificate(byteInputStream()) as X509Certificate

private fun String.pemBody(): ByteArray =
    Base64.getMimeDecoder().decode(lines().filterNot { it.startsWith("-----") }.joinToString(""))
