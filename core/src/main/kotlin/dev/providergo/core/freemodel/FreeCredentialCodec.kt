package dev.providergo.core.freemodel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Serialises a [FreeCredential] for the credential store.
 *
 * The credential is stored as one opaque string, so a channel's access token,
 * refresh token and display name travel together while still living in the OS
 * credential store rather than in SQLite.
 */
public fun encodeFreeCredential(credential: FreeCredential): String = buildJsonObject {
    put("accessToken", JsonPrimitive(credential.accessToken))
    credential.refreshToken?.let { put("refreshToken", JsonPrimitive(it)) }
    credential.tokenType.takeIf { it != "Bearer" }?.let { put("tokenType", JsonPrimitive(it)) }
    credential.accountLabel?.let { put("accountLabel", JsonPrimitive(it)) }
    credential.deviceId?.let { put("deviceId", JsonPrimitive(it)) }
    if (credential.extra.isNotEmpty()) {
        put(
            "extra",
            buildJsonObject {
                credential.extra.forEach { (key, value) -> put(key, JsonPrimitive(value)) }
            },
        )
    }
    if (credential.expiresAtMillis > 0) {
        put("expiresAtMillis", JsonPrimitive(credential.expiresAtMillis))
    }
}.toString()

/**
 * Reads a stored [FreeCredential], tolerating a plain token string.
 *
 * A user who pastes a bare token instead of completing the login flow is a
 * supported case; treating that as a JSON parse failure would silently drop
 * their credential.
 *
 * @return `null` when [stored] is blank or contains no token.
 */
public fun parseFreeCredential(stored: String): FreeCredential? {
    val trimmed = stored.trim()
    if (trimmed.isEmpty()) return null
    if (!trimmed.startsWith("{")) return FreeCredential(accessToken = trimmed)
    val element = runCatching { Json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null
    return fromJson(element)
}

private fun fromJson(element: JsonObject): FreeCredential? {
    val token = element.firstString("accessToken", "access_token") ?: return null
    return FreeCredential(
        accessToken = token,
        refreshToken = element.firstString("refreshToken", "refresh_token"),
        tokenType = element.firstString("tokenType", "token_type") ?: "Bearer",
        expiresAtMillis = element["expiresAtMillis"]?.jsonPrimitive?.longOrNull ?: 0L,
        accountLabel = element.firstString("accountLabel", "account_label"),
        deviceId = element.firstString("deviceId", "device_id", "device_mid"),
        extra = (element["extra"] as? JsonObject)
            ?.mapNotNull { (key, value) ->
                ((value as? JsonPrimitive)?.contentOrNull)?.let { key to it }
            }
            ?.toMap()
            ?: emptyMap(),
    )
}

private fun JsonObject.firstString(vararg keys: String): String? {
    for (key in keys) {
        val value = (this[key] as? JsonPrimitive)?.contentOrNull
        if (!value.isNullOrBlank()) return value
    }
    return null
}
