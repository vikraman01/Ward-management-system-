package com.wardmanagement.app

import android.content.Context
import android.util.Base64
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.ExistingWorkPolicy
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

object TelegramConfigStore {
    private const val PREFS = "telegram_upload_config"
    private const val KEY_TOKEN = "encrypted_bot_token"
    private const val KEY_CHANNEL = "channel_id"
    private const val KEY_AUTO = "auto_upload"
    private const val KEY_PROTECT = "protect_content"
    private const val KEY_INCLUDE_DETAILS = "include_patient_details_in_caption"
    private const val KEY_API_ID = "encrypted_telethon_api_id"
    private const val KEY_API_HASH = "encrypted_telethon_api_hash"
    private const val KEY_SESSION = "encrypted_telethon_session"
    private const val KEY_TELETHON_CHANNEL = "telethon_channel_id"
    private const val KEY_BACKEND_URL = "encrypted_pyrogram_backend_url"
    private const val KEY_BACKEND_KEY = "encrypted_pyrogram_backend_key"
    private const val ALIAS = "ward_manager_telegram_key"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun secretKey(): java.security.Key {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(ALIAS, null)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String {
        val combined = Base64.decode(value, Base64.NO_WRAP)
        require(combined.size > 12) { "Stored Telegram credential is invalid" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, combined.copyOfRange(0, 12)))
        return cipher.doFinal(combined.copyOfRange(12, combined.size)).toString(Charsets.UTF_8)
    }

    fun importConfig(context: Context, jsonText: String) {
        val json = JSONObject(jsonText)
        val telethon = json.optJSONObject("telethon") ?: json
        val apiId = telethon.optInt("api_id", 0)
        val apiHash = telethon.optString("api_hash").trim()
        val session = telethon.optString("session_string").trim()
        val telethonChannel = telethon.optString("channel_id").trim()
        val hasAnyTelethonField = apiId != 0 || apiHash.isNotBlank() || session.isNotBlank() ||
            (json.optJSONObject("telethon") != null && telethonChannel.isNotBlank())
        val telethonConfigured = apiId > 0 && apiHash.isNotBlank() && session.isNotBlank() && telethonChannel.isNotBlank()
        require(!hasAnyTelethonField || telethonConfigured) {
            "Telethon configuration is incomplete. Provide api_id, api_hash, session_string and channel_id together."
        }

        val token = json.optString("bot_token").trim()
        val botChannel = json.optString("bot_channel_id", json.optString("channel_id")).trim()
        val hasAnyBotField = token.isNotBlank() || json.has("bot_channel_id") && botChannel.isNotBlank()
        val botConfigured = token.isNotBlank() && botChannel.isNotBlank()
        require(!hasAnyBotField || botConfigured) {
            "Bot API configuration requires both bot_token and bot_channel_id."
        }

        val backend = json.optJSONObject("pyrogram_backend")
        val backendUrl = backend?.optString("base_url").orEmpty().trim().trimEnd('/')
        val backendKey = backend?.optString("api_key").orEmpty().trim()
        val hasAnyBackendField = backend != null && (backend.has("base_url") || backend.has("api_key"))
        val backendConfigured = backendUrl.isNotBlank() && backendKey.isNotBlank()
        require(!hasAnyBackendField || backendConfigured) {
            "Pyrogram backend configuration requires both base_url and api_key."
        }
        if (backendConfigured) {
            val parsed = runCatching { java.net.URI(backendUrl) }.getOrNull()
            require(parsed?.scheme.equals("https", true) && !parsed?.host.isNullOrBlank() &&
                parsed?.userInfo == null && parsed?.query == null && parsed?.fragment == null) {
                "Pyrogram backend URL must be a valid HTTPS URL without embedded credentials, query or fragment."
            }
        }

        require(telethonConfigured || botConfigured || backendConfigured) {
            "JSON must contain a complete Telethon, Bot API or Pyrogram backend configuration."
        }
        if (telethonConfigured) {
            require(apiHash.matches(Regex("[A-Fa-f0-9]{32}"))) { "Telethon api_hash must be a 32-character hexadecimal value." }
            require(session.length > 40) { "Telethon session_string appears incomplete." }
        }
        if (token.isNotBlank()) require(Regex("[0-9]{5,}:[A-Za-z0-9_-]{20,}").matches(token)) {
            "Invalid Telegram bot token in configuration"
        }

        // Import replaces the active Telegram configuration instead of silently
        // retaining old credentials for a different channel/account.
        val editor = prefs(context).edit()
            .remove(KEY_API_ID).remove(KEY_API_HASH).remove(KEY_SESSION).remove(KEY_TELETHON_CHANNEL)
            .remove(KEY_TOKEN).remove(KEY_CHANNEL)
            .remove(KEY_BACKEND_URL).remove(KEY_BACKEND_KEY)
            .putBoolean(KEY_AUTO, json.optBoolean("auto_upload", true))
            .putBoolean(KEY_PROTECT, json.optBoolean("protect_content", true))
            .putBoolean(KEY_INCLUDE_DETAILS, json.optBoolean("include_patient_details_in_caption", false))
        if (telethonConfigured) {
            editor.putString(KEY_API_ID, encrypt(apiId.toString()))
                .putString(KEY_API_HASH, encrypt(apiHash))
                .putString(KEY_SESSION, encrypt(session))
                .putString(KEY_TELETHON_CHANNEL, telethonChannel)
        }
        if (botConfigured) editor.putString(KEY_TOKEN, encrypt(token)).putString(KEY_CHANNEL, botChannel)
        if (backendConfigured) editor.putString(KEY_BACKEND_URL, encrypt(backendUrl)).putString(KEY_BACKEND_KEY, encrypt(backendKey))
        editor.apply()
    }

    fun status(context: Context): String {
        val p = prefs(context)
        val telethonReady = !p.getString(KEY_API_ID, null).isNullOrBlank() &&
            !p.getString(KEY_API_HASH, null).isNullOrBlank() && !p.getString(KEY_SESSION, null).isNullOrBlank()
        val botReady = !p.getString(KEY_TOKEN, null).isNullOrBlank() && !p.getString(KEY_CHANNEL, null).isNullOrBlank()
        val backendReady = !p.getString(KEY_BACKEND_URL, null).isNullOrBlank() &&
            !p.getString(KEY_BACKEND_KEY, null).isNullOrBlank()
        return when {
            !telethonReady && !botReady && !backendReady -> "Not configured"
            !p.getBoolean(KEY_AUTO, true) -> when {
                telethonReady -> "Telethon configured • automatic upload OFF"
                backendReady -> "Pyrogram backend configured • automatic upload OFF"
                else -> "Bot API configured • automatic upload OFF"
            }
            telethonReady -> "Telethon session configured"
            backendReady -> "Legacy Pyrogram backend configured"
            else -> "Bot API configured"
        }
    }

    fun telethonCredentials(context: Context, requireAutoUpload: Boolean = true): TelethonCredentials? {
        val p = prefs(context)
        if (requireAutoUpload && !p.getBoolean(KEY_AUTO, true)) return null
        val id = p.getString(KEY_API_ID, null) ?: return null
        val hash = p.getString(KEY_API_HASH, null) ?: return null
        val session = p.getString(KEY_SESSION, null) ?: return null
        val channel = p.getString(KEY_TELETHON_CHANNEL, null) ?: return null
        return TelethonCredentials(decrypt(id).toInt(), decrypt(hash), decrypt(session), channel)
    }

    fun clearTelethon(context: Context) {
        prefs(context).edit().remove(KEY_API_ID).remove(KEY_API_HASH).remove(KEY_SESSION)
            .remove(KEY_TELETHON_CHANNEL).apply()
    }

    fun includePatientDetailsInCaption(context: Context): Boolean =
        prefs(context).getBoolean(KEY_INCLUDE_DETAILS, false)

    fun setIncludePatientDetailsInCaption(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_INCLUDE_DETAILS, enabled).apply()
    }

    fun protectContent(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PROTECT, true)

    fun isAutoUploadReady(context: Context): Boolean {
        val p = prefs(context)
        if (!p.getBoolean(KEY_AUTO, true)) return false
        val telethonReady = !p.getString(KEY_API_ID, null).isNullOrBlank() &&
            !p.getString(KEY_API_HASH, null).isNullOrBlank() &&
            !p.getString(KEY_SESSION, null).isNullOrBlank() &&
            !p.getString(KEY_TELETHON_CHANNEL, null).isNullOrBlank()
        val botReady = !p.getString(KEY_TOKEN, null).isNullOrBlank() &&
            !p.getString(KEY_CHANNEL, null).isNullOrBlank()
        val backendReady = !p.getString(KEY_BACKEND_URL, null).isNullOrBlank() &&
            !p.getString(KEY_BACKEND_KEY, null).isNullOrBlank()
        return telethonReady || botReady || backendReady
    }

    fun credentialsForViewing(context: Context): String? {
        val encrypted = prefs(context).getString(KEY_TOKEN, null) ?: return null
        return decrypt(encrypted)
    }

    fun credentials(context: Context): Triple<String, String, Boolean>? {
        val p = prefs(context)
        val encrypted = p.getString(KEY_TOKEN, null) ?: return null
        val channel = p.getString(KEY_CHANNEL, null) ?: return null
        if (!p.getBoolean(KEY_AUTO, true)) return null
        return Triple(decrypt(encrypted), channel, p.getBoolean(KEY_PROTECT, true))
    }

    fun pyrogramBackend(context: Context, requireAutoUpload: Boolean = true): Pair<String, String>? {
        val p = prefs(context)
        if (requireAutoUpload && !p.getBoolean(KEY_AUTO, true)) return null
        val url = p.getString(KEY_BACKEND_URL, null) ?: return null
        val key = p.getString(KEY_BACKEND_KEY, null) ?: return null
        return decrypt(url).trimEnd('/') to decrypt(key)
    }
}
object TelegramUploadRegistry {
    private const val PREFS = "telegram_uploaded_file_ids"
    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Stable archive IDs prevent two records with the same filename sharing a remote reference.
    // Filename fallback preserves compatibility with archives created by earlier app versions.
    fun put(context: Context, recordId: String, filename: String, fileId: String) {
        require(recordId.isNotBlank()) { "Archive record ID is missing" }
        preferences(context).edit()
            .putString("record:$recordId", fileId)
            .putString("upload_status:$recordId", "Uploaded")
            .apply()
    }

    fun setStatus(context: Context, recordId: String, status: String) {
        if (recordId.isBlank()) return
        preferences(context).edit()
            .putString("upload_status:$recordId", status.take(48))
            .apply()
    }

    fun status(context: Context, recordId: String): String =
        preferences(context).getString("upload_status:$recordId", "Not queued").orEmpty()

    fun put(context: Context, filename: String, fileId: String) {
        preferences(context).edit().putString(filename, fileId).apply()
    }

    fun get(context: Context, recordId: String, filename: String): String =
        preferences(context).getString("record:$recordId", null)
            ?: preferences(context).getString(filename, "").orEmpty()

    fun get(context: Context, filename: String): String =
        preferences(context).getString(filename, "").orEmpty()

    fun remove(context: Context, recordId: String) {
        preferences(context).edit().remove("record:$recordId")
            .remove("upload_status:$recordId").apply()
    }
}

object TelegramRemoteFile {
    private fun temporaryDownloadFolder(context: Context): File {
        val folder = File(context.cacheDir, "telegram_downloads").apply { mkdirs() }
        val cutoff = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
        folder.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
        return folder
    }

    fun download(context: Context, fileId: String, originalName: String): File {
        if (fileId.startsWith("telethon:")) {
            val credentials = TelegramConfigStore.telethonCredentials(context, requireAutoUpload = false)
                ?: throw IllegalStateException("Telethon session configuration is missing")
            val messageId = fileId.removePrefix("telethon:")
            require(messageId.matches(Regex("[0-9]+"))) { "Invalid Telethon message reference" }
            val safeName = originalName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val folder = temporaryDownloadFolder(context)
            val output = File(folder, "telegram_view_${UUID.randomUUID()}_$safeName")
            return try {
                TelethonRuntime.download(context, credentials, messageId, output)
            } catch (e: Exception) {
                output.delete()
                throw e
            }
        }
        if (fileId.startsWith("pyrogram:")) {
            val backend = TelegramConfigStore.pyrogramBackend(context, requireAutoUpload = false)
                ?: throw IllegalStateException("Pyrogram backend configuration is missing")
            val messageId = fileId.removePrefix("pyrogram:")
            require(messageId.matches(Regex("[0-9]+"))) { "Invalid Pyrogram message reference" }
            val safeName = originalName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val folder = temporaryDownloadFolder(context)
            val output = File(folder, "telegram_view_${UUID.randomUUID()}_$safeName")
            val connection = (URL("${backend.first}/download/$messageId").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("X-API-Key", backend.second)
                connectTimeout = 30000
                readTimeout = 600000
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299) {
                    val message = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IllegalStateException("Pyrogram download failed (HTTP $code): $message")
                }
                connection.inputStream.use { input -> output.outputStream().buffered().use { input.copyTo(it) } }
                if (!output.exists() || output.length() == 0L) {
                    throw IllegalStateException("Downloaded Telegram file is empty")
                }
                return output
            } catch (e: Exception) {
                output.delete()
                throw e
            } finally {
                connection.disconnect()
            }
        }
        val token = TelegramConfigStore.credentialsForViewing(context)
            ?: throw IllegalStateException("Telegram configuration is missing")
        val encodedId = java.net.URLEncoder.encode(fileId, "UTF-8")
        val api = URL("https://api.telegram.org/bot$token/getFile?file_id=$encodedId").openConnection() as HttpURLConnection
        api.connectTimeout = 20000
        api.readTimeout = 30000
        val apiResponse = try {
            val code = api.responseCode
            val stream = if (code in 200..299) api.inputStream else api.errorStream
            stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            api.disconnect()
        }
        val json = JSONObject(apiResponse)
        if (!json.optBoolean("ok")) throw IllegalStateException(json.optString("description", "Telegram getFile failed"))
        val path = json.getJSONObject("result").getString("file_path")
        val safeName = originalName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val folder = temporaryDownloadFolder(context)
        val output = File(folder, "telegram_view_${UUID.randomUUID()}_$safeName")
        val download = URL("https://api.telegram.org/file/bot$token/$path").openConnection() as HttpURLConnection
        download.connectTimeout = 20000
        download.readTimeout = 120000
        try {
            val code = download.responseCode
            if (code !in 200..299) {
                val message = download.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IllegalStateException("Telegram file download failed (HTTP $code): $message")
            }
            download.inputStream.use { input -> output.outputStream().use { input.copyTo(it) } }
            if (!output.exists() || output.length() == 0L) {
                throw IllegalStateException("Downloaded Telegram file is empty")
            }
            return output
        } catch (e: Exception) {
            output.delete()
            throw e
        } finally {
            download.disconnect()
        }
    }
}

object TelegramUploadQueue {
    fun enqueue(
        context: Context,
        file: File,
        patientName: String,
        age: String,
        sex: String,
        ip: String,
        date: String,
        view: String,
        notes: String,
        recordId: String = file.name
    ) {
        if (!file.exists() || !file.isFile || file.length() == 0L || recordId.isBlank()) return
        val previousStatus = TelegramUploadRegistry.status(context, recordId)
        if (previousStatus !in setOf("Queued", "Uploading", "Retrying")) {
            TelegramUploadRegistry.setStatus(context, recordId, "Queued")
        }
        val request = OneTimeWorkRequestBuilder<TelegramUploadWorker>()
            .setInputData(Data.Builder()
                .putString(TelegramUploadWorker.KEY_PATH, file.absolutePath)
                .putString(TelegramUploadWorker.KEY_RECORD_ID, recordId.take(128))
                // WorkManager Data is limited to roughly 10 KB. Keep backup metadata
                // bounded; the full notes remain safely stored in the local archive index.
                .putString("patient_name", patientName.take(256)).putString("patient_age", age.take(32))
                .putString("patient_sex", sex.take(32)).putString("patient_ip", ip.take(96))
                .putString("study_date", date.take(32)).putString("view", view.take(96))
                .putString("notes", notes.take(1000)).build())
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "telegram_upload_$recordId",
            ExistingWorkPolicy.KEEP,
            request
        )
    }
}

class TelegramUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val file = File(inputData.getString(KEY_PATH).orEmpty())
            val recordId = inputData.getString(KEY_RECORD_ID).orEmpty().ifBlank { file.name }
            if (!file.exists() || !file.isFile || file.length() == 0L) {
                TelegramUploadRegistry.setStatus(applicationContext, recordId, "Local file missing")
                return@withContext Result.failure()
            }
            val telethon = TelegramConfigStore.telethonCredentials(applicationContext)
            val backend = TelegramConfigStore.pyrogramBackend(applicationContext)
            val credentials = TelegramConfigStore.credentials(applicationContext)
            if (file.length() > BOT_API_MAX_BYTES && telethon == null && backend == null) {
                TelegramUploadRegistry.setStatus(applicationContext, recordId, "Needs Telethon/Pyrogram")
                return@withContext Result.failure(
                    Data.Builder().putString("message", "File exceeds the 50 MB hosted Bot API limit. Import a Telethon session or configure the legacy upload backend.").build()
                )
            }
            if (telethon == null && backend == null && credentials == null) {
                TelegramUploadRegistry.setStatus(applicationContext, recordId, "Not configured")
                return@withContext Result.failure()
            }
            TelegramUploadRegistry.setStatus(applicationContext, recordId, "Uploading")
            val protect = TelegramConfigStore.protectContent(applicationContext)
            val includeDetails = TelegramConfigStore.includePatientDetailsInCaption(applicationContext)
            val caption = buildString {
                if (includeDetails) {
                    append("Patient: ").append(inputData.getString("patient_name").orEmpty())
                    append("\nAge: ").append(inputData.getString("patient_age").orEmpty().ifBlank { "Not recorded" })
                    append("\nSex: ").append(inputData.getString("patient_sex").orEmpty().ifBlank { "Not recorded" })
                    append("\nIP No: ").append(inputData.getString("patient_ip").orEmpty().ifBlank { "Not recorded" })
                    inputData.getString("notes")?.takeIf { it.isNotBlank() }?.let { append("\nNotes: ").append(it) }
                } else {
                    append("Ward Manager imaging backup")
                }
                append("\nDate: ").append(inputData.getString("study_date").orEmpty())
                append("\nStudy: ").append(inputData.getString("view").orEmpty())
            }
            val safeCaption = if (caption.length > 1024) caption.take(1021) + "…" else caption
            val telegramFileId = if (telethon != null) {
                "telethon:" + TelethonRuntime.upload(applicationContext, telethon, file, safeCaption)
            } else if (file.length() > BOT_API_MAX_BYTES) {
                uploadViaPyrogram(file, backend!!, protect, safeCaption, includeDetails)
            } else if (credentials != null) {
                upload(file, credentials.first, credentials.second, protect, safeCaption)
            } else {
                uploadViaPyrogram(file, backend!!, protect, safeCaption, includeDetails)
            }
            TelegramUploadRegistry.put(applicationContext, recordId, file.name, telegramFileId)
            Result.success()
        } catch (cancelled: CancellationException) {
            val recordId = inputData.getString(KEY_RECORD_ID).orEmpty()
            TelegramUploadRegistry.setStatus(applicationContext, recordId, "Paused")
            throw cancelled
        } catch (e: Exception) {
            val recordId = inputData.getString(KEY_RECORD_ID).orEmpty()
            return@withContext if (runAttemptCount < 5) {
                TelegramUploadRegistry.setStatus(applicationContext, recordId, "Retrying")
                Result.retry()
            } else {
                TelegramUploadRegistry.setStatus(applicationContext, recordId, "Failed")
                Result.failure(Data.Builder().putString("message", e.message ?: "Telegram upload failed").build())
            }
        }
    }

    private fun uploadViaPyrogram(
        file: File,
        backend: Pair<String, String>,
        protect: Boolean,
        caption: String,
        includePatientDetails: Boolean
    ): String {
        val boundary = "WardManagerPyrogram${System.currentTimeMillis()}"
        val connection = (URL("${backend.first}/upload").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30000
            readTimeout = 600000
            setRequestProperty("X-API-Key", backend.second)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setChunkedStreamingMode(1024 * 1024)
        }
        DataOutputStream(connection.outputStream).use { out ->
            fun field(name: String, value: String) {
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
                out.write(value.toByteArray(Charsets.UTF_8))
                out.writeBytes("\r\n")
            }
            field("patient_name", if (includePatientDetails) inputData.getString("patient_name").orEmpty() else "")
            field("patient_age", if (includePatientDetails) inputData.getString("patient_age").orEmpty() else "")
            field("patient_sex", if (includePatientDetails) inputData.getString("patient_sex").orEmpty() else "")
            field("patient_ip", if (includePatientDetails) inputData.getString("patient_ip").orEmpty() else "")
            field("study_date", inputData.getString("study_date").orEmpty())
            field("view", inputData.getString("view").orEmpty())
            field("notes", if (includePatientDetails) inputData.getString("notes").orEmpty() else "")
            field("protect_content", protect.toString())
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\n")
            out.writeBytes("Content-Type: application/octet-stream\r\n\r\n")
            file.inputStream().buffered().use { it.copyTo(out) }
            out.writeBytes("\r\n--$boundary--\r\n")
        }
        val code = connection.responseCode
        val response = (if (code in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        connection.disconnect()
        val json = JSONObject(response)
        if (code !in 200..299 || !json.optBoolean("ok", false)) {
            throw IllegalStateException(json.optString("detail", "Pyrogram upload failed (HTTP $code)"))
        }
        return json.optString("telegram_ref").takeIf { it.startsWith("pyrogram:") }
            ?: throw IllegalStateException("Pyrogram service did not return a Telegram reference")
    }

    private fun upload(file: File, token: String, channel: String, protect: Boolean, caption: String): String {
        val boundary = "WardManager${System.currentTimeMillis()}"
        val connection = (URL("https://api.telegram.org/bot$token/sendDocument").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        DataOutputStream(connection.outputStream).use { out ->
            fun field(name: String, value: String) {
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
                out.write(value.toByteArray(Charsets.UTF_8))
                out.writeBytes("\r\n")
            }
            field("chat_id", channel)
            field("protect_content", protect.toString())
            field("caption", caption)
            out.writeBytes("--$boundary\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"document\"; filename=\"${file.name}\"\r\n")
            out.writeBytes("Content-Type: application/octet-stream\r\n\r\n")
            file.inputStream().buffered().use { it.copyTo(out) }
            out.writeBytes("\r\n--$boundary--\r\n")
            out.flush()
        }
        val code = connection.responseCode
        val response = (if (code in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        connection.disconnect()
        val json = JSONObject(response)
        if (code !in 200..299 || !json.optBoolean("ok", false)) {
            throw IllegalStateException(json.optString("description", "Telegram API error (HTTP $code)"))
        }
        val result = json.optJSONObject("result") ?: throw IllegalStateException("Telegram response has no result")
        val document = result.optJSONObject("document") ?: result.optJSONObject("video")
            ?: throw IllegalStateException("Telegram response has no document/video")
        return document.optString("file_id").takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Telegram did not return a file_id")
    }

    companion object {
        const val KEY_PATH = "file_path"
        const val KEY_RECORD_ID = "record_id"
        private const val BOT_API_MAX_BYTES = 50L * 1024L * 1024L
    }
}
