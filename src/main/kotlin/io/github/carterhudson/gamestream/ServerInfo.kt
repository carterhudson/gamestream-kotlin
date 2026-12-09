package io.github.carterhudson.gamestream

/** What a host's `serverinfo` reports. [currentGameId] is null when no app is running. */
public data class ServerInfo(
    public val hostname: String,
    public val appVersion: String?,
    public val uniqueId: String?,
    public val busy: Boolean,
    public val currentGameId: Int?,
)
