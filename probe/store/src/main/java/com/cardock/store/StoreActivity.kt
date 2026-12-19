package com.cardock.store

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInfo
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.URL

class StoreActivity : Activity() {
    private lateinit var serverInput: EditText
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private var releases = emptyList<StoreRelease>()
    private var request = 0
    private var pending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(16))
            setBackgroundColor(Color.rgb(18, 25, 34))
        }
        column.addView(label("CarDock 应用商店", 26))
        val toolbar = LinearLayout(this)
        serverInput = EditText(this).apply {
            hint = "HTTPS 服务器地址"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(getPreferences(MODE_PRIVATE).getString("server", ""))
        }
        toolbar.addView(serverInput, LinearLayout.LayoutParams(0, dp(60), 1f))
        toolbar.addView(Button(this).apply {
            text = "加载应用"
            setOnClickListener { load() }
        }, LinearLayout.LayoutParams(dp(116), dp(60)))
        column.addView(toolbar)
        status = label("输入服务器地址以加载应用", 16)
        column.addView(status)
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(ScrollView(this).apply { addView(results) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(column)
        if (serverInput.text.isNotBlank()) load()
    }

    override fun onResume() {
        super.onResume()
        StoreInstaller.retryReceipts(applicationContext)
        refreshRows()
    }

    private fun load() {
        val raw = serverInput.text.toString().trim().trimEnd('/')
        val url = runCatching { URL(raw) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isBlank() ||
            url.userInfo != null || url.query != null || url.ref != null) {
            status.text = "请输入有效的 HTTPS 服务器地址"
            return
        }
        getPreferences(MODE_PRIVATE).edit().putString("server", raw).apply()
        val currentRequest = ++request
        releases = emptyList()
        refreshRows()
        status.text = "正在加载应用…"
        Thread {
            val result = runCatching { StoreRelease.catalog(url) }
            runOnUiThread {
                if (isDestroyed || currentRequest != request) return@runOnUiThread
                releases = result.getOrDefault(emptyList())
                status.text = result.fold(
                    onSuccess = { if (it.isEmpty()) "暂无上架应用" else "${it.size} 款应用" },
                    onFailure = { "目录加载失败：${it.message}" },
                )
                refreshRows()
            }
        }.start()
    }

    private fun refreshRows() {
        results.removeAllViews()
        for (release in releases) {
            val row = LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(12), dp(8))
                setBackgroundColor(Color.rgb(31, 43, 57))
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.addView(label(release.name, 21))
            info.addView(label("${release.packageName}  ·  ${release.versionName}", 14))
            if (release.description.isNotBlank()) info.addView(label(release.description, 15))
            row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            val installed = installedVersion(release.packageName)
            val launch = packageManager.getLaunchIntentForPackage(release.packageName)
            val compatible = Build.VERSION.SDK_INT >= release.minSdk
            val needsInstall = installed == null || installed < release.version
            val action = Button(this).apply {
                text = when {
                    needsInstall && !compatible -> "不兼容"
                    installed == null -> "安装"
                    needsInstall -> "更新"
                    launch != null -> "打开"
                    else -> "已安装"
                }
                isEnabled = if (needsInstall) compatible && !pending else launch != null
                setOnClickListener {
                    if (needsInstall) install(release) else launch?.let { startActivity(it) }
                }
            }
            row.addView(action, LinearLayout.LayoutParams(dp(112), dp(56)))
            results.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }

    @Suppress("DEPRECATION")
    private fun installedVersion(packageName: String): Long? =
        runCatching { packageManager.getPackageInfo(packageName, 0).version() }.getOrNull()

    private fun install(release: StoreRelease) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            status.text = "请允许 CarDock 安装未知应用，返回后再次点击安装"
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            }
            return
        }
        pending = true
        refreshRows()
        status.text = "正在下载并校验 ${release.name}…"
        val context = applicationContext
        Thread {
            val result = runCatching { StoreInstaller.submit(context, release) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                pending = false
                status.text = result.fold(
                    onSuccess = { "已提交 ${release.name}，请查看系统安装提示" },
                    onFailure = { "安装未提交：${it.message}" },
                )
                refreshRows()
            }
        }.start()
    }

    private fun label(value: String, size: Int) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(Color.rgb(235, 241, 247))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

@Suppress("DEPRECATION")
internal fun PackageInfo.version(): Long =
    if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
