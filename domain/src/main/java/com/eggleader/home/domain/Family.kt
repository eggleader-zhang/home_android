package com.eggleader.home.domain

import com.eggleader.home.model.Account
import com.eggleader.home.model.Change
import java.net.URLEncoder
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * Account-scoped tools. Implementations validate each route, own authorization and discard stale
 * responses.
 */
interface Family {
    val account: Account
    val partition: String
    val origin: String
    val video: OkHttpClient
    val audio: OkHttpClient

    fun supports(feature: String): Boolean

    fun can(permission: String) = account.can(permission)

    suspend fun read(route: String): JSONObject

    suspend fun write(
        route: String,
        body: JSONObject = JSONObject(),
        verb: String = "POST",
    ): JSONObject

    suspend fun command(
        type: String,
        id: Long,
        route: String,
        body: JSONObject,
        verb: String = "POST",
    ): Change<JSONObject>
}

fun query(s: String): String = URLEncoder.encode(s, "UTF-8")

fun JSONObject.text(k: String, default: String = "") =
    if (isNull(k)) default else optString(k, default)

fun JSONObject.rows(key: String = "items") =
    optJSONArray(key)
        ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        .orEmpty()

fun JSONObject.strings(key: String) =
    optJSONArray(key)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

fun json(vararg fields: Pair<String, Any?>) =
    JSONObject().apply {
        for ((key, value) in fields) if (value != null)
            put(key, if (value is Collection<*>) JSONArray(value) else value)
    }

fun bytes(n: Long): String =
    when {
        n >= 1073741824L -> "%.1f GB".format(n / 1073741824.0)
        n >= 1048576L -> "%.1f MB".format(n / 1048576.0)
        n >= 1024L -> "%.1f KB".format(n / 1024.0)
        else -> "$n B"
    }
