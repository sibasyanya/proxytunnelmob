package com.example.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.model.InstalledAppInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Scans installed applications off the main thread and caches lightweight 96x96 ImageBitmaps
 * in an LruCache so LazyColumn split-tunneling scrolling stays at 60/120 FPS.
 */
class InstalledAppsRepository(private val context: Context) {

    private val iconCache = object : LruCache<String, ImageBitmap>(180) {}

    @Volatile
    private var cachedApps: List<InstalledAppInfo>? = null

    suspend fun getInstalledApps(forceRefresh: Boolean = false): List<InstalledAppInfo> {
        if (!forceRefresh) {
            cachedApps?.let { return it }
        }
        return withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val ownPackage = context.packageName
            val rawApps = runCatching {
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
            }.getOrDefault(emptyList())

            val result = ArrayList<InstalledAppInfo>(rawApps.size)
            for (info in rawApps) {
                val pkg = info.packageName ?: continue
                if (pkg == ownPackage) continue
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                val label = runCatching { pm.getApplicationLabel(info)?.toString()?.trim() }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: pkg
                result.add(
                    InstalledAppInfo(
                        packageName = pkg,
                        label = label,
                        isSystemApp = isSystem
                    )
                )
            }
            result.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            cachedApps = result
            result
        }
    }

    fun getCachedIcon(packageName: String): ImageBitmap? = iconCache.get(packageName)

    suspend fun loadAppIcon(packageName: String): ImageBitmap? {
        iconCache.get(packageName)?.let { return it }
        return withContext(Dispatchers.IO) {
            iconCache.get(packageName)?.let { return@withContext it }
            val drawable = runCatching {
                context.packageManager.getApplicationIcon(packageName)
            }.getOrNull() ?: return@withContext null

            val bitmap = drawableToScaledBitmap(drawable, ICON_SIZE_PX).asImageBitmap()
            iconCache.put(packageName, bitmap)
            bitmap
        }
    }

    private fun drawableToScaledBitmap(drawable: Drawable, targetSizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            if (src.width == targetSizePx && src.height == targetSizePx) {
                return src
            }
            return Bitmap.createScaledBitmap(src, targetSizePx, targetSizePx, true)
        }
        val bitmap = Bitmap.createBitmap(targetSizePx, targetSizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, targetSizePx, targetSizePx)
        drawable.draw(canvas)
        return bitmap
    }

    companion object {
        private const val ICON_SIZE_PX = 96
    }
}
