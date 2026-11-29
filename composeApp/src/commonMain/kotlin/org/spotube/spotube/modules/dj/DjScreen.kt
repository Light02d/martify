/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.spotube.spotube.modules.dj

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.composeunstyled.Text
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.composables.MillenniumSegmentedButton
import org.spotube.millennium.composables.MillenniumSegmentedButtonDefaults
import org.spotube.millennium.composables.MillenniumSegmentedButtonRow
import org.spotube.millennium.composables.MillenniumSeparator
import org.spotube.millennium.composables.MillenniumSlider
import org.spotube.millennium.composables.MillenniumSwitch
import org.spotube.millennium.composables.MillenniumTextField
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.audioplayer.QueueEntry
import org.spotube.spotube.core.dj.DjSessionState
import org.spotube.spotube.core.dj.DjSet
import org.spotube.spotube.core.dj.DjSetKind
import org.spotube.spotube.core.dj.DjVoice
import org.spotube.spotube.core.dj.DjVoiceQuality
import org.spotube.spotube.core.dj.DjVoicePackState
import org.spotube.millennium.composables.MillenniumProgress
import androidx.compose.foundation.layout.height
import org.spotube.spotube.core.dj.rememberDjVoiceInput
import org.spotube.spotube.core.ui.component.ApplicationMainBar
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appBackground
import org.spotube.spotube.core.ui.theming.appPanelBrush
import org.spotube.spotube.modules.settings.DjCommentaryLevel
import org.spotube.spotube.modules.settings.DjPersona
import org.spotube.spotube.modules.settings.UserSettings
import org.spotube.spotube.modules.shell.LocalAppShellBottomInset
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMagic
import org.spotube.spotube.resources.iconsax.IconsaxSetting2
import org.spotube.spotube.resources.iconsax.IconsaxSound
import spotube.composeapp.generated.resources.*

@Composable
fun DjScreen() {
    val viewModel = koinViewModel<DjViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val voices by viewModel.voices.collectAsStateWithLifecycle()
    val speechAvailable by viewModel.speechAvailable.collectAsStateWithLifecycle()
    val shellBottomInset = LocalAppShellBottomInset.current
    val navigationCommands = koinInject<NavigationCommands>()
    val listen = rememberDjVoiceInput(onResult = viewModel::sendVoiceRequest)

    Column(Modifier.fillMaxSize().appBackground()) {
        ApplicationMainBar(
            title = { Text(stringResource(Res.string.dj_screen_title)) },
            actions = {
                MillenniumIconButton(onClick = { navigationCommands.navigateTo(Routes.DjSettings) }, style = MillenniumIconButtonStyle.Quiet) {
                    AppIcon(imageVector = Iconsax.IconsaxSetting2, contentDescription = stringResource(Res.string.dj_settings_title))
                }
            }
        )
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 20.dp, bottom = shellBottomInset + 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (val session = state.session) {
                    DjSessionState.Idle -> IdlePanel(state.historyTrackCount, onStart = viewModel::start)
                    is DjSessionState.Starting -> StartingPanel(session.message)
                    is DjSessionState.Failed -> DjPanel {
                        Text(session.message, color = AppTheme.colors.error, style = AppTheme.typography.bodyMedium)
                        MillenniumButton(onClick = viewModel::dismissError, style = MillenniumButtonStyle.Secondary) {
                            Text(stringResource(Res.string.dj_dismiss))
                        }
                    }
                    is DjSessionState.Live -> LivePanel(
                        session = session,
                        nowPlaying = state.nowPlaying,
                        onSwitch = viewModel::switchItUp,
                        onStop = viewModel::stop,
                        onClearNotice = viewModel::clearNotice,
                    )
                }

                RequestPanel(
                    viewModel = viewModel,
                    busy = (state.session as? DjSessionState.Live)?.busy == true || state.session is DjSessionState.Starting,
                    onListen = listen,
                )

                if (!speechAvailable) {
                    DjPanel {
                        Text(
                            stringResource(Res.string.dj_no_speech_engine),
                            style = AppTheme.typography.bodySmall,
                            color = AppTheme.colors.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

/** DJ settings as their own full page, opened from the gear on the DJ screen. */
@Composable
fun DjSettingsScreen() {
    val viewModel = koinViewModel<DjViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val voices by viewModel.visibleVoices.collectAsStateWithLifecycle()
    val showAllLanguages by viewModel.showAllLanguages.collectAsStateWithLifecycle()
    val michael by viewModel.michael.collectAsStateWithLifecycle()
    val shellBottomInset = LocalAppShellBottomInset.current

    Column(Modifier.fillMaxSize().appBackground()) {
        ApplicationMainBar(title = { Text(stringResource(Res.string.dj_settings_title)) })
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 20.dp, bottom = shellBottomInset + 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                SettingsPanel(
                    settings = state.settings,
                    voices = voices,
                    showAllLanguages = showAllLanguages,
                    michael = michael,
                    historyCount = state.historyTrackCount,
                    viewModel = viewModel,
                )
            }
        }
    }
}

@Composable
private fun DjPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().millenniumSurface(
            background = appPanelBrush(),
            shape = RoundedCornerShape(10.dp),
            borderColor = MillenniumTheme.colors.border,
            borderWidth = 1.dp,
            innerGlowColor = MillenniumTheme.colors.highlight.copy(alpha = 0.25f)
        ).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content
    )
}

@Composable
private fun IdlePanel(historyCount: Int, onStart: () -> Unit) {
    DjPanel {
        Equalizer(active = false, modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp))
        Text(
            stringResource(Res.string.dj_idle_title),
            style = AppTheme.typography.headlineSmall,
            color = AppTheme.colors.onSurface
        )
        Text(
            stringResource(Res.string.dj_idle_body),
            style = AppTheme.typography.bodyMedium,
            color = AppTheme.colors.onSurfaceVariant
        )
        Text(
            if (historyCount > 0) stringResource(Res.string.dj_idle_history, historyCount)
            else stringResource(Res.string.dj_idle_no_history),
            style = AppTheme.typography.bodySmall,
            color = AppTheme.colors.onSurfaceVariant
        )
        MillenniumButton(onClick = onStart, modifier = Modifier.fillMaxWidth()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(imageVector = Iconsax.IconsaxSound, contentDescription = null)
                Text(stringResource(Res.string.dj_start))
            }
        }
    }
}

@Composable
private fun StartingPanel(message: String?) {
    DjPanel {
        Equalizer(active = true, modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp))
        Text(
            message ?: stringResource(Res.string.dj_starting),
            style = AppTheme.typography.bodyMedium,
            color = AppTheme.colors.onSurfaceVariant
        )
    }
}

@Composable
private fun LivePanel(
    session: DjSessionState.Live,
    nowPlaying: QueueEntry.StreamingTrack?,
    onSwitch: () -> Unit,
    onStop: () -> Unit,
    onClearNotice: () -> Unit,
) {
    DjPanel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    setKindLabel(session.currentSet.kind).uppercase(),
                    style = AppTheme.typography.labelSmall,
                    color = AppTheme.colors.primary
                )
                Text(
                    session.currentSet.title,
                    style = AppTheme.typography.headlineSmall,
                    color = AppTheme.colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Equalizer(active = session.speaking, modifier = Modifier.size(width = 72.dp, height = 40.dp))
        }

        nowPlaying?.let { entry ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AsyncImage(
                    model = entry.artworkModel,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)).background(MillenniumTheme.colors.raised)
                )
                Column(Modifier.weight(1f)) {
                    Text(entry.track.title, style = AppTheme.typography.bodyLarge, color = AppTheme.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        entry.track.artists.joinToString(", ") { it.name },
                        style = AppTheme.typography.bodySmall,
                        color = AppTheme.colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        session.lines.lastOrNull()?.let { line ->
            Text(
                "“${line.text}”",
                style = AppTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = AppTheme.colors.onSurface
            )
        }

        session.notice?.let { notice ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(notice, style = AppTheme.typography.bodySmall, color = AppTheme.colors.error, modifier = Modifier.weight(1f))
                MillenniumButton(onClick = onClearNotice, style = MillenniumButtonStyle.Secondary) { Text(stringResource(Res.string.dj_dismiss)) }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MillenniumButton(onClick = onSwitch, loading = session.busy, enabled = !session.busy, modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(imageVector = Iconsax.IconsaxMagic, contentDescription = null)
                    Text(stringResource(Res.string.dj_switch_it_up))
                }
            }
            MillenniumButton(onClick = onStop, style = MillenniumButtonStyle.Secondary) {
                Text(stringResource(Res.string.dj_stop))
            }
        }

        SetTrackList(session.currentSet, nowPlayingId = nowPlaying?.track?.id)
        session.upcomingSet?.let { next ->
            MillenniumSeparator()
            Text(
                stringResource(Res.string.dj_up_next, next.title),
                style = AppTheme.typography.labelMedium,
                color = AppTheme.colors.onSurfaceVariant
            )
        }

        if (session.lines.size > 1) {
            MillenniumSeparator()
            Text(stringResource(Res.string.dj_transcript), style = AppTheme.typography.labelMedium, color = AppTheme.colors.onSurfaceVariant)
            session.lines.dropLast(1).takeLast(5).reversed().forEach { line ->
                Text(line.text, style = AppTheme.typography.bodySmall, color = AppTheme.colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SetTrackList(set: DjSet, nowPlayingId: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        set.tracks.forEachIndexed { index, track ->
            val playing = track.id == nowPlayingId
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "${index + 1}",
                    style = AppTheme.typography.labelMedium,
                    color = if (playing) AppTheme.colors.primary else AppTheme.colors.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 18.dp)
                )
                Text(
                    "${track.title} · ${track.artists.firstOrNull()?.name.orEmpty()}",
                    style = AppTheme.typography.bodySmall,
                    color = if (playing) AppTheme.colors.primary else AppTheme.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun RequestPanel(viewModel: DjViewModel, busy: Boolean, onListen: (() -> Unit)?) {
    DjPanel {
        Text(stringResource(Res.string.dj_request_title), style = AppTheme.typography.titleMedium, color = AppTheme.colors.onSurface)
        MillenniumTextField(
            state = viewModel.requestInput,
            placeholder = stringResource(Res.string.dj_request_placeholder),
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MillenniumButton(onClick = viewModel::sendRequest, enabled = !busy, loading = busy, modifier = Modifier.weight(1f)) {
                Text(stringResource(Res.string.dj_request_send))
            }
            if (onListen != null) {
                MillenniumButton(onClick = onListen, enabled = !busy, style = MillenniumButtonStyle.Secondary) {
                    Text(stringResource(Res.string.dj_request_voice))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(Res.string.dj_chip_chill, Res.string.dj_chip_throwback, Res.string.dj_chip_new, Res.string.dj_chip_energy).forEach { chip ->
                val label = stringResource(chip)
                MillenniumButton(
                    onClick = { viewModel.sendVoiceRequest(label) },
                    enabled = !busy,
                    style = MillenniumButtonStyle.Secondary
                ) { Text(label, style = AppTheme.typography.labelSmall, maxLines = 1) }
            }
        }
        Text(stringResource(Res.string.dj_request_hint), style = AppTheme.typography.bodySmall, color = AppTheme.colors.onSurfaceVariant)
    }
}

@Composable
private fun SettingsPanel(
    settings: UserSettings,
    voices: List<DjVoice>,
    showAllLanguages: Boolean,
    michael: DjVoicePackState,
    historyCount: Int,
    viewModel: DjViewModel,
) {
    DjPanel {
        // Voice first and always open: it's the setting people come here for.
        Text(stringResource(Res.string.dj_settings_voice), style = AppTheme.typography.labelMedium, color = AppTheme.colors.onSurfaceVariant)
        if (michael !is DjVoicePackState.Unsupported) {
            MichaelCard(
                state = michael,
                selected = settings.djVoiceId == viewModel.michaelVoiceId,
                sizeMb = viewModel.michaelSizeMb,
                onInstall = viewModel::installMichael,
                onCancel = viewModel::cancelMichael,
                onUse = viewModel::useMichael,
                onRemove = viewModel::removeMichael,
            )
        }
        if (voices.none { it.quality > DjVoiceQuality.STANDARD }) {
            Text(stringResource(Res.string.dj_voice_download_hint), style = AppTheme.typography.bodySmall, color = AppTheme.colors.onSurfaceVariant)
        }
        Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
            VoiceRow(stringResource(Res.string.dj_voice_default), selected = settings.djVoiceId.isBlank()) { viewModel.setVoice("") }
            voices.forEach { voice ->
                VoiceRow(voice.labelWithQuality(), selected = settings.djVoiceId == voice.id) { viewModel.setVoice(voice.id) }
            }
        }
        MillenniumSwitch(
            checked = showAllLanguages,
            onCheckedChange = viewModel::setShowAllLanguages,
            label = stringResource(Res.string.dj_voice_show_all)
        )
        MillenniumButton(onClick = viewModel::previewVoice, style = MillenniumButtonStyle.Secondary) {
            Text(stringResource(Res.string.dj_voice_preview))
        }
        MillenniumSeparator()

        Text(stringResource(Res.string.dj_settings_commentary), style = AppTheme.typography.labelMedium, color = AppTheme.colors.onSurfaceVariant)
        val levels = DjCommentaryLevel.entries
        MillenniumSegmentedButtonRow(Modifier.fillMaxWidth()) {
            levels.forEachIndexed { i, level ->
                MillenniumSegmentedButton(
                    selected = settings.djCommentary == level,
                    onClick = { viewModel.setCommentary(level) },
                    shape = MillenniumSegmentedButtonDefaults.itemShape(i, levels.size)
                ) {
                    Text(stringResource(when (level) {
                        DjCommentaryLevel.FULL -> Res.string.dj_commentary_full
                        DjCommentaryLevel.BRIEF -> Res.string.dj_commentary_brief
                        DjCommentaryLevel.OFF -> Res.string.dj_commentary_off
                    }))
                }
            }
        }

        Text(stringResource(Res.string.dj_settings_persona), style = AppTheme.typography.labelMedium, color = AppTheme.colors.onSurfaceVariant)
        val personas = DjPersona.entries
        MillenniumSegmentedButtonRow(Modifier.fillMaxWidth()) {
            personas.forEachIndexed { i, persona ->
                MillenniumSegmentedButton(
                    selected = settings.djPersona == persona,
                    onClick = { viewModel.setPersona(persona) },
                    shape = MillenniumSegmentedButtonDefaults.itemShape(i, personas.size)
                ) {
                    Text(stringResource(when (persona) {
                        DjPersona.HYPE -> Res.string.dj_persona_hype
                        DjPersona.CHILL -> Res.string.dj_persona_chill
                        DjPersona.STORYTELLER -> Res.string.dj_persona_story
                    }))
                }
            }
        }

        Text(
            stringResource(Res.string.dj_settings_rate, settings.djSpeechRate.toString()),
            style = AppTheme.typography.bodyMedium,
            color = AppTheme.colors.onSurface
        )
        MillenniumSlider(
            value = settings.djSpeechRate,
            onValueChange = viewModel::setSpeechRate,
            label = stringResource(Res.string.dj_settings_rate, settings.djSpeechRate.toString()),
            valueRange = 0.5f..2f,
            steps = 14,
            modifier = Modifier.fillMaxWidth()
        )
        MillenniumSwitch(
            checked = settings.djDuckMusic,
            onCheckedChange = viewModel::setDuckMusic,
            label = stringResource(Res.string.dj_settings_duck)
        )

        MillenniumSeparator()
        LlmSettings(settings, viewModel)

        MillenniumSeparator()
        Text(
            stringResource(Res.string.dj_settings_history, historyCount),
            style = AppTheme.typography.bodySmall,
            color = AppTheme.colors.onSurfaceVariant
        )
        MillenniumButton(onClick = viewModel::clearHistory, style = MillenniumButtonStyle.Secondary) {
            Text(stringResource(Res.string.dj_settings_clear_history))
        }
    }
}

@Composable
private fun LlmSettings(settings: UserSettings, viewModel: DjViewModel) {
    val endpoint = rememberTextFieldState(settings.djLlmEndpoint)
    val apiKey = rememberTextFieldState(settings.djLlmApiKey)
    val model = rememberTextFieldState(settings.djLlmModel)
    Text(stringResource(Res.string.dj_llm_title), style = AppTheme.typography.bodyMedium, color = AppTheme.colors.onSurface)
    Text(stringResource(Res.string.dj_llm_body), style = AppTheme.typography.bodySmall, color = AppTheme.colors.onSurfaceVariant)
    MillenniumTextField(state = endpoint, label = stringResource(Res.string.dj_llm_endpoint), placeholder = "http://localhost:11434/v1", modifier = Modifier.fillMaxWidth())
    MillenniumTextField(state = model, label = stringResource(Res.string.dj_llm_model), placeholder = "llama3.2", modifier = Modifier.fillMaxWidth())
    MillenniumTextField(state = apiKey, label = stringResource(Res.string.dj_llm_key), modifier = Modifier.fillMaxWidth())
    MillenniumButton(
        onClick = { viewModel.setLlm(endpoint.text.toString(), apiKey.text.toString(), model.text.toString()) },
        style = MillenniumButtonStyle.Secondary
    ) { Text(stringResource(Res.string.dj_llm_save)) }
}

/** Michael (Kokoro): install with progress, then choose, preview through the button below, or remove. */
@Composable
private fun MichaelCard(
    state: DjVoicePackState,
    selected: Boolean,
    sizeMb: Int,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onUse: () -> Unit,
    onRemove: () -> Unit,
) {
    val accent = MillenniumTheme.colors.accent
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = if (selected) 0.22f else 0.10f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            stringResource(Res.string.dj_michael_title),
            style = AppTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = AppTheme.colors.onSurface
        )
        Text(stringResource(Res.string.dj_michael_subtitle), style = AppTheme.typography.bodySmall, color = AppTheme.colors.onSurfaceVariant)
        when (state) {
            DjVoicePackState.NotInstalled, DjVoicePackState.Unsupported -> MillenniumButton(onClick = onInstall) {
                Text(stringResource(Res.string.dj_michael_install, sizeMb))
            }
            is DjVoicePackState.Downloading -> {
                MillenniumProgress(progress = state.progress, modifier = Modifier.fillMaxWidth().height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(
                            Res.string.dj_michael_downloading,
                            (state.downloadedBytes / 1_000_000).toInt(),
                            (state.totalBytes / 1_000_000).toInt()
                        ),
                        style = AppTheme.typography.bodySmall,
                        color = AppTheme.colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    MillenniumButton(onClick = onCancel, style = MillenniumButtonStyle.Secondary) {
                        Text(stringResource(Res.string.dj_michael_cancel))
                    }
                }
            }
            is DjVoicePackState.Failed -> {
                Text(stringResource(Res.string.dj_michael_failed), style = AppTheme.typography.bodySmall, color = AppTheme.colors.error)
                MillenniumButton(onClick = onInstall) { Text(stringResource(Res.string.dj_michael_retry)) }
            }
            DjVoicePackState.Installed -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected) {
                    Text(
                        stringResource(Res.string.dj_michael_in_use),
                        style = AppTheme.typography.labelLarge,
                        color = AppTheme.colors.primary,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    MillenniumButton(onClick = onUse, modifier = Modifier.weight(1f)) {
                        Text(stringResource(Res.string.dj_michael_use))
                    }
                }
                MillenniumButton(onClick = onRemove, style = MillenniumButtonStyle.Secondary) {
                    Text(stringResource(Res.string.dj_michael_remove))
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
            .background(if (selected) MillenniumTheme.colors.accent.copy(alpha = 0.18f) else MillenniumTheme.colors.raised.copy(alpha = 0f))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(label, style = AppTheme.typography.bodySmall, color = AppTheme.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun DjVoice.label() = if (language.isNullOrBlank() || name.contains(language)) name else "$name ($language)"

@Composable
private fun DjVoice.labelWithQuality(): String = when (quality) {
    DjVoiceQuality.PREMIUM -> stringResource(Res.string.dj_voice_quality_premium, label())
    DjVoiceQuality.ENHANCED -> stringResource(Res.string.dj_voice_quality_enhanced, label())
    DjVoiceQuality.STANDARD -> label()
}

@Composable
private fun setKindLabel(kind: DjSetKind): String = stringResource(
    when (kind) {
        DjSetKind.HEAVY_ROTATION -> Res.string.dj_kind_heavy
        DjSetKind.THROWBACK -> Res.string.dj_kind_throwback
        DjSetKind.FRESH_FINDS -> Res.string.dj_kind_fresh
        DjSetKind.ARTIST_SPOTLIGHT -> Res.string.dj_kind_spotlight
        DjSetKind.FROM_YOUR_LIBRARY -> Res.string.dj_kind_library
        DjSetKind.REQUEST -> Res.string.dj_kind_request
        DjSetKind.WARM_UP -> Res.string.dj_kind_warmup
        DjSetKind.NEW_RELEASES -> Res.string.dj_kind_new_releases
        DjSetKind.BECAUSE_YOU_LIKE -> Res.string.dj_kind_because
        DjSetKind.GENRE_DIVE -> Res.string.dj_kind_genre
        DjSetKind.DECADE_REWIND -> Res.string.dj_kind_decade
        DjSetKind.TIME_OF_DAY -> Res.string.dj_kind_time
    }
)

/** Bars that bounce while the DJ talks (or while it's thinking), drawn in the theme's accent. */
@Composable
private fun Equalizer(active: Boolean, modifier: Modifier) {
    val colors = MillenniumTheme.colors
    val transition = rememberInfiniteTransition()
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse)
    )
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val bars = 9
            val gap = size.width / (bars * 2f)
            for (i in 0 until bars) {
                val wave = if (active) {
                    val p = (phase + i * 0.37f) % 1f
                    0.25f + 0.75f * kotlin.math.abs(kotlin.math.sin(p * kotlin.math.PI.toFloat() * 2f))
                } else 0.2f + 0.08f * (i % 3)
                val h = size.height * wave
                val x = gap / 2 + i * gap * 2
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(colors.accent, colors.accent.copy(alpha = 0.4f))),
                    topLeft = Offset(x, size.height - h),
                    size = androidx.compose.ui.geometry.Size(gap, h),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(gap / 2, gap / 2)
                )
            }
        }
    }
}
