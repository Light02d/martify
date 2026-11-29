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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.composeunstyled.Text
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.composables.MillenniumButtonStyle
import org.spotube.millennium.composables.MillenniumIconButton
import org.spotube.millennium.composables.MillenniumIconButtonStyle
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.millennium.theme.millenniumSurface
import org.spotube.spotube.core.dj.DjService
import org.spotube.spotube.core.dj.DjSessionState
import org.spotube.spotube.core.navigation.NavigationCommands
import org.spotube.spotube.core.navigation.Routes
import org.spotube.spotube.core.ui.theming.AppIcon
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.core.ui.theming.appPanelBrush
import org.spotube.spotube.resources.iconsax.Iconsax
import org.spotube.spotube.resources.iconsax.IconsaxMagic
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.dj_home_card_body
import spotube.composeapp.generated.resources.dj_home_card_live
import spotube.composeapp.generated.resources.dj_home_card_open
import spotube.composeapp.generated.resources.dj_home_card_start
import spotube.composeapp.generated.resources.dj_player_label
import spotube.composeapp.generated.resources.dj_screen_title
import spotube.composeapp.generated.resources.dj_switch_it_up

/** What the player and Home need to know about the DJ, already computed for rendering. */
data class DjQuickUiState(
    val live: Boolean = false,
    val starting: Boolean = false,
    val setTitle: String? = null,
    val lastLine: String? = null,
    val speaking: Boolean = false,
    val busy: Boolean = false,
)

/** Drives the DJ controls outside the DJ screen: the player strip, the mini-player button and the Home card. */
class DjQuickControlsViewModel(private val djService: DjService) : ViewModel() {
    val uiState: StateFlow<DjQuickUiState> = djService.state.map { state ->
        when (state) {
            is DjSessionState.Live -> DjQuickUiState(
                live = true,
                setTitle = state.currentSet.title,
                lastLine = state.lines.lastOrNull()?.text,
                speaking = state.speaking,
                busy = state.busy,
            )
            is DjSessionState.Starting -> DjQuickUiState(starting = true)
            else -> DjQuickUiState()
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DjQuickUiState())

    fun start() = djService.start()
    fun switchItUp() = djService.switchItUp()
}

/** Shown above the track title in the full player while the DJ is live: the set, the DJ's last line and "Switch it up". */
@Composable
fun DjPlayerStrip(modifier: Modifier = Modifier) {
    val viewModel = koinViewModel<DjQuickControlsViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (!state.live) return
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(AppTheme.colors.onSurface.copy(alpha = 0.06f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DjBadge(speaking = state.speaking)
        Column(Modifier.weight(1f)) {
            Text(
                state.setTitle.orEmpty(),
                style = AppTheme.typography.labelLarge,
                color = AppTheme.colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            state.lastLine?.let {
                Text(
                    it,
                    style = AppTheme.typography.bodySmall,
                    color = AppTheme.colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        MillenniumIconButton(
            onClick = viewModel::switchItUp,
            enabled = !state.busy,
            style = MillenniumIconButtonStyle.Secondary
        ) {
            AppIcon(Iconsax.IconsaxMagic, contentDescription = stringResource(Res.string.dj_switch_it_up))
        }
    }
}

/** A compact "switch it up" button for the mini player, only while the DJ is live. */
@Composable
fun DjMiniPlayerButton() {
    val viewModel = koinViewModel<DjQuickControlsViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (!state.live) return
    MillenniumIconButton(
        onClick = viewModel::switchItUp,
        enabled = !state.busy,
        style = MillenniumIconButtonStyle.Quiet
    ) {
        AppIcon(Iconsax.IconsaxMagic, contentDescription = stringResource(Res.string.dj_switch_it_up))
    }
}

/** The DJ's card at the top of Home: start it in one tap, or jump back in while it's live. */
@Composable
fun DjHomeCard(modifier: Modifier = Modifier) {
    val viewModel = koinViewModel<DjQuickControlsViewModel>()
    val navigationCommands = koinInject<NavigationCommands>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val accent = MillenniumTheme.colors.accent
    Column(
        modifier = modifier
            .fillMaxWidth()
            .millenniumSurface(
                background = Brush.linearGradient(listOf(accent.copy(alpha = 0.35f), accent.copy(alpha = 0.08f))),
                shape = RoundedCornerShape(14.dp),
                borderColor = MillenniumTheme.colors.border,
                borderWidth = 1.dp,
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DjBadge(speaking = state.speaking || state.starting)
            Text(
                stringResource(Res.string.dj_screen_title),
                style = AppTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = AppTheme.colors.onSurface
            )
        }
        Text(
            if (state.live) stringResource(Res.string.dj_home_card_live, state.setTitle.orEmpty())
            else stringResource(Res.string.dj_home_card_body),
            style = AppTheme.typography.bodyMedium,
            color = AppTheme.colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        MillenniumButton(
            onClick = {
                if (!state.live && !state.starting) viewModel.start()
                navigationCommands.navigateTo(Routes.Dj)
            },
            loading = state.starting,
            style = if (state.live) MillenniumButtonStyle.Secondary else MillenniumButtonStyle.Primary
        ) {
            Text(stringResource(if (state.live) Res.string.dj_home_card_open else Res.string.dj_home_card_start))
        }
    }
}

/** The round "DJ" mark used next to DJ controls; glows while the DJ is talking. */
@Composable
private fun DjBadge(speaking: Boolean) {
    val accent = MillenniumTheme.colors.accent
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .millenniumSurface(
                background = if (speaking) Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.6f))) else appPanelBrush(),
                shape = RoundedCornerShape(17.dp),
                borderColor = accent.copy(alpha = if (speaking) 0.9f else 0.4f),
                borderWidth = 1.dp,
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(Res.string.dj_player_label),
            style = AppTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = if (speaking) MillenniumTheme.colors.background else AppTheme.colors.onSurface
        )
    }
}
