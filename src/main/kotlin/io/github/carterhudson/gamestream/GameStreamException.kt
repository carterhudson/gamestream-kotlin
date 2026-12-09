package io.github.carterhudson.gamestream

import java.io.IOException

/** The host answered, but with an error status, for example 401 when this client is not paired with it. */
public class GameStreamException(
    public val statusCode: Int,
    message: String,
) : IOException(message)
