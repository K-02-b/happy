package com.slopus.happy.speech

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class SpeechHttpTest {
    @Test fun normalizesBaseAndRejectsUnsafeForms() {
        assertEquals("https://example.test/v1", speechBase("https://example.test")?.toString())
        assertEquals("https://example.test/v1", speechBase("https://example.test/v1/")?.toString())
        assertEquals("https://example.test/prefix/v1", speechBase("https://example.test/prefix/v1/")?.toString())
        assertEquals("https://example.test/api", speechBase("https://example.test/api")?.toString())
        for (url in listOf("", "http://example.test", "https://token@example.test", "https://@example.test", "https://example.test?", "https://example.test/#", "https://example.test/\napi", "https://example.test\\path")) {
            assertNull(url, speechBase(url))
        }
        assertFalse(validSpeechToken("first\r\nsecond"))
    }

    @Test fun postsAudioContractWithoutHappyCredentials() = runBlocking {
        withServer { server, http ->
            val root = config(server, "", "mock-token")
            server.enqueue(json("{\"text\":\"你好\"}"))
            assertEquals("你好", http.transcribe(root, "mock-media".encodeToByteArray()))
            val stt = server.takeRequest()
            assertEquals("POST", stt.method)
            assertTrue(stt.requestLine.contains(" /v1/audio/transcriptions "))
            assertEquals("Bearer mock-token", stt.headers["Authorization"])
            assertNull(stt.headers["X-Happy-Client"])
            assertNull(stt.headers["Cookie"])
            assertTrue(stt.headers["Content-Type"]!!.startsWith("multipart/form-data; boundary="))
            val multipart = stt.body!!.utf8()
            for (field in listOf("name=\"model\"", "mock-stt", "name=\"file\"", "filename=\"speech.m4a\"", "audio/mp4", "mock-media")) assertTrue(field, multipart.contains(field))

            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "audio/mpeg").body("ID3mock").build())
            val audio = http.synthesize(config(server, "/custom/v1/"), "选中的回复")
            assertEquals(".mp3", audio.extension)
            assertEquals("ID3mock", audio.bytes.decodeToString())
            val tts = server.takeRequest()
            assertEquals("POST", tts.method)
            assertTrue(tts.requestLine.contains(" /custom/v1/audio/speech "))
            assertNull(tts.headers["Authorization"])
            assertEquals("{\"model\":\"mock-tts\",\"input\":\"选中的回复\",\"voice\":\"mock-voice\",\"response_format\":\"mp3\"}", tts.body!!.utf8())
        }
    }

    @Test fun failuresAreBoundedAndNeverForwardRedirects() = runBlocking {
        withServer { server, http ->
            val c = config(server, "/v1", "mock-token")
            failure(SpeechProblem.TooLarge) { http.transcribe(c, ByteArray(MAX_RECORD_BYTES + 1)) }
            failure(SpeechProblem.TooLarge) { http.synthesize(c, "x".repeat(MAX_REPLY_CHARS + 1)) }
            assertEquals(0, server.requestCount)
            for ((status, problem) in listOf(401 to SpeechProblem.Auth, 404 to SpeechProblem.Service, 413 to SpeechProblem.TooLarge, 503 to SpeechProblem.Service)) {
                server.enqueue(MockResponse.Builder().code(status).body("opaque test error").build())
                failure(problem) { http.synthesize(c, "one") }
            }
            server.enqueue(MockResponse.Builder().code(307).addHeader("Location", "/unexpected").build())
            failure(SpeechProblem.Service) { http.synthesize(c, "one") }
            assertEquals(5, server.requestCount)
            server.enqueue(json("{\"text\":true}"))
            failure(SpeechProblem.Service) { http.transcribe(c, byteArrayOf(1)) }
            server.enqueue(json("{\"text\":\"   \"}"))
            failure(SpeechProblem.Empty) { http.transcribe(c, byteArrayOf(1)) }
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").chunkedBody("x".repeat(100_000), 2048).build())
            failure(SpeechProblem.TooLarge) { http.transcribe(c, byteArrayOf(1)) }
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "audio/mpeg").addHeader("Content-Length", MAX_SPEECH_BYTES + 1).build())
            failure(SpeechProblem.TooLarge) { http.synthesize(c, "one") }
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "audio/mpeg").body("<html>").build())
            failure(SpeechProblem.Service) { http.synthesize(c, "one") }
        }
    }

    @Test fun normalTrustRejectsUnknownTlsAndReadingCanBeCancelled() = runBlocking {
        withServer { server, http ->
            val c = config(server, "", "mock-token")
            failure(SpeechProblem.Network) { SpeechHttp().synthesize(c, "not delivered") }
            assertEquals(0, server.requestCount)
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "audio/wav").body("RIFF1234WAVEmock").bodyDelay(1, TimeUnit.SECONDS).build())
            assertNull(withTimeoutOrNull(100) { http.synthesize(c, "cancelled") })
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/octet-stream").body("RIFF1234WAVEmock").build())
            assertEquals(".wav", http.synthesize(c, "one").extension)
        }
    }

    private fun config(server: MockWebServer, path: String, token: String? = null) = SpeechConfig(
        requireNotNull(speechBase("https://localhost:${server.port}$path")), "mock-stt", "mock-tts", "mock-voice", token,
    )

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private suspend fun failure(expected: SpeechProblem, action: suspend () -> Unit) {
        try { action(); fail("Expected $expected") }
        catch (e: SpeechFailure) { assertEquals(expected, e.problem); assertNull(e.message); assertNull(e.cause) }
    }

    private suspend fun withServer(action: suspend (MockWebServer, SpeechHttp) -> Unit) {
        val cert = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverKeys = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientKeys = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val http = SpeechHttp(OkHttpClient.Builder().sslSocketFactory(clientKeys.sslSocketFactory(), clientKeys.trustManager).build())
        MockWebServer().use { server -> server.useHttps(serverKeys.sslSocketFactory()); server.start(); action(server, http) }
    }
}