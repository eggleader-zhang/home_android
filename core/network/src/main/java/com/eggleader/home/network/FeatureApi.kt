package com.eggleader.home.network

import com.eggleader.home.model.*
import java.io.IOException
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

class FeatureApi
internal constructor(
    private val transport: Transport,
    private val authorize: suspend () -> String,
) {
    private val readRoots =
        listOf(
            "media-discovery/",
            "media-library/items",
            "media-workflows/runs",
            "mobile/media/",
            "mobile/download-targets",
            "mobile/downloads/",
            "mobile/calendar",
            "mobile/playback/",
            "mobile/music/",
            "mobile/ai/",
            "mobile/reports",
            "mobile/report-settings",
            "home-hub/usage/overview",
            "home-hub/accounts",
            "home-hub/antigravity/discovered",
            "media-workbench/items",
        )
    // 新增只读接口为固定路径：仅精确放行路径部分（可携带 query），避免额外路径段被前缀放行
    private val exactReadRoots =
        setOf(
            "home-hub/accounts",
            "home-hub/antigravity/discovered",
            "media-workbench/items",
            // Phase 4：刷流与站点固定只读入口，仅精确匹配路径部分（可携带 query）。
            "brush/overview",
            "brush/tasks",
            "brush/candidates",
            "brush/runs",
            "sites",
            "sites/analytics",
            "sites/options",
            "sites/runs",
            // 下载器列表兼容有无尾斜杠两种写法。
            "qbittorrent",
            "qbittorrent/",
            // Phase 5：Docker 巡检与受管服务器只读入口。
            "docker/endpoints",
            "docker/containers",
            "docker/update-jobs",
            "managed-servers",
            // Phase 5：通知中心只读入口（兼容 notifications 与 notifications/ 两种写法）。
            "notifications/center",
            "notifications/history",
            "notifications/",
            "notifications",
            // Phase 5：定时任务与执行日志只读入口（兼容 tasks 与 tasks/ 两种写法）。
            "tasks",
            "tasks/",
            "jobs/history",
            "jobs/logs",
            "jobs/statuses",
            "jobs/task-options",
            // Phase 6：个人账户、外部调用 API 密钥与双重验证只读入口。
            "users/me",
            "users/me/api-tokens",
            "users/me/two-factor",
        )
    // Phase 5：容器 ID 允许点号，但单独用严格正则校验，避免放宽其他路径的字符集。
    private val containerReadPatterns =
        listOf(
            Regex("docker/endpoints/[0-9]+/containers/(?!\\.+(?:/|$))[a-zA-Z0-9_.-]+"),
            Regex(
                "docker/endpoints/[0-9]+/containers/(?!\\.+(?:/|$))[a-zA-Z0-9_.-]+/logs"
            ),
        )
    // 带数字 ID 的只读接口使用严格正则校验，拒绝额外路径段、越界 ID、路径穿越与片段。
    private val patternReadRoots =
        listOf(
            Regex("sites/[0-9]+/(snapshots|runs|messages|resources)"),
            Regex(
                "qbittorrent/[0-9]+/(torrents|transfer|playback-protection|playback-protection/sources)"
            ),
            Regex("docker/update-jobs/[0-9]+"),
            Regex("tasks/[0-9]+"),
            Regex("notifications/history/[0-9]+"),
        )
    private val mutations =
        Regex(
            "mobile/(playback/(sessions|history(/[a-f0-9]{64})?|progress/[a-f0-9]{48})|media/(download-preflight|subscriptions/[0-9]+/reminders)|music/[A-Za-z0-9_/-]+|report-settings)" +
                "|home-hub/usage/refresh" +
                "|home-hub/accounts/[A-Za-z0-9_-]+" +
                "|media-workbench/(scan|execute)"
        )
    // Phase 4：刷流、站点与下载器写操作白名单，严格匹配路径且只允许 POST。
    private val postMutations =
        Regex(
            "brush/tasks/[0-9]+/(pause|resume|hold|delete)" +
                "|brush/policies/[0-9]+/(scan|pause|resume)" +
                "|sites/[0-9]+/(test|refresh|simulate-login|check-in)" +
                "|qbittorrent/[0-9]+/torrents/(pause|resume)"
        )
    // Phase 5：Docker 升级、服务器刷新、通知测试与任务触发仅允许 POST。
    private val phase5PostMutations =
        Regex(
            "docker/updates/check" +
                "|docker/update-jobs" +
                "|docker/update-jobs/[0-9]+/cancel" +
                "|docker/update-jobs/cancel-active" +
                "|docker/endpoints/[0-9]+/containers/(?!\\.+(?:/|$))[a-zA-Z0-9_.-]+/actions" +
                "|managed-servers/refresh-status" +
                "|notifications/[0-9]+/test" +
                "|notifications/history/[0-9]+/retry" +
                "|tasks/[0-9]+/trigger"
        )
    // Phase 5：通知规则轻量切换与定时任务启停仅允许 PUT。
    private val phase5PutMutations =
        Regex(
            "notifications/center/media-subscription" +
                "|notifications/center/library-playback/[a-zA-Z0-9_-]+" +
                "|notifications/center/device-ai/[a-zA-Z0-9_-]+" +
                "|notifications/center/daily-push/[a-zA-Z0-9_-]+" +
                "|notifications/center/task-notifications/[a-zA-Z0-9_-]+" +
                "|tasks/[0-9]+"
        )
    // Phase 6：个人昵称与密码修改仅允许 PUT，且严格匹配完整路径。
    private val accountPutMutations = Regex("users/me|users/me/password")
    // Phase 6：外部调用密钥创建、吊销与双重验证全部操作仅允许 POST。
    private val accountPostMutations =
        Regex(
            "users/me/api-tokens" +
                "|users/me/api-tokens/[0-9]+/revoke" +
                "|users/me/two-factor/(setup|enable|disable|recovery-codes|cancel)"
        )
    // Phase 6：外部调用密钥启停/更新仅允许 PATCH，且密钥 ID 必须是纯数字。
    private val accountTokenPatchPath = Regex("users/me/api-tokens/[0-9]+")
    private val playlistPath = Regex("mobile/music/playlists/[a-f0-9]{32}")
    private val accountPath = Regex("home-hub/accounts/[A-Za-z0-9_-]+")
    private val commands =
        Regex(
            "mobile/(media/(subscriptions(/[0-9]+(/scan)?)?|resources/[0-9]+/download)|downloads/[0-9]+/actions)"
        )

    suspend fun read(path: String): JSONObject {
        val base = path.substringBefore('?')
        // 容器 ID 可以包含点号，仅当完整路径命中容器只读正则时才放宽字符集检查。
        val containerPath = containerReadPatterns.any { it.matches(base) }
        val strictBase = base.matches(Regex("[a-zA-Z0-9_/-]+"))
        val allowed =
            if (MusicLibraryRoutes.owns(base)) MusicLibraryRoutes.mayRead(base)
            else containerPath ||
                (strictBase &&
                    (base in exactReadRoots ||
                        readRoots.any { root ->
                            root !in exactReadRoots && path.startsWith(root)
                        } ||
                        patternReadRoots.any { it.matches(base) }))
        require('#' !in path && allowed)
        return when (val v = transport.read(path, authorize())) {
            is JSONArray -> JSONObject().put("items", v)
            is JSONObject -> v
            else -> throw Fault(0, "无法解析返回的数据")
        }
    }

    suspend fun write(path: String, body: JSONObject, verb: String): JSONObject {
        val postOnly =
            path in MusicLibraryRoutes.applePosts ||
                MusicLibraryRoutes.preview(path) || postMutations.matches(path) ||
                phase5PostMutations.matches(path) ||
                accountPostMutations.matches(path)
        val putOnly = phase5PutMutations.matches(path) || accountPutMutations.matches(path)
        val tokenPatch = accountTokenPatchPath.matches(path)
        require(
            (mutations.matches(path) || postOnly || putOnly || tokenPatch) &&
                verb in setOf("PUT", "POST", "DELETE", "PATCH")
        )
        if (postOnly) require(verb == "POST")
        if (putOnly) require(verb == "PUT")
        if (tokenPatch) require(verb == "PATCH")
        if (path == "mobile/report-settings") require(verb == "PUT")
        if (path == "home-hub/usage/refresh") require(verb == "POST")
        if (path == "media-workbench/scan" || path == "media-workbench/execute")
            require(verb == "POST")
        val playlist = path.matches(playlistPath)
        val account = path.matches(accountPath)
        if (account) require(verb == "PATCH")
        require(verb != "PATCH" || playlist || account || tokenPatch)
        val revision = if (playlist) body.getLong("revision") else null
        val headers = if (revision != null) mapOf("If-Match" to "\"$revision\"") else emptyMap()
        val data = if (playlist) JSONObject(body.toString()).apply { remove("revision") } else body
        return transport.mutate(path, authorize(), verb, data, headers) as? JSONObject
            ?: JSONObject()
    }

    suspend fun command(key: String, path: String, body: JSONObject, verb: String): JSONObject {
        val action = MusicLibraryRoutes.action(path, verb)
        if (action != null) {
            require(java.util.UUID.fromString(key).toString() == key)
            val result = transport.mutate(path, authorize(), verb, body, mapOf("Idempotency-Key" to key)) as? JSONObject
                ?: throw IOException("回执格式无效")
            val record = result.optLong("resource_id")
            val expected = when (action) {
                "music_subscribe" -> if (result.optString("state") == "applied") record else body.getLong("profile_id")
                "music_scan" -> body.getLong("directory_id")
                "music_change" -> path.substringAfterLast('/').toLong()
                else -> path.substringBeforeLast('/').substringAfterLast('/').toLong()
            }
            if (key != result.optString("key") || action != result.optString("action") || record <= 0 || record != expected)
                throw IOException("回执与请求不一致")
            return when (result.optString("state")) {
                "applied" -> result
                "failed" -> throw Fault(409, "操作未完成，请刷新核对")
                else -> throw IOException("等待核对")
            }
        }
        require(commands.matches(path) && verb in setOf("POST", "PUT"))
        return SyncApi(transport, authorize).submit(key, path, verb, body)
    }

    val video: OkHttpClient by lazy {
        transport.anonymous
            .newBuilder()
            .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                if (
                    req.method !in setOf("GET", "HEAD") ||
                        !req.url.toString().startsWith(transport.origin + "/api/v1/") ||
                        req.url.query != null ||
                        !req.url.encodedPath.matches(
                            Regex(
                                "/api/v1/mobile/playback/[a-f0-9]{48}/(stream|subtitles/[0-9]{1,2})"
                            )
                        )
                )
                    throw IOException("无效的播放地址")
                val bearer =
                    try {
                        runBlocking { authorize() }
                    } catch (_: Exception) {
                        throw IOException("需要重新登录")
                    }
                chain.proceed(req.newBuilder().header("Authorization", "Bearer $bearer").build())
            }
            .build()
    }
}
