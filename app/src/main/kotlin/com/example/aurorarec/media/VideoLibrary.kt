package com.lbc.liblcat.planetsc.app.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

/** 一条已保存的录像。 */
data class SavedVideo(
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
)

/**
 * 录好的临时文件搬到系统相册（MediaStore），这样用户在「图库」里就能直接看到，
 * 卸载 App 也不会丢。
 */
object VideoLibrary {

    const val RELATIVE_PATH = "Movies/Planetsc"

    data class SaveResult(val uri: Uri, val displayName: String)

    /**
     * 把 [file] 插入相册。整个过程用 IS_PENDING 包住，
     * 这样扫描器不会读到写了一半的文件。
     */
    fun save(context: Context, file: File, durationMs: Long, mime: String): SaveResult {
        val name = buildFileName(file)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, mime)
            put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.Video.Media.DURATION, durationMs)
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val uri = resolver.insert(collection, values)
            ?: error("相册拒绝写入（无法创建媒体条目）")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { input -> input.copyTo(out, 256 * 1024) }
            } ?: error("无法打开相册输出流")
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        }
        file.delete()
        return SaveResult(uri, name)
    }

    private fun buildFileName(file: File): String {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val ext = file.extension.ifBlank { "mp4" }
        return "Planetsc_$stamp.$ext"
    }

    /** 读取相册里本应用录制的视频，按时间倒序。 */
    fun list(context: Context, limit: Int = 100): List<SavedVideo> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DATE_ADDED,
        )
        val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("%$RELATIVE_PATH%")
        val sort = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        val out = mutableListOf<SavedVideo>()
        try {
            context.contentResolver.query(collection, projection, selection, args, sort)
                ?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                    val nameCol =
                        cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                    val wCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
                    val hCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
                    while (cursor.moveToNext() && out.size < limit) {
                        val id = cursor.getLong(idCol)
                        out += SavedVideo(
                            uri = android.content.ContentUris.withAppendedId(collection, id),
                            displayName = cursor.getString(nameCol) ?: "未命名.mp4",
                            durationMs = cursor.getLong(durCol),
                            sizeBytes = cursor.getLong(sizeCol),
                            width = cursor.getInt(wCol),
                            height = cursor.getInt(hCol),
                        )
                    }
                }
        } catch (_: Throwable) {
            // 没有读取媒体权限时查询会失败，界面显示空列表即可。
        }
        return out
    }
}
