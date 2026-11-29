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

import kotlinx.serialization.Serializable

/** Whether a set should lean on what the listener knows or on things they've never heard. */
@Serializable
enum class DjFamiliarity { ANY, FAVORITES, THROWBACK, DISCOVER }

/**
 * A listener's request, reduced to things the DJ can act on. Requests steer the session; they
 * don't promise one exact song (the same contract the big streaming DJs have).
 */
@Serializable
data class DjRequest(
    val raw: String,
    /** Free-text search queries to seed the set with, e.g. "lofi beats", "90s hip hop". */
    val searchQueries: List<String> = emptyList(),
    /** An artist the listener asked for by name ("more like X", "play some X"). */
    val artist: String? = null,
    val mood: String? = null,
    val genre: String? = null,
    /** Start year of a decade or exact year mentioned ("80s", "2016"). */
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val familiarity: DjFamiliarity = DjFamiliarity.ANY,
    /** "Surprise me", "switch it up", "reset": drop the current direction entirely. */
    val reset: Boolean = false,
    /** "More like this": seed the set from the track that's playing now. */
    val moreLikeCurrent: Boolean = false,
) {
    /** A short label for the set this request produces, for the UI and the DJ's intro. */
    val label: String
        get() = listOfNotNull(
            mood,
            decadeLabel(),
            genre,
            artist?.let { "like $it" },
        ).joinToString(" ").ifBlank { raw.trim().take(40) }

    private fun decadeLabel(): String? {
        val from = yearFrom ?: return null
        val to = yearTo ?: from
        return when {
            to - from == 9 && from % 10 == 0 -> "${(from % 100).toString().padStart(2, '0')}s"
            from == to -> "$from"
            else -> "$from–$to"
        }
    }
}

/**
 * Turns typed or spoken requests into a [DjRequest] without any network call. When an LLM
 * endpoint is configured, [DjLlmClient] may refine the result; this parser is always the fallback.
 */
object DjRequestParser {
    private val moods = mapOf(
        "chill" to listOf("chill", "relax", "relaxing", "calm", "mellow", "laid back", "laid-back", "cozy", "lofi", "lo-fi"),
        "upbeat" to listOf("upbeat", "happy", "feel good", "feel-good", "sunny", "cheerful", "bright"),
        "energetic" to listOf("energy", "energetic", "hype", "pump", "pumped", "workout", "gym", "run", "running", "party", "banger", "bangers", "turn up"),
        "sad" to listOf("sad", "heartbreak", "heartbroken", "cry", "crying", "melancholy", "moody", "blue"),
        "romantic" to listOf("romantic", "love", "date night", "sensual", "slow jam", "slow jams"),
        "focus" to listOf("focus", "study", "studying", "work", "working", "concentrate", "coding", "deep work"),
        "sleepy" to listOf("sleep", "sleepy", "bedtime", "wind down", "night time", "late night"),
        "dark" to listOf("dark", "angry", "aggressive", "heavy", "intense"),
    )

    private val genres = listOf(
        "hip hop", "hip-hop", "rap", "trap", "drill", "r&b", "rnb", "soul", "funk", "disco", "pop", "k-pop", "kpop",
        "j-pop", "rock", "indie", "alternative", "punk", "metal", "emo", "grunge", "jazz", "blues", "classical",
        "country", "folk", "bluegrass", "reggae", "dancehall", "reggaeton", "latin", "afrobeats", "afrobeat",
        "amapiano", "house", "techno", "trance", "edm", "dubstep", "drum and bass", "dnb", "electronic",
        "ambient", "lofi", "lo-fi", "synthwave", "gospel", "bollywood", "phonk", "grime", "garage", "soundtrack",
        "anime", "acoustic", "piano", "instrumental", "bossa nova", "salsa", "bachata", "cumbia", "ska",
    )

    private val resetPhrases = listOf(
        "switch it up", "switch up", "something else", "surprise me", "reset", "start over", "anything", "random",
        "change it", "change the vibe", "different", "mix it up",
    )
    private val throwbackPhrases = listOf("throwback", "old school", "oldies", "nostalgia", "nostalgic", "back in the day", "classics", "used to")
    private val favoritePhrases = listOf("favorite", "favourite", "my top", "my songs", "i love", "familiar", "on repeat", "most played")
    private val discoverPhrases = listOf("new", "discover", "something i haven't", "never heard", "fresh", "unknown", "underground", "hidden gem")

    private val decadeRegex = Regex("""\b(?:the\s+)?'?(\d{2}|\d{4})'?s\b""")
    private val yearRegex = Regex("""\b(19[5-9]\d|20[0-4]\d)\b""")
    private val artistRegex = Regex(
        """\b(?:more\s+like|similar\s+to|sounds?\s+like|something\s+like|songs?\s+by|music\s+by|tracks?\s+by|play\s+(?:some|me\s+some|more)?\s*)\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val moreLikeThisPhrases = listOf(
        "more like this", "more of this", "similar to this", "like this song", "like this one", "more like that", "keep this vibe", "same vibe",
    )

    fun parse(text: String, currentYear: Int): DjRequest {
        val raw = text.trim()
        val lower = raw.lowercase()
        if (lower.isBlank()) return DjRequest(raw = raw, reset = true)
        if (moreLikeThisPhrases.any { lower.contains(it) }) return DjRequest(raw = raw, moreLikeCurrent = true)

        val mood = moods.entries.firstOrNull { (_, words) -> words.any { lower.containsWord(it) } }?.key
        val genre = genres.firstOrNull { lower.containsWord(it) }?.let(::canonicalGenre)

        var yearFrom: Int? = null
        var yearTo: Int? = null
        decadeRegex.find(lower)?.groupValues?.get(1)?.toIntOrNull()?.let { n ->
            val start = when {
                n >= 1000 -> n - n % 10
                n <= currentYear % 100 -> 2000 + n - n % 10
                else -> 1900 + n - n % 10
            }
            yearFrom = start
            yearTo = start + 9
        }
        if (yearFrom == null) {
            yearRegex.find(lower)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it <= currentYear }?.let {
                yearFrom = it
                yearTo = it
            }
        }

        val familiarity = when {
            throwbackPhrases.any { lower.contains(it) } -> DjFamiliarity.THROWBACK
            discoverPhrases.any { lower.containsWord(it) } -> DjFamiliarity.DISCOVER
            favoritePhrases.any { lower.contains(it) } -> DjFamiliarity.FAVORITES
            else -> DjFamiliarity.ANY
        }

        val artist = artistRegex.find(raw)?.groupValues?.get(1)
            ?.trim()
            ?.trimEnd('.', '!', '?')
            ?.takeIf { candidate ->
                val c = candidate.lowercase()
                // "play some chill 90s rap" names a vibe, not an artist.
                c.isNotBlank() && c.length <= 40 &&
                    moods.values.flatten().none { c.containsWord(it) } &&
                    genres.none { c.containsWord(it) } &&
                    !decadeRegex.containsMatchIn(c) && !yearRegex.containsMatchIn(c) &&
                    listOf("music", "songs", "something", "stuff", "tracks", "anything").none { c == it || c.startsWith("$it ") }
            }

        val reset = resetPhrases.any { lower.contains(it) } && mood == null && genre == null && artist == null && yearFrom == null

        val queries = buildList {
            val vibe = listOfNotNull(mood?.takeIf { it != "focus" && it != "sleepy" }, genre).joinToString(" ")
            val era = yearFrom?.let { from -> if (yearTo != null && yearTo != from) "${from}s" else "$from" }
            when {
                artist != null -> add(artist)
                vibe.isNotBlank() && era != null -> add("$era $vibe")
                vibe.isNotBlank() -> add(vibe)
                era != null -> add("$era hits")
            }
            if (mood == "focus") add("${genre ?: "instrumental"} focus")
            if (mood == "sleepy") add("${genre ?: "ambient"} sleep")
            // Anything we didn't understand still has a shot as a plain search.
            if (isEmpty() && !reset && familiarity == DjFamiliarity.ANY) add(raw)
        }

        return DjRequest(
            raw = raw,
            searchQueries = queries.distinct(),
            artist = artist,
            mood = mood,
            genre = genre,
            yearFrom = yearFrom,
            yearTo = yearTo,
            familiarity = familiarity,
            reset = reset
        )
    }

    private fun canonicalGenre(g: String) = when (g) {
        "hip-hop" -> "hip hop"
        "rnb" -> "r&b"
        "kpop" -> "k-pop"
        "lo-fi" -> "lofi"
        "dnb" -> "drum and bass"
        "afrobeat" -> "afrobeats"
        else -> g
    }

    private fun String.containsWord(word: String): Boolean =
        Regex("""(^|[^\p{L}\p{N}])${Regex.escape(word)}($|[^\p{L}\p{N}])""").containsMatchIn(this)
}
