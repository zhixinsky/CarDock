package com.cardock.store

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.content.Intent
import android.content.pm.PackageInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import java.net.URL

class StoreActivity : Activity() {
    private var serverAddress = ""
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private var releases = emptyList<StoreRelease>()
    private var request = 0
    private var pending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        serverAddress = getPreferences(MODE_PRIVATE).getString("server", "").orEmpty()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(12))
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = surface(PANEL, 22, OUTLINE)
            setPadding(dp(20), dp(12), dp(12), dp(12))
        }
        val title = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        title.addView(label("CarDock 应用商店", 25, strong = true))
        status = label("连接服务器以查看应用", 14, MUTED).apply {
            maxLines = 2
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        title.addView(status)
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(action("刷新") {
            if (serverAddress.isBlank()) configureServer() else load(serverAddress)
        }, LinearLayout.LayoutParams(dp(72), dp(48)).apply { marginStart = dp(8) })
        header.addView(action("服务器") { configureServer() },
            LinearLayout.LayoutParams(dp(88), dp(48)).apply { marginStart = dp(8) })
        column.addView(header)
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(ScrollView(this).apply {
            clipToPadding = false
            setPadding(0, dp(14), 0, dp(8))
            addView(results)
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(column)
        if (serverAddress.isNotBlank()) load(serverAddress)
    }

    private fun configureServer() {
        val input = EditText(this).apply {
            hint = "https://"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(serverAddress)
            setSelection(text.length)
        }
        val addressField = LinearLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input, LinearLayout.LayoutParams(-1, -2))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("服务器地址")
            .setView(addressField)
            .setNegativeButton("取消", null)
            .setPositiveButton("连接", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (load(input.text.toString())) dialog.dismiss()
                else input.error = "请输入有效的 HTTPS 地址"
            }
        }
        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        StoreInstaller.retryReceipts(applicationContext)
        refreshRows()
    }

    private fun load(address: String): Boolean {
        val raw = address.trim().trimEnd('/')
        val url = runCatching { URL(raw) }.getOrNull()
        if (url == null || url.protocol != "https" || url.host.isBlank() ||
            url.userInfo != null || url.query != null || url.ref != null) {
            return false
        }
        serverAddress = raw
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
        return true
    }

    private fun refreshRows() {
        results.removeAllViews()
        val columns = if (resources.configuration.screenWidthDp >= 640) 2 else 1
        for (group in releases.chunked(columns)) {
            val row = LinearLayout(this)
            for ((index, release) in group.withIndex()) {
                row.addView(appCard(release), LinearLayout.LayoutParams(0, -1, 1f).apply {
                    if (index > 0) marginStart = dp(12)
                })
            }
            if (group.size < columns) {
                row.addView(Space(this), LinearLayout.LayoutParams(0, 1, 1f).apply {
                    marginStart = dp(12)
                })
            }
            results.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }
    }

    private fun appCard(release: StoreRelease): LinearLayout {
        val installed = installedVersion(release.packageName)
        val launch = packageManager.getLaunchIntentForPackage(release.packageName)
        val compatible = Build.VERSION.SDK_INT >= release.minSdk
        val needsInstall = installed == null || installed < release.version
        val name = displayName(release)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = surface(PANEL, 22, OUTLINE)
        }
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val icon = runCatching { packageManager.getApplicationIcon(release.packageName) }.getOrNull()
        val tile = if (icon != null) {
            ImageView(this).apply {
                setImageDrawable(icon)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
        } else {
            label(name.take(1).uppercase(), 23, INK, strong = true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(ACCENT, Color.rgb(102, 189, 211)),
                ).apply { cornerRadius = dp(17).toFloat() }
            }
        }
        heading.addView(tile, LinearLayout.LayoutParams(dp(56), dp(56)))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(label(name, 22, strong = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        info.addView(label("版本 ${release.versionName}", 14, MUTED))
        heading.addView(info, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
        card.addView(heading)
        if (release.description.isNotBlank()) {
            card.addView(label(release.description, 15, MUTED).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        card.addView(Space(this), LinearLayout.LayoutParams(1, dp(16), 1f))
        val footer = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val size = android.text.format.Formatter.formatShortFileSize(this, release.size)
        footer.addView(label(if (installed != null && needsInstall) "有可用更新" else size, 14, MUTED),
            LinearLayout.LayoutParams(0, -2, 1f))
        val actionText = when {
            needsInstall && !compatible -> "不兼容"
            installed == null -> "安装"
            needsInstall -> "更新"
            launch != null -> "打开"
            else -> "已安装"
        }
        footer.addView(action(actionText, primary = needsInstall && compatible) {
            if (needsInstall) install(release) else launch?.let { startActivity(it) }
        }.apply {
            isEnabled = if (needsInstall) compatible && !pending else launch != null
            alpha = if (isEnabled) 1f else 0.54f
            contentDescription = "$actionText $name"
        }, LinearLayout.LayoutParams(dp(88), dp(48)))
        card.addView(footer)
        return card
    }

    private fun displayName(release: StoreRelease): String {
        if (release.name.isNotBlank() && release.name != release.packageName) return release.name
        val installedLabel = runCatching {
            packageManager.getApplicationInfo(release.packageName, 0).loadLabel(packageManager).toString()
        }.getOrNull()
        return installedLabel ?: when (release.packageName) {
            "com.bkbk.wallpaper.custom", "com.bkbk.wallpaper" -> "壁纸"
            "com.luna.music.car" -> "音乐"
            else -> release.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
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
        status.text = "正在下载并校验 ${displayName(release)}…"
        val context = applicationContext
        Thread {
            val result = runCatching { StoreInstaller.submit(context, release) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                pending = false
                status.text = result.fold(
                    onSuccess = { "已提交 ${displayName(release)}，请查看系统安装提示" },
                    onFailure = { "安装未提交：${it.message}" },
                )
                refreshRows()
            }
        }.start()
    }

    private fun label(value: String, size: Int, color: Int = TEXT, strong: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    private fun action(title: String, primary: Boolean = false, clicked: () -> Unit) =
        Button(this).apply {
            text = title
            isAllCaps = false
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (primary) INK else TEXT)
            stateListAnimator = null
            setPadding(dp(8), 0, dp(8), 0)
            background = RippleDrawable(
                ColorStateList.valueOf(if (primary) 0x33213E37 else 0x44FFFFFF),
                surface(if (primary) ACCENT else CONTROL, 14),
                null,
            )
            setOnClickListener { clicked() }
        }

    private fun surface(fill: Int, radius: Int, border: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        val PANEL = Color.argb(158, 15, 28, 38)
        val CONTROL = Color.argb(165, 49, 70, 80)
        val OUTLINE = Color.argb(70, 186, 221, 227)
        val TEXT = Color.rgb(240, 250, 248)
        val MUTED = Color.rgb(182, 207, 208)
        val ACCENT = Color.rgb(161, 242, 212)
        val INK = Color.rgb(14, 43, 38)
    }
}

@Suppress("DEPRECATION")
internal fun PackageInfo.version(): Long =
    if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
