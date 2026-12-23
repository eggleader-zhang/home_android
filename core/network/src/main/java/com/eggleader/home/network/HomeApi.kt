package com.eggleader.home.network

import com.eggleader.home.model.*
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

private fun query(v: String) = URLEncoder.encode(v, "UTF-8")

private fun JSONObject.entry() = Entry(getStringValue("id"), getString("name"))

private fun JSONObject.getStringValue(key: String) = get(key).toString()

private fun JSONObject.runRow() =
    Row(
        getLong("id"),
        str("title", "入库记录"),
        str("status"),
        listOf(
                str("stage").takeIf { it.isNotBlank() }?.let(::friendlyState).orEmpty(),
                str("message"),
                optJSONObject("remediation")?.str("summary").orEmpty(),
                millis().takeIf { it > 0 }?.let(::stamp).orEmpty(),
            )
            .filter(String::isNotBlank)
            .joinToString(" · "),
    )

private fun JSONObject.tracking(): Tracking {
    val seasons = optJSONArray("seasons") ?: JSONArray()
    return Tracking(
        getLong("id"),
        getString("title"),
        getBoolean("enabled"),
        getBoolean("archived"),
        (0 until seasons.length()).map { seasons.getInt(it) },
        getString("expected_state").also {
            require(it.matches(Regex("[a-f0-9]{64}")))
        },
        optJSONObject("episode_scope")
            ?.let { scope ->
                scope
                    .keys()
                    .asSequence()
                    .flatMap { s ->
                        val numbers = scope.getJSONArray(s)
                        (0 until numbers.length()).asSequence().map {
                            "S%02dE%03d".format(s.toInt(), numbers.getInt(it))
                        }
                    }
                    .toList()
            }
            .orEmpty(),
    )
}

private fun JSONObject.device() =
    Metric(
        str("deviceName").ifBlank { str("deviceId") },
        friendlyState(str("state")),
        optional("agents")
            .joinToString("\n") { a ->
                listOf(a.str("project"), a.str("title"), friendlyState(a.str("state")))
                    .filter(String::isNotBlank)
                    .joinToString(" · ")
            }
            .ifEmpty { stamp(millis("updatedAt")) },
    )

private fun JSONObject.quota(): Metric {
    val windows = optional("limits")
    val value =
        windows.firstOrNull { !it.isNull("percentRemainingBp") }?.getInt("percentRemainingBp")
    val lines =
        windows.joinToString("\n") { w ->
            val ratio =
                if (w.isNull("percentRemainingBp")) null else w.getInt("percentRemainingBp") / 100.0
            val text =
                when {
                    ratio != null -> "剩余 $ratio%"
                    w.optBoolean("isUnlimited") -> "不限量"
                    w.optJSONObject("display")?.str("valueText")?.isNotBlank() == true ->
                        w.getJSONObject("display").str("valueText")
                    !w.isNull("remaining") -> "剩余 ${w.str("remaining")} ${w.str("unit")}"
                    else -> friendlyState(w.str("status"))
                }
            val reset = w.millis("resetAt")
            w.str("label") + "  " + text + if (reset > 0) " · ${stamp(reset)} 重置" else ""
        }
    return Metric(
        str("name", str("providerId")),
        friendlyState(str("status")),
        lines.ifEmpty { str("message") },
        value?.let { it / 10000f },
    )
}

internal fun decodeEvent(type: String?, data: JSONObject): Live? =
    when (type) {
        "snapshot" -> Live.Devices(data.rows("devices").map { it.device() })
        "usage_snapshot" -> Live.Usage(data.rows("subscriptions").map { it.quota() })
        "refresh_phase" -> Live.Phase(data.getString("requestId"), data.getString("phase"))
        else -> null
    }

class HomeApi(val transport: Transport, private val authorize: suspend () -> String) {
    val features = FeatureApi(transport, authorize)
    val paths = TrustedPaths(transport, authorize)
    val sync = SyncApi(transport, authorize)

    private suspend fun get(path: String) = transport.read(path, authorize()) as JSONObject

    private suspend fun list(path: String) =
        (transport.read(path, authorize()) as JSONArray).objects()

    private suspend fun write(
        path: String,
        body: JSONObject = JSONObject(),
        method: String = "PUT",
    ) = transport.mutate(path, authorize(), method, body)

    /** 校验媒体库极简接口路径，只允许固定前缀且拒绝路径穿越与片段。 */
    private fun simplePath(path: String): String {
        val base = path.substringBefore('?')
        require(
            '#' !in path &&
                ".." !in base &&
                '\\' !in base &&
                (
                    base == "media-library/sync" ||
                        base == "media-library/simple" ||
                        base.matches(Regex("media-library/simple/[A-Za-z0-9_./-]+"))
                )
        )
        return path
    }

    /** 媒体库极简接口读取：绕过旧白名单限制，同时把顶层数组统一包装为 items。 */
    suspend fun mediaLibraryRead(path: String): JSONObject {
        val safe = simplePath(path)
        val value = transport.read(safe, authorize())
        return when (value) {
            is JSONObject -> value
            is JSONArray -> JSONObject().put("items", value)
            else -> throw Fault(0, "无法解析返回的数据")
        }
    }

    /** 媒体库极简接口写入：仅允许 POST/PUT 到媒体库同步、重试入库与补刮削入口。 */
    suspend fun mediaLibraryWrite(
        path: String,
        body: JSONObject,
        method: String = "POST",
    ): JSONObject {
        require(method in setOf("POST", "PUT"))
        val safe = simplePath(path)
        return transport.mutate(safe, authorize(), method, body) as? JSONObject ?: JSONObject()
    }

    suspend fun account(): Account {
        val obj = get("users/me")
        val roles = obj.rows("groups").filter { it.optBoolean("is_active", true) }
        val permissions =
            if (obj.optBoolean("is_superuser")) setOf("*")
            else
                roles
                    .flatMap { r ->
                        val perms = r.getJSONArray("permissions")
                        (0 until perms.length()).map { perms.getString(it) }
                    }
                    .toSet()
        return Account(
            obj.getLong("id"),
            obj.str("nickname").ifBlank { obj.str("name").ifBlank { "家庭成员" } },
            permissions,
        )
    }

    suspend fun attention(): Attention {
        val src = paths.summary("attention")
        return Attention(
            src.rows().map {
                Alert(
                    it.getString("key"),
                    it.getString("title"),
                    it.getInt("count"),
                    it.str("detail"),
                    it.str("severity"),
                )
            },
            src.getBoolean("partial"),
            src.getBoolean("all_clear"),
            src.millis(),
        )
    }

    suspend fun metrics(section: String): List<Metric> {
        require(section in listOf("ai-hub", "sites-ops", "downloads", "docker", "media", "tasks"))
        val v = paths.summary(section)
        val note = if (v.optBoolean("partial")) "部分来源不可用" else stamp(v.millis())
        return when (section) {
            "ai-hub" ->
                listOf(
                    Metric(
                        "开发机",
                        "${v.getInt("online_device_count")} 台在线",
                        "${v.getInt("waiting_device_count")} 台等待输入 · $note",
                    ),
                    Metric(
                        "AI 订阅",
                        "${v.getInt("enabled_account_count")} 个账号",
                        "${v.getInt("warning_count")} 项提醒 · $note",
                    ),
                )
            "sites-ops" ->
                listOfNotNull(
                    v.optJSONObject("sites")?.let {
                        Metric(
                            "站点",
                            "${it.getInt("checked_in_today")} 已签到",
                            "${it.getInt("abnormal_count")} 项异常 · $note",
                        )
                    },
                    v.optJSONObject("workflows")?.let {
                        Metric("入库", "${it.getInt("pending_count")} 待处理", note)
                    },
                )
            "downloads" ->
                listOf(
                    Metric(
                        "下载器",
                        if (v.optInt("reachable_server_count", 0) == 0) "未连接"
                        else rate(v.optLong("download_speed", -1)),
                        "${v.str("downloading_count","—")} 下载中 · $note",
                    )
                )
            "docker" ->
                listOf(
                    Metric(
                        "容器",
                        "${v.getInt("running_count")} 运行中",
                        "${v.getInt("abnormal_count")} 项异常 · ${v.getInt("update_available_count")} 可更新 · $note",
                    )
                )
            "media" ->
                listOf(
                    Metric(
                        "影视库",
                        "${v.str("movie_count","—")} 部电影",
                        "${v.str("series_count","—")} 部剧集 · $note",
                    )
                )
            else -> listOf(Metric("定时任务", v.str("running_count", "—"), note))
        }
    }

    suspend fun runs(offset: Int, attention: Boolean): Batch<Row> {
        val rows =
            list(
                "media-workflows/runs?skip=$offset&limit=30&bucket=" +
                    if (attention) "attention" else "all"
            )
        return Batch(rows.map { it.runRow() }, rows.size == 30)
    }

    suspend fun run(id: Long) = get("media-workflows/runs/$id").runRow()

    suspend fun devices() = get("home-hub/devices").rows("devices").map { it.device() }

    suspend fun usage(onPhase: (Live.Phase) -> Unit = {}): List<Metric> {
        val overview = get("home-hub/usage/overview")
        overview.optJSONObject("lastPhase")?.let {
            val id = it.str("requestId")
            val state = it.str("phase")
            if (id.isNotBlank() && state.isNotBlank()) onPhase(Live.Phase(id, state))
        }
        return overview.getJSONObject("snapshot").rows("subscriptions").map { it.quota() }
    }

    suspend fun events(kind: String) = transport.events(kind, authorize())

    suspend fun refreshAi() =
        (write("home-hub/usage/refresh", JSONObject(), "POST") as JSONObject).getString("requestId")

    suspend fun subscriptions(offset: Int, keyword: String): Batch<Row> {
        val page = get("media-discovery/subscriptions?skip=$offset&limit=30&q=" + query(keyword))
        val result =
            page.rows().map {
                Row(
                    it.getLong("id"),
                    it.str("title"),
                    if (it.getBoolean("enabled")) "追踪中" else "追踪暂停",
                    (if (it.str("media_type") == "tv") "剧集" else "电影") +
                        " · " +
                        friendlyState(it.str("status")) +
                        it.str("last_message").let { msg -> if (msg.isBlank()) "" else " · $msg" },
                )
            }
        return Batch(result, offset + result.size < page.getInt("total"))
    }

    suspend fun tracking(id: Long) = get("media-discovery/subscriptions/$id/tracking").tracking()

    suspend fun updateTracking(current: Tracking, enabled: Boolean, key: String = ""): Tracking {
        require(!current.archived && current.enabled != enabled)
        val body = JSONObject().put("expected_state", current.fingerprint).put("enabled", enabled)
        if (key.isNotEmpty() && transport.has("operations")) {
            sync.submit(key, "mobile/subscriptions/${current.id}/tracking", "PUT", body)
            return tracking(current.id)
        }
        return (write("media-discovery/subscriptions/${current.id}/tracking", body) as JSONObject)
            .tracking()
    }

    suspend fun downloads(offset: Int): Batch<Row> {
        val rows = list("media-discovery/downloads?skip=$offset&limit=30")
        return Batch(
            rows.map {
                val pipe = it.optJSONObject("pipeline") ?: it
                Row(it.getLong("id"), it.str("title"), pipe.str("status"), pipe.str("message"))
            },
            rows.size == 30,
        )
    }

    suspend fun downloaders() =
        get("qbittorrent/").rows().filter { it.optBoolean("is_active", true) }.map { it.entry() }

    suspend fun torrents(server: Long) =
        list("qbittorrent/$server/torrents").map {
            Torrent(
                server,
                it.getString("hash"),
                it.str("name"),
                it.str("state"),
                it.getDouble("progress").toFloat(),
                rate(it.optLong("dlspeed", -1)),
                it.str("purpose") != "media",
            )
        }

    suspend fun controlTorrent(row: Torrent, pause: Boolean, key: String = "") {
        require(!row.protected && row.hash.matches(Regex("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")))
        val action = if (pause) "pause" else "resume"
        if (key.isNotEmpty() && transport.has("operations")) {
            sync.submit(
                key,
                "mobile/downloaders/${row.server}/$action",
                "POST",
                JSONObject().put("hashes", JSONArray().put(row.hash)),
            )
            return
        }
        write(
            "qbittorrent/${row.server}/torrents/$action",
            JSONObject().put("hashes", JSONArray().put(row.hash)),
            "POST",
        )
    }

    suspend fun sites(offset: Int): Batch<Row> {
        val page = get("sites?skip=$offset&limit=30")
        val rows =
            page.rows().map {
                val site = it.getJSONObject("site")
                val snap = it.optJSONObject("latest_snapshot")
                val note =
                    when {
                        !site.optBoolean("is_active") -> "已停用"
                        snap == null -> "暂无快照"
                        snap.str("error_message").isNotBlank() -> "采集异常"
                        else -> "最近快照"
                    }
                Row(
                    site.getLong("id"),
                    site.getString("name"),
                    note,
                    snap
                        ?.let { s ->
                            "分享率 ${s.str("ratio","—")} · 做种 ${s.str("seeding_count","—")} · ${stamp(s.millis("collected_at"))}"
                        }
                        .orEmpty(),
                )
            }
        return Batch(rows, offset + rows.size < page.getInt("total"))
    }

    suspend fun inbox(after: Long) = messages("after=$after")

    suspend fun recent(before: Long?) =
        messages("newest=true" + (before?.let { "&before=$it" } ?: ""))

    private suspend fun messages(query: String): Batch<Notice> {
        val data = get("mobile/inbox?$query&limit=100")
        return Batch(
            data.rows().map {
                Notice(
                    it.getLong("id"),
                    it.getString("title"),
                    it.getString("category"),
                    destination(it.str("target")),
                    it.optLong("target_id", 0).takeIf { v -> v > 0 },
                    it.millis("created_at"),
                    it.getBoolean("read"),
                )
            },
            data.getBoolean("has_more"),
        )
    }

    suspend fun markRead(id: Long) {
        write("mobile/inbox/$id/read")
    }

    suspend fun sessions() =
        get("mobile/sessions").rows().map {
            DeviceSession(
                it.getString("id"),
                it.getString("label"),
                it.getBoolean("current"),
                it.millis("issued_at"),
                it.millis("expires_at"),
            )
        }

    suspend fun revoke(sid: String) {
        require(sid.matches(Regex("[0-9a-f]{32}")))
        transport.mutate("mobile/sessions/$sid", authorize(), "DELETE")
    }

    suspend fun install(id: String, endpoint: String?) {
        require(id == java.util.UUID.fromString(id).toString())
        if (endpoint == null) transport.mutate("mobile/installations/$id", authorize(), "DELETE")
        else write("mobile/installations/$id", JSONObject().put("endpoint", endpoint))
    }

    private fun JSONObject.memberInfo(): Link {
        val active =
            rows("groups").filter { it.optBoolean("is_active", true) && it.optBoolean("is_system") }
        val role =
            when {
                optBoolean("is_superuser") || active.any { it.str("role") == "ADMIN" } -> "管理员"
                active.any { it.str("role") == "FAMILY" } -> "家庭成员"
                else -> "自定义权限"
            }
        return Link(
            getLong("id"),
            str("nickname").ifBlank { str("name").ifBlank { "用户 ${getLong("id")}" } },
            role,
            optBoolean("is_superuser"),
        )
    }

    suspend fun members() = get("users/?limit=200").rows().map { it.memberInfo() }

    suspend fun member(id: Long) = get("users/$id").memberInfo()

    suspend fun role(id: Long, family: Boolean) {
        write("mobile/members/$id", JSONObject().put("family_member", family))
    }

    suspend fun servers() = get("music/servers").rows().map { it.entry() }

    suspend fun libraries(server: Long) =
        get("music/servers/$server/libraries").rows().map { it.entry() }

    suspend fun songs(server: Long, lib: Long, keyword: String, offset: Int): Batch<Song> {
        val data =
            get(
                "music/servers/$server/libraries/$lib/items?kind=track&limit=30&offset=$offset&query=" +
                    query(keyword)
            )
        return Batch(
            data.rows().map {
                Song(
                    server,
                    it.getLong("id"),
                    it.str("title"),
                    it.str("artist"),
                    it.str("album"),
                    (it.optDouble("duration", 0.0) * 1000).toLong(),
                )
            },
            data.getBoolean("has_more"),
        )
    }

    suspend fun openMusic() {
        write("music/session", method = "POST")
    }

    suspend fun playback(song: Song): String {
        val base = "/api/v1/music/servers/${song.server}/tracks/${song.id}/stream"
        val info = get("music/servers/${song.server}/tracks/${song.id}/playback")
        require(info.getString("stream_url") == base)
        return transport.origin + base
    }
}
