package com.eggleader.home.network

import com.eggleader.home.model.*
import org.json.JSONArray
import org.json.JSONObject

fun CardLayout.toJson() =
    JSONObject()
        .put("revision", revision)
        .put("local", local)
        .put(
            "cards",
            JSONArray().apply {
                cards.forEach { card ->
                    put(
                        JSONObject()
                            .put("id", card.id)
                            .put("hidden", card.hidden)
                            .put("size", if (card.compact) "compact" else "expanded")
                    )
                }
            },
        )

fun JSONObject.toLayout() =
    CardLayout(
            getInt("revision"),
            rows("cards").map {
                HomeCard(it.getString("id"), it.str("size") == "compact", it.optBoolean("hidden"))
            },
            optBoolean("local"),
        )
        .normalize()

class SyncApi
internal constructor(
    private val transport: Transport,
    private val authorize: suspend () -> String,
) {
    suspend fun layout() = (transport.read("mobile/layout", authorize()) as JSONObject).toLayout()

    suspend fun save(next: CardLayout) =
        (transport.mutate(
                "mobile/layout",
                authorize(),
                "PUT",
                JSONObject().put("cards", next.toJson().getJSONArray("cards")),
                mapOf("If-Match" to "\"${next.revision}\""),
            ) as JSONObject)
            .toLayout()

    suspend fun changes(domain: String, cursor: String?): Delta {
        require(domain in setOf("subscriptions", "downloads", "layout"))
        val query =
            cursor?.takeIf { it.matches(Regex("[a-f0-9]{48}")) }?.let { "&cursor=$it" }.orEmpty()
        val json = transport.read("mobile/changes?domain=$domain$query", authorize()) as JSONObject
        return Delta(
            json.getString("cursor"),
            json.getBoolean("more"),
            json.rows().map {
                val id = it.getLong("id")
                val value = it.optJSONObject("card")
                if (domain == "subscriptions" && value?.optString("status") == "archived")
                    return@map Revision(id, it.str("version"), true, null)
                val card =
                    value?.let { data ->
                        require(id == data.getLong("id"))
                        val status = data.str("status")
                        if (domain == "subscriptions")
                            Row(
                                id,
                                data.getString("title"),
                                if (data.getBoolean("enabled")) "追踪中" else "追踪暂停",
                                (if (data.str("media_type") == "tv") "剧集" else "电影") +
                                    " · " +
                                    friendlyState(status),
                            )
                        else
                            Row(
                                id,
                                data.getString("title"),
                                status,
                                "进度 ${data.optInt("progress")}%",
                            )
                    }
                Revision(id, it.str("version"), it.getBoolean("deleted"), card)
            },
        )
    }

    suspend fun musicReceipt(p: com.eggleader.home.model.Pending): String {
        val id = p.requestKey
        require(java.util.UUID.fromString(id).toString() == id)
        val data = transport.read("mobile/operations/$id", authorize()) as JSONObject
        val state = data.getString("state")
        val record = data.getLong("resource_id")
        if (data.optString("key") != id || data.optString("action") != p.type || record <= 0 ||
            (record != p.id && !(p.type == "music_subscribe" && state == "applied")))
            throw java.io.IOException("回执不匹配")
        return state
    }

    suspend fun receipt(id: String): String {
        require(java.util.UUID.fromString(id).toString() == id)
        return (transport.read("mobile/operations/$id", authorize()) as JSONObject).getString(
            "state"
        )
    }

    suspend fun submit(id: String, path: String, method: String, body: JSONObject): JSONObject {
        require(path.startsWith("mobile/") && java.util.UUID.fromString(id).toString() == id)
        val result =
            transport.mutate(path, authorize(), method, body, mapOf("Idempotency-Key" to id))
                as JSONObject
        when (result.getString("state")) {
            "applied" -> return result
            "failed" -> throw Fault(409, "该操作未完成，请刷新核对")
            else -> throw java.io.IOException("等待核对")
        }
    }
}
