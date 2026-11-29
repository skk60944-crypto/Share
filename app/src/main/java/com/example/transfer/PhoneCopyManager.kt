package com.example.transfer

import android.content.Context
import com.example.data.model.PhoneCopyCategoryItem
import com.example.data.model.PhoneCopyCategoryType
import com.example.data.model.SmartBucketType
import com.example.data.model.TransferItem
import com.example.data.repository.AppRepository
import com.example.data.repository.FileRepository
import com.example.data.repository.MediaRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PhoneCopyManager(
    @Suppress("UNUSED_PARAMETER") private val context: Context,
    private val appRepository: AppRepository,
    private val mediaRepository: MediaRepository,
    private val fileRepository: FileRepository
) {

    suspend fun scanPhoneCopySummary(): List<PhoneCopyCategoryItem> = withContext(Dispatchers.IO) {
        val (localApps, _) = appRepository.loadInstalledApps()
        val photos = mediaRepository.loadPhotos()
        val videos = mediaRepository.loadVideos()
        val music = mediaRepository.loadMusic()
        val buckets = fileRepository.scanSmartBuckets()
        val docs = buckets[SmartBucketType.DOCUMENTS]?.files.orEmpty()

        listOf(
            PhoneCopyCategoryItem(
                type = PhoneCopyCategoryType.APPS,
                count = localApps.size,
                totalBytes = localApps.sumOf { it.totalSizeBytes }
            ),
            PhoneCopyCategoryItem(
                type = PhoneCopyCategoryType.PHOTOS,
                count = photos.size,
                totalBytes = photos.sumOf { it.sizeBytes }
            ),
            PhoneCopyCategoryItem(
                type = PhoneCopyCategoryType.VIDEOS,
                count = videos.size,
                totalBytes = videos.sumOf { it.sizeBytes }
            ),
            PhoneCopyCategoryItem(
                type = PhoneCopyCategoryType.MUSIC,
                count = music.size,
                totalBytes = music.sumOf { it.sizeBytes }
            ),
            PhoneCopyCategoryItem(
                type = PhoneCopyCategoryType.DOCUMENTS,
                count = docs.size,
                totalBytes = docs.sumOf { it.sizeBytes }
            )
        )
    }

    suspend fun buildMigrationBatch(selectedTypes: Set<PhoneCopyCategoryType>): List<TransferItem> =
        withContext(Dispatchers.IO) {
            val batch = mutableListOf<TransferItem>()

            if (PhoneCopyCategoryType.APPS in selectedTypes) {
                val (localApps, _) = appRepository.loadInstalledApps()
                batch.addAll(localApps.map { it.toTransferItem() })
            }
            if (PhoneCopyCategoryType.PHOTOS in selectedTypes) {
                batch.addAll(mediaRepository.loadPhotos().map { it.toTransferItem() })
            }
            if (PhoneCopyCategoryType.VIDEOS in selectedTypes) {
                batch.addAll(mediaRepository.loadVideos().map { it.toTransferItem() })
            }
            if (PhoneCopyCategoryType.MUSIC in selectedTypes) {
                batch.addAll(mediaRepository.loadMusic().map { it.toTransferItem() })
            }
            if (PhoneCopyCategoryType.DOCUMENTS in selectedTypes) {
                val docs = fileRepository.scanSmartBuckets()[SmartBucketType.DOCUMENTS]?.files.orEmpty()
                batch.addAll(docs.map { it.toTransferItem() })
            }
            batch
        }
}
