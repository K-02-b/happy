# Android 自托管语音 / Self-hosted speech

This is turn-based speech in Android Happy Agent conversations (Happy Protocol V2), not a realtime call. The existing Happy Agent conversation handles the message; the speech service does not need a chat/LLM endpoint. Happy CLI relay voice remains disabled; iOS is unchanged.

## 手机端设置 / Android setup

1. Open the Happy Agent home voice button, or Settings → Voice (设置 → 语音).
2. Set the HTTPS API base, transcription model ID, synthesis model ID and voice ID provided by your service. Optionally enter a dedicated speech bearer token; do not enter a Happy Agent pairing code, Happy CLI credentials or an unrelated API key.
3. In a conversation, with an empty draft, tap the microphone in the header, then tap the stop button to transcribe. Granting OS permission does not start recording; return to the chat and tap again. Review/edit the local draft, then use normal Send. To read a reply, hold the completed assistant text and select **Read aloud**. Use the header stop button to cancel a pending request or stop playback.

All Happy Agent connections in this installation share the device-local config. With no stored config (fresh install or after clearing the URL and saving), chat speech controls are absent, no speech network request or permission request is made, and there is no hosted fallback. Saving does not probe the endpoint. Settings are private and excluded from backup; only ciphertext of the token is stored, bound to the normalized API base with Android Keystore AES-GCM. A blank token keeps it at the exact same normalized base; changing the base removes it unless you explicitly enter a replacement. The form never displays a previous token. Use the remove checkbox to clear it at the same base.

The URL must be reachable **from the phone** (LAN/VPN/public hostname or IP) and the TLS certificate must be trusted by Android and match that hostname or, for an IP, its IP SAN. `localhost` / `127.0.0.1` on a phone is the phone itself, not the Happy Agent host. Use a trusted TLS reverse proxy if your speech process listens on host-local HTTP. No cleartext, custom trust bypass, credentials in URL, query strings, fragments, redirect following or failover. If local network access is restricted by Android or device policy, use a permitted network/host; there is no bypass.

## Server contract

Serve both `POST` routes under the same configured API base (OpenAI-compatible audio shape only). `https://speech.example.net` and `https://speech.example.net/v1/` target `/v1/audio/...`. A nonempty path is the explicit API base: `https://speech.example.net/team/v1/` targets `/team/v1/audio/...`, and `https://speech.example.net/speech-api` targets `/speech-api/audio/...` without adding another `/v1`.

| Route | Request | Successful response |
| --- | --- | --- |
| `/audio/transcriptions` | `multipart/form-data`, `model` string and `file` named `speech.m4a`, `audio/mp4` (AAC-LC in MPEG-4; requested mono 16 kHz) | `application/json`, UTF-8 JSON object `{"text":"example transcript"}` with a nonblank string |
| `/audio/speech` | `application/json`, `{"model":"example-tts","input":"Selected reply","voice":"example-voice","response_format":"mp3"}` | Binary `audio/mpeg` (MP3 preferred); playable WAV with `audio/wav` is also accepted. `application/octet-stream` works only with recognizable MP3/WAV bytes. No JSON/base64 or generated URL. |

When set, `Authorization: Bearer <dedicated-speech-token>` is sent only to the configured base's routes. `401`/`403` mean auth failure; `413` is a size error. Other non-2xx (including 404/wrong API prefix), incompatible MIME/response data and TLS/network failures produce local messages; backend error bodies are not displayed or logged. For deployment, terminate TLS on an address the phone can reach, allow both POST paths without redirection, forward the headers and body unchanged, and choose model IDs that match the server. Configure your service and proxy not to log request/response bodies or authorization headers.

Client limits: capture up to 60 seconds (reaching the limit discards, never uploads); up to 2 MiB of M4A; up to 96 KiB of transcription JSON and 12,000 UTF-16 code units of transcript; up to 4,000 UTF-16 code units of TTS input (no truncation), 8 MiB audio and 120 seconds of playback. Requests have 8-second connection, 15-second write, 35-second read and 45-second total deadlines, and don't retry. The phone sends only the one explicitly selected assistant text row (its source Markdown, which can contain visible code or link destinations, not hidden reasoning, tool results, attachments or history). Audio is temporary; the editable transcription stays on the screen, without syncing via the normal draft API. It is not inserted over existing text. Canceling stops local I/O/playback; it cannot retract data already received by your own server.

Use synthetic files for server integration checks, for example:

```sh
curl --fail-with-body -F model=example-stt -F 'file=@sample.m4a;type=audio/mp4' \
  https://speech.example.net/v1/audio/transcriptions
curl --fail-with-body -H 'Content-Type: application/json' \
  -d '{"model":"example-tts","input":"Synthetic test","voice":"example-voice","response_format":"mp3"}' \
  https://speech.example.net/v1/audio/speech --output sample.mp3
```

If the endpoint requires auth, add the dedicated Authorization header using a secure local secret mechanism. These examples don't deploy anything.

## Build and validation

The Dev (`debug`) build defaults to self-hosted speech; `-Phappy.selfHostedSpeech=true` explicitly selects it for any build. Existing upstream `release`, `preview`, and `bench` default to hosted agent calls and retain their original settings and offers. To test that upstream path in debug, use `-Phappy.selfHostedSpeech=false` along with the existing hosted ID/fixtures. In fork mode the hosted ID is ignored, and debug hosted-call hooks are not registered by Agent Home. None of these switches turns on relay voice.

JVM loopback uses synthetic bytes, a short-lived TLS certificate and a test-only trust manager. It checks the HTTP contract and transport limits/security, not audio recording/decoding. Coroutine fakes cover duplicate actions, time limit, stale draft rejection and cancellation. For a device check (only when explicitly approved), use a separate test conversation and your test speech endpoint, grant mic permission, record synthetic audio, review/edit the result, and verify neither another draft nor the agent receives it automatically. Test selecting a reply, stopping playback, moving away and switching account/backgrounding mid-operation; then try no configuration, bad TLS, and invalid credentials. Device microphone routing, certificate store and decoded playback must be validated on the intended phone; passing a loopback test does not establish those.