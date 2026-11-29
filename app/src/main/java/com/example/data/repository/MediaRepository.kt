package com.example.data.repository

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.data.model.ItemCategory
import com.example.data.model.MediaItem
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaRepository(private val context: Context) {

    private val videoThumbCache = LruCache<Long, ImageBitmap>(160)

    fun getCachedVideoThumbnail(videoId: Long): ImageBitmap? = videoThumbCache.get(videoId)

    suspend fun loadVideoThumbnail(video: MediaItem): ImageBitmap? {
        videoThumbCache.get(video.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            videoThumbCache.get(video.id)?.let { return@withContext it }
            try {
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(video.uri, Size(240, 150), null)
                } else {
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(
                        context.contentResolver,
                        video.id,
                        MediaStore.Video.Thumbnails.MINI_KIND,
                        null
                    )
                }
                bmp?.asImageBitmap()?.also { videoThumbCache.put(video.id, it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun loadPhotos(): List<MediaItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<MediaItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATA,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE
        )
        try {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATA)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val dateSec = cursor.getLong(dateCol)
                    result.add(
                        MediaItem(
                            id = id,
                            name = cursor.getString(nameCol) ?: "IMG_$id.jpg",
                            path = cursor.getString(dataCol) ?: "",
                            uri = uri,
                            sizeBytes = size,
                            dateAddedSec = dateSec,
                            bucketName = cursor.getString(bucketCol) ?: "Gallery",
                            mimeType = cursor.getString(mimeCol) ?: "image/*",
                            category = ItemCategory.PHOTO,
                            formattedSize = FormatUtils.formatSize(size),
                            dateGroupLabel = FormatUtils.formatDateGroup(dateSec)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            // Permission not yet granted
        } catch (_: Exception) {
            // Ignored
        }
        result
    }

    suspend fun loadMusic(): List<MediaItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<MediaItem>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.MIME_TYPE
        )
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val durationMs = cursor.getLong(durCol)
                    result.add(
                        MediaItem(
                            id = id,
                            name = cursor.getString(nameCol) ?: "Audio_$id.mp3",
                            path = cursor.getString(dataCol) ?: "",
                            uri = uri,
                            sizeBytes = size,
                            durationMs = durationMs,
                            dateAddedSec = cursor.getLong(dateCol),
                            bucketName = "Music",
                            mimeType = cursor.getString(mimeCol) ?: "audio/*",
                            category = ItemCategory.MUSIC,
                            formattedSize = FormatUtils.formatSize(size),
                            formattedDuration = FormatUtils.formatDuration(durationMs)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            // Permission not yet granted
        } catch (_: Exception) {
            // Ignored
        }
        result
    }

    suspend fun loadVideos(): List<MediaItem> = withContext(Dispatchers.IO) {
        val result = mutableListOf<MediaItem>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE
        )
        try {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val bucketCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    val size = cursor.getLong(sizeCol)
                    if (size <= 0L) continue
                    val durationMs = cursor.getLong(durCol)
                    result.add(
                        MediaItem(
                            id = id,
                            name = cursor.getString(nameCol) ?: "Video_$id.mp4",
                            path = cursor.getString(dataCol) ?: "",
                            uri = uri,
                            sizeBytes = size,
                            durationMs = durationMs,
                            dateAddedSec = cursor.getLong(dateCol),
                            bucketName = cursor.getString(bucketCol) ?: "Videos",
                            mimeType = cursor.getString(mimeCol) ?: "video/*",
                            category = ItemCategory.VIDEO,
                            formattedSize = FormatUtils.formatSize(size),
                            formattedDuration = FormatUtils.formatDuration(durationMs)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            // Permission not yet granted
        } catch (_: Exception) {
            // Ignored
        }
        result
    }
}
