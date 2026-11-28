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
import org.spotube.plugin_interfaces.plugin_apis.metadata.track.MetadataTrack
import org.spotube.spotube.modules.settings.DjPersona
import org.spotube.spotube.modules.settings.UserSettings
import kotlin.random.Random
import kotlin.time.Clock

/** What the DJ is about to talk over. */
sealed interface DjMoment {
    /** The session just started; [set] is the first set. */
    data class Hello(val set: DjSet, val listenerName: String?) : DjMoment

    /** A new set begins with [track]. */
    data class SetIntro(val set: DjSet, val track: MetadataTrack, val stats: DjTrackStats?) : DjMoment

    /** A drop-in between two tracks of the same set. */
    data class Segue(val set: DjSet, val track: MetadataTrack, val stats: DjTrackStats?) : DjMoment

    /** A request was heard and a set built for it. */
    data class RequestAck(val set: DjSet) : DjMoment

    /** A request found nothing to play. */
    data class RequestMiss(val request: DjRequest) : DjMoment

    data object Goodbye : DjMoment
}

/**
 * Writes the DJ's lines. Offline, it fills hand-written templates with facts we actually know
 * (titles, artists, release years, how often and how long ago the listener played something);
 * with an LLM endpoint configured, the same facts become a brief for [DjLlmClient] and the
 * templates are the fallback. Lines never contain lyrics.
 */
class DjCommentary(private val llmClient: DjLlmClient) {

    suspend fun lineFor(moment: DjMoment, settings: UserSettings): String {
        val template = template(moment, settings.djPersona)
        if (!llmClient.isConfigured(settings)) return template
        return llmClient.writeLine(settings, brief(moment), personaStyle(settings.djPersona)) ?: template
    }

    // region Offline templates

    private fun template(moment: DjMoment, persona: DjPersona): String = when (moment) {
        is DjMoment.Hello -> {
            val greeting = pick(persona,
                hype = listOf("${timeGreeting()}! Your DJ is in the booth.", "${timeGreeting()}, let's get this going!"),
                chill = listOf("${timeGreeting()}. Settle in, I've got you.", "Hey there. ${timeGreeting()}."),
                story = listOf("${timeGreeting()}, and welcome back to your own little radio station.", "${timeGreeting()}. Pull up a chair."))
            "$greeting ${setPitch(moment.set, persona)}"
        }

        is DjMoment.SetIntro -> "${setPitch(moment.set, persona)} ${trackIntro(moment.track, moment.stats, persona, first = true)}"

        is DjMoment.Segue -> trackIntro(moment.track, moment.stats, persona, first = false)

        is DjMoment.RequestAck -> pick(persona,
            hype = listOf("Heard you loud and clear. ${moment.set.title}, coming right up!", "Say less. Switching to ${moment.set.title}."),
            chill = listOf("Got it. Easing into ${moment.set.title}.", "Sure thing. Here's some ${moment.set.title}."),
            story = listOf("You asked for ${moment.set.title}, so let's take a little detour.", "A request! ${moment.set.title}, just for you."))

        is DjMoment.RequestMiss -> pick(persona,
            hype = listOf("I couldn't find anything for \"${moment.request.raw}\", so I'm keeping the vibe going."),
            chill = listOf("Nothing turned up for that one. I'll keep things rolling."),
            story = listOf("I looked everywhere for \"${moment.request.raw}\" and came up empty. Let's carry on."))

        DjMoment.Goodbye -> pick(persona,
            hype = listOf("That's a wrap from me. Catch you next time!", "DJ out. Stay loud!"),
            chill = listOf("I'll step away now. Take care.", "That's me signing off. Enjoy the quiet."),
            story = listOf("And that's where we'll end today's story. Until next time."))
    }

    private fun setPitch(set: DjSet, persona: DjPersona): String = when (set.kind) {
        DjSetKind.WARM_UP -> pick(persona,
            hype = listOf("Starting with a mix of songs you love and a few you're about to."),
            chill = listOf("We'll start easy: some favourites, some new ones."),
            story = listOf("We'll open with a few familiar faces and a couple of strangers worth meeting."))
        DjSetKind.HEAVY_ROTATION -> pick(persona,
            hype = listOf("Now, the songs you just can't stop playing.", "Heavy rotation time: your certified favourites."),
            chill = listOf("Here are a few you keep coming back to."),
            story = listOf("Every listener has their comfort songs. These are yours."))
        DjSetKind.THROWBACK -> pick(persona,
            hype = listOf("Throwback time! These were on repeat a while back.", "Let's rewind to some old favourites you haven't touched in ages."),
            chill = listOf("Going back a bit now, to songs you haven't heard in a while."),
            story = listOf("Let's dust off a few songs that used to be everywhere in your life."))
        DjSetKind.FRESH_FINDS -> pick(persona,
            hype = listOf("Fresh finds incoming. New to you, picked from your taste.", "Time to discover something. These are all new to you."),
            chill = listOf("A few new ones now, picked because of what you like."),
            story = listOf("Here's something you haven't heard yet. I think it'll fit right in."))
        DjSetKind.ARTIST_SPOTLIGHT -> {
            val artist = set.spotlightArtist ?: "one of your favourite artists"
            pick(persona,
                hype = listOf("Spotlight on $artist, one of your most played!", "You've been playing a lot of $artist, so let's go deep."),
                chill = listOf("A little time with $artist now."),
                story = listOf("Let's spend a few songs with $artist, who's been keeping you company a lot lately."))
        }
        DjSetKind.FROM_YOUR_LIBRARY -> pick(persona,
            hype = listOf("Pulling some gems straight from your library."),
            chill = listOf("A few from your saved songs."),
            story = listOf("You saved these for a reason. Let's remember why."))
        DjSetKind.REQUEST -> pick(persona,
            hype = listOf("By request: ${set.title}."),
            chill = listOf("As requested, ${set.title}."),
            story = listOf("This one's for you: ${set.title}."))
    }

    private fun trackIntro(track: MetadataTrack, stats: DjTrackStats?, persona: DjPersona, first: Boolean): String {
        val who = track.artists.firstOrNull()?.name ?: "this artist"
        val title = track.title
        val year = track.album?.releaseDate?.take(4)?.toIntOrNull()
        val fact = when {
            stats != null && stats.plays >= 10 -> "You've played this ${stats.plays} times."
            stats != null && stats.plays >= 3 && daysSince(stats.lastPlayedAtMs) > 45 ->
                "You haven't played this in about ${monthsSince(stats.lastPlayedAtMs)} months."
            stats == null && year != null && year <= currentYear() - 15 -> "This one's from $year."
            stats == null -> null
            else -> null
        }
        val lead = if (first) pick(persona,
            hype = listOf("Kicking it off with", "First up,", "Let's go with"),
            chill = listOf("Starting with", "First,", "Here's"),
            story = listOf("We begin with", "First, there's", "Opening the chapter,"))
        else pick(persona,
            hype = listOf("Next up,", "Keep it going with", "Coming in hot,"),
            chill = listOf("Next,", "Here's", "Drifting into"),
            story = listOf("Next on the journey,", "Here's", "Turning the page to"))
        return listOfNotNull("$lead $title by $who.", fact).joinToString(" ")
    }

    // endregion

    // region LLM brief

    private fun brief(moment: DjMoment): String = when (moment) {
        is DjMoment.Hello -> "Greet the listener (it's ${timeOfDay()}) and introduce the first set: ${describe(moment.set)}."
        is DjMoment.SetIntro -> "Introduce a new set: ${describe(moment.set)}. Then introduce the first track: ${describe(moment.track, moment.stats)}."
        is DjMoment.Segue -> "Briefly introduce the next track in the set \"${moment.set.title}\": ${describe(moment.track, moment.stats)}. One sentence."
        is DjMoment.RequestAck -> "The listener asked: \"${moment.set.request?.raw}\". Acknowledge it and introduce the set: ${describe(moment.set)}."
        is DjMoment.RequestMiss -> "The listener asked for \"${moment.request.raw}\" but nothing matched. Apologise briefly and say you'll keep the music going."
        DjMoment.Goodbye -> "Sign off; the listener turned the DJ off. One short sentence."
    }

    private fun describe(set: DjSet): String {
        val why = when (set.kind) {
            DjSetKind.WARM_UP -> "a warm-up mix of the listener's favourites and new recommendations"
            DjSetKind.HEAVY_ROTATION -> "tracks the listener plays the most"
            DjSetKind.THROWBACK -> "tracks the listener used to love but hasn't played in months"
            DjSetKind.FRESH_FINDS -> "recommendations the listener has never played, based on their taste"
            DjSetKind.ARTIST_SPOTLIGHT -> "top tracks by ${set.spotlightArtist}, one of the listener's most played artists"
            DjSetKind.FROM_YOUR_LIBRARY -> "songs from the listener's saved library"
            DjSetKind.REQUEST -> "a set built from the listener's request \"${set.request?.raw}\""
        }
        val artists = set.tracks.flatMap { t -> t.artists.map { it.name } }.distinct().take(4).joinToString(", ")
        return "\"${set.title}\" ($why; artists include $artists)"
    }

    private fun describe(track: MetadataTrack, stats: DjTrackStats?): String = buildString {
        append("\"${track.title}\" by ${track.artists.joinToString(", ") { it.name }}")
        track.album?.title?.let { append(" from the album \"$it\"") }
        track.album?.releaseDate?.take(4)?.let { append(", released $it") }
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

    private fun pick(persona: DjPersona, hype: List<String>, chill: List<String>, story: List<String>): String =
        when (persona) {
            DjPersona.HYPE -> hype
            DjPersona.CHILL -> chill
            DjPersona.STORYTELLER -> story
        }.random(Random)

    private fun nowMs() = Clock.System.now().toEpochMilliseconds()
    private fun daysSince(ms: Long) = ((nowMs() - ms) / 86_400_000L).coerceAtLeast(0)
    private fun monthsSince(ms: Long) = (daysSince(ms) / 30).coerceAtLeast(1)
    private fun hour() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).hour
    private fun currentYear() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).year

    private fun timeOfDay() = when (hour()) {
        in 5..11 -> "morning"
        in 12..16 -> "afternoon"
        in 17..21 -> "evening"
        else -> "late at night"
    }

    private fun timeGreeting() = when (hour()) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Hey, night owl"
    }
}
