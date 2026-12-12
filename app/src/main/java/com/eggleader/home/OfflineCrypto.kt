@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.eggleader.home

import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.media3.common.C
import androidx.media3.datasource.*
import com.eggleader.home.data.finishAuthenticated
import com.eggleader.home.domain.*
import com.eggleader.home.model.Song
import com.eggleader.home.music.*
import java.io.*
import java.security.*
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.abs
import org.json.JSONObject

// Keep ciphertext and tag in a single keystore operation on Android 8.
internal const val CHUNK = 48 * 1024
internal const val EXTRA = 28
internal const val CAP = 2L * 1024 * 1024 * 1024

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

internal fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()

internal fun packed(size: Long) = size + (size + CHUNK - 1) / CHUNK * EXTRA

internal fun encoded(b: ByteArray) = Base64.getEncoder().encodeToString(b)

internal fun encryptChunk(
    key: SecretKey,
    version: String,
    index: Int,
    payload: ByteArray,
): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    cipher.updateAAD("$version/$index".toByteArray())
    return cipher.iv + cipher.finishAuthenticated(payload)
}

internal fun decryptChunk(key: SecretKey, version: String, index: Int, data: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
    cipher.updateAAD("$version/$index".toByteArray())
    val plaintext = cipher.finishAuthenticated(data, 12)
    if (plaintext.size != data.size - EXTRA) throw GeneralSecurityException("离线数据长度错误")
    return plaintext
}

internal fun grantFields(
    envelope: JSONObject,
    instance: String,
    publicKey: String,
    device: String,
    uid: Long,
    song: Song,
): JSONObject {
    val key = Base64.getDecoder().decode(publicKey)
    require(digest(key) == instance)
    val content = Base64.getDecoder().decode(envelope.getString("payload"))
    val sig = Signature.getInstance("SHA256withECDSA")
    sig.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
    sig.update(content)
    require(sig.verify(Base64.getDecoder().decode(envelope.getString("signature"))))
    val value = JSONObject(content.decodeToString())
    require(
        value.text("kind") == "music" &&
            value.text("instance") == instance &&
            value.text("device") == device
    )
    require(
        value.getLong("user") == uid &&
            value.getLong("server") == song.server &&
            value.getLong("track") == song.id
    )
    require(value.text("version") == song.version && value.getLong("size") in 1..536870912L)
    require(
        value.getLong("expires") - value.getLong("issued") in 1..259200L &&
            value.text("sha256").matches(Regex("[a-f0-9]{64}"))
    )
    return value
}

internal data class ProofClock(val boot: Int, val wall: Long, val uptime: Long) {
    fun valid(anchor: ProofClock, expires: Long): Boolean {
        val elapsed = uptime - anchor.uptime
        return boot >= 0 &&
            boot == anchor.boot &&
            elapsed >= 0 &&
            wall >= anchor.wall &&
            abs(wall - anchor.wall - elapsed) <= 120000L &&
            maxOf(wall, anchor.wall + elapsed) < expires * 1000
    }
}

internal class TrackKeys(val owner: String) {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val aes = "music-cache-$owner"
    private val ec = "music-grant-$owner"

    fun create() {
        if (!store.containsAlias(aes))
            KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
                init(
                    KeyGenParameterSpec.Builder(
                            aes,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
        if (!store.containsAlias(ec))
            KeyPairGenerator.getInstance("EC", "AndroidKeyStore").apply {
                initialize(
                    KeyGenParameterSpec.Builder(ec, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build()
                )
                generateKeyPair()
            }
    }

    fun data() = store.getKey(aes, null) as SecretKey

    fun pub() = encoded(store.getCertificate(ec).publicKey.encoded)

    fun sign(song: Song): JSONObject {
        val nonce = ident()
        val proof =
            Signature.getInstance("SHA256withECDSA").run {
                initSign(store.getKey(ec, null) as PrivateKey)
                update("${song.key()}/${song.version}/$nonce".toByteArray())
                encoded(sign())
            }
        return song.ref().put("nonce", nonce).put("proof", proof).put("public_key", pub())
    }

    fun destroy() {
        store.deleteEntry(aes)
        store.deleteEntry(ec)
    }
}

internal class Blocks(
    private val file: RandomAccessFile,
    private val version: String,
    private val size: Long,
    private val key: SecretKey,
) : Closeable {
    private var current = -1
    private var buffer = ByteArray(0)

    fun read(position: Long, output: ByteArray, start: Int, length: Int): Int {
        if (length == 0) return 0
        if (position >= size) return -1
        val index = (position / CHUNK).toInt()
        val offset = (position % CHUNK).toInt()
        if (index != current) {
            val raw =
                ByteArray(minOf(CHUNK.toLong(), size - index.toLong() * CHUNK).toInt() + EXTRA)
            file.seek(index.toLong() * (CHUNK + EXTRA))
            file.readFully(raw)
            buffer.fill(0)
            buffer = decryptChunk(key, version, index, raw)
            current = index
        }
        val count = minOf(length, buffer.size - offset)
        buffer.copyInto(output, start, offset, offset + count)
        return count
    }

    override fun close() {
        buffer.fill(0)
        file.close()
    }
}

internal class LocalAudio(private val manager: OfflineMusic) : BaseDataSource(false) {
    private var blocks: Blocks? = null
    private var uri: Uri? = null
    private var offset = 0L
    private var remaining = 0L
    private var version = ""

    override fun getUri() = uri

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            val url = dataSpec.uri
            require(url.scheme == "eggmusic" && url.host == "local")
            version = requireNotNull(url.lastPathSegment)
            val track = manager.authorized(version)
            offset = dataSpec.position
            require(offset in 0..track.size)
            remaining = track.size - offset
            if (dataSpec.length != C.LENGTH_UNSET.toLong())
                remaining = minOf(remaining, dataSpec.length)
            blocks = manager.reader(track)
            uri = url
            transferStarted(dataSpec)
            return remaining
        } catch (e: Exception) {
            throw IOException("本机曲目已锁定，请联网核验", e)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        try {
            manager.authorized(version)
            val n =
                blocks!!.read(
                    this.offset,
                    buffer,
                    offset,
                    minOf(remaining, length.toLong()).toInt(),
                )
            if (n <= 0) throw EOFException()
            this.offset += n
            remaining -= n
            bytesTransferred(n)
            return n
        } catch (e: Exception) {
            if (e is GeneralSecurityException || e is EOFException) manager.invalidate(version)
            throw IOException("离线授权失效或数据损坏", e)
        }
    }

    override fun close() {
        try {
            blocks?.close()
        } finally {
            blocks = null
            if (uri != null) {
                uri = null
                transferEnded()
            }
        }
    }
}
