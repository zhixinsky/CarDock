package com.cardock.probe

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 极简 HTTP 客户端：只依赖 HttpURLConnection，不引入第三方库。
 */
object ReportClient {

    const val PREFS = "probe"
    const val KEY_SERVER = "server"

    fun postJson(url: String, body: JSONObject): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw IOException("HTTP $code: $text")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }

    fun serverUrl(ctx: Context): String {
        val stored = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SERVER, ctx.getString(R.string.default_server_url))
        return (stored ?: "").trim().trimEnd('/')
    }

    fun postEventAsync(ctx: Context, deviceId: String, target: String, status: String, message: String) {
        val body = JSONObject()
        body.put("device_id", deviceId)
        body.put("package", target)
        body.put("status", status)
        body.put("message", message)
        val url = serverUrl(ctx) + "/api/v1/events"
        Thread {
            runCatching { postJson(url, body) }
        }.start()
    }
}
