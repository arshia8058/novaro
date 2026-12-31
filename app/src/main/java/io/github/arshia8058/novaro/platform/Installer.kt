package io.github.arshia8058.novaro.platform

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

/** Result of a PackageInstaller session, mapped to understandable text. */
data class InstallEvent(
    val sessionId: Int,
    val status: Int,
    val message: String,
    val packageName: String?,
    val success: Boolean,
)

object InstallEvents {
    private val _last = MutableStateFlow<InstallEvent?>(null)
    val last: StateFlow<InstallEvent?> = _last
    fun post(event: InstallEvent) { _last.value = event }
    fun clear() { _last.value = null }
}

class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
        val rawMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // The system wants the user to confirm. Launch its confirmation UI.
            val confirmIntent = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
            }
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmIntent) }
            }
            InstallEvents.post(
                InstallEvent(sessionId, status, "Waiting for your confirmation to install", packageName, false)
            )
            return
        }

        val message = when (status) {
            PackageInstaller.STATUS_SUCCESS -> "Installed successfully"
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation was cancelled"
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Installation blocked by the system or a security policy"
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                "Conflicts with an already-installed app (different signature or version)"
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "This app is not compatible with this device (Android version or CPU architecture)"
            PackageInstaller.STATUS_FAILURE_INVALID -> "The APK file is invalid or corrupted"
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage space to install"
            else -> rawMessage ?: "Installation failed (code $status)"
        }
        InstallEvents.post(
            InstallEvent(sessionId, status, message, packageName, status == PackageInstaller.STATUS_SUCCESS)
        )
    }
}

/**
 * Installs single APKs and Novaro `.apks` bundles (base + splits) through the
 * official PackageInstaller session API. Installation always requires the
 * user's confirmation in the system UI; nothing is ever auto-installed.
 */
object AppInstaller {

    data class BundleInfo(
        val packageName: String,
        val label: String,
        val versionName: String,
        val minSdk: Int,
        val abis: List<String>,
        val apkFiles: List<File>,
    )

    /** Extracts a .apks bundle to cache and reads its manifest.json. */
    fun extractBundle(context: Context, uri: Uri): BundleInfo {
        val dir = File(context.cacheDir, "install-${System.currentTimeMillis()}").apply { mkdirs() }
        var manifest: JSONObject? = null
        val apks = mutableListOf<File>()
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open the app bundle")
        // A bundle arrives from another phone: cap manifest size and total
        // extracted bytes (zip-bomb guard), reject duplicate entry names.
        val freeBytes = runCatching { dir.usableSpace }.getOrDefault(0L)
        var extractedBytes = 0L
        val seenNames = mutableSetOf<String>()
        ZipInputStream(input.buffered()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val safeName = entry.name.substringAfterLast('/').substringAfterLast('\\')
                when {
                    safeName == "manifest.json" -> {
                        val bytes = zip.readNBytesCompat(64 * 1024)
                        manifest = JSONObject(bytes.toString(Charsets.UTF_8))
                    }
                    safeName.endsWith(".apk", ignoreCase = true) -> {
                        require(seenNames.add(safeName)) { "Duplicate entry in bundle: $safeName" }
                        val target = File(dir, safeName)
                        FileOutputStream(target).use { output ->
                            val buffer = ByteArray(128 * 1024)
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                extractedBytes += read
                                require(freeBytes <= 0 || extractedBytes < freeBytes) {
                                    "Not enough free space to extract this app"
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                        apks.add(target)
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        if (apks.isEmpty()) throw IllegalStateException("No APK files inside this bundle")
        // Base first: PackageInstaller accepts any order, but keep it deterministic.
        apks.sortBy { if (it.name == "base.apk") 0 else 1 }
        val json = manifest
        return BundleInfo(
            packageName = json?.optString("packageName") ?: "",
            label = json?.optString("label") ?: "App",
            versionName = json?.optString("versionName") ?: "",
            minSdk = json?.optInt("minSdk") ?: 0,
            abis = json?.optJSONArray("abis")?.let { array ->
                (0 until array.length()).map { array.optString(it) }
            } ?: emptyList(),
            apkFiles = apks,
        )
    }

    fun canRequestInstalls(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Starts an install session for one or more APK files. Returns session id. */
    fun installApkFiles(context: Context, apkFiles: List<File>): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apkFiles.sumOf { it.length() })
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        val session = installer.openSession(sessionId)
        try {
            apkFiles.forEach { apk ->
                session.openWrite(apk.name, 0, apk.length()).use { output ->
                    apk.inputStream().use { input -> input.copyTo(output, 128 * 1024) }
                    session.fsync(output)
                }
            }
            val intent = Intent(context, InstallStatusReceiver::class.java).apply {
                action = "io.github.arshia8058.novaro.INSTALL_STATUS"
                putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(context, sessionId, intent, flags)
            session.commit(pendingIntent.intentSender)
        } catch (e: Exception) {
            runCatching { session.abandon() }
            throw e
        } finally {
            runCatching { session.close() }
        }
        return sessionId
    }

    /** Copies a single APK from a content URI to cache, then installs it. */
    fun installSingleApk(context: Context, uri: Uri, displayName: String): Int {
        val dir = File(context.cacheDir, "install-${System.currentTimeMillis()}").apply { mkdirs() }
        val safeName = displayName.substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { "app.apk" }
        val target = File(dir, safeName)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open the APK")
        input.use { stream ->
            FileOutputStream(target).use { output -> stream.copyTo(output, 128 * 1024) }
        }
        try {
            return installApkFiles(context, listOf(target))
        } finally {
            // PackageInstaller copied the bytes during openWrite.
            runCatching { dir.deleteRecursively() }
        }
    }
}

/** Reads at most [limit] bytes; throws if the entry is larger. */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        require(out.size() + read <= limit) { "Bundle manifest is too large" }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}
