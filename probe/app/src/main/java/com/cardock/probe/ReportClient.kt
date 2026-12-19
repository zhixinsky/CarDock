package com.cardock.probe

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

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

    fun download(url: String, dest: File): Long {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 60000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "CarDockProbe")
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }

            var total = 0L
            connection.inputStream.use { input ->
                dest.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        total += read
                    }
                }
            }
            if (total <= 0L) {
                dest.delete()
                throw IOException("下载内容为空")
            }
            return total
        } finally {
            connection.disconnect()
        }
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
