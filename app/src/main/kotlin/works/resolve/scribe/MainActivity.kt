package works.resolve.scribe

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import works.resolve.scribe.ui.setup.SetupScreen
import works.resolve.scribe.ui.theme.ScribeTheme

class MainActivity : ComponentActivity() {

    private var imeEnabled by mutableStateOf(false)
    private var micGranted by mutableStateOf(false)

    // Null when we cannot offer the voice input setup step on this device.
    private var voiceInputSelected by mutableStateOf<Boolean?>(null)

    /**
     * Whether the mic permission has been requested from this install at
     * least once. Disambiguates `shouldShowRequestPermissionRationale`:
     * false means "never asked" before the first request and "permanently
     * denied" (Android suppressed the dialog after repeated denials) after.
     */
    private val askedMicBefore: Boolean
        get() = getSharedPreferences("setup", Context.MODE_PRIVATE)
            .getBoolean(KEY_MIC_ASKED, false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ModelSetup.initialize(this)

        setContent {
            val models by ModelSetup.state.collectAsStateWithLifecycle()
            ScribeTheme {
                SetupScreen(
                    imeEnabled = imeEnabled,
                    micGranted = micGranted,
                    voiceInputSelected = voiceInputSelected,
                    models = models,
                    onOpenImeSettings = ::openImeSettings,
                    onRequestMicPermission = ::requestMicPermission,
                    onOpenVoiceInputSettings = ::openVoiceInputSettings,
                    onDownloadModel = { ModelSetup.download(this, it) },
                    onUseModel = { ModelSetup.use(this, it) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        imeEnabled = isImeEnabled(this)
        micGranted = hasMicPermission()
        voiceInputSelected = readVoiceInputSelection()
    }

    private fun readVoiceInputSelection(): Boolean? {
        if (voiceInputSettingsIntent() == null) return null
        val selected = try {
            Settings.Secure.getString(contentResolver, VOICE_RECOGNITION_SERVICE)
        } catch (_: SecurityException) {
            // Some Android builds may not expose this setting to third-party apps.
            return null
        }
        return selected?.let(ComponentName::unflattenFromString) ==
            ComponentName(this, ScribeRecognitionService::class.java)
    }

    private fun openImeSettings() {
        startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
    }

    private fun voiceInputSettingsIntent(): Intent? {
        // AOSP Settings only shows the voice input picker when this feature is present.
        if (!packageManager.hasSystemFeature(FEATURE_VOICE_RECOGNIZERS)) return null
        val intent = Intent(ACTION_LANGUAGE_SETTINGS)
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        // Only offer the shortcut when it leads to a single system Settings activity.
        val activity = packageManager.queryIntentActivities(
            intent,
            PackageManager.ResolveInfoFlags.of(flags.toLong())
        ).singleOrNull()?.activityInfo?.takeIf { it.exported } ?: return null
        return intent.setClassName(activity.packageName, activity.name)
    }

    private fun openVoiceInputSettings() {
        val intent = voiceInputSettingsIntent()
        if (intent == null) {
            voiceInputSelected = null
            return
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            voiceInputSelected = null
        } catch (_: SecurityException) {
            voiceInputSelected = null
        }
    }

    private fun requestMicPermission() {
        if (hasMicPermission()) return
        if (micPermissionDialogSuppressed()) {
            // Permanently denied: the system will never show the dialog
            // again, so route to this app's page in system settings, where
            // the user can re-enable the microphone.
            openAppPermissionSettings()
            return
        }
        getSharedPreferences("setup", Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MIC_ASKED, true)
            .apply()
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    /**
     * True once Android has fixed (permanently denied) the permission: we
     * have asked before, the user has not granted, and the platform will no
     * longer show a rationale-capable dialog.
     */
    private fun micPermissionDialogSuppressed(): Boolean = askedMicBefore &&
        !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)

    private fun openAppPermissionSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
    }

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            micGranted = granted || hasMicPermission()
            if (!micGranted && micPermissionDialogSuppressed()) {
                // The dialog was suppressed and the request returned instantly
                // denied; the only path forward is the system settings page.
                openAppPermissionSettings()
            }
        }

    companion object {
        private const val KEY_MIC_ASKED = "mic_asked_before"

        // The Settings app's Languages page (not the locale picker). These names are not in the SDK.
        private const val ACTION_LANGUAGE_SETTINGS = "android.settings.LANGUAGE_SETTINGS"
        private const val FEATURE_VOICE_RECOGNIZERS = "android.software.voice_recognizers"
        private const val VOICE_RECOGNITION_SERVICE = "voice_recognition_service"

        fun isImeEnabled(context: Context): Boolean =
            context.getSystemService(InputMethodManager::class.java)
                ?.enabledInputMethodList
                ?.any { it.packageName == context.packageName } == true
    }
}

internal fun Context.hasMicPermission(): Boolean =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
