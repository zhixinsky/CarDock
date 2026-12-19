package com.cardock.probe

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * 一次性探测入口：采集车机信息、判定安装通道、自测安装并上报。
 */
class MainActivity : Activity() {

    private lateinit var etServer: EditText
    private lateinit var tvStatus: TextView
    private lateinit var tvReport: TextView

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var deviceId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etServer = findViewById(R.id.etServer)
        tvStatus = findViewById(R.id.tvStatus)
        tvReport = findViewById(R.id.tvReport)
        deviceId = ProbeCollector.deviceId(this)
        findViewById<TextView>(R.id.tvDeviceId).text = deviceId

        val prefs = getSharedPreferences(ReportClient.PREFS, MODE_PRIVATE)
        etServer.setText(prefs.getString(ReportClient.KEY_SERVER, getString(R.string.default_server_url)))

        findViewById<Button>(R.id.btnCollect).setOnClickListener {
            saveServer()
            collectAndShow()
        }
        findViewById<Button>(R.id.btnReport).setOnClickListener {
            saveServer()
            report(showDialog = true)
        }
        findViewById<Button>(R.id.btnTestInstall).setOnClickListener { pickApk() }

        InstallResultReceiver.listener = { outcome ->
            main.post {
                tvStatus.text = "${outcome.label} ${outcome.message}"
                val status = when (outcome.statusCode) {
                    PackageInstaller.STATUS_SUCCESS -> "success"
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> "pending"
                    else -> "failure"
                }
                ReportClient.postEventAsync(
                    this,
                    deviceId,
                    outcome.targetPackage,
                    status,
                    "${outcome.label} ${outcome.message}",
                )
            }
        }

        collectAndShow()
        report(showDialog = false)
    }

    override fun onDestroy() {
        InstallResultReceiver.listener = null
        io.shutdown()
        super.onDestroy()
    }

    private fun collectAndShow() {
        tvReport.text = ProbeCollector.describe(ProbeCollector.collect(this))
    }

    private fun report(showDialog: Boolean) {
        val payload = ProbeCollector.collect(this)
        tvStatus.text = getString(R.string.status_reporting)
        val url = ReportClient.serverUrl(this) + "/api/v1/probes"

        io.execute {
            try {
                val response = ReportClient.postJson(url, payload)
                val body = JSONObject(response)
                main.post {
                    val channel = body.optString("install_channel", "unknown")
                    val store = body.optJSONObject("store")
                    val extra = if (store != null) " · 商店 ${store.optString("version_name")}" else ""
                    tvStatus.text = "上报成功 · 通道: $channel$extra"
                    if (showDialog) {
                        AlertDialog.Builder(this)
                            .setTitle(R.string.report_result)
                            .setMessage(response)
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                    }
                }
            } catch (e: Exception) {
                main.post { tvStatus.text = "上报失败: ${e.message}" }
            }
        }
    }

    private fun saveServer() {
        val url = etServer.text.toString().trim().trimEnd('/')
        etServer.setText(url)
        getSharedPreferences(ReportClient.PREFS, MODE_PRIVATE)
            .edit()
            .putString(ReportClient.KEY_SERVER, url)
            .apply()
    }

    private fun pickApk() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/vnd.android.package-archive")
        try {
            startActivityForResult(intent, REQ_PICK_APK)
        } catch (e: Exception) {
            val fallback = Intent(Intent.ACTION_GET_CONTENT).setType("*/*")
            runCatching { startActivityForResult(fallback, REQ_PICK_APK) }
                .onFailure { Toast.makeText(this, R.string.no_file_picker, Toast.LENGTH_LONG).show() }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_APK || resultCode != RESULT_OK) {
            return
        }
        val uri = data?.data ?: return
        tvStatus.text = getString(R.string.status_preparing)

        io.execute {
            try {
                val apk = File(cacheDir, "selftest.apk")
                contentResolver.openInputStream(uri)?.use { input ->
                    apk.outputStream().use { output -> input.copyTo(output) }
                }
                main.post { tvStatus.text = "测试包: ${apk.length() / 1024} KB" }
                InstallChannel.install(this, apk) { result ->
                    tvStatus.text = "[${result.channel}] ${result.detail}"
                }
            } catch (e: Exception) {
                main.post { tvStatus.text = "读取失败: ${e.message}" }
            }
        }
    }

    companion object {
        private const val REQ_PICK_APK = 1001
    }
}
