package com.cardock.store

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

internal data class StoreRelease(
    val server: URL,
    val packageName: String,
    val name: String,
    val description: String,
    val version: Long,
    val versionName: String,
    val minSdk: Int,
    val size: Long,
    val sha256: String,
    val download: URL,
    val icon: Bitmap?,
    val versionCount: Int,
) {
    companion object {
        private val iconCache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }

        fun catalog(server: URL): List<StoreRelease> {
            val body = request(URL("$server/api/v1/catalog"), fresh = true) { connection ->
                JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            }
            val apps = body.getJSONArray("apps")
            return List(apps.length()) { index ->
                val item = apps.getJSONObject(index)
                val iconPath = item.optString("icon_url")
                val icon = if (iconPath.isBlank()) null else loadIcon(URL(server, iconPath))
                deserialize(server, item, item.getString("name"), item.optString("description"), icon)
            }
        }

        private fun loadIcon(url: URL): Bitmap? {
            val cacheKey = url.toString()
            return iconCache.get(cacheKey) ?: runCatching {
                request(url) { connection ->
                    val bytes = connection.inputStream.use { stream ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val count = stream.read(buffer)
                            if (count == -1) break
                            require(output.size() + count <= 1024 * 1024) { "图标文件过大" }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    require(options.outWidth in 1..1024 && options.outHeight in 1..1024)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }.getOrNull()?.also { iconCache.put(cacheKey, it) }
        }

        fun versions(app: StoreRelease): List<StoreRelease> {
            val url = URL(app.server.toString() + "/api/v1/apps/" + app.packageName + "/versions")
            return request(url) { connection ->
                val body = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                val versions = body.getJSONArray("versions")
                List(versions.length()) { index ->
                    deserialize(app.server, versions.getJSONObject(index), app.name, app.description, app.icon)
                }
            }
        }

        private fun deserialize(server: URL, item: JSONObject, name: String, description: String, icon: Bitmap?) =
            StoreRelease(
                server, item.getString("package"), name, description, item.getLong("version_code"),
                item.getString("version_name"), item.getInt("min_sdk"), item.getLong("size"),
                item.getString("sha256"), URL(server, item.getString("download_url")), icon,
                item.optInt("version_count", 1),
            )
    }
}

internal data class InstallOutcome(val packageName: String, val status: String, val message: String)

internal object StoreInstaller {
    const val LAST_INSTALL = "last_install"
    private val receipts = Executors.newSingleThreadExecutor()

    fun installResults(context: Context) =
        context.getSharedPreferences("install_results", Context.MODE_PRIVATE)

    fun lastInstallResult(context: Context): InstallOutcome? {
        val raw = installResults(context).getString(LAST_INSTALL, null) ?: return null
        val outcome = JSONObject(raw)
        return InstallOutcome(outcome.getString("package"), outcome.getString("status"), outcome.getString("message"))
    }

    @Suppress("DEPRECATION")
    fun submit(
        context: Context,
        release: StoreRelease,
        onProgress: (bytes: Long, percent: Int) -> Unit,
        onVerifying: () -> Unit,
    ) {
        val file = File.createTempFile("car-dock-", ".apk", context.cacheDir)
        try {
            require(release.size > 0) { "服务器未提供有效的安装包大小" }
            val digest = MessageDigest.getInstance("SHA-256")
            request(release.download) { connection ->
                DigestInputStream(connection.inputStream, digest).use { source ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        var total = 0L
                        var lastPercent = -1
                        while (true) {
                            val count = source.read(buffer)
                            if (count == -1) break
                            total += count
                            require(total <= release.size) { "安装包大小超出目录记录" }
                            output.write(buffer, 0, count)
                            val percent = (total.toDouble() / release.size * 100).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(total, percent)
                            }
                        }
                    }
                }
            }
            onVerifying()
            val actualHash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            require(file.length() > 0 && file.length() == release.size &&
                actualHash.equals(release.sha256, ignoreCase = true)) { "安装包校验失败" }
            val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            require(archive != null && archive.packageName == release.packageName && archive.version() == release.version) {
                "安装包的包名或版本与服务器目录不一致"
            }

            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setSize(file.length())
            params.setAppPackageName(release.packageName)
            val sessionId = installer.createSession(params)
            try {
                installer.openSession(sessionId).use { session ->
                    file.inputStream().use { input ->
                        session.openWrite("base.apk", 0, file.length()).use { output ->
                            input.copyTo(output)
                            session.fsync(output)
                        }
                    }
                    val callback = Intent(context, InstallReceiver::class.java)
                        .putExtra("server", release.server.toString())
                        .putExtra("package", release.packageName)
                        .putExtra("version", release.version)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    session.commit(PendingIntent.getBroadcast(context, sessionId, callback, flags).intentSender)
                }
            } catch (error: Exception) {
                runCatching { installer.abandonSession(sessionId) }
                throw error
            }
        } catch (error: Exception) {
            record(context, release.server.toString(), release.packageName, release.version,
                "failure", error.message.orEmpty())
            retryReceipts(context)
            throw error
        } finally {
            file.delete()
        }
    }

    fun record(context: Context, server: String, pkg: String, version: Long, status: String, message: String) {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        val identity = "$androidId|${Build.MANUFACTURER}|${Build.MODEL}"
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        val device = "dev_" + digest.take(8).joinToString("") { "%02x".format(it.toInt() and 255) }
        val event = JSONObject()
            .put("device_id", device).put("package", pkg).put("version_code", version)
            .put("status", status).put("message", message)
        val record = JSONObject().put("server", server).put("event", event)
        installResults(context).edit().putString(LAST_INSTALL, event.toString()).apply()
        context.getSharedPreferences("receipts", Context.MODE_PRIVATE).edit()
            .putString("${System.currentTimeMillis()}-${UUID.randomUUID()}", record.toString()).commit()
    }

    fun retryReceipts(context: Context, finished: () -> Unit = {}) {
        receipts.execute {
            try {
                val queue = context.getSharedPreferences("receipts", Context.MODE_PRIVATE)
                for ((key, entry) in queue.all.toSortedMap()) {
                    runCatching {
                        val record = JSONObject(entry as String)
                        request(URL(record.getString("server") + "/api/v1/events"), record.getJSONObject("event")) {
                            it.inputStream.close()
                        }
                        queue.edit().remove(key).apply()
                    }
                }
            } finally {
                finished()
            }
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val server = intent.getStringExtra("server") ?: return
        val pkg = intent.getStringExtra("package") ?: return
        val code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val status = when (code) {
            PackageInstaller.STATUS_SUCCESS -> "success"
            PackageInstaller.STATUS_PENDING_USER_ACTION -> "pending"
            else -> "failure"
        }
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        StoreInstaller.record(context, server, pkg, intent.getLongExtra("version", 0), status, message)
        val pending = goAsync()
        StoreInstaller.retryReceipts(context, pending::finish)
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            confirmation?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (confirmation != null) runCatching { context.startActivity(confirmation) }
        }
    }
}

private fun <T> request(
    url: URL,
    body: JSONObject? = null,
    fresh: Boolean = false,
    read: (HttpURLConnection) -> T,
): T {
    require(url.protocol == "https" && url.host.isNotBlank() && url.userInfo == null) {
        "服务器与下载地址必须使用 HTTPS"
    }
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 10000
        connection.readTimeout = 15000
        connection.instanceFollowRedirects = false
        if (fresh) {
            connection.useCaches = false
            connection.setRequestProperty("Cache-Control", "no-cache")
        }
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val code = connection.responseCode
        if (code !in 200..299) throw IOException("HTTP $code")
        return read(connection)
    } finally {
        connection.disconnect()
    }
}
