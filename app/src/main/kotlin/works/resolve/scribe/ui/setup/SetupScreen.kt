package works.resolve.scribe.ui.setup

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                // Scaffold supplies the edge-to-edge insets (target 37) and the
                // top-bar height.
                .padding(innerPadding)
                // Stay usable on short/landscape displays.
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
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
                    stringResource(
                        if (imeEnabled) R.string.setup_status_yes else R.string.setup_status_no
                    )
                ),
                iconRes = R.drawable.keyboard_24,
                done = imeEnabled
            )

            SetupStep(
                headline = stringResource(R.string.setup_grant_mic),
                status = stringResource(
                    R.string.setup_permission_status,
                    stringResource(
                        if (micGranted) R.string.setup_status_yes else R.string.setup_status_no
                    )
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

            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.setup_models_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            for (model in SpeechModel.entries) {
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
    val progress = operation?.downloadPercent
    val actionLabel = if (installed) R.string.setup_use_model else R.string.setup_download_model
    val status = when {
        models.loading -> stringResource(R.string.setup_models_loading)
        progress != null -> stringResource(R.string.setup_model_downloading, progress)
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
    ListItem(
        headlineContent = { Text(stringResource(model.nameRes)) },
        supportingContent = {
            Column {
                Text(stringResource(R.string.setup_model_size, model.sizeMb))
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
            progress = { progress / 100f },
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
    ScribeTheme {
        SetupScreen(
            imeEnabled = true,
            micGranted = true,
            models = ModelSetupState(
                loading = false,
                installed = setOf(SpeechModel.ZIPFORMER_20M),
                active = SpeechModel.ZIPFORMER_20M,
                operation = ModelSetupOperation(SpeechModel.ZIPFORMER2, 40)
            ),
            onOpenImeSettings = {},
            onRequestMicPermission = {},
            onDownloadModel = {},
            onUseModel = {}
        )
    }
}
