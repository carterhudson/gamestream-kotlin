package io.github.carterhudson.gamestream

/** An app the host offers to stream. [id] is the one [ServerInfo.currentGameId] reports while it runs. */
public data class App(
    public val id: Int,
    public val name: String,
    public val hdrSupported: Boolean,
)
