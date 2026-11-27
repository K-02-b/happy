package com.slopus.happy.speech

import android.content.Context
import android.util.AtomicFile
import com.slopus.happy.auth.AndroidKeyStoreKeys
import com.slopus.happy.auth.SecureStoreKeys
import java.io.File
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Not included in local/account preferences or Android backups. No credential is returned to the form. */
internal class SpeechSettings(dir: File, private val keys: SecureStoreKeys) {
    constructor(context: Context) : this(context.noBackupFilesDir, AndroidKeyStoreKeys())

    private val file = AtomicFile(File(dir, "agent-speech.json"))

    @Serializable
    internal class Form(val url: String = "", val stt: String = "", val tts: String = "", val voice: String = "")

    @Serializable
    private class Saved(val form: Form = Form(), val sealed: String? = null)

    internal class Summary(val form: Form, val hasToken: Boolean) {
        val configured get() = speechBase(form.url) != null && listOf(form.stt, form.tts, form.voice).all(::validVoiceName)
    }

    @Synchronized private fun read(): Saved = try {
        file.openRead().use {
            val bytes = it.readNBytesCompat(16 * 1024 + 1)
            if (bytes.size > 16 * 1024) throw SpeechFailure(SpeechProblem.Storage)
            Json.decodeFromString<Saved>(bytes.decodeToString())
        }
    } catch (_: java.io.FileNotFoundException) {
        Saved()
    }

    suspend fun summary(): Summary = withContext(Dispatchers.IO) {
        read().let { Summary(it.form, it.sealed != null) }
    }

    suspend fun config(): SpeechConfig = withContext(Dispatchers.IO) { loadConfig() }

    @Synchronized private fun loadConfig(): SpeechConfig {
        val saved = read()
        val form = saved.form
        val base = speechBase(form.url) ?: throw SpeechFailure(SpeechProblem.Invalid)
        if (!listOf(form.stt, form.tts, form.voice).all(::validVoiceName)) throw SpeechFailure(SpeechProblem.Invalid)
        val token = saved.sealed?.let { encoded ->
            try {
                val blob = Base64.getDecoder().decode(encoded)
                val cipher = Cipher.getInstance(CIPHER)
                cipher.init(Cipher.DECRYPT_MODE, keys.secretKey(KEY) ?: throw SpeechFailure(SpeechProblem.Storage), GCMParameterSpec(128, blob, 0, IV_BYTES))
                cipher.updateAAD(base.toString().encodeToByteArray())
                cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES).decodeToString().takeIf(::validSpeechToken)
                    ?: throw SpeechFailure(SpeechProblem.Storage)
            } catch (_: Exception) {
                throw SpeechFailure(SpeechProblem.Storage)
            }
        }
        return SpeechConfig(base, form.stt, form.tts, form.voice, token)
    }

    /** Empty token keeps the old one only at the exact same normalized API prefix. */
    suspend fun save(form: Form, replacement: String, removeToken: Boolean) = withContext(Dispatchers.IO) {
        write(form, replacement.trim(), removeToken)
    }

    @Synchronized private fun write(form: Form, replacement: String, removeToken: Boolean) {
        val base = if (form.url.isBlank()) null else speechBase(form.url) ?: throw SpeechFailure(SpeechProblem.Invalid)
        val fields = listOf(form.stt.trim(), form.tts.trim(), form.voice.trim())
        if (base != null && (!fields.all(::validVoiceName) || !validSpeechToken(replacement))) throw SpeechFailure(SpeechProblem.Invalid)
        val saved = if (base == null) {
            Saved() // An empty base disables speech and clears its token.
        } else {
            val normalized = Form(base.toString(), fields[0], fields[1], fields[2])
            val sealed = when {
                replacement.isNotEmpty() -> {
                    val cipher = Cipher.getInstance(CIPHER)
                    cipher.init(Cipher.ENCRYPT_MODE, keys.secretKey(KEY) ?: keys.createSecretKey(KEY))
                    cipher.updateAAD(normalized.url.encodeToByteArray())
                    Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(replacement.encodeToByteArray()))
                }
                removeToken -> null
                else -> read().takeIf { it.form.url == normalized.url }?.sealed
            }
            Saved(normalized, sealed)
        }
        val stream = file.startWrite()
        try {
            stream.write(Json.encodeToString(saved).encodeToByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val buffer = ByteArray(limit)
        var total = 0
        while (total < limit) {
            val read = read(buffer, total, limit - total)
            if (read < 0) break
            total += read
        }
        return buffer.copyOf(total)
    }

    private companion object {
        const val KEY = "agent-speech-token-v1"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}