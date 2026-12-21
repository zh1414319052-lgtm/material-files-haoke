/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.httpserver

import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.databinding.HttpServerActivityBinding
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat

class HttpServerActivity : AppActivity() {
    private lateinit var binding: HttpServerActivityBinding
    private val openDirectoryLauncher = registerForActivityResult(
        FileListActivity.OpenDirectoryContract()
    ) { path ->
        if (path != null) {
            if (path.isLinuxPath) {
                Settings.HTTP_SERVER_HOME_DIRECTORY.putValue(path)
                updateConfigViews()
                restartIfRunning()
            } else {
                showToast(R.string.http_server_local_only_hint)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = HttpServerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.toggleButton.setOnClickListener {
            when (HttpServerService.stateLiveData.valueCompat) {
                HttpServerService.State.STOPPED -> HttpServerService.start(this)
                HttpServerService.State.RUNNING, HttpServerService.State.STARTING ->
                    HttpServerService.stop(this)
                HttpServerService.State.STOPPING -> {}
            }
        }
        binding.copyUrlButton.setOnClickListener {
            val url = HttpServerUrl.getUrl()
            if (url != null) {
                clipboardManager.copyText(url, this)
            } else {
                showToast(R.string.ftp_server_url_summary_no_local_inet_address)
            }
        }
        binding.portRow.setOnClickListener { showPortDialog() }
        binding.homeDirRow.setOnClickListener {
            openDirectoryLauncher.launch(Settings.HTTP_SERVER_HOME_DIRECTORY.valueCompat)
        }
        binding.writableSwitch.isChecked = Settings.HTTP_SERVER_WRITABLE.valueCompat
        binding.writableSwitch.setOnCheckedChangeListener { _, isChecked ->
            Settings.HTTP_SERVER_WRITABLE.putValue(isChecked)
            restartIfRunning()
        }

        HttpServerService.stateLiveData.observe(this) { updateStateViews(it) }
        updateConfigViews()
    }

    private fun updateStateViews(state: HttpServerService.State) {
        val url = HttpServerUrl.getUrl()
        binding.stateText.setText(
            when (state) {
                HttpServerService.State.STARTING -> R.string.ftp_server_state_summary_starting
                HttpServerService.State.RUNNING -> R.string.ftp_server_state_summary_running
                HttpServerService.State.STOPPING -> R.string.ftp_server_state_summary_stopping
                HttpServerService.State.STOPPED -> R.string.ftp_server_state_summary_stopped
            }
        )
        binding.toggleButton.setText(
            if (state == HttpServerService.State.RUNNING || state == HttpServerService.State.STARTING) {
                R.string.stop
            } else {
                R.string.http_server_start
            }
        )
        binding.toggleButton.isEnabled = state != HttpServerService.State.STOPPING
        binding.urlText.text = url ?: getString(R.string.ftp_server_url_summary_no_local_inet_address)
        binding.copyUrlButton.isEnabled = url != null

        val showQr = state == HttpServerService.State.RUNNING && url != null
        binding.qrCodeImage.isVisible = showQr
        if (showQr && url != null) {
            binding.qrCodeImage.setImageBitmap(QrCodeGenerator.generate(url, 480))
        }
    }

    private fun updateConfigViews() {
        binding.portValueText.text = Settings.HTTP_SERVER_PORT.valueCompat.toString()
        binding.homeDirValueText.text =
            Settings.HTTP_SERVER_HOME_DIRECTORY.valueCompat.toUserFriendlyString()
        updateStateViews(HttpServerService.stateLiveData.valueCompat)
    }

    private fun showPortDialog() {
        val edit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(Settings.HTTP_SERVER_PORT.valueCompat.toString())
            setSelection(text.length)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ftp_server_port_title)
            .setView(edit)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val port = edit.text.toString().toIntOrNull()
                if (port != null && port in 1024..65535) {
                    Settings.HTTP_SERVER_PORT.putValue(port)
                    updateConfigViews()
                    restartIfRunning()
                } else {
                    showToast(R.string.http_server_port_invalid)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun restartIfRunning() {
        if (HttpServerService.stateLiveData.valueCompat == HttpServerService.State.RUNNING) {
            HttpServerService.stop(this)
            binding.root.postDelayed({ HttpServerService.start(this) }, 250L)
        }
    }
}
