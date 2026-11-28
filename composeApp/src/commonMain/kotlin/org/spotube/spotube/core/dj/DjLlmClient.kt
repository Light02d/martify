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

import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.serialization.kotlinx.json.json
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.koin.core.component.KoinComponent
import org.spotube.spotube.core.di.injectLogger
import org.spotube.spotube.core.network.HttpClientFactory
import org.spotube.spotube.modules.settings.UserSettings

/**
 * Optional brains for the DJ: any OpenAI-compatible `/chat/completions` endpoint the listener
 * configures (a local Ollama or LM Studio server, or a hosted provider). Only track titles,
 * artist names and the listener's own request text are sent, and nothing at all is sent while
 * the endpoint setting is blank. Every call can fail; callers always have an offline fallback.
 */
class DjLlmClient(private val httpClientFactory: HttpClientFactory) : KoinComponent {
    private val logger by injectLogger<DjLlmClient>()
    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client by lazy {
        httpClientFactory.create {
            install(ContentNegotiation) { json(lenientJson) }
            install(HttpTimeout)
        }
    }

    fun isConfigured(settings: UserSettings) = settings.djLlmEndpoint.isNotBlank()

    /** Writes one spoken DJ line from [brief]. Returns null on any failure. */
    suspend fun writeLine(settings: UserSettings, brief: String, personaStyle: String): String? = chat(
        settings,
        system = "You are the on-air voice of a personal music DJ inside a music app. $personaStyle " +
            "Speak directly to one listener. Reply with only the words to say out loud: one to three short " +
            "sentences, under 45 words, no emojis, no hashtags, no stage directions, no quotation marks. " +
            "Never quote or invent song lyrics. Only mention facts given to you.",
        user = brief,
    )?.let(::cleanSpokenLine)

    /** Reads a free-form request into a [DjRequest]. Returns null on any failure. */
    suspend fun interpretRequest(settings: UserSettings, text: String, currentYear: Int): DjRequest? {
        val reply = chat(
            settings,
            system = "Convert a listener's music request into JSON for a DJ. Reply with only a JSON object with keys: " +
                "searchQueries (array of 1-3 short music search queries), artist (string or null), mood (string or null), " +
                "genre (string or null), yearFrom (int or null), yearTo (int or null), " +
                "familiarity (one of ANY, FAVORITES, THROWBACK, DISCOVER), reset (boolean, true only for 'surprise me' style requests). " +
                "The current year is $currentYear.",
            user = text,
        ) ?: return null
        val body = reply.substringAfter('{', "").substringBeforeLast('}', "")
        if (body.isBlank()) return null
        return runCatching { lenientJson.decodeFromString<LlmRequest>("{$body}") }
            .onFailure { logger.w(it) { "DJ LLM returned an unreadable request" } }
            .getOrNull()
            ?.let { r ->
                DjRequest(
                    raw = text,
                    searchQueries = r.searchQueries.map { it.trim() }.filter { it.isNotBlank() }.take(3),
                    artist = r.artist?.takeIf { it.isNotBlank() },
                    mood = r.mood?.takeIf { it.isNotBlank() }?.lowercase(),
                    genre = r.genre?.takeIf { it.isNotBlank() }?.lowercase(),
                    yearFrom = r.yearFrom,
                    yearTo = r.yearTo ?: r.yearFrom,
                    familiarity = runCatching { DjFamiliarity.valueOf(r.familiarity.uppercase()) }.getOrDefault(DjFamiliarity.ANY),
                    reset = r.reset,
                )
            }
    }

    private suspend fun chat(settings: UserSettings, system: String, user: String): String? {
        if (!isConfigured(settings)) return null
        val url = settings.djLlmEndpoint.trim().trimEnd('/').let { base ->
            if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        }
        return try {
            val response = client.post(url) {
                contentType(ContentType.Application.Json)
                settings.djLlmApiKey.takeIf { it.isNotBlank() }?.let { header(HttpHeaders.Authorization, "Bearer $it") }
                timeout { requestTimeoutMillis = 20_000 }
                setBody(
                    ChatRequest(
                        model = settings.djLlmModel.ifBlank { "default" },
                        messages = listOf(ChatMessage("system", system), ChatMessage("user", user)),
                        temperature = 0.9,
                        maxTokens = 220,
                    )
                )
            }
            if (!response.status.isSuccess()) {
                logger.w { "DJ LLM endpoint answered ${response.status}" }
                return null
            }
            response.body<ChatResponse>().choices.firstOrNull()?.message?.content?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.w(e) { "DJ LLM endpoint unreachable" }
            null
        }
    }

    /** Models like to wrap replies in quotes or add "DJ:" prefixes; none of that should be spoken. */
    private fun cleanSpokenLine(text: String): String? = text
        .replace(Regex("""<think>.*?</think>""", RegexOption.DOT_MATCHES_ALL), "")
        .lines().joinToString(" ") { it.trim() }
        .replace(Regex("""^\s*(DJ|Host|Assistant)\s*:\s*""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""[*_#`]"""), "")
        .trim().trim('"', '“', '”')
        .takeIf { it.isNotBlank() }
        ?.take(400)

    @Serializable
    private data class ChatMessage(val role: String, val content: String)

    @Serializable
    private data class ChatRequest(
        val model: String,
        val messages: List<ChatMessage>,
        val temperature: Double,
        @SerialName("max_tokens") val maxTokens: Int,
        val stream: Boolean = false,
    )

    @Serializable
    private data class ChatResponse(val choices: List<Choice> = emptyList()) {
        @Serializable
        data class Choice(val message: ChatMessage? = null)
    }

    @Serializable
    private data class LlmRequest(
        val searchQueries: List<String> = emptyList(),
        val artist: String? = null,
        val mood: String? = null,
        val genre: String? = null,
        val yearFrom: Int? = null,
        val yearTo: Int? = null,
        val familiarity: String = "ANY",
        val reset: Boolean = false,
    )
}
