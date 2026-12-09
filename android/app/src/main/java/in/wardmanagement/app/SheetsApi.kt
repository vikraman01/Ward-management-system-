package com.wardmanagement.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SheetsApi(private val endpoint: String, private val token: String) {
    private val client = OkHttpClient()
    suspend fun list(sheet: String): List<Map<String, String>> = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("action", "list").put("sheet", sheet).put("token", token)
        val request = Request.Builder().url(endpoint).post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body?.string() ?: error("Empty response")
            val root = JSONObject(body)
            if (!root.optBoolean("ok")) error(root.optString("error", "API error"))
            val array = root.optJSONArray("rows") ?: JSONArray()
            (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                obj.keys().asSequence().associateWith { key -> obj.optString(key, "") }
            }
        }
    }
}
