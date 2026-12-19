package com.cardock.probe

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 判定当前车机可用的安装通道，并执行一次真实安装尝试。
 */
object InstallChannel {

    data class Result(
        val ok: Boolean,
        val channel: String,
        val detail: String,
        val targetPackage: String,
    )

    private val SU_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/system/sd/xbin/su",
        "/system/bin/failsafe/su",
        "/data/local/su",
        "/data/local/bin/su",
        "/data/local/xbin/su",
    )

    fun detect(ctx: Context): JSONObject {
        val packageManager = ctx.packageManager
        val suPaths = SU_PATHS.filter { File(it).exists() }
        val isSystemApp = (ctx.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        val policyManager = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        val isDeviceOwner = policyManager?.isDeviceOwnerApp(ctx.packageName) ?: false
        val canRequestInstall = if (Build.VERSION.SDK_INT >= 26) {
            packageManager.canRequestPackageInstalls()
        } else {
            true
        }

        val capabilities = JSONObject()
        capabilities.put("su_paths", JSONArray(suPaths))
        capabilities.put("root_available", suPaths.isNotEmpty())
        capabilities.put("is_system_app", isSystemApp)
        capabilities.put("device_owner", isDeviceOwner)
        capabilities.put("can_request_install_packages", canRequestInstall)
        capabilities.put("pm_binary", File("/system/bin/pm").exists())
        capabilities.put("selinux_enforcing", readText("/sys/fs/selinux/enforce") == "1")
        capabilities.put("install_channel", pickChannel(suPaths.isNotEmpty(), isSystemApp || isDeviceOwner, canRequestInstall))
        return capabilities
    }

    fun install(ctx: Context, apk: File, onResult: (Result) -> Unit) {
        val mainHandler = Handler(Looper.getMainLooper())
        val capabilities = detect(ctx)
        val target = ctx.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)?.packageName ?: "unknown"

        if (capabilities.optBoolean("root_available")) {
            Thread {
                val result = rootInstall(apk, target)
                mainHandler.post { onResult(result) }
            }.start()
            return
        }

        if (Build.VERSION.SDK_INT >= 26 && !capabilities.optBoolean("can_request_install_packages")) {
            mainHandler.post { onResult(Result(false, "blocked", "未授予「安装未知应用」权限", target)) }
            openUnknownSourcesSettings(ctx)
            return
        }

        try {
            sessionInstall(ctx, apk, target)
            mainHandler.post { onResult(Result(true, "package_installer", "已提交安装，等待系统确认", target)) }
        } catch (e: Exception) {
            val message = e.message ?: e.javaClass.simpleName
            mainHandler.post { onResult(Result(false, "package_installer", message, target)) }
        }
    }

    private fun pickChannel(hasRoot: Boolean, isPrivileged: Boolean, canRequestInstall: Boolean): String {
        return when {
            hasRoot -> "root"
            isPrivileged -> "system"
            canRequestInstall -> "package_installer"
            else -> "blocked"
        }
    }

    private fun sessionInstall(ctx: Context, apk: File, target: String) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apk.length())

        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("base.apk", 0, apk.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }

            val flags = if (Build.VERSION.SDK_INT >= 31) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val intent = Intent(ctx, InstallResultReceiver::class.java)
                .putExtra(InstallResultReceiver.EXTRA_SESSION, sessionId)
                .putExtra(InstallResultReceiver.EXTRA_TARGET, target)
            val pendingIntent = PendingIntent.getBroadcast(ctx, sessionId, intent, flags)
            session.commit(pendingIntent.intentSender)
        }
    }

    private fun rootInstall(apk: File, target: String): Result {
        val remote = "/data/local/tmp/cardock_selftest.apk"
        val quoted = apk.absolutePath.replace("'", "'\\''")
        val (copyCode, copyOutput) = exec("cp '$quoted' $remote")
        if (copyCode != 0) {
            return Result(false, "root", "复制安装包失败: ${copyOutput.ifEmpty { "exit=$copyCode" }}", target)
        }

        val (code, output) = exec("pm install -r -d $remote")
        val success = code == 0 && output.contains("Success", ignoreCase = true)
        return Result(success, "root", output.trim().ifEmpty { "exit=$code" }, target)
    }

    private fun exec(command: String): Pair<Int, String> {
        return try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor() to output
        } catch (e: Exception) {
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun openUnknownSourcesSettings(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) {
            return
        }
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${ctx.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(intent) }
    }

    private fun readText(path: String): String? {
        return runCatching { File(path).readText().trim() }.getOrNull()
    }
}
