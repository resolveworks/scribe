package works.resolve.scribe

import android.content.Context
import androidx.annotation.MainThread
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class ModelSetupError { DOWNLOAD, SELECTION }

/** A null installProgress means selection only. */
internal data class ModelSetupOperation(
    val model: SpeechModel,
    val installProgress: ModelInstallProgress?
)

internal data class ModelSetupState(
    val loading: Boolean = true,
    val models: List<SpeechModel> = emptyList(),
    val installed: Set<SpeechModel> = emptySet(),
    val active: SpeechModel? = null,
    val operation: ModelSetupOperation? = null,
    val errors: Map<SpeechModel, ModelSetupError> = emptyMap()
)

/** Process-scoped: neither the work nor its progress belongs to an Activity instance. */
internal object ModelSetup {
    private val worker = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow(ModelSetupState())
    val state: StateFlow<ModelSetupState> = mutableState.asStateFlow()

    private var initialized = false

    @MainThread
    fun initialize(context: Context) {
        if (initialized) return
        initialized = true
        val appContext = context.applicationContext
        worker.execute { mutableState.value = readState(appContext, emptyMap()) }
    }

    @MainThread
    fun download(context: Context, model: SpeechModel) = start(context, model, download = true)

    @MainThread
    fun use(context: Context, model: SpeechModel) = start(context, model, download = false)

    @MainThread
    private fun start(context: Context, model: SpeechModel, download: Boolean) {
        val current = mutableState.value
        if (current.loading || current.operation != null || current.active == model) return
        // Reject stale callbacks after the model's availability changes.
        if (model !in current.models) return
        val installed = model in current.installed
        if (download == installed) return

        val errors = current.errors - model
        val progress = if (download) {
            ModelInstallProgress(
                ModelInstallPhase.DOWNLOAD,
                null
            )
        } else {
            null
        }
        mutableState.value = current.copy(
            operation = ModelSetupOperation(model, progress),
            errors = errors
        )
        val appContext = context.applicationContext
        worker.execute {
            val error = installOrSelect(appContext, model, download)
            val nextErrors = if (error == null) errors else errors + (model to error)
            mutableState.value = readState(appContext, nextErrors)
        }
    }

    private fun installOrSelect(
        context: Context,
        model: SpeechModel,
        download: Boolean
    ): ModelSetupError? {
        if (download) {
            try {
                SpeechModels.install(context, model) { progress ->
                    val operation = ModelSetupOperation(model, progress)
                    mutableState.value = mutableState.value.copy(operation = operation)
                }
            } catch (_: IOException) {
                return ModelSetupError.DOWNLOAD
            }
        }
        return try {
            SpeechModels.select(context, model, onlyIfNoneActive = download)
            null
        } catch (_: IOException) {
            ModelSetupError.SELECTION
        }
    }

    private fun readState(
        context: Context,
        errors: Map<SpeechModel, ModelSetupError>
    ): ModelSetupState {
        val legacyInstalled = ModelCatalog.legacyModels.filter {
            SpeechModels.isInstalled(context, it)
        }
        val installed = ModelCatalog.models.filter { SpeechModels.isInstalled(context, it) }
        return ModelSetupState(
            loading = false,
            models = ModelCatalog.models + legacyInstalled,
            installed = (installed + legacyInstalled).toSet(),
            active = SpeechModels.selectedModel(context),
            errors = errors
        )
    }
}
