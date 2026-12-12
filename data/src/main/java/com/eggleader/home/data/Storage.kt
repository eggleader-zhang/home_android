package com.eggleader.home.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room3.*
import androidx.sqlite.driver.AndroidSQLiteDriver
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
) {
    fun value() = Pending(type, id, hash, goal, since)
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

@Database(entities = [Summary::class, PendingAction::class], version = 1, exportSchema = true)
abstract class LocalStore : RoomDatabase() {
    abstract fun records(): Cache

    companion object {
        fun open(context: Context) =
            Room.databaseBuilder<LocalStore>(context.applicationContext, "home.db")
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .build()
    }
}

private val Context.preferences by preferencesDataStore(name = "appearance")

class Preferences(private val context: Context) {
    val appearance = context.preferences.data.map { it[stringPreferencesKey("mode")] ?: "dark" }
    val design = context.preferences.data.map { it[stringPreferencesKey("style")] ?: "cyberpunk" }
    val lastOrigin = context.preferences.data.map { it[stringPreferencesKey("origin")].orEmpty() }

    suspend fun set(key: String, value: String) {
        require(key in setOf("mode", "style", "origin"))
        context.preferences.edit { it[stringPreferencesKey(key)] = value }
    }
}

class Vault(context: Context) {
    private val path = File(context.noBackupFilesDir, "current.session")
    private val file = AtomicFile(path)
    private val keyName = "eggleader.home.session.v1"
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
        val bytes = cipher.iv + cipher.doFinal(value.toString().toByteArray())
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
        return JSONObject(String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8))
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
