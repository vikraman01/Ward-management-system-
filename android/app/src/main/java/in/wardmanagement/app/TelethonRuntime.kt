package com.wardmanagement.app

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

data class TelethonCredentials(
    val apiId: Int,
    val apiHash: String,
    val sessionString: String,
    val channelId: String
)

object TelethonRuntime {
    private fun python(context: Context): Python {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context.applicationContext))
        return Python.getInstance()
    }

    @Synchronized
    fun testConnection(context: Context, credentials: TelethonCredentials): String {
        val result = python(context).getModule("telethon_bridge").callAttr(
            "test_connection",
            credentials.apiId,
            credentials.apiHash,
            credentials.sessionString,
            credentials.channelId
        )
        return result.toString()
    }

    @Synchronized
    fun upload(
        context: Context,
        credentials: TelethonCredentials,
        file: File,
        caption: String
    ): String {
        val result = python(context).getModule("telethon_bridge").callAttr(
            "upload",
            credentials.apiId,
            credentials.apiHash,
            credentials.sessionString,
            credentials.channelId,
            file.absolutePath,
            caption
        )
        return result.toString().takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Telethon did not return a Telegram message ID.")
    }

    @Synchronized
    fun download(
        context: Context,
        credentials: TelethonCredentials,
        messageId: String,
        output: File
    ): File {
        output.parentFile?.mkdirs()
        var downloadedFile: File? = null
        try {
            val result = python(context).getModule("telethon_bridge").callAttr(
                "download",
                credentials.apiId,
                credentials.apiHash,
                credentials.sessionString,
                credentials.channelId,
                messageId,
                output.absolutePath
            ).toString()
            val downloaded = File(result)
            downloadedFile = downloaded
            if (!downloaded.exists() || downloaded.length() == 0L) {
                throw IllegalStateException("Telethon download did not produce a file.")
            }
            if (downloaded.absolutePath != output.absolutePath && !downloaded.renameTo(output)) {
                downloaded.copyTo(output, overwrite = true)
                downloaded.delete()
            }
            if (!output.exists() || output.length() == 0L) {
                throw IllegalStateException("Telethon download produced an empty output file.")
            }
            return output
        } catch (e: Exception) {
            output.delete()
            downloadedFile?.takeIf { it.absolutePath != output.absolutePath }?.delete()
            throw e
        }
    }
}
