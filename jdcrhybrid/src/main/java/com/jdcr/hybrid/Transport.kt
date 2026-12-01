package com.jdcr.hybrid

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * One document's bidirectional bridge. The adapter translates its wire format and errors.
 * All these operations run on the UI dispatcher. A new transport must admit messages only
 * from the new main document, including when successive documents have the same origin.
 */
interface Transport {
    /** Register the native endpoint before the engine loads the document. */
    fun bind(handler: suspend (method: String, args: JsonObject) -> JsonElement)

    /** Complete after the web endpoint is ready. Throw on a terminal handshake failure. */
    suspend fun awaitReady()

    /** Release any local callback registration on cancellation. A web-side action may continue. */
    suspend fun call(method: String, args: JsonObject): JsonElement

    /** Idempotently unregister the endpoint and abandon all outstanding callbacks. */
    fun close()
}
