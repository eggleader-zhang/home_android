package com.eggleader.home

import android.graphics.Bitmap
import android.graphics.Color
import com.eggleader.home.designsystem.decodeArtworkThumbnail
import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

/** 使用系统 BitmapFactory，避免 JVM 桩隐藏设备上的采样默认值。 */
class ArtworkDecodeTest {
    private fun image(width: Int, height: Int, format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.MAGENTA)
        val out = ByteArrayOutputStream()
        check(bitmap.compress(format, 95, out))
        bitmap.recycle()
        return out.toByteArray()
    }

    @Test
    fun preservesPosterAndDownsamplesLargeCover() {
        val poster = decodeArtworkThumbnail(image(342, 513, Bitmap.CompressFormat.JPEG))
        assertNotNull(poster)
        assertEquals(342, poster!!.width)
        assertEquals(513, poster.height)
        val cover = decodeArtworkThumbnail(image(2048, 1024, Bitmap.CompressFormat.PNG))
        assertNotNull(cover)
        assertEquals(512, cover!!.width)
        assertEquals(256, cover.height)
        assertEquals(Color.MAGENTA, cover.getPixel(256, 128))
    }

    @Test
    fun ignoresInvalidImages() {
        assertNull(decodeArtworkThumbnail(byteArrayOf()))
        assertNull(decodeArtworkThumbnail(byteArrayOf(1, 2, 3)))
    }
}
