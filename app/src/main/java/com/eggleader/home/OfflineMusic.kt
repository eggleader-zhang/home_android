package com.eggleader.home

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.provider.Settings
import androidx.work.*
import com.eggleader.home.data.*
import com.eggleader.home.domain.*
import com.eggleader.home.model.*
import com.eggleader.home.music.*
import java.io.*
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import org.json.JSONObject

internal const val MUSIC_WORK = "music.offline"

internal class OfflineMusic(private val app: HomeApp) {
    private val dir = File(app.noBackupFilesDir, "music-local")
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val pointer = File(dir, "owner")
    private val mutex = Mutex()
    private val check = Mutex()
    private var watcher: Job? = null
    private var networkListener: ConnectivityManager.NetworkCallback? = null
    val cache = MutableStateFlow(CacheInfo())
    @Volatile private var owner = ""
    @Volatile private var catalog = json()
    @Volatile
    var unlocked = false
        private set

    private val secure
        get() = app.screenProtected()

    private val manager
        get() = WorkManager.getInstance(app)

    private val keys
        get() = TrackKeys(owner)

    private val vault
        get() = Vault(app, "music.$owner")

    private val entries
        get() = catalog.rows()

    val canUnlock
        get() = secure && pointer.isFile

    private fun folder() = File(dir, owner)

    private fun file(version: String, suffix: String = "bin"): File {
        require(version.matches(Regex("[a-f0-9]{64}")))
        return File(folder(), "$version.$suffix")
    }

    private fun clock() =
        ProofClock(
            Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1),
            System.currentTimeMillis(),
            SystemClock.elapsedRealtime(),
        )

    private fun stamp(row: JSONObject, instant: ProofClock = clock()) =
        row.put("boot", instant.boot).put("wall", instant.wall).put("uptime", instant.uptime)

    private fun ready(row: JSONObject) =
        unlocked &&
            secure &&
            clock()
                .valid(
                    ProofClock(row.optInt("boot", -1), row.optLong("wall"), row.optLong("uptime")),
                    row.optLong("expiry"),
                ) &&
            file(row.getString("version")).length() == packed(row.getLong("size"))

    @Synchronized
    private fun sync(persist: Boolean = true) {
        if (owner.isBlank()) return
        if (persist) vault.save(catalog)
        val rows = entries.map { r ->
            LocalTrack(
                r.song().copy(offline = true),
                r.getLong("size"),
                r.getLong("expiry"),
                r.strings("groups").toSet(),
                ready(r),
            )
        }
        cache.update {
            it.copy(
                songs = rows,
                secure = secure,
                wifi = catalog.optBoolean("wifi", true),
                used = folder().listFiles().orEmpty().sumOf { f -> f.length() },
            )
        }
    }

    private fun savedOwner() = runCatching {
        pointer.readText()
    }
        .getOrNull()
        ?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }

    @Synchronized
    private fun bind(id: String, online: Boolean) {
        if (owner == id && unlocked) {
            sync(false)
            return
        }
        val prior = savedOwner()
        if (prior != null && prior != id) destroy()
        owner = id
        if (online) {
            folder().mkdirs()
            pointer.writeText(id)
        }
        catalog = vault.load() ?: json()
        if (!online) require(entries.isNotEmpty() && secure)
        unlocked = secure
        sync(false)
    }

    fun attach(repo: Repository) {
        if (!repo.supports("music") || !repo.can("SERVER_READ")) {
            app.io.launch { if (app.sessions.current === repo) destroy() }
            return
        }
        watcher?.cancel()
        watcher =
            app.io.launch {
                mutex.withLock {
                    if (app.sessions.current !== repo) return@launch
                    try {
                        bind(repo.partition, true)
                    } catch (_: Exception) {
                        destroy()
                        return@launch
                    }
                }
                if (networkListener == null)
                    runCatching {
                        val callback =
                            object : ConnectivityManager.NetworkCallback() {
                                override fun onAvailable(network: android.net.Network) {
                                    verify()
                                }
                            }
                        network?.registerDefaultNetworkCallback(callback)
                        networkListener = callback
                    }
                runCatching { repo.openMusic() }
                verify()
                while (isActive && app.sessions.current === repo) {
                    delay(15000)
                    if (entries.isNotEmpty()) {
                        runCatching { sync(false) }
                        stopExpired()
                        if (
                            entries.any {
                                it.optLong("expiry") - System.currentTimeMillis() / 1000 < 3600
                            }
                        )
                            verify()
                    }
                }
            }
    }

    suspend fun unlock() =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (app.sessions.gate.value !is Gate.Locked || !secure) return@withLock false
                runCatching {
                        bind(requireNotNull(savedOwner()), false)
                        keys.data()
                        cache.value.songs.any { it.ready }
                    }
                    .getOrDefault(false)
            }
        }

    @Synchronized
    fun destroy() {
        unlocked = false
        watcher?.cancel()
        watcher = null
        networkListener?.let { runCatching { network?.unregisterNetworkCallback(it) } }
        networkListener = null
        runCatching { manager.cancelUniqueWork(MUSIC_WORK) }
        owner
            .ifBlank { savedOwner().orEmpty() }
            .takeIf { it.isNotEmpty() }
            ?.let { id ->
                runCatching { TrackKeys(id).destroy() }
                runCatching { Vault(app, "music.$id").clear() }
                runCatching { Vault(app, "queue.$id").clear() }
            }
        owner = ""
        catalog = json()
        cache.value = CacheInfo()
        dir.deleteRecursively()
    }

    fun unlockedPartition() = owner.takeIf { it.isNotBlank() && unlocked }

    @Synchronized
    fun persist(id: String, value: JSONObject?) {
        if (app.sessions.current?.partition != id && unlockedPartition() != id) return
        val storage = Vault(app, "queue.$id")
        if (value == null) storage.clear() else storage.save(value)
    }

    fun authorized(version: String): LocalTrack {
        require(
            unlocked &&
                (app.sessions.current?.partition == owner || app.sessions.gate.value is Gate.Locked)
        )
        val row =
            entries.firstOrNull { it.text("version") == version } ?: throw IOException("离线记录已删除")
        require(ready(row))
        return cache.value.songs.first { it.song.version == version && it.ready }
    }

    fun reader(track: LocalTrack): Blocks {
        val key = keys.data()
        return Blocks(
            RandomAccessFile(file(track.song.version), "r"),
            track.song.version,
            track.size,
            key,
        )
    }

    suspend fun art(song: Song) =
        withContext(Dispatchers.IO) {
            runCatching {
                authorized(song.version)
                val f = file(song.version, "cover")
                if (f.length() !in 28..1048576) return@runCatching null
                decryptChunk(keys.data(), song.version, -1, f.readBytes())
            }
                .getOrNull()
        }

    private fun storeCover(repo: Repository, song: Song) {
        if (!song.artwork.matches(Regex("/api/v1/music/servers/${song.server}/covers/[0-9]+")))
            return
        runCatching {
            repo.audio
                .newCall(Request.Builder().url(repo.origin + song.artwork).build())
                .execute()
                .use { r ->
                    val body = r.body ?: return
                    if (
                        !r.isSuccessful ||
                            body.contentType()?.type != "image" ||
                            body.source().request(1048000)
                    )
                        return
                    val bytes = body.bytes()
                    if (bytes.size + EXTRA > space()) return
                    requireOwner(repo)
                    file(song.version, "cover")
                        .writeBytes(encryptChunk(keys.data(), song.version, -1, bytes))
                }
        }
    }

    fun invalidate(version: String) {
        clear(null, version)
    }

    private fun stopExpired() {
        app.io.launch(Dispatchers.Main.immediate) {
            val song = app.player.state.value.song
            if (song?.offline == true && runCatching { authorized(song.version) }.isFailure)
                app.player.clear()
        }
    }

    fun status(value: String) {
        cache.update { it.copy(message = value) }
    }

    fun wifi(enable: Boolean) {
        app.io.launch {
            mutex.withLock {
                if (owner.isNotEmpty()) {
                    catalog.put("wifi", enable)
                    sync()
                }
            }
        }
    }

    fun clear(group: String?, version: String?) {
        val old = owner
        app.io.launch {
            mutex.withLock {
                if (owner.isEmpty() || old != owner) return@launch
                val keep = entries.filter { r ->
                    val v = r.getString("version")
                    if (version != null && v != version) return@filter true
                    val left = if (group == null) emptyList() else r.strings("groups") - group
                    if (left.isEmpty()) {
                        file(v).delete()
                        file(v, "cover").delete()
                        false
                    } else {
                        r.put("groups", org.json.JSONArray(left))
                        true
                    }
                }
                catalog.put("items", org.json.JSONArray(keep))
                sync()
                stopExpired()
                if (version == null && group == null) clearParts()
            }
        }
    }

    private fun clearParts() {
        folder().listFiles()?.filter { it.extension == "part" }?.forEach { it.delete() }
    }

    private fun requireOwner(repo: Repository) {
        require(
            app.sessions.current === repo &&
                owner == repo.partition &&
                repo.supports("offline_music") &&
                repo.can("SERVER_READ") &&
                secure &&
                unlocked
        )
    }

    private fun space() =
        minOf(
                CAP - folder().listFiles().orEmpty().sumOf { it.length() },
                dir.usableSpace - 64 * 1024 * 1024,
            )
            .coerceAtLeast(0)

    suspend fun preview(repo: Repository, songs: List<Song>, group: String) =
        withContext(Dispatchers.IO) {
            requireOwner(repo)
            val planned =
                songs
                    .distinctBy { it.key() }
                    .map { s ->
                        val track = repo.read("mobile/music/tracks/${s.key()}")
                        if (!track.optBoolean("offline")) throw Fault(0, "此曲库未允许离线，或含无法离线的曲目")
                        if (s.version.isNotBlank() && track.text("version") != s.version)
                            throw Fault(0, "版本已变更，请重新选择")
                        track
                    }
            val add = planned.filterNot { p ->
                entries.any { it.text("version") == p.text("version") && ready(it) }
            }
            val total = add.sumOf { packed(it.getLong("size")) }
            val available = space() + add.sumOf { file(it.getString("version"), "part").length() }
            SavePlan(planned, group, total, planned.size - add.size, available, total <= available)
        }

    fun save(repo: Repository, plan: SavePlan) {
        if (!plan.fits || cache.value.busy) return
        cache.update { it.copy(busy = true, message = "准备离线授权") }
        app.io.launch {
            try {
                mutex.withLock {
                    requireOwner(repo)
                    val wanted = plan.songs.map { it.song().ref().put("group", plan.group) }
                    catalog.put("pending", org.json.JSONArray(wanted))
                    val keep = wanted.map { it.text("version") }.toSet()
                    folder()
                        .listFiles()
                        ?.filter { it.extension == "part" && it.nameWithoutExtension !in keep }
                        ?.forEach { it.delete() }
                    sync()
                    val request =
                        OneTimeWorkRequestBuilder<MusicWorker>()
                            .setConstraints(
                                Constraints.Builder()
                                    .setRequiredNetworkType(app.musicNetworkType)
                                    .setRequiresStorageNotLow(true)
                                    .build()
                            )
                            .setInputData(workDataOf("owner" to repo.partition))
                            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                            .build()
                    manager.enqueueUniqueWork(MUSIC_WORK, ExistingWorkPolicy.REPLACE, request)
                    status(if (allowedNetwork()) "已加入离线队列" else "等待 Wi-Fi")
                }
            } catch (_: Exception) {
                cache.update { it.copy(message = "离线任务未能启动", busy = false) }
            }
        }
    }

    fun cancel() {
        manager.cancelUniqueWork(MUSIC_WORK)
        app.io.launch {
            mutex.withLock {
                if (owner.isNotEmpty()) {
                    catalog.remove("pending")
                    clearParts()
                    sync()
                }
                cache.update { it.copy(busy = false, message = "已取消未完成的下载") }
            }
        }
    }

    private fun allowedNetwork(): Boolean {
        if (app.musicNetworkType == NetworkType.NOT_REQUIRED) return true
        val manager = network ?: return false
        val cap = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return !cache.value.wifi || cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private suspend fun grant(repo: Repository, s: Song): JSONObject {
        keys.create()
        val request = keys.sign(s)
        val proof = repo.write("mobile/music/offline-grants", request)
        val g = grantFields(proof, repo.instance, repo.signingKey, keys.pub(), repo.account.id, s)
        require(
            g.text("nonce") == request.text("nonce") &&
                kotlin.math.abs(g.getLong("issued") - clock().wall / 1000) < 300
        )
        return g
    }

    private suspend fun receive(repo: Repository, s: Song, g: JSONObject) {
        val version = s.version
        val size = g.getLong("size")
        val part = file(version, "part")
        val key = keys.data()
        val hash = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(part, "rw").use { out ->
            try {
                val n = minOf(out.length() / (CHUNK + EXTRA), size / CHUNK).toInt()
                out.setLength(n.toLong() * (CHUNK + EXTRA))
                repeat(n) { index ->
                    val raw = ByteArray(CHUNK + EXTRA)
                    out.readFully(raw)
                    hash.update(decryptChunk(key, version, index, raw))
                }
            } catch (_: Exception) {
                hash.reset()
                out.setLength(0)
                out.seek(0)
            }
            val offset = out.filePointer / (CHUNK + EXTRA) * CHUNK
            if (space() < packed(size) - out.length()) throw Fault(0, "存储空间不足，请先移除离线曲目")
            if (offset < size) {
                val request =
                    Request.Builder()
                        .url(
                            repo.origin + "/api/v1/music/servers/${s.server}/tracks/${s.id}/stream"
                        )
                if (offset > 0) request.header("Range", "bytes=$offset-")
                repo.audio.newCall(request.build()).execute().use { response ->
                    val body = response.body ?: throw IOException()
                    if (
                        offset > 0 &&
                            (response.code != 206 ||
                                response.header("Content-Range") != "bytes $offset-${size-1}/$size")
                    ) {
                        out.setLength(0)
                        throw IOException("无法续传")
                    }
                    if (
                        offset == 0L && response.code != 200 ||
                            body.contentLength() != size - offset
                    )
                        throw IOException()
                    val input = DataInputStream(body.byteStream())
                    var start = offset
                    while (start < size) {
                        currentCoroutineContext().ensureActive()
                        requireOwner(repo)
                        if (!allowedNetwork()) throw IOException("等待网络")
                        val bytes = ByteArray(minOf(CHUNK.toLong(), size - start).toInt())
                        input.readFully(bytes)
                        hash.update(bytes)
                        out.write(encryptChunk(key, version, (start / CHUNK).toInt(), bytes))
                        start += bytes.size
                        bytes.fill(0)
                    }
                    out.fd.sync()
                }
            }
            if (hash.digest().hex() != g.text("sha256") || out.length() != packed(size)) {
                out.setLength(0)
                throw Fault(0, "文件已变化或完整性核验失败，未保存")
            }
        }
        requireOwner(repo)
        require(part.renameTo(file(version)))
    }

    suspend fun run(repo: Repository): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (owner.isEmpty()) bind(repo.partition, true)
                requireOwner(repo)
                if (!allowedNetwork()) {
                    status("等待允许的网络")
                    return@withLock false
                }
                val pending = catalog.rows("pending")
                cache.update { it.copy(busy = true) }
                for ((index, ref) in pending.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    requireOwner(repo)
                    val version = ref.getString("version")
                    val group = ref.getString("group")
                    val existing = entries.firstOrNull { it.text("version") == version }
                    val groups = existing?.strings("groups").orEmpty().toSet() + group
                    status("正在处理 ${index+1}/${pending.size}")
                    val row =
                        if (existing != null && ready(existing)) existing
                        else {
                            val song =
                                repo
                                    .read(
                                        "mobile/music/tracks/${ref.getLong("server_id")}/${ref.getString("id")}"
                                    )
                                    .song()
                            if (song.version != version) {
                                file(version, "part").delete()
                                throw Fault(0, "曲目版本已改变，请重新选择")
                            }
                            val grant = grant(repo, song)
                            repo.openMusic()
                            receive(repo, song, grant)
                            storeCover(repo, song)
                            stamp(
                                song
                                    .encode()
                                    .put("expiry", grant.getLong("expires"))
                                    .put("size", grant.getLong("size"))
                                    .put("sha256", grant.text("sha256"))
                            )
                        }
                    requireOwner(repo)
                    row.put("groups", org.json.JSONArray(groups))
                    catalog
                        .put(
                            "items",
                            org.json.JSONArray(
                                entries.filter { it.text("version") != version } + row
                            ),
                        )
                        .put("pending", org.json.JSONArray(pending.drop(index + 1)))
                    sync()
                }
                cache.update { it.copy(busy = false, message = "离线保存完成") }
                true
            }
        }

    fun verify() {
        val repo = app.sessions.current ?: return
        if (!check.tryLock()) return
        app.io.launch {
            try {
                if (entries.isEmpty()) return@launch
                app.sessions.verify(repo)
                if (repo.offline.value) return@launch
                mutex.withLock {
                    requireOwner(repo)
                    for (batch in entries.chunked(25)) {
                        val valid =
                            repo
                                .write(
                                    "mobile/music/offline-check",
                                    json(
                                        "public_key" to keys.pub(),
                                        "tracks" to batch.map { it.song().ref() },
                                    ),
                                )
                                .strings("valid")
                        val keep = entries.toMutableList()
                        for (row in batch) {
                            val version = row.getString("version")
                            if (version !in valid) {
                                keep.remove(row)
                                file(version).delete()
                                file(version, "cover").delete()
                            } else {
                                if (row.optLong("expiry") < clock().wall / 1000 + 3600) {
                                    val renew = grant(repo, row.song())
                                    if (renew.text("sha256") != row.text("sha256")) {
                                        keep.remove(row)
                                        file(version).delete()
                                        file(version, "cover").delete()
                                        continue
                                    }
                                    row.put("expiry", renew.getLong("expires"))
                                }
                                stamp(row)
                            }
                        }
                        requireOwner(repo)
                        catalog.put("items", org.json.JSONArray(keep))
                        sync()
                        stopExpired()
                    }
                    status("授权已核验")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is Fault && e.status in setOf(401, 403)) {
                    unlocked = false
                    sync(false)
                    stopExpired()
                }
                status("离线授权核验未完成")
            } finally {
                check.unlock()
            }
        }
    }
}

class MusicWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as HomeApp
        val repo =
            app.sessions.restore()
                ?: return if (app.sessions.gate.value is Gate.Locked) Result.retry()
                else Result.failure()
        if (inputData.getString("owner") != repo.partition) return Result.failure()
        try {
            return if (app.localMusic.run(repo)) Result.success() else Result.retry()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val retry = (e is IOException || e is Fault && e.status >= 500) && runAttemptCount < 8
            app.localMusic.cache.update {
                it.copy(busy = retry, message = if (retry) "传输中断，稍后自动续传" else e.friendly())
            }
            return if (retry) Result.retry() else Result.failure()
        }
    }
}
