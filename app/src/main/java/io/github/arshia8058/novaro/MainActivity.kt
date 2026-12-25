package io.github.arshia8058.novaro

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.arshia8058.novaro.data.SettingsStore
import io.github.arshia8058.novaro.platform.MediaRepository
import io.github.arshia8058.novaro.platform.PickedFile
import io.github.arshia8058.novaro.platform.TransferManager
import io.github.arshia8058.novaro.ui.NovaroApp
import io.github.arshia8058.novaro.ui.ShareIntake
import java.util.Locale

class NovaroApp : Application() {
    override fun onCreate() {
        super.onCreate()
        TransferManager.init(this)
    }
}

class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(applyLanguage(newBase))
    }

    private fun applyLanguage(base: Context): Context {
        val language = runCatching { SettingsStore(base).load().language }.getOrDefault("system")
        if (language == "system") return base
        val locale = Locale.forLanguageTag(language)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShareIntent(intent)
        setContent { NovaroApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        // Recreate so the share intake is consumed by the UI.
        if (ShareIntake.pending?.isNotEmpty() == true) recreate()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(streamExtra(intent))
            Intent.ACTION_SEND_MULTIPLE -> streamListExtra(intent)
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        val picked = uris.mapNotNull { uri ->
            runCatching { MediaRepository.describeUri(this, uri) }.getOrNull()?.let { item ->
                PickedFile(
                    name = item.name,
                    sizeBytes = item.sizeBytes,
                    mimeType = item.mimeType,
                    uri = uri,
                )
            }
        }
        if (picked.isNotEmpty()) ShareIntake.pending = picked
    }

    private fun streamExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }

    private fun streamListExtra(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        }
}
