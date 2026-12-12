package com.eggleader.home.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room3.*
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import com.eggleader.home.model.*
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

@Entity data class Summary(@PrimaryKey val owner: String, val counts: String, val fetched: Long)

@Entity
data class PendingAction(
    @PrimaryKey val owner: String,
    val type: String,
    val id: Long,
    val hash: String,
    val goal: Boolean,
    val since: Long,
    @ColumnInfo(defaultValue = "''") val requestKey: String = "",
) {
    fun value() = Pending(type, id, hash, goal, since, requestKey)
}

@Dao
interface Cache {
    @Query("SELECT * FROM Summary WHERE owner = :owner")
    suspend fun summary(owner: String): Summary?

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(row: Summary)

    @Query("DELETE FROM Summary WHERE owner = :owner") suspend fun discard(owner: String)

    // Also read the unsuffixed key written by version 1.0.0.
    @Query(
        "SELECT * FROM PendingAction WHERE owner = :owner " +
            "OR substr(owner, 1, length(:owner) + 1) = :owner || '/' ORDER BY since, owner"
    )
    suspend fun pending(owner: String): List<PendingAction>

    @Insert suspend fun start(action: PendingAction)

    @Query("DELETE FROM PendingAction WHERE owner = :owner") suspend fun finish(owner: String)

    @Query("DELETE FROM Summary") suspend fun clear()

    @Query("DELETE FROM PendingAction") suspend fun reset()
}

@Entity(primaryKeys = ["owner", "domain", "item"])
data class CachedValue(
    val owner: String,
    val domain: String,
    val item: String,
    val json: String,
    val fetched: Long,
)

@Dao
interface Layers {
    @Query("SELECT * FROM CachedValue WHERE owner=:owner AND domain=:domain AND item=:item")
    suspend fun get(owner: String, domain: String, item: String): CachedValue?

    @Query(
        "SELECT * FROM CachedValue WHERE owner=:owner AND domain=:domain AND item!='@cursor' ORDER BY CAST(item AS INTEGER) DESC LIMIT 100"
    )
    suspend fun items(owner: String, domain: String): List<CachedValue>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(values: List<CachedValue>)

    @Query("DELETE FROM CachedValue WHERE owner=:owner AND domain=:domain AND item IN (:keys)")
    suspend fun delete(owner: String, domain: String, keys: List<String>)

    @Transaction
    suspend fun apply(
        owner: String,
        domain: String,
        values: List<CachedValue>,
        deleted: List<String>,
        cursor: String,
        now: Long,
    ) {
        if (deleted.isNotEmpty()) delete(owner, domain, deleted)
        save(values + CachedValue(owner, domain, "@cursor", cursor, now))
    }

    @Query("DELETE FROM CachedValue WHERE owner=:owner AND domain=:domain")
    suspend fun discard(owner: String, domain: String)

    @Query(
        "DELETE FROM CachedValue WHERE domain!='layout' AND NOT EXISTS (SELECT 1 FROM CachedValue b WHERE CachedValue.owner=b.owner AND CachedValue.domain=b.domain AND b.item='@cursor' AND b.fetched>=:cutoff)"
    )
    suspend fun prune(cutoff: Long)

    @Query("DELETE FROM CachedValue") suspend fun clear()
}

val migrateV1 =
    object : androidx.room3.migration.Migration(1, 2) {
        override suspend fun migrate(connection: androidx.sqlite.SQLiteConnection) {
            connection.execSQL(
                "ALTER TABLE PendingAction ADD COLUMN requestKey TEXT NOT NULL DEFAULT ''"
            )
            connection.execSQL(
                "CREATE TABLE IF NOT EXISTS CachedValue (owner TEXT NOT NULL, domain TEXT NOT NULL, item TEXT NOT NULL, json TEXT NOT NULL, fetched INTEGER NOT NULL, PRIMARY KEY(owner,domain,item))"
            )
        }
    }

@Database(
    entities = [Summary::class, PendingAction::class, CachedValue::class],
    version = 2,
    exportSchema = true,
)
abstract class LocalStore : RoomDatabase() {
    abstract fun records(): Cache

    abstract fun layers(): Layers

    companion object {
        fun open(context: Context, name: String = "home.db") =
            Room.databaseBuilder<LocalStore>(context.applicationContext, name)
                .setDriver(AndroidSQLiteDriver())
                .addMigrations(migrateV1)
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
    }
}

private val Context.preferences by preferencesDataStore(name = "appearance")

class Preferences(private val context: Context) {
    val appearance = context.preferences.data.map { it[stringPreferencesKey("mode")] ?: "dark" }
    val routes = context.preferences.data.map { it[stringPreferencesKey("routes")] == "on" }
    val motion = context.preferences.data.map { it[stringPreferencesKey("motion")] != "off" }
    val design = context.preferences.data.map { it[stringPreferencesKey("style")] ?: "cyberpunk" }
    val lastOrigin = context.preferences.data.map { it[stringPreferencesKey("origin")].orEmpty() }

    suspend fun set(key: String, value: String) {
        require(key in setOf("mode", "style", "origin", "routes", "motion"))
        context.preferences.edit { it[stringPreferencesKey(key)] = value }
    }
}

// API 26 Keystore may truncate an oversized operation or misread an input slice.
// Supply bounded, zero-offset arrays. Keep all plaintext private until GCM authentication.
fun Cipher.finishAuthenticated(data: ByteArray, start: Int = 0): ByteArray {
    val chunk = 48 * 1024
    if (data.size - start <= chunk)
        return doFinal(if (start == 0) data else data.copyOfRange(start, data.size))
    val output = java.io.ByteArrayOutputStream(data.size)
    var pos = start
    while (data.size - pos > chunk) {
        update(data.copyOfRange(pos, pos + chunk))?.let { output.write(it) }
        pos += chunk
    }
    output.write(doFinal(data.copyOfRange(pos, data.size)))
    return output.toByteArray()
}

class Vault(context: Context, private val slot: String = "session") {
    init {
        require(slot.matches(Regex("[a-z0-9.-]+")))
    }

    private val path = File(context.noBackupFilesDir, "current.$slot")
    private val file = AtomicFile(path)
    private val keyName = "eggleader.home.$slot.v1"
    private val store
        get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey {
        (store.getKey(keyName, null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            keyName,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
            }
            .generateKey()
    }

    @Synchronized
    fun save(value: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val bytes = cipher.iv + cipher.finishAuthenticated(value.toString().toByteArray())
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    @Synchronized
    fun load(): JSONObject? {
        if (!path.exists()) return null
        val data = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return JSONObject(String(cipher.finishAuthenticated(data, 12), Charsets.UTF_8))
    }

    @Synchronized
    fun clear() {
        file.delete()
        store.deleteEntry(keyName)
    }
}

internal fun Context.installation(): String {
    val file = File(noBackupFilesDir, "installation")
    if (file.isFile) return UUID.fromString(file.readText()).toString()
    return UUID.randomUUID().toString().also { file.writeText(it) }
}

internal val summaryNames =
    mapOf(
        "vibe_waiting" to "开发机等待输入",
        "ai_quota" to "AI 额度提醒",
        "ai_auth_required" to "AI 授权失效",
        "docker_abnormal" to "异常容器",
        "docker_updates" to "镜像更新",
        "media_workflows" to "入库待处理",
        "media_workbench" to "影视条目待核对",
        "site_failures" to "站点异常",
        "playback_protection" to "播放保护",
    )

internal fun summary(owner: String, data: Attention, at: Long): Summary {
    val items = JSONArray()
    data.items
        .filter { it.key in summaryNames }
        .forEach { items.put(JSONArray().put(it.key).put(it.count)) }
    return Summary(owner, items.toString(), at)
}

internal fun Summary.restore(): Snapshot<Attention> {
    val arr = JSONArray(counts)
    val rows =
        (0 until arr.length()).map {
            val item = arr.getJSONArray(it)
            val k = item.getString(0)
            Alert(k, summaryNames[k] ?: "待处理", item.getInt(1))
        }
    return Snapshot(Attention(rows, true, false, 0), fetched, true)
}
