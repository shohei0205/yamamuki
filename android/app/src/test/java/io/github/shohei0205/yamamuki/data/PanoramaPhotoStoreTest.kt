// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.data

import android.app.Application
import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZonedDateTime

/** 撮影した眺望の画像に、地点・方角・時刻が記録されるかを確かめる。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanoramaPhotoStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun exif(info: PanoramaPhotoInfo): ExifInterface {
        val file = folder.newFile()
        PanoramaPhotoStore.writeJpeg(file, Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888), info)
        return ExifInterface(file)
    }

    @Test
    fun writesPlaceDirectionAndTime() {
        val exif = exif(PanoramaPhotoInfo(35.360626, 138.727363, 3775.6, 271.234, ZonedDateTime.parse("2026-12-28T06:05:04+09:00")))
        val (lat, lon) = exif.latLong!!
        assertEquals(35.360626, lat, 1e-5)
        assertEquals(138.727363, lon, 1e-5)
        assertEquals(3775.6, exif.getAltitude(0.0), 0.01)
        assertEquals(271.23, exif.getAttributeDouble(ExifInterface.TAG_GPS_IMG_DIRECTION, -1.0), 1e-9)
        assertEquals("T", exif.getAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF))
        assertEquals("2026:12:28 06:05:04", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("+09:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
    }

    @Test
    fun writesSouthWestAndBelowSeaLevel() {
        val exif = exif(PanoramaPhotoInfo(-12.5, -70.25, -3.5, 0.0, ZonedDateTime.parse("2026-12-28T06:05:04Z")))
        val (lat, lon) = exif.latLong!!
        assertEquals(-12.5, lat, 1e-5)
        assertEquals(-70.25, lon, 1e-5)
        assertEquals(-3.5, exif.getAltitude(0.0), 0.01)
    }
}
