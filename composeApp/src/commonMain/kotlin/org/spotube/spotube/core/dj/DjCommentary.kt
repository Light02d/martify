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

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.StringArrayResource
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.core.i18n.getString
import org.spotube.spotube.core.i18n.getStringArray
import org.spotube.spotube.modules.settings.DjPersona
import org.spotube.spotube.modules.settings.UserSettings
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.dj_fact_months_ago
import spotube.composeapp.generated.resources.dj_fact_new_release
import spotube.composeapp.generated.resources.dj_fact_new_to_you
import spotube.composeapp.generated.resources.dj_fact_play_count
import spotube.composeapp.generated.resources.dj_fact_popular
import spotube.composeapp.generated.resources.dj_fact_release_year
import spotube.composeapp.generated.resources.dj_greeting_afternoon
import spotube.composeapp.generated.resources.dj_greeting_evening
import spotube.composeapp.generated.resources.dj_greeting_morning
import spotube.composeapp.generated.resources.dj_greeting_night
import spotube.composeapp.generated.resources.dj_line_track
import spotube.composeapp.generated.resources.dj_lines_goodbye_chill
import spotube.composeapp.generated.resources.dj_lines_goodbye_hype
import spotube.composeapp.generated.resources.dj_lines_goodbye_story
import spotube.composeapp.generated.resources.dj_lines_hello_chill
import spotube.composeapp.generated.resources.dj_lines_hello_hype
import spotube.composeapp.generated.resources.dj_lines_hello_story
import spotube.composeapp.generated.resources.dj_lines_insight
import spotube.composeapp.generated.resources.dj_lines_lead_first_chill
import spotube.composeapp.generated.resources.dj_lines_lead_first_hype
import spotube.composeapp.generated.resources.dj_lines_lead_first_story
import spotube.composeapp.generated.resources.dj_lines_lead_next_chill
import spotube.composeapp.generated.resources.dj_lines_lead_next_hype
import spotube.composeapp.generated.resources.dj_lines_lead_next_story
import spotube.composeapp.generated.resources.dj_lines_request_chill
import spotube.composeapp.generated.resources.dj_lines_request_hype
import spotube.composeapp.generated.resources.dj_lines_request_miss
import spotube.composeapp.generated.resources.dj_lines_request_story
import spotube.composeapp.generated.resources.dj_lines_skip_chill
import spotube.composeapp.generated.resources.dj_lines_skip_hype
import spotube.composeapp.generated.resources.dj_lines_skip_story
import spotube.composeapp.generated.resources.dj_lines_tease
import spotube.composeapp.generated.resources.dj_pitch_because
import spotube.composeapp.generated.resources.dj_pitch_decade
import spotube.composeapp.generated.resources.dj_pitch_fresh
import spotube.composeapp.generated.resources.dj_pitch_genre
import spotube.composeapp.generated.resources.dj_pitch_heavy
import spotube.composeapp.generated.resources.dj_pitch_library
import spotube.composeapp.generated.resources.dj_pitch_new_releases
import spotube.composeapp.generated.resources.dj_pitch_request
import spotube.composeapp.generated.resources.dj_pitch_spotlight
import spotube.composeapp.generated.resources.dj_pitch_throwback
import spotube.composeapp.generated.resources.dj_pitch_time
import spotube.composeapp.generated.resources.dj_pitch_warmup
import kotlin.random.Random
import kotlin.time.Clock

/** What the DJ is about to talk over. */
sealed interface DjMoment {
    /** The session just started; [set] is the first set. [topArtist] is this week's most played, if any. */
    data class Hello(val set: DjSet, val topArtist: String?) : DjMoment

    /** A new set begins with [track]. */
    data class SetIntro(val set: DjSet, val track: MetadataTrack, val stats: DjTrackStats?) : DjMoment

    /** A drop-in between two tracks of the same set. */
    data class Segue(val set: DjSet, val track: MetadataTrack, val stats: DjTrackStats?) : DjMoment

    /** Over the last track of a set: what's coming after it. */
    data class Tease(val next: DjSet) : DjMoment

    /** The listener kept skipping, so the DJ switched to [set]. */
    data class SkipReaction(val set: DjSet, val track: MetadataTrack, val stats: DjTrackStats?) : DjMoment

    /** A request was heard and a set built for it. */
    data class RequestAck(val set: DjSet, val track: MetadataTrack, val stats: DjTrackStats?) : DjMoment

    /** A request found nothing to play. */
    data class RequestMiss(val request: DjRequest) : DjMoment

    data object Goodbye : DjMoment
}

/**
 * Writes the DJ's lines. Offline, it fills the translatable lines in `strings.xml` with facts we
 * actually know: titles, artists, release dates, how often and how long ago the listener played
 * something. With an LLM endpoint configured, the same facts become a brief for [DjLlmClient] and
 * the offline line is the fallback. Lines never contain lyrics.
 */
class DjCommentary(private val llmClient: DjLlmClient) {

    suspend fun lineFor(moment: DjMoment, settings: UserSettings): String {
        val offline = offlineLine(moment, settings.djPersona)
        if (!llmClient.isConfigured(settings)) return offline
        return llmClient.writeLine(settings, brief(moment), personaStyle(settings.djPersona)) ?: offline
    }

    // region Offline lines

    private suspend fun offlineLine(moment: DjMoment, persona: DjPersona): String = when (moment) {
        is DjMoment.Hello -> sentences(
            pick(persona.hello(), "greeting" to greeting()),
            moment.topArtist?.let { pick(Res.array.dj_lines_insight, "artist" to it) },
            pitch(moment.set),
        )

        is DjMoment.SetIntro -> sentences(pitch(moment.set), trackIntro(moment.set, moment.track, moment.stats, persona, first = true))

        is DjMoment.Segue -> trackIntro(moment.set, moment.track, moment.stats, persona, first = false)

        is DjMoment.Tease -> pick(Res.array.dj_lines_tease, "next" to moment.next.title)

        is DjMoment.SkipReaction -> sentences(
            pick(persona.skip()),
            pitch(moment.set),
            trackIntro(moment.set, moment.track, moment.stats, persona, first = true),
        )

        is DjMoment.RequestAck -> sentences(
            pick(persona.request(), "set" to moment.set.title),
            trackIntro(moment.set, moment.track, moment.stats, persona, first = true),
        )

        is DjMoment.RequestMiss -> pick(Res.array.dj_lines_request_miss, "request" to moment.request.raw)

        DjMoment.Goodbye -> pick(persona.goodbye())
    }

    private suspend fun pitch(set: DjSet): String {
        val lines = when (set.kind) {
            DjSetKind.WARM_UP -> Res.array.dj_pitch_warmup
            DjSetKind.HEAVY_ROTATION -> Res.array.dj_pitch_heavy
            DjSetKind.THROWBACK -> Res.array.dj_pitch_throwback
            DjSetKind.FRESH_FINDS -> Res.array.dj_pitch_fresh
            DjSetKind.ARTIST_SPOTLIGHT -> Res.array.dj_pitch_spotlight
            DjSetKind.FROM_YOUR_LIBRARY -> Res.array.dj_pitch_library
            DjSetKind.NEW_RELEASES -> Res.array.dj_pitch_new_releases
            DjSetKind.BECAUSE_YOU_LIKE -> Res.array.dj_pitch_because
            DjSetKind.GENRE_DIVE -> Res.array.dj_pitch_genre
            DjSetKind.DECADE_REWIND -> Res.array.dj_pitch_decade
            DjSetKind.TIME_OF_DAY -> Res.array.dj_pitch_time
            DjSetKind.REQUEST -> Res.array.dj_pitch_request
        }
        return pick(lines, "subject" to (set.subject ?: set.title))
    }

    private suspend fun trackIntro(set: DjSet, track: MetadataTrack, stats: DjTrackStats?, persona: DjPersona, first: Boolean): String {
        val lead = pick(if (first) persona.leadFirst() else persona.leadNext())
        val who = track.artists.firstOrNull()?.name.orEmpty()
        val intro = getString(Res.string.dj_line_track, lead, track.title, who)
        return sentences(intro, fact(set, track, stats))
    }

    /** One true, interesting thing about [track], or null when there's nothing worth saying. */
    private suspend fun fact(set: DjSet, track: MetadataTrack, stats: DjTrackStats?): String? {
        val releasedDaysAgo = daysSinceRelease(track.album?.releaseDate)
        val year = releaseYear(track)
        return when {
            stats != null && stats.plays >= 10 -> getString(Res.string.dj_fact_play_count, stats.plays)
            stats != null && stats.plays >= 3 && daysSince(stats.lastPlayedAtMs) > 45 ->
                getString(Res.string.dj_fact_months_ago, (daysSince(stats.lastPlayedAtMs) / 30).coerceAtLeast(1).toInt())
            releasedDaysAgo != null && releasedDaysAgo in 1..45 -> getString(Res.string.dj_fact_new_release, releasedDaysAgo.toInt())
            stats == null && (track.popularity ?: 0) >= 85 -> getString(Res.string.dj_fact_popular)
            stats == null && set.kind in DISCOVERY_KINDS && Random.nextBoolean() -> getString(Res.string.dj_fact_new_to_you)
            stats == null && year != null && year <= currentYear() - 15 -> getString(Res.string.dj_fact_release_year, year)
            else -> null
        }
    }

    // endregion

    // region LLM brief (sent to the model, not shown to the listener)

    private fun brief(moment: DjMoment): String = when (moment) {
        is DjMoment.Hello -> buildString {
            append("Greet the listener (it's ${timeOfDay()}) and introduce the first set: ${describe(moment.set)}.")
            moment.topArtist?.let { append(" Mention they've been playing a lot of $it this week.") }
        }
        is DjMoment.SetIntro -> "Introduce a new set: ${describe(moment.set)}. Then introduce the first track: ${describe(moment.track, moment.stats)}."
        is DjMoment.Segue -> "Briefly introduce the next track in the set \"${moment.set.title}\": ${describe(moment.track, moment.stats)}. One sentence."
        is DjMoment.Tease -> "In one short sentence, tease what's coming after this song: ${describe(moment.next)}."
        is DjMoment.SkipReaction -> "The listener skipped a few songs in a row. Acknowledge it lightly (no guilt), say you're switching it up, " +
            "and introduce: ${describe(moment.set)}, starting with ${describe(moment.track, moment.stats)}."
        is DjMoment.RequestAck -> "The listener asked: \"${moment.set.request?.raw}\". Acknowledge it and introduce the set: " +
            "${describe(moment.set)}, starting with ${describe(moment.track, moment.stats)}."
        is DjMoment.RequestMiss -> "The listener asked for \"${moment.request.raw}\" but nothing matched. Apologise briefly and say you'll keep the music going."
        DjMoment.Goodbye -> "Sign off; the listener turned the DJ off. One short sentence."
    }

    private fun describe(set: DjSet): String {
        val why = when (set.kind) {
            DjSetKind.WARM_UP -> "a warm-up mix of the listener's favourites and new recommendations"
            DjSetKind.HEAVY_ROTATION -> "tracks the listener plays the most"
            DjSetKind.THROWBACK -> "tracks the listener used to love but hasn't played in months"
            DjSetKind.FRESH_FINDS -> "recommendations the listener has never played, based on their taste"
            DjSetKind.ARTIST_SPOTLIGHT -> "top tracks by ${set.subject}, one of the listener's most played artists"
            DjSetKind.FROM_YOUR_LIBRARY -> "songs from the listener's saved library"
            DjSetKind.NEW_RELEASES -> "brand new releases from artists the listener loves"
            DjSetKind.BECAUSE_YOU_LIKE -> "artists related to ${set.subject}, whom the listener loves, none of which they've played"
            DjSetKind.GENRE_DIVE -> "a deep dive into ${set.subject}, a genre the listener loves"
            DjSetKind.DECADE_REWIND -> "music from the ${set.subject}, a decade the listener's favourites come from"
            DjSetKind.TIME_OF_DAY -> "music picked for the time of day (${set.subject})"
            DjSetKind.REQUEST -> "a set built from the listener's request \"${set.request?.raw}\""
        }
        val artists = set.tracks.flatMap { t -> t.artists.map { it.name } }.distinct().take(4).joinToString(", ")
        return "\"${set.title}\" ($why; artists include $artists)"
    }

    private fun describe(track: MetadataTrack, stats: DjTrackStats?): String = buildString {
        append("\"${track.title}\" by ${track.artists.joinToString(", ") { it.name }}")
        track.album?.title?.let { append(" from the album \"$it\"") }
        track.album?.releaseDate?.take(4)?.let { append(", released $it") }
        daysSinceRelease(track.album?.releaseDate)?.takeIf { it in 0..45 }?.let { append(" (only $it days ago)") }
        when {
            stats == null -> append("; the listener has never played it")
            stats.plays > 0 -> append("; the listener has played it ${stats.plays} times, last about ${daysSince(stats.lastPlayedAtMs)} days ago")
        }
    }

    private fun personaStyle(persona: DjPersona) = when (persona) {
        DjPersona.HYPE -> "Your style is upbeat, warm and energetic, like a fun radio host."
        DjPersona.CHILL -> "Your style is calm, low-key and gentle, like a late-night radio host."
        DjPersona.STORYTELLER -> "Your style is thoughtful and a little poetic, like a host who loves the story behind music."
    }

    // endregion

    private fun DjPersona.hello() = when (this) {
        DjPersona.HYPE -> Res.array.dj_lines_hello_hype
        DjPersona.CHILL -> Res.array.dj_lines_hello_chill
        DjPersona.STORYTELLER -> Res.array.dj_lines_hello_story
    }

    private fun DjPersona.leadFirst() = when (this) {
        DjPersona.HYPE -> Res.array.dj_lines_lead_first_hype
        DjPersona.CHILL -> Res.array.dj_lines_lead_first_chill
        DjPersona.STORYTELLER -> Res.array.dj_lines_lead_first_story
    }

    private fun DjPersona.leadNext() = when (this) {
        DjPersona.HYPE -> Res.array.dj_lines_lead_next_hype
        DjPersona.CHILL -> Res.array.dj_lines_lead_next_chill
        DjPersona.STORYTELLER -> Res.array.dj_lines_lead_next_story
    }

    private fun DjPersona.skip() = when (this) {
        DjPersona.HYPE -> Res.array.dj_lines_skip_hype
        DjPersona.CHILL -> Res.array.dj_lines_skip_chill
        DjPersona.STORYTELLER -> Res.array.dj_lines_skip_story
    }

    private fun DjPersona.request() = when (this) {
        DjPersona.HYPE -> Res.array.dj_lines_request_hype
        DjPersona.CHILL -> Res.array.dj_lines_request_chill
        DjPersona.STORYTELLER -> Res.array.dj_lines_request_story
    }

    private fun DjPersona.goodbye() = when (this) {
        DjPersona.HYPE -> Res.array.dj_lines_goodbye_hype
        DjPersona.CHILL -> Res.array.dj_lines_goodbye_chill
        DjPersona.STORYTELLER -> Res.array.dj_lines_goodbye_story
    }

    /** A random line from [lines] with `{name}` placeholders filled in. */
    private suspend fun pick(lines: StringArrayResource, vararg values: Pair<String, String>): String =
        fillPlaceholders(getStringArray(lines).random(Random), *values)

    private suspend fun greeting(): String = getString(
        when (hour()) {
            in 5..11 -> Res.string.dj_greeting_morning
            in 12..16 -> Res.string.dj_greeting_afternoon
            in 17..21 -> Res.string.dj_greeting_evening
            else -> Res.string.dj_greeting_night
        }
    )

    private fun nowMs() = Clock.System.now().toEpochMilliseconds()
    private fun daysSince(ms: Long) = ((nowMs() - ms) / 86_400_000L).coerceAtLeast(0)
    private fun hour() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).hour
    private fun currentYear() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).year

    private fun timeOfDay() = when (hour()) {
        in 5..11 -> "morning"
        in 12..16 -> "afternoon"
        in 17..21 -> "evening"
        else -> "late at night"
    }

    private companion object {
        val DISCOVERY_KINDS = setOf(DjSetKind.FRESH_FINDS, DjSetKind.BECAUSE_YOU_LIKE, DjSetKind.GENRE_DIVE, DjSetKind.TIME_OF_DAY)
    }
}

/** Replaces each `{name}` in [template] with its value. Unknown placeholders are left as they are. */
internal fun fillPlaceholders(template: String, vararg values: Pair<String, String>): String =
    values.fold(template) { text, (name, value) -> text.replace("{$name}", value) }

/** Joins the non-blank parts into one spoken paragraph. */
internal fun sentences(vararg parts: String?): String = parts.filterNot { it.isNullOrBlank() }.joinToString(" ")
