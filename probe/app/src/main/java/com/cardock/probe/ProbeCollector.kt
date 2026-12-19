package com.cardock.probe

import android.content.Context
import android.graphics.Point
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 采集车机环境与安装能力，作为一次性探测包上报给后台。
 */
object ProbeCollector {

    fun deviceId(ctx: Context): String {
        val androidId = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        val raw = "$androidId|${Build.MANUFACTURER}|${Build.MODEL}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "dev_" + hex.take(16)
    }

    fun collect(ctx: Context): JSONObject {
        val pm = ctx.packageManager
        val info = pm.getPackageInfo(ctx.packageName, 0)
        val capabilities = InstallChannel.detect(ctx)

        val json = JSONObject()
        json.put("device_id", deviceId(ctx))
        json.put("android_id", Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID).orEmpty())
        json.put("manufacturer", Build.MANUFACTURER)
        json.put("brand", Build.BRAND)
        json.put("model", Build.MODEL)
        json.put("device", Build.DEVICE)
        json.put("product", Build.PRODUCT)
        json.put("hardware", Build.HARDWARE)
        json.put("android_release", Build.VERSION.RELEASE)
        json.put("sdk_int", Build.VERSION.SDK_INT)
        if (Build.VERSION.SDK_INT >= 23) {
            json.put("security_patch", Build.VERSION.SECURITY_PATCH)
        }
        json.put("build_fingerprint", Build.FINGERPRINT)
        json.put("abi", JSONArray(Build.SUPPORTED_ABIS.toList()))
        json.put("screen", screenInfo(ctx))
        json.put("locale", Locale.getDefault().toString())
        json.put("timezone", TimeZone.getDefault().id)

        val app = JSONObject()
        app.put("package", ctx.packageName)
        app.put("version_name", info.versionName ?: "")
        app.put("version_code", versionCodeOf(info))
        app.put("first_install", info.firstInstallTime)
        app.put("installer", pm.getInstallerPackageName(ctx.packageName) ?: "")
        json.put("app", app)
        json.put("app_version", "${info.versionName}(${versionCodeOf(info)})")

        json.put("capabilities", capabilities)
        json.put("storage_free_mb", freeMb(ctx))
        json.put("generated_at", iso8601())
        return json
    }

    fun describe(json: JSONObject): String {
        val screen = json.optJSONObject("screen")
        val app = json.optJSONObject("app")
        val caps = json.optJSONObject("capabilities")
        val builder = StringBuilder()

        builder.appendLine("设备: ${json.optString("manufacturer")} ${json.optString("brand")} ${json.optString("model")}")
        builder.appendLine("系统: Android ${json.optString("android_release")} (API ${json.optInt("sdk_int")})")
        builder.appendLine("ABI: ${json.optJSONArray("abi")}")
        if (screen != null) {
            builder.appendLine(
                "屏幕: ${screen.optInt("width_px")}x${screen.optInt("height_px")} @ ${screen.optInt("density_dpi")}dpi " +
                    "(${screen.optInt("width_dp")}x${screen.optInt("height_dp")}dp)"
            )
        }
        if (app != null) {
            val installer = app.optString("installer").ifEmpty { "未知" }
            builder.appendLine("安装来源: $installer")
        }
        builder.appendLine("存储可用: ${json.optLong("storage_free_mb")} MB")
        if (caps != null) {
            builder.appendLine()
            builder.appendLine("安装通道: ${caps.optString("install_channel")}")
            builder.appendLine("root: ${yesNo(caps.optBoolean("root_available"))}  su: ${caps.optJSONArray("su_paths")}")
            builder.appendLine(
                "系统应用: ${yesNo(caps.optBoolean("is_system_app"))}  " +
                    "设备所有者: ${yesNo(caps.optBoolean("device_owner"))}"
            )
            builder.appendLine("允许安装未知应用: ${yesNo(caps.optBoolean("can_request_install_packages"))}")
            builder.appendLine(
                "SELinux 强制: ${yesNo(caps.optBoolean("selinux_enforcing"))}  " +
                    "pm 可用: ${yesNo(caps.optBoolean("pm_binary"))}"
            )
        }
        return builder.toString()
    }

    private fun yesNo(value: Boolean): String = if (value) "是" else "否"

    @Suppress("DEPRECATION")
    private fun screenInfo(ctx: Context): JSONObject {
        val metrics = ctx.resources.displayMetrics
        var width = metrics.widthPixels
        var height = metrics.heightPixels

        if (Build.VERSION.SDK_INT >= 30) {
            val windowManager = ctx.getSystemService(WindowManager::class.java)
            val bounds = windowManager.maximumWindowMetrics.bounds
            width = bounds.width()
            height = bounds.height()
        } else {
            val windowManager = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val point = Point()
            windowManager.defaultDisplay.getRealSize(point)
            width = point.x
            height = point.y
        }

        val out = JSONObject()
        out.put("width_px", width)
        out.put("height_px", height)
        out.put("density_dpi", metrics.densityDpi)
        out.put("width_dp", Math.round(width / metrics.density))
        out.put("height_dp", Math.round(height / metrics.density))
        return out
    }

    private fun freeMb(ctx: Context): Long {
        return try {
            val stat = StatFs(ctx.filesDir.absolutePath)
            stat.availableBlocksLong * stat.blockSizeLong / (1024 * 1024)
        } catch (e: Exception) {
            0L
        }
    }

    private fun versionCodeOf(info: android.content.pm.PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    private fun iso8601(): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }
}
