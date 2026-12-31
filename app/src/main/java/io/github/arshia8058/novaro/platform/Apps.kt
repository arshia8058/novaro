package io.github.arshia8058.novaro.platform

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import io.github.arshia8058.novaro.core.AppMeta
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class InstalledApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val sizeBytes: Long,
    val isGame: Boolean,
    val isSystem: Boolean,
    val splitCount: Int,
    val minSdk: Int,
    val targetSdk: Int,
)

/**
 * Installed-app listing and APK extraction.
 *
 * Android only allows reading another app's APK files (base + splits) from
 * their public install paths; private app data is sandboxed and can never be
 * transferred. Novaro is explicit about that in the UI and docs.
 */
object AppsRepository {

    fun listInstalledApps(context: Context, includeSystem: Boolean): List<InstalledApp> {
        val pm = context.packageManager
        val packages = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION") pm.getInstalledPackages(0)
            }
        }.getOrDefault(emptyList())

        return packages.mapNotNull { pkg ->
            val info = pkg.applicationInfo ?: return@mapNotNull null
            if (info.packageName == context.packageName) return@mapNotNull null
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val updatedSystem = (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (isSystem && !updatedSystem && !includeSystem) return@mapNotNull null
            // Only offer apps the user can actually open, unless system apps are shown.
            if (!includeSystem && pm.getLaunchIntentForPackage(info.packageName) == null) {
                return@mapNotNull null
            }
            val splitDirs = info.splitSourceDirs?.toList().orEmpty()
            var size = runCatching { File(info.sourceDir).length() }.getOrDefault(0L)
            splitDirs.forEach { size += runCatching { File(it).length() }.getOrDefault(0L) }
            InstalledApp(
                packageName = info.packageName,
                label = runCatching { pm.getApplicationLabel(info).toString() }
                    .getOrDefault(info.packageName),
                versionName = pkg.versionName ?: "",
                versionCode = if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode
                else @Suppress("DEPRECATION") pkg.versionCode.toLong(),
                sizeBytes = size,
                isGame = isGame(info),
                isSystem = isSystem,
                splitCount = splitDirs.size,
                minSdk = info.minSdkVersion,
                targetSdk = info.targetSdkVersion,
            )
        }.sortedBy { it.label.lowercase() }
    }

    private fun isGame(info: ApplicationInfo): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && info.category == ApplicationInfo.CATEGORY_GAME) return true
        @Suppress("DEPRECATION")
        return (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
    }

    fun loadIcon(context: Context, packageName: String, sizePx: Int = 144): Bitmap? = runCatching {
        val drawable = context.packageManager.getApplicationIcon(packageName)
        drawableToBitmap(drawable, sizePx)
    }.getOrNull()

    fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bitmap
    }

    data class BuiltBundle(val file: File, val meta: AppMeta, val displayName: String)

    /**
     * Packs base APK + every split into a `.apks` zip with a manifest.json.
     * Streaming copy only; large games never sit in RAM.
     */
    fun buildBundle(context: Context, packageName: String): BuiltBundle {
        val pm = context.packageManager
        val pkg = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION") pm.getPackageInfo(packageName, 0)
        }
        val info = pkg.applicationInfo ?: throw IllegalStateException("App info unavailable")
        val baseApk = File(info.sourceDir)
        if (!baseApk.canRead()) throw IllegalStateException("Base APK is not readable")
        val splitFiles = info.splitSourceDirs?.map { File(it) }.orEmpty()
        val splitNames = info.splitNames?.toList().orEmpty()

        val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(packageName)
        val safeLabel = label.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifBlank { packageName }
        val versionName = pkg.versionName ?: "0"
        val displayName = "$safeLabel-$versionName.apks"

        val abis = mutableSetOf<String>()
        splitFiles.forEach { split ->
            val name = split.name.lowercase()
            when {
                "arm64_v8a" in name -> abis.add("arm64-v8a")
                "armeabi_v7a" in name -> abis.add("armeabi-v7a")
                "armeabi" in name -> abis.add("armeabi")
                "x86_64" in name -> abis.add("x86_64")
                "x86" in name -> abis.add("x86")
            }
        }

        val meta = AppMeta(
            packageName = packageName,
            versionName = versionName,
            versionCode = if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode
            else @Suppress("DEPRECATION") pkg.versionCode.toLong(),
            minSdk = info.minSdkVersion,
            targetSdk = info.targetSdkVersion,
            abis = abis.toList(),
            splitNames = splitNames,
        )

        val bundleDir = File(context.cacheDir, "bundles").apply { mkdirs() }
        // Unique on-disk name: two apps can share a label/version.
        val bundleFile = File(bundleDir, "$packageName-${System.currentTimeMillis()}.apks")
        val manifestJson = JSONObject()
            .put("format", "novaro-apks-1")
            .put("packageName", meta.packageName)
            .put("label", label)
            .put("versionName", meta.versionName)
            .put("versionCode", meta.versionCode)
            .put("minSdk", meta.minSdk)
            .put("targetSdk", meta.targetSdk)
            .put("abis", JSONArray(meta.abis))
            .put("splits", JSONArray(splitFiles.map { it.name }))
            .toString(2)

        ZipOutputStream(BufferedOutputStream(FileOutputStream(bundleFile))).use { zip ->
            zip.setLevel(1) // APKs are already compressed; store fast.
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifestJson.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            addFileToZip(zip, baseApk, "base.apk")
            splitFiles.forEach { split ->
                // A silently dropped split makes an uninstallable bundle.
                require(split.canRead()) { "Cannot read split APK: ${split.name}" }
                addFileToZip(zip, split, split.name)
            }
        }
        return BuiltBundle(bundleFile, meta, displayName)
    }

    private fun addFileToZip(zip: ZipOutputStream, file: File, entryName: String) {
        zip.putNextEntry(ZipEntry(entryName))
        FileInputStream(file).use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                zip.write(buffer, 0, read)
            }
        }
        zip.closeEntry()
    }

    /** Human-readable compatibility problems for a target device, empty if fine. */
    fun compatibilityWarnings(meta: AppMeta, targetSdk: Int, targetAbis: List<String>): List<String> {
        val warnings = mutableListOf<String>()
        if (meta.minSdk > targetSdk) {
            warnings.add("Requires Android API ${meta.minSdk}, target device is API $targetSdk")
        }
        if (meta.abis.isNotEmpty() && targetAbis.isNotEmpty() &&
            meta.abis.none { it in targetAbis }
        ) {
            warnings.add("Built for ${meta.abis.joinToString()}, target device is ${targetAbis.joinToString()}")
        }
        return warnings
    }
}
