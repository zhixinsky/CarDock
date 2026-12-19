package com.cardock.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller

/**
 * 接收 PackageInstaller 的安装结果广播，并转发给界面与后台。
 */
class InstallResultReceiver : BroadcastReceiver() {

    data class Outcome(
        val sessionId: Int,
        val statusCode: Int,
        val label: String,
        val message: String,
        val targetPackage: String,
    )

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val target = intent.getStringExtra(EXTRA_TARGET) ?: "unknown"

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = getConfirmIntent(intent)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirm) }
            }
        }

        val label = when (status) {
            PackageInstaller.STATUS_SUCCESS -> "安装成功"
            PackageInstaller.STATUS_PENDING_USER_ACTION -> "等待用户确认"
            PackageInstaller.STATUS_FAILURE -> "安装失败"
            PackageInstaller.STATUS_FAILURE_ABORTED -> "安装已中止"
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "安装被拦截"
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "安装冲突（签名或版本）"
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "设备不兼容"
            PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效"
            PackageInstaller.STATUS_FAILURE_STORAGE -> "存储不足"
            else -> "未知状态 $status"
        }

        listener?.invoke(
            Outcome(
                sessionId = intent.getIntExtra(EXTRA_SESSION, -1),
                statusCode = status,
                label = label,
                message = message,
                targetPackage = target,
            )
        )
    }

    @Suppress("DEPRECATION")
    private fun getConfirmIntent(intent: Intent): Intent? {
        return intent.getParcelableExtra(Intent.EXTRA_INTENT)
    }

    companion object {
        const val EXTRA_SESSION = "session_id"
        const val EXTRA_TARGET = "target_package"

        @Volatile
        var listener: ((Outcome) -> Unit)? = null
    }
}
