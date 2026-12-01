package com.jdcr.hybrid

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

interface HybridPlugin {

    val methods: Set<String>

    val requiresHost: Boolean
        get() = true

    val requiresVisible: Boolean
        get() = false

    suspend fun handle(method: String, args: JsonObject, host: HybridHost?): JsonElement

    fun close() {}

}