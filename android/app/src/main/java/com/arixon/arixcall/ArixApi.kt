package com.arixon.arixcall

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal object ArixApi {
    fun request(baseUrl: String, path: String, method: String, body: JSONObject? = null, token: String? = null): JSONObject {
        val cleanBase = baseUrl.trim().trimEnd('/')
        require(cleanBase.startsWith("https://")) { "Enter your Render HTTPS API URL." }
        val connection = (URL(cleanBase + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 12000
            readTimeout = 15000
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val result = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            if (status !in 200..299) {
                throw IllegalStateException(result.optString("detail").ifBlank { "Server request failed ($status)." })
            }
            return result
        } finally {
            connection.disconnect()
        }
    }
}
