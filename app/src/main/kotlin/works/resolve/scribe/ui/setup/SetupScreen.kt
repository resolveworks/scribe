package works.resolve.scribe.ui.setup

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import java.text.Collator
import java.util.Locale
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
    voiceInputSelected: Boolean?,
    models: ModelSetupState,
    onOpenImeSettings: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onOpenVoiceInputSettings: () -> Unit,
    onDownloadModel: (SpeechModel) -> Unit,
    onUseModel: (SpeechModel) -> Unit,
    modifier: Modifier = Modifier
) {
    var language by rememberSaveable { mutableStateOf<String?>(null) }
    val languages = remember(models.models) { models.models.flatMap { it.languages }.toSet() }
    val matchingModels = remember(language, models.models) {
        val selected = language
        if (selected == null) models.models else models.models.filter { selected in it.languages }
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
                .consumeWindowInsets(innerPadding),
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

                    if (voiceInputSelected != null) {
                        SetupStep(
                            headline = stringResource(R.string.setup_voice_input),
                            status = stringResource(
                                R.string.setup_voice_input_status,
                                if (voiceInputSelected) yes else no
                            ),
                            iconRes = R.drawable.mic_24,
                            done = voiceInputSelected
                        )
                    }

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
                    if (voiceInputSelected == false) {
                        OutlinedButton(
                            onClick = onOpenVoiceInputSettings,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        ) {
                            Text(stringResource(R.string.setup_voice_input))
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
                LanguageDropdown(
                    languages = languages,
                    selected = language,
                    onSelect = { language = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                )
            }
            if (models.loading || matchingModels.isEmpty()) {
                item {
                    val message = if (models.loading) {
                        R.string.setup_models_loading
                    } else {
                        R.string.setup_models_no_matches
                    }
                    Text(stringResource(message), modifier = Modifier.padding(horizontal = 16.dp))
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageDropdown(
    languages: Set<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val mandarin = stringResource(R.string.setup_language_mandarin)
    val all = stringResource(R.string.setup_languages_all)
    val options = remember(languages, locale, mandarin) {
        languages.map { tag ->
            val name = if (tag ==
                "cmn"
            ) {
                mandarin
            } else {
                Locale.forLanguageTag(tag).getDisplayLanguage(locale)
            }
            tag to name
        }.sortedWith(compareBy(Collator.getInstance(locale)) { it.second })
    }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = options.firstOrNull { it.first == selected }?.second ?: all,
            onValueChange = {},
            readOnly = true,
            enabled = options.isNotEmpty(),
            singleLine = true,
            label = { Text(stringResource(R.string.setup_language)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(
                ExposedDropdownMenuAnchorType.PrimaryNotEditable
            )
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(all) },
                onClick = {
                    onSelect(null)
                    expanded = false
                }
            )
            for ((code, name) in options) {
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = {
                        onSelect(code)
                        expanded = false
                    }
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
    val percent = progress?.percent
    val status = when {
        progress?.phase == ModelInstallPhase.DOWNLOAD -> if (percent == null) {
            stringResource(R.string.setup_model_downloading_unknown)
        } else {
            stringResource(R.string.setup_model_downloading, percent)
        }

        percent == 100 -> stringResource(R.string.setup_model_finalizing)

        percent != null -> stringResource(R.string.setup_model_unpacking, percent)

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
        headlineContent = { Text(model.name) },
        supportingContent = {
            Column {
                Text(status)
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        trailingContent = if (!models.loading && !active && operation == null) {
            {
                val enabled = models.operation == null
                if (installed) {
                    OutlinedButton(onClick = onAction, enabled = enabled) {
                        Text(stringResource(R.string.setup_use_model))
                    }
                } else {
                    IconButton(onClick = onAction, enabled = enabled) {
                        Icon(
                            painter = painterResource(R.drawable.download_24),
                            contentDescription = stringResource(
                                R.string.setup_download_model,
                                model.name
                            )
                        )
                    }
                }
            }
        } else {
            null
        }
    )
    if (progress != null) {
        val bar = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
        if (percent == null) {
            LinearProgressIndicator(modifier = bar)
        } else {
            LinearProgressIndicator(progress = { percent / 100f }, modifier = bar)
        }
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
    val active = SpeechModel(
        id = "streaming-zipformer-en",
        files = emptyList(),
        name = "Zipformer English · 20M",
        languageTags = listOf("en")
    ) { error("Preview model") }
    val unpacking = active.copy(
        id = "streaming-zipformer-ctc-zh",
        name = "Mandarin Zipformer CTC · Regular · INT8",
        languageTags = listOf("cmn")
    )
    ScribeTheme {
        SetupScreen(
            imeEnabled = true,
            micGranted = true,
            voiceInputSelected = true,
            models = ModelSetupState(
                loading = false,
                models = listOf(active, unpacking),
                installed = setOf(active),
                active = active,
                operation = ModelSetupOperation(
                    unpacking,
                    ModelInstallProgress(ModelInstallPhase.UNPACK, 40)
                )
            ),
            onOpenImeSettings = {},
            onRequestMicPermission = {},
            onOpenVoiceInputSettings = {},
            onDownloadModel = {},
            onUseModel = {}
        )
    }
}
