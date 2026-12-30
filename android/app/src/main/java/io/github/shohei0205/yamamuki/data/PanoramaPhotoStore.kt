// SPDX-FileCopyrightText: 2026 The yamamuki Authors
// SPDX-License-Identifier: MIT

package io.github.shohei0205.yamamuki.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import io.github.shohei0205.yamamuki.core.Heading
import java.io.File
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/** 眺望の画像に記録する撮影の情報。[headingDeg] は画面の中央の方角(真北が 0°、時計回り)、[elevationM] は地点の地面の標高。 */
data class PanoramaPhotoInfo(
    val latitude: Double,
    val longitude: Double,
    val elevationM: Double,
    val headingDeg: Double,
    val takenAt: ZonedDateTime,
)

/** 撮影した眺望を、撮影の情報(EXIF)付きの JPEG で端末の写真に保存する。iOS の PanoramaPhoto と同じ項目を書く。 */
object PanoramaPhotoStore {
    private const val JPEG_QUALITY = 95
    private const val FOLDER = "Yamamuki"
    private val FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.US)
    private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)
    private val EXIF_OFFSET = DateTimeFormatter.ofPattern("xxx", Locale.US)

    /** 端末の写真への書き込みに許可が要るか。Android 10 以降は、自分で作る画像には要らない。 */
    val needsPermission: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    /** 保存する。失敗したら [IOException] などを投げる。画像の処理をするので、メインスレッドでは呼ばない。 */
    fun save(context: Context, bitmap: Bitmap, info: PanoramaPhotoInfo) {
        val name = "yamamuki-${FILE_TIME.format(info.takenAt)}.jpg"
        // EXIF はファイルにしか書けないので、キャッシュに作ってから写す。
        val temp = File.createTempFile("panorama", ".jpg", context.cacheDir)
        try {
            writeJpeg(temp, bitmap, info)
            if (needsPermission) saveToFolder(context, temp, name) else saveToMediaStore(context, temp, name, info)
        } finally {
            temp.delete()
        }
    }

    internal fun writeJpeg(file: File, bitmap: Bitmap, info: PanoramaPhotoInfo) {
        file.outputStream().use {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it)) throw IOException("JPEG を作れません") // 文言チェック対象外
        }
        ExifInterface(file).apply {
            setLatLong(info.latitude, info.longitude)
            setAltitude(info.elevationM)
            setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, "${(Heading.photoDirection(info.headingDeg) * 100).roundToLong()}/100")
            setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, ExifInterface.GPS_DIRECTION_TRUE)
            val time = EXIF_TIME.format(info.takenAt)
            val offset = EXIF_OFFSET.format(info.takenAt)
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, time)
            setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, time)
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
            setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset)
            saveAttributes()
        }
    }

    private fun saveToMediaStore(context: Context, file: File, name: String, info: PanoramaPhotoInfo) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$FOLDER")
            put(MediaStore.Images.Media.DATE_TAKEN, info.takenAt.toInstant().toEpochMilli())
            // 書き終えるまで、ほかのアプリに見せない。
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("保存先を作れません") // 文言チェック対象外
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("保存先を開けません") // 文言チェック対象外
            out.use { o -> file.inputStream().use { it.copyTo(o) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun saveToFolder(context: Context, file: File, name: String) {
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("保存先のフォルダを作れません") // 文言チェック対象外
        val target = file.copyTo(File(folder, name))
        MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf("image/jpeg"), null)
    }
}
