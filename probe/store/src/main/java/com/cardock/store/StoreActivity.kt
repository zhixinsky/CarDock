package com.cardock.store

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import java.net.URL

class StoreActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var installStatus: TextView
    private lateinit var downloadProgress: ProgressBar
    private lateinit var refreshButton: Button
    private lateinit var results: LinearLayout
    private var releases = emptyList<StoreRelease>()
    private var loading = false
    private var pending = false
    private var hasCatalog = false
    private val main = Handler(Looper.getMainLooper())
    private val autoRefresh = object : Runnable {
        override fun run() {
            load()
            main.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }
    private val installResultListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == StoreInstaller.LAST_INSTALL) {
            showInstallResult()
            refreshRows()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep alpha in the window surface so Android can composite its wallpaper under the store.
        window.setFormat(PixelFormat.TRANSLUCENT)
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
        status = label("正在加载应用…", 14, MUTED).apply {
            maxLines = 2
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        title.addView(status)
        installStatus = label("", 14, MUTED).apply {
            maxLines = 2
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        title.addView(installStatus)
        downloadProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(CONTROL)
            indeterminateTintList = ColorStateList.valueOf(ACCENT)
            contentDescription = "下载进度"
            visibility = View.GONE
        }
        title.addView(downloadProgress, LinearLayout.LayoutParams(-1, dp(12)).apply {
            topMargin = dp(4)
        })
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        refreshButton = action("刷新") { load() }
        header.addView(refreshButton,
            LinearLayout.LayoutParams(dp(80), dp(48)).apply { marginStart = dp(8) })
        column.addView(header)
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(ScrollView(this).apply {
            clipToPadding = false
            setPadding(0, dp(14), 0, dp(8))
            addView(results, FrameLayout.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(column)
    }

    override fun onStart() {
        super.onStart()
        StoreInstaller.installResults(this).registerOnSharedPreferenceChangeListener(installResultListener)
        showInstallResult()
    }

    override fun onResume() {
        super.onResume()
        StoreInstaller.retryReceipts(applicationContext)
        refreshRows()
        autoRefresh.run()
    }

    override fun onPause() {
        main.removeCallbacks(autoRefresh)
        super.onPause()
    }

    override fun onStop() {
        StoreInstaller.installResults(this).unregisterOnSharedPreferenceChangeListener(installResultListener)
        super.onStop()
    }

    private fun load() {
        if (loading || pending) return
        loading = true
        updateRefreshButton()
        Thread {
            val result = runCatching { StoreRelease.catalog(SERVER_URL) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loading = false
                updateRefreshButton()
                result.onSuccess { next ->
                    val changed = next != releases
                    releases = next
                    hasCatalog = true
                    status.text = if (next.isEmpty()) "暂无上架应用" else "${next.size} 款应用"
                    if (changed) refreshRows()
                    showInstallResult()
                }.onFailure {
                    status.text = if (hasCatalog) "刷新失败，保留上次应用目录" else "目录加载失败：${it.message}"
                }
            }
        }.start()
    }

    private fun updateRefreshButton() {
        refreshButton.isEnabled = !pending && !loading
        refreshButton.alpha = if (refreshButton.isEnabled) 1f else 0.54f
    }

    private fun showInstallResult(): Boolean {
        if (pending) return false
        val result = StoreInstaller.lastInstallResult(this) ?: return false
        val release = releases.find { it.packageName == result.packageName }
        val name = release?.let(::displayName) ?: result.packageName
        setInstallStatus(when (result.status) {
            "success" -> "$name 安装成功"
            "pending" -> "$name 等待系统确认"
            else -> "$name 安装失败：${result.message}"
        })
        return true
    }

    private fun setInstallStatus(message: String) {
        installStatus.text = message
        installStatus.visibility = View.VISIBLE
    }

    private fun refreshRows() {
        results.removeAllViews()
        val columns = if (resources.configuration.screenWidthDp >= 640) 2 else 1
        for (group in releases.chunked(columns)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = columns.toFloat()
                setBaselineAligned(false)
            }
            for ((index, release) in group.withIndex()) {
                row.addView(appCard(release), LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (columns > 1) {
                        if (index > 0) marginStart = dp(6)
                        if (index < columns - 1) marginEnd = dp(6)
                    }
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
        val tile = if (release.icon != null || icon != null) {
            ImageView(this).apply {
                if (release.icon != null) setImageBitmap(release.icon) else setImageDrawable(icon)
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
        val size = Formatter.formatShortFileSize(this, release.size)
        footer.addView(label(if (installed != null && needsInstall) "有可用更新" else size, 14, MUTED),
            LinearLayout.LayoutParams(0, -2, 1f))
        if (release.versionCount > 1) {
            footer.addView(action("版本") { showVersions(release) }.apply {
                isEnabled = !pending
            }, LinearLayout.LayoutParams(dp(64), dp(48)).apply { marginEnd = dp(8) })
        }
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
        return installedLabel ?: release.packageName
    }

    private fun showVersions(app: StoreRelease) {
        status.text = "正在加载版本…"
        Thread {
            val result = runCatching { StoreRelease.versions(app) }
            runOnUiThread {
                if (isDestroyed || isFinishing || pending) return@runOnUiThread
                val versions = result.getOrElse {
                    status.text = "版本加载失败：${it.message}"
                    return@runOnUiThread
                }
                status.text = "${releases.size} 款应用"
                val items = versions.map { "${it.versionName}  ·  ${it.version}" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(displayName(app))
                    .setItems(items) { _, index ->
                        val chosen = versions[index]
                        val installed = installedVersion(chosen.packageName)
                        when {
                            Build.VERSION.SDK_INT < chosen.minSdk -> status.text = "此版本不兼容当前设备"
                            installed == chosen.version -> status.text = "此版本已安装"
                            installed != null && installed > chosen.version -> status.text = "设备已安装更高版本"
                            else -> install(chosen)
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun installedVersion(packageName: String): Long? =
        runCatching { packageManager.getPackageInfo(packageName, 0).version() }.getOrNull()

    private fun install(release: StoreRelease) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            setInstallStatus("请允许 CarDock 安装未知应用，返回后再次点击安装")
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            }
            return
        }
        pending = true
        updateRefreshButton()
        StoreInstaller.installResults(this).edit().remove(StoreInstaller.LAST_INSTALL).apply()
        refreshRows()
        val name = displayName(release)
        val size = Formatter.formatShortFileSize(this, release.size)
        setInstallStatus("正在连接 · $name")
        downloadProgress.isIndeterminate = true
        downloadProgress.visibility = View.VISIBLE
        val context = applicationContext
        Thread {
            val result = runCatching {
                StoreInstaller.submit(context, release, onProgress = { bytes, percent ->
                    runOnUiThread {
                        if (!isDestroyed && pending) {
                            val downloaded = Formatter.formatShortFileSize(this, bytes)
                            setInstallStatus("$name · $percent% · $downloaded / $size")
                            downloadProgress.isIndeterminate = false
                            downloadProgress.progress = percent
                        }
                    }
                }, onVerifying = {
                    runOnUiThread {
                        if (!isDestroyed && pending) {
                            setInstallStatus("正在校验 $name…")
                            downloadProgress.isIndeterminate = true
                        }
                    }
                })
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                pending = false
                downloadProgress.visibility = View.GONE
                updateRefreshButton()
                if (!showInstallResult()) {
                    setInstallStatus(result.fold(
                        onSuccess = { "已提交 $name，请查看系统安装提示" },
                        onFailure = { "安装未提交：${it.message}" },
                    ))
                }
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
        const val REFRESH_INTERVAL_MS = 30_000L
        val SERVER_URL = URL("https://cardock.dokor.cn")
        val PANEL = Color.argb(218, 15, 28, 38)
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
