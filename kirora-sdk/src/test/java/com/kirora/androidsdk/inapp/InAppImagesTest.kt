package com.kirora.androidsdk.inapp

import android.graphics.Bitmap
import com.kirora.androidsdk.inapp.ui.InAppImages
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class InAppImagesTest {
    private fun decode(width: Int, height: Int, maxPx: Int): Bitmap {
        val file = ByteArrayOutputStream().also { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val decode = InAppImages::class.java.getDeclaredMethod("decode", ByteArray::class.java, Int::class.java).apply { isAccessible = true }
        return decode.invoke(InAppImages, file.toByteArray(), maxPx) as Bitmap
    }

    @Test
    fun aPictureIsDecodedNoLargerThanItsPlace() {
        for ((width, height) in listOf(4000 to 1000, 1000 to 3000, 1201 to 1201, 1799 to 90)) {
            val bitmap = decode(width, height, 1200)
            assertTrue("$width x $height gave ${bitmap.width} x ${bitmap.height}", maxOf(bitmap.width, bitmap.height) in 880..1200)
            assertEquals(width.toFloat() / height, bitmap.width.toFloat() / bitmap.height, width.toFloat() / height * 0.03f)
        }
        assertEquals("a small one as it is", 300, decode(300, 200, 1200).width)
    }

    @Test
    fun aPhotoIsDrawnTheWayTheCameraWasHeld() {
        val jpeg = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        fun held(orientation: Int): Bitmap {
            // The file's start, an Exif block with only the orientation, and the rest.
            val tiff = byteArrayOf(0x4D, 0x4D, 0, 42, 0, 0, 0, 8, 0, 1, 1, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)
            val exif = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
            val file = jpeg.copyOfRange(0, 2) + byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, (exif.size + 2).toByte()) + exif + jpeg.copyOfRange(2, jpeg.size)
            val decode = InAppImages::class.java.getDeclaredMethod("decode", ByteArray::class.java, Int::class.java).apply { isAccessible = true }
            return decode.invoke(InAppImages, file, 1200) as Bitmap
        }
        for (orientation in 1..4) assertEquals("$orientation", 40 to 20, held(orientation).let { it.width to it.height })
        for (orientation in 5..8) assertEquals("$orientation", 20 to 40, held(orientation).let { it.width to it.height })
    }

    @Test
    fun anAddressThatIsntOneLoadsNothing() = runBlocking {
        assertNull(InAppImages.load("https://", 100))
        assertNull(InAppImages.load("http://example.com/a.png", 100))
    }
}
