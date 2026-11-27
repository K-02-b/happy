package com.slopus.happy.speech

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.BufferedSink

internal const val RECORD_MS = 60_000L
internal const val PLAYBACK_MS = 120_000L
internal const val MAX_RECORD_BYTES = 2 * 1024 * 1024
internal const val MAX_SPEECH_BYTES = 8 * 1024 * 1024
internal const val MAX_REPLY_CHARS = 4_000
internal const val MAX_TRANSCRIPT_CHARS = 12_000
internal const val MAX_BASE_CHARS = 512
internal const val MAX_MODEL_CHARS = 100
internal const val MAX_TOKEN_CHARS = 2048
private const val MAX_TRANSCRIPT_BYTES = 96 * 1024L

/** One shared API prefix. A bare origin means /v1; a nonempty path is used verbatim. */
internal fun speechBase(raw: String): HttpUrl? {
    val text = raw.trim()
    if (text.length > MAX_BASE_CHARS || !text.startsWith("https://", ignoreCase = true) ||
        text.any { it.isWhitespace() || it.isISOControl() || it == '\\' } ||
        text.substringAfter("://").substringBefore('/').let { it.isEmpty() || '@' in it } || '?' in text || '#' in text
    ) return null
    val url = text.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() } ?: return null
    val path = url.encodedPath.trimEnd('/').ifEmpty { "/v1" }
    return url.newBuilder().encodedPath(path).build()
}

internal fun validVoiceName(text: String) = text.isNotBlank() && text.length <= MAX_MODEL_CHARS && text.none { it.isISOControl() }
internal fun validSpeechToken(text: String) = text.length <= MAX_TOKEN_CHARS && text.all { it in '!'..'~' }

// Not a data class: no generated toString containing a dedicated secret or server URL.
internal class SpeechConfig(val base: HttpUrl, val stt: String, val tts: String, val voice: String, val token: String?)

internal enum class SpeechProblem { Invalid, Empty, TooLarge, Auth, Service, Network, Microphone, Playback, Expired, DraftChanged, Storage }
internal class SpeechFailure(val problem: SpeechProblem) : IOException()

internal class SpeechAudio(val bytes: ByteArray, val extension: String)

internal interface SpeechTransport {
    suspend fun transcribe(config: SpeechConfig, recording: ByteArray): String
    suspend fun synthesize(config: SpeechConfig, text: String): SpeechAudio
}

/** Separate client: no Happy headers, auth, cookies, cache, logging, redirects or request retries. */
internal class SpeechHttp(baseClient: OkHttpClient = OkHttpClient()) : SpeechTransport {
    private val http = baseClient.newBuilder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(45, TimeUnit.SECONDS).connectTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS).readTimeout(35, TimeUnit.SECONDS).build()

    override suspend fun transcribe(config: SpeechConfig, recording: ByteArray): String {
        if (recording.isEmpty()) throw SpeechFailure(SpeechProblem.Empty)
        if (recording.size > MAX_RECORD_BYTES) throw SpeechFailure(SpeechProblem.TooLarge)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", config.stt)
            .addFormDataPart("file", "speech.m4a", recording.toRequestBody("audio/mp4".toMediaType()))
            .build()
        return post(config, "transcriptions", body, "application/json") { response ->
            if (response.contentType()?.let { it.type == "application" && it.subtype == "json" } != true) {
                throw SpeechFailure(SpeechProblem.Service)
            }
            val bytes = bounded(response, MAX_TRANSCRIPT_BYTES)
            val text = try {
                val objectValue = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
                (objectValue?.get("text") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    ?: throw SpeechFailure(SpeechProblem.Service)
            } catch (_: IllegalArgumentException) {
                throw SpeechFailure(SpeechProblem.Service)
            } catch (_: java.nio.charset.CharacterCodingException) {
                throw SpeechFailure(SpeechProblem.Service)
            }
            if (text.isBlank()) throw SpeechFailure(SpeechProblem.Empty)
            if (text.length > MAX_TRANSCRIPT_CHARS) throw SpeechFailure(SpeechProblem.TooLarge)
            text
        }
    }

    override suspend fun synthesize(config: SpeechConfig, text: String): SpeechAudio {
        if (text.isBlank()) throw SpeechFailure(SpeechProblem.Empty)
        if (text.length > MAX_REPLY_CHARS) throw SpeechFailure(SpeechProblem.TooLarge)
        val body = buildJsonObject {
            put("model", config.tts)
            put("input", text)
            put("voice", config.voice)
            put("response_format", "mp3")
        }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        return post(config, "speech", body, "audio/mpeg, audio/wav, application/octet-stream") { response ->
            val media = response.contentType()?.let { "${it.type}/${it.subtype}" }
            if (media !in AUDIO_TYPES) throw SpeechFailure(SpeechProblem.Service)
            val bytes = bounded(response, MAX_SPEECH_BYTES.toLong())
            val mp3 = bytes.has(0, "ID3") || (bytes.size >= 4 && bytes[0].toInt() == -1 && bytes[1].toInt() and 0xe0 == 0xe0)
            val wav = bytes.has(0, "RIFF") && bytes.has(8, "WAVE")
            val ext = when {
                mp3 && (media == "application/octet-stream" || media in MPEG_TYPES) -> ".mp3"
                wav && (media == "application/octet-stream" || media in WAVE_TYPES) -> ".wav"
                else -> throw SpeechFailure(SpeechProblem.Service)
            }
            SpeechAudio(bytes, ext)
        }
    }

    private suspend fun <T> post(config: SpeechConfig, path: String, body: RequestBody, accept: String, parse: (ResponseBody) -> T): T {
        val request = Request.Builder().url(config.base.newBuilder().addPathSegment("audio").addPathSegment(path).build())
            .header("Accept", accept)
            .apply { config.token?.let { header("Authorization", "Bearer $it") } }
            .post(object : RequestBody() {
                override fun isOneShot() = true
                override fun contentType() = body.contentType()
                override fun contentLength() = body.contentLength()
                override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
            }).build()
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resumeWithException(SpeechFailure(SpeechProblem.Network))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw SpeechFailure(when (it.code) {
                                401, 403 -> SpeechProblem.Auth
                                413 -> SpeechProblem.TooLarge
                                else -> SpeechProblem.Service
                            })
                            parse(it.body)
                        }
                    }
                    result.fold(cont::resume) { e ->
                        cont.resumeWithException(e as? SpeechFailure ?: SpeechFailure(if (e is IOException) SpeechProblem.Network else SpeechProblem.Service))
                    }
                }
            })
        }
    }

    private fun bounded(body: ResponseBody, max: Long): ByteArray {
        if (body.contentLength() > max) throw SpeechFailure(SpeechProblem.TooLarge)
        val source = body.source()
        if (source.request(max + 1)) throw SpeechFailure(SpeechProblem.TooLarge)
        return source.readByteArray()
    }

    private fun ByteArray.has(at: Int, magic: String) = size >= at + magic.length && magic.indices.all { this[at + it] == magic[it].code.toByte() }

    private companion object {
        val MPEG_TYPES = setOf("audio/mpeg", "audio/mp3")
        val WAVE_TYPES = setOf("audio/wav", "audio/wave", "audio/x-wav", "audio/vnd.wave")
        val AUDIO_TYPES = MPEG_TYPES + WAVE_TYPES + "application/octet-stream"
    }
}