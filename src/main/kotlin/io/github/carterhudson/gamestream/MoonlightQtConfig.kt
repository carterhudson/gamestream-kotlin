package io.github.carterhudson.gamestream

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines

private const val DEFAULT_HTTP_PORT = 47989

/**
 * The pairing that Moonlight-Qt saved in its `Moonlight.conf`, for its first host: enough to build a
 * [GameStreamHost] without pairing again.
 */
public data class MoonlightQtConfig(
    public val hostName: String?,
    public val address: String,
    public val httpsPort: Int,
    public val clientCertificatePem: String,
    public val clientKeyPem: String,
    public val serverCertificatePem: String,
    /** Apps the viewer hid in Moonlight, by [App.id]. */
    public val hiddenAppIds: Set<Int> = emptySet(),
) {
    /** A client for the paired host. */
    public fun host(): GameStreamHost = GameStreamHost(
        address = address,
        httpsPort = httpsPort,
        clientCertificatePem = clientCertificatePem,
        clientKeyPem = clientKeyPem,
        serverCertificatePem = serverCertificatePem,
    )

    public companion object {
        /** Reads [file], or returns null when it is missing or holds no paired host. */
        public fun read(file: Path): MoonlightQtConfig? {
            if (!file.exists()) return null
            val lines = file.readLines()
            val general = lines.section("[General]")
            val hosts = lines.section("[hosts]")
            val address = hosts["1\\manualaddress"]?.takeIf { it.isNotBlank() }
                ?: hosts["1\\localaddress"]?.takeIf { it.isNotBlank() }
                ?: return null
            val httpPort = hosts["1\\localport"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_HTTP_PORT
            return MoonlightQtConfig(
                hostName = hosts["1\\hostname"]?.takeIf { it.isNotBlank() },
                address = address,
                // The host serves HTTPS five ports below its HTTP port (47989 -> 47984).
                httpsPort = httpPort - 5,
                clientCertificatePem = general["certificate"]?.qtByteArray() ?: return null,
                clientKeyPem = general["key"]?.qtByteArray() ?: return null,
                serverCertificatePem = hosts["1\\srvcert"]?.qtByteArray() ?: return null,
                hiddenAppIds = hosts.hiddenAppIds(),
            )
        }
    }
}

/** Moonlight lists the host's apps as `1\apps\<n>\id` and `1\apps\<n>\hidden`, counting from 1. */
private fun Map<String, String>.hiddenAppIds(): Set<Int> {
    val count = this["1\\apps\\size"]?.toIntOrNull() ?: return emptySet()
    return (1..count)
        .filter { this["1\\apps\\$it\\hidden"] == "true" }
        .mapNotNull { this["1\\apps\\$it\\id"]?.toIntOrNull() }
        .toSet()
}

private fun List<String>.section(header: String): Map<String, String> = dropWhile { it != header }
    .drop(1)
    .takeWhile { !it.startsWith("[") }
    .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
    .toMap()

/** Qt writes a byte array as `@ByteArray(...)`, quoted when it holds spaces, with newlines as `\n`. */
internal fun String.qtByteArray(): String? = removeSurrounding("\"")
    .takeIf { it.startsWith("@ByteArray(") && it.endsWith(")") }
    ?.removeSurrounding(prefix = "@ByteArray(", suffix = ")")
    ?.replace("\\n", "\n")
