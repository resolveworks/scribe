package works.resolve.scribe.ui.setup

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import works.resolve.scribe.GeneratedSherpaCatalog
import works.resolve.scribe.ModelInstallPhase
import works.resolve.scribe.ModelInstallProgress
import works.resolve.scribe.ModelSetupError
import works.resolve.scribe.ModelSetupOperation
import works.resolve.scribe.ModelSetupState
import works.resolve.scribe.R
import works.resolve.scribe.SpeechModel
import works.resolve.scribe.ui.theme.ScribeTheme

// TopAppBar is @ExperimentalMaterial3Api in stable 1.4.0; stable from 1.5.0-alpha23.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SetupScreen(
    imeEnabled: Boolean,
    micGranted: Boolean,
    models: ModelSetupState,
    onOpenImeSettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onDownloadModel: (SpeechModel) -> Unit,
    onUseModel: (SpeechModel) -> Unit,
    modifier: Modifier = Modifier
) {
    var query by rememberSaveable { mutableStateOf("") }
    val matchingModels = remember(query) {
        val search = query.trim()
        GeneratedSherpaCatalog.models.filter { model ->
            model.id.contains(search, ignoreCase = true) ||
                model.languages?.contains(search, ignoreCase = true) == true
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.setup_title),
                        maxLines = 1
                    )
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                val yes = stringResource(R.string.setup_status_yes)
                val no = stringResource(R.string.setup_status_no)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.setup_body),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    SetupStep(
                        headline = stringResource(R.string.setup_enable_ime),
                        status = stringResource(
                            R.string.setup_ime_status,
                            if (imeEnabled) yes else no
                        ),
                        iconRes = R.drawable.keyboard_24,
                        done = imeEnabled
                    )

                    SetupStep(
                        headline = stringResource(R.string.setup_grant_mic),
                        status = stringResource(
                            R.string.setup_permission_status,
                            if (micGranted) yes else no
                        ),
                        iconRes = R.drawable.mic_24,
                        done = micGranted
                    )

                    if (!imeEnabled) {
                        Button(
                            onClick = onOpenImeSettings,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                        ) {
                            Text(stringResource(R.string.setup_enable_ime))
                        }
                    }
                    if (!micGranted) {
                        Button(
                            onClick = onRequestMicPermission,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                        ) {
                            Text(stringResource(R.string.setup_grant_mic))
                        }
                    }
                }
            }
            item {
                Text(
                    text = stringResource(R.string.setup_models_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp)
                )
            }
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(stringResource(R.string.setup_models_search)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                )
            }
            if (matchingModels.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.setup_models_no_matches),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }
            items(matchingModels, key = { it.id }) { model ->
                val installed = model in models.installed
                ModelRow(
                    model = model,
                    models = models,
                    onAction = { if (installed) onUseModel(model) else onDownloadModel(model) }
                )
            }
        }
    }
}

@Composable
private fun ModelRow(model: SpeechModel, models: ModelSetupState, onAction: () -> Unit) {
    val installed = model in models.installed
    val active = models.active == model
    val operation = models.operation?.takeIf { it.model == model }
    val progress = operation?.installProgress
    val actionLabel = if (installed) R.string.setup_use_model else R.string.setup_download_model
    val status = when {
        models.loading -> stringResource(R.string.setup_models_loading)

        progress?.phase == ModelInstallPhase.DOWNLOAD ->
            stringResource(R.string.setup_model_downloading, progress.percent)

        progress?.percent == 100 -> stringResource(R.string.setup_model_finalizing)

        progress != null -> stringResource(R.string.setup_model_unpacking, progress.percent)

        operation != null -> stringResource(R.string.setup_model_activating)

        active -> stringResource(R.string.setup_model_active)

        installed -> stringResource(R.string.setup_model_downloaded)

        else -> stringResource(R.string.setup_model_not_downloaded)
    }
    val error = when (models.errors[model]) {
        ModelSetupError.DOWNLOAD -> stringResource(R.string.setup_download_failed)
        ModelSetupError.SELECTION -> stringResource(R.string.setup_use_model_failed)
        null -> null
    }
    val type = stringResource(
        if (model.streaming) R.string.setup_model_streaming else R.string.setup_model_offline
    )
    val sizeMb = (model.sizeBytes + model.extras.sumOf { it.sizeBytes } + 500_000) / 1_000_000
    ListItem(
        headlineContent = { Text(model.id.removePrefix("sherpa-onnx-")) },
        supportingContent = {
            Column {
                Text(type)
                model.languages?.takeIf { it.isNotBlank() }?.let { Text(it) }
                Text(stringResource(R.string.setup_model_size, sizeMb))
                Text(status)
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        trailingContent = if (!models.loading && !active && operation == null) {
            {
                OutlinedButton(onClick = onAction, enabled = models.operation == null) {
                    Text(stringResource(actionLabel))
                }
            }
        } else {
            null
        }
    )
    if (progress != null) {
        LinearProgressIndicator(
            progress = { progress.percent / 100f },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        )
    }
}

@Composable
private fun SetupStep(headline: String, status: String, @DrawableRes iconRes: Int, done: Boolean) {
    ListItem(
        headlineContent = { Text(headline) },
        supportingContent = { Text(status) },
        leadingContent = {
            Icon(
                painter = painterResource(iconRes),
                // Decorative: the row text carries the meaning.
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = if (done) {
            {
                Icon(
                    painter = painterResource(R.drawable.check_24),
                    // Status is already stated by the supporting text.
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        } else {
            null
        }
    )
}

@Preview(showBackground = true)
@Composable
private fun SetupScreenPreview() {
    val active = GeneratedSherpaCatalog.models.firstOrNull()
    val unpacking = GeneratedSherpaCatalog.models.getOrNull(1)
    ScribeTheme {
        SetupScreen(
            imeEnabled = true,
            micGranted = true,
            models = ModelSetupState(
                loading = false,
                installed = setOfNotNull(active),
                active = active,
                operation = unpacking?.let {
                    ModelSetupOperation(it, ModelInstallProgress(ModelInstallPhase.UNPACK, 40))
                }
            ),
            onOpenImeSettings = {},
            onRequestMicPermission = {},
            onDownloadModel = {},
            onUseModel = {}
        )
    }
}
