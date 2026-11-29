package com.example.data.repository

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.data.model.InstalledAppInfo
import com.example.data.model.ItemCategory
import com.example.data.model.TransferItem
import com.example.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AppRepository(private val context: Context) {

    companion object {
        private const val ICON_SIZE_PX = 96
        private const val ICON_CACHE_MAX_ENTRIES = 180
    }

    private val iconCache = LruCache<String, ImageBitmap>(ICON_CACHE_MAX_ENTRIES)

    /**
     * Queries strictly launchable apps that users can actually open via ACTION_MAIN + CATEGORY_LAUNCHER,
     * deduplicated by packageName. Never returns hidden background services, overlays, or stubs.
     * Separates into:
     *  - Local: user-installed apps ((flags and FLAG_SYSTEM) == 0)
     *  - System: pre-installed launchable system apps (Chrome, Camera, Gallery, Calculator, Settings, etc.)
     */
    suspend fun loadInstalledApps(): Pair<List<InstalledAppInfo>, List<InstalledAppInfo>> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(launcherIntent, 0)
                }
            } catch (_: Exception) {
                emptyList()
            }

            val seenPackages = HashSet<String>(resolveInfos.size)
            val localList = mutableListOf<InstalledAppInfo>()
            val systemList = mutableListOf<InstalledAppInfo>()

            for (resolveInfo in resolveInfos) {
                val activityInfo = resolveInfo.activityInfo ?: continue
                val appInfo = activityInfo.applicationInfo ?: continue
                val packageName = activityInfo.packageName ?: continue
                if (!seenPackages.add(packageName)) continue

                val sourcePath = appInfo.sourceDir ?: continue
                val sourceFile = File(sourcePath)
                if (!sourceFile.exists()) continue

                val splits = appInfo.splitSourceDirs?.filter { File(it).exists() } ?: emptyList()
                var totalBytes = sourceFile.length()
                for (splitPath in splits) {
                    totalBytes += File(splitPath).length()
                }

                val label = try {
                    val activityLabel = resolveInfo.loadLabel(pm)?.toString()?.trim().orEmpty()
                    activityLabel.ifBlank { appInfo.loadLabel(pm).toString().trim() }
                } catch (_: Exception) {
                    packageName
                }.ifBlank { packageName }

                val versionName = try {
                    val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getPackageInfo(packageName, 0)
                    }
                    pkgInfo.versionName ?: "1.0"
                } catch (_: Exception) {
                    "1.0"
                }

                val isSystemApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

                val entry = InstalledAppInfo(
                    packageName = packageName,
                    appName = label,
                    versionName = versionName,
                    sourceApkPath = sourcePath,
                    splitApkPaths = splits,
                    totalSizeBytes = totalBytes,
                    isSystemApp = isSystemApp,
                    formattedSize = FormatUtils.formatSize(totalBytes)
                )

                if (isSystemApp) systemList.add(entry) else localList.add(entry)
            }

            localList.sortBy { it.appName.lowercase() }
            systemList.sortBy { it.appName.lowercase() }
            localList to systemList
        }

    /**
     * O(1) memory-only cache lookup safe to call during composition.
     */
    fun getCachedAppIcon(packageName: String): ImageBitmap? = iconCache.get(packageName)

    /**
     * Decodes and downscales an app icon to 96x96 px strictly on Dispatchers.IO,
     * caching the resulting ImageBitmap in an LruCache keyed by packageName.
     */
    suspend fun loadAppIcon(packageName: String): ImageBitmap? {
        iconCache.get(packageName)?.let { return it }
        return withContext(Dispatchers.IO) {
            iconCache.get(packageName)?.let { return@withContext it }
            try {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                val scaledBitmap = drawableToScaledBitmap(drawable, ICON_SIZE_PX)
                val imageBitmap = scaledBitmap.asImageBitmap()
                iconCache.put(packageName, imageBitmap)
                imageBitmap
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun drawableToScaledBitmap(drawable: Drawable, targetPx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            if (src.width == targetPx && src.height == targetPx) return src
            return Bitmap.createScaledBitmap(src, targetPx, targetPx, true)
        }
        val bitmap = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, targetPx, targetPx)
        drawable.draw(canvas)
        return bitmap
    }

    /**
     * Resolves an APK TransferItem to an actual readable file on disk.
     * For Split APKs, bundles base.apk + all split APKs into a single `.apks` zip archive.
     */
    suspend fun prepareApkFileForTransfer(item: TransferItem): File = withContext(Dispatchers.IO) {
        if (!item.isSplitApk) {
            return@withContext File(item.path)
        }
        val cacheDir = File(context.cacheDir, "apks_bundle").apply { mkdirs() }
        val safeName = item.effectiveTransferName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val bundleFile = File(cacheDir, safeName)

        ZipOutputStream(BufferedOutputStream(FileOutputStream(bundleFile), 65536)).use { zos ->
            val allFiles = buildList {
                add(File(item.path))
                item.splitPaths.forEach { add(File(it)) }
            }
            val buffer = ByteArray(65536)
            for (apk in allFiles) {
                if (!apk.exists()) continue
                zos.putNextEntry(ZipEntry(apk.name))
                BufferedInputStream(FileInputStream(apk), 65536).use { bis ->
                    var read: Int
                    while (bis.read(buffer).also { read = it } != -1) {
                        zos.write(buffer, 0, read)
                    }
                }
                zos.closeEntry()
            }
        }
        bundleFile
    }

    /**
     * Extracts FlashShare's own base APK so it can be shared directly via Hotspot/Browser.
     */
    fun getSelfApkTransferItem(): TransferItem? {
        return try {
            val appInfo = context.applicationInfo
            val sourceFile = File(appInfo.sourceDir)
            if (!sourceFile.exists()) return null
            val splits = appInfo.splitSourceDirs?.filter { File(it).exists() } ?: emptyList()
            val totalSize = sourceFile.length() + splits.sumOf { File(it).length() }
            TransferItem(
                id = "self_apk",
                name = if (splits.isEmpty()) "FlashShare.apk" else "FlashShare.apks",
                path = sourceFile.absolutePath,
                sizeBytes = totalSize,
                mimeType = if (splits.isEmpty()) "application/vnd.android.package-archive" else "application/zip",
                category = ItemCategory.APP,
                splitPaths = splits,
                packageName = context.packageName
            )
        } catch (_: Exception) {
            null
        }
    }
}
