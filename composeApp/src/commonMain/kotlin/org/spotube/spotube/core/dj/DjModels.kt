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

package org.spotube.spotube.core.dj

import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack

/** The kinds of sets the DJ rotates through, each with its own reason to exist. */
enum class DjSetKind {
    /** The first set: a bit of everything to warm up. */
    WARM_UP,

    /** Tracks the listener keeps finishing. */
    HEAVY_ROTATION,

    /** Tracks they loved but haven't heard in a while. */
    THROWBACK,

    /** Recommendations seeded by their taste, none of which they've played. */
    FRESH_FINDS,

    /** One artist they play a lot, plus their top tracks. */
    ARTIST_SPOTLIGHT,

    /** Saved tracks from their library. */
    FROM_YOUR_LIBRARY,

    /** Recent albums and singles (last ~two months) by artists they love. */
    NEW_RELEASES,

    /** Artists related to one they love, that they haven't played yet. */
    BECAUSE_YOU_LIKE,

    /** One genre from their history, explored past what they already know. */
    GENRE_DIVE,

    /** The decade their loved tracks come from most, revisited. */
    DECADE_REWIND,

    /** Music for the time of day (easy mornings, late nights, Friday nights out). */
    TIME_OF_DAY,

    /** Built from a typed or spoken request. */
    REQUEST,
}

data class DjSet(
    val id: Long,
    val kind: DjSetKind,
    /** Short heading shown on the DJ screen and in the player, e.g. "Throwbacks" or "chill 90s r&b". */
    val title: String,
    val tracks: List<MetadataTrack>,
    /** What the set is about, for commentary: an artist, genre, decade, request or time-of-day mood. */
    val subject: String? = null,
    val request: DjRequest? = null,
)

/** One thing the DJ said, kept for the on-screen transcript. */
data class DjLine(val text: String, val atMs: Long)

sealed interface DjSessionState {
    data object Idle : DjSessionState
    data class Starting(val message: String? = null) : DjSessionState
    data class Live(
        val currentSet: DjSet,
        val upcomingSet: DjSet? = null,
        val speaking: Boolean = false,
        val lines: List<DjLine> = emptyList(),
        val busy: Boolean = false,
        val notice: String? = null,
    ) : DjSessionState

    data class Failed(val message: String) : DjSessionState
}
