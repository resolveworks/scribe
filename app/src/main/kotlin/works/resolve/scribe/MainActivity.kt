package works.resolve.scribe

import android.Manifest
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
                    models = models,
                    onOpenImeSettings = ::openImeSettings,
                    onRequestMicPermission = ::requestMicPermission,
                    onDownloadModel = { ModelSetup.download(this, it) },
                    onUseModel = { ModelSetup.use(this, it) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        imeEnabled = isImeEnabled(this)
        micGranted = isMicGranted(this)
    }

    private fun openImeSettings() {
        startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
    }

    private fun requestMicPermission() {
        if (isMicGranted(this)) return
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
            micGranted = granted || isMicGranted(this)
            if (!micGranted && micPermissionDialogSuppressed()) {
                // The dialog was suppressed and the request returned instantly
                // denied; the only path forward is the system settings page.
                openAppPermissionSettings()
            }
        }

    companion object {
        private const val KEY_MIC_ASKED = "mic_asked_before"

        fun isImeEnabled(context: Context): Boolean =
            context.getSystemService(InputMethodManager::class.java)
                ?.enabledInputMethodList
                ?.any { it.packageName == context.packageName } == true

        fun isMicGranted(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
    }
}
