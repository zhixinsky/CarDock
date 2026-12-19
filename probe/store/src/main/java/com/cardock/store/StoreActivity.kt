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
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import java.net.URL

class StoreActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var results: LinearLayout
    private var releases = emptyList<StoreRelease>()
    private var loading = false
    private var downloadingPackage: String? = null
    private var downloadButton: Button? = null
    private var downloadLabel = ""
    private var submittedPackage: String? = null
    private val pending: Boolean get() = downloadingPackage != null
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
            val result = StoreInstaller.lastInstallResult(this)
            if (result?.packageName == submittedPackage) submittedPackage = null
            refreshRows()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep alpha in the window surface so Android can composite its wallpaper under the store.
        window.setFormat(PixelFormat.TRANSLUCENT)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val gutter = sideGutterPx()
            setPadding(gutter, dp(12), gutter, dp(12))
        }
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), 0)
        }
        title.addView(label("CarDock 应用商店", 25, strong = true).apply {
            setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        })
        status = label("正在加载应用…", 14, MUTED).apply {
            maxLines = 2
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        title.addView(status)
        column.addView(title)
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
        Thread {
            val result = runCatching { StoreRelease.catalog(SERVER_URL) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loading = false
                result.onSuccess { next ->
                    val changed = next != releases
                    releases = next
                    hasCatalog = true
                    status.text = if (next.isEmpty()) "暂无上架应用" else "${next.size} 款应用"
                    if (changed) refreshRows()
                }.onFailure {
                    status.text = if (hasCatalog) "刷新失败，保留上次应用目录" else "目录加载失败：${it.message}"
                }
            }
        }.start()
    }

    private fun sideGutterPx(): Int = maxOf(
        dp(36),
        (resources.displayMetrics.widthPixels * SIDE_GUTTER_RATIO).toInt(),
    )

    private fun gridColumns(): Int {
        val gutterDp = (sideGutterPx() / resources.displayMetrics.density).toInt()
        val availableDp = resources.configuration.screenWidthDp - gutterDp * 2
        return (availableDp / MIN_CARD_WIDTH_DP).coerceIn(1, MAX_COLUMNS)
    }

    private fun refreshRows() {
        downloadButton = null
        results.removeAllViews()
        val columns = gridColumns()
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
        val latestOutcome = StoreInstaller.lastInstallResult(this)
        val outcome = latestOutcome?.takeIf { it.packageName == release.packageName }
        val downloading = downloadingPackage == release.packageName
        val awaitingConfirmation = outcome?.status == "pending"
        val installing = submittedPackage == release.packageName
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
                isEnabled = !pending && !awaitingConfirmation && !installing
            }, LinearLayout.LayoutParams(dp(64), dp(48)).apply { marginEnd = dp(8) })
        }
        val actionText = when {
            downloading -> downloadLabel
            awaitingConfirmation -> "等待确认"
            installing -> "安装中"
            needsInstall && !compatible -> "不兼容"
            needsInstall && outcome?.status == "failure" -> "失败 · 重试"
            installed == null -> "安装"
            needsInstall -> "更新"
            launch != null -> "打开"
            else -> "已安装"
        }
        val actionButton = action(actionText, primary = needsInstall && compatible) {
            if (needsInstall) install(release) else launch?.let { startActivity(it) }
        }.apply {
            isEnabled = !downloading && !awaitingConfirmation && !installing &&
                (if (needsInstall) compatible && !pending else launch != null)
            alpha = if (isEnabled || downloading || awaitingConfirmation || installing) 1f else 0.54f
            contentDescription = "$actionText $name"
        }
        if (downloading) downloadButton = actionButton
        footer.addView(actionButton, LinearLayout.LayoutParams(dp(104), dp(48)))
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
        if (pending) return
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "允许 CarDock 安装未知应用后，再点一次安装", Toast.LENGTH_LONG).show()
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            }
            return
        }
        val name = displayName(release)
        downloadingPackage = release.packageName
        downloadLabel = "连接中"
        StoreInstaller.installResults(this).edit().remove(StoreInstaller.LAST_INSTALL).apply()
        refreshRows()
        val context = applicationContext
        Thread {
            val result = runCatching {
                StoreInstaller.submit(context, release, onProgress = { _, percent ->
                    runOnUiThread { updateDownloadLabel(name, "下载 $percent%") }
                }, onVerifying = {
                    runOnUiThread { updateDownloadLabel(name, "校验中") }
                })
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                downloadingPackage = null
                val outcome = StoreInstaller.lastInstallResult(this)
                if (result.isSuccess && outcome?.packageName != release.packageName) {
                    submittedPackage = release.packageName
                }
                result.onFailure {
                    Toast.makeText(this, it.message ?: "安装未提交", Toast.LENGTH_LONG).show()
                }
                refreshRows()
            }
        }.start()
    }

    private fun updateDownloadLabel(name: String, label: String) {
        if (isDestroyed || !pending) return
        downloadLabel = label
        downloadButton?.let {
            it.text = label
            it.contentDescription = "$name $label"
        }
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
        const val MIN_CARD_WIDTH_DP = 280
        const val MAX_COLUMNS = 4
        const val SIDE_GUTTER_RATIO = 0.04f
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
