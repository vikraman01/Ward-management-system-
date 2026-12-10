package com.wardmanagement.app

import android.content.Context
import android.util.Base64
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Telegram Bot API integration. The bot token is encrypted with an Android Keystore
 * AES-GCM key and is never placed in WorkManager input data or source control.
 */
internal object TelegramConfigStore {
    private const val PREFS = "telegram_upload_config"
    private const val KEY_ALIAS = "ward_manager_telegram_aes"
    private const val TOKEN = "encrypted_bot_token"
    private const val CHAT = "channel_id"
    private const val AUTO = "auto_upload"
    private const val PROTECT = "protect_content"
    private const val CONFIGURED = "configured"

    fun importConfig(context: Context, jsonText: String) {
        val json = JSONObject(jsonText)
        val token = json.optString("bot_token").trim()
        val channel = json.optString("channel_id").trim()
        require(token.matches(Regex("[0-9]{5,}:[A-Za-z0-9_-]{20,}"))) {
            "Invalid bot_token in configuration file."
        }
        require(channel.isNotBlank()) { "channel_id is missing from configuration." }
        val encrypted = encrypt(token)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(TOKEN, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(CHAT, channel)
            .putBoolean(AUTO, json.optBoolean("auto_upload", true))
            .putBoolean(PROTECT, json.optBoolean("protect_content", true))
            .putBoolean(CONFIGURED, true)
            .apply()
    }

    fun isConfigured(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(CONFIGURED, false)

    fun autoUploadEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean(CONFIGURED, false) && prefs.getBoolean(AUTO, true)
    }

    fun status(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(CONFIGURED, false)) return "Telegram is not configured"
        return "Telegram configured • " + if (prefs.getBoolean(AUTO, true)) "automatic upload ON" else "automatic upload OFF"
    }

    fun credentials(context: Context): Triple<String, String, Boolean> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val encoded = requireNotNull(prefs.getString(TOKEN, null)) { "Telegram bot token is not configured." }
        val encrypted = Base64.decode(encoded, Base64.NO_WRAP)
        val token = decrypt(encrypted)
        val channel = requireNotNull(prefs.getString(CHAT, null)) { "Telegram channel ID is not configured." }
        return Triple(token, channel, prefs.getBoolean(PROTECT, true))
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(value: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return cipher.iv + encrypted
    }

    private fun decrypt(value: ByteArray): String {
        require(value.size > 12) { "Stored Telegram configuration is invalid. Import it again." }
        val iv = value.copyOfRange(0, 12)
        val encrypted = value.copyOfRange(12, value.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }
}

internal object TelegramUploadQueue {
    fun enqueue(context: Context, file: File) {
        if (!TelegramConfigStore.autoUploadEnabled(context)) return
        val input = Data.Builder().putString("file_path", file.absolutePath).build()
        val request = OneTimeWorkRequestBuilder<TelegramUploadWorker>()
            .setInputData(input)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "telegram_upload_${file.name}",
            ExistingWorkPolicy.KEEP,
            request
        )
    }
}

internal class TelegramUploadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val filePath = inputData.getString("file_path") ?: return Result.failure()
            val file = File(filePath)
            if (!file.exists() || file.length() == 0L) return Result.failure()
            // Telegram's standard hosted Bot API currently accepts uploads up to 50 MB.
            if (file.length() > 50L * 1024L * 1024L) {
                return Result.failure(Data.Builder().putString("reason", "File exceeds Telegram Bot API 50 MB upload limit").build())
            }
            val (token, channel, protectContent) = TelegramConfigStore.credentials(applicationContext)
            uploadDocument(token, channel, protectContent, file)
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 5) Result.retry()
            else Result.failure(Data.Builder().putString("reason", e.message ?: "Telegram upload failed").build())
        }
    }

    private fun uploadDocument(token: String, channel: String, protect: Boolean, file: File) {
        val boundary = "WardManagerBoundary${System.currentTimeMillis()}"
        val connection = (URL("https://api.telegram.org/bot$token/sendDocument").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            connection.outputStream.buffered().use { output ->
                fun field(name: String, value: String) {
                    output.write("--$boundary\r\n".toByteArray())
                    output.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
                    output.write(value.toByteArray(Charsets.UTF_8))
                    output.write("\r\n".toByteArray())
                }
                field("chat_id", channel)
                field("protect_content", protect.toString())
                output.write("--$boundary\r\n".toByteArray())
                val safeName = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                output.write("Content-Disposition: form-data; name=\"document\"; filename=\"$safeName\"\r\n".toByteArray())
                output.write("Content-Type: application/octet-stream\r\n\r\n".toByteArray())
                file.inputStream().buffered().use { it.copyTo(output) }
                output.write("\r\n--$boundary--\r\n".toByteArray())
            }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            val response = runCatching { JSONObject(body) }.getOrNull()
            if (code !in 200..299 || response?.optBoolean("ok") != true) {
                throw IllegalStateException(response?.optString("description")?.takeIf { it.isNotBlank() }
                    ?: "Telegram upload failed (HTTP $code)")
            }
        } finally {
            connection.disconnect()
        }
    }
}
