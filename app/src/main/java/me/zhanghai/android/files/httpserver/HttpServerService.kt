/*
 * Copyright (c) 2026 Haoke Community Optimization (based on Material Files by Hai Zhang)
 * All Rights Reserved.
 */

package me.zhanghai.android.files.httpserver

import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java.net.InetAddress
import java.util.concurrent.Executors
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppLocaleHelper
import me.zhanghai.android.files.app.NotificationIds
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.mainExecutorCompat
import me.zhanghai.android.files.compat.stopForegroundCompat
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.NotificationChannelTemplate
import me.zhanghai.android.files.util.NotificationTemplate
import me.zhanghai.android.files.util.RuntimeBroadcastReceiver
import me.zhanghai.android.files.util.WakeWifiLock
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.getLocalAddress
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat

object HttpServerUrl {
    fun getUrl(): String? {
        val localAddress = InetAddress::class.getLocalAddress() ?: return null
        val host = localAddress.hostAddress ?: return null
        val port = Settings.HTTP_SERVER_PORT.valueCompat
        return "http://$host:$port/"
    }

    fun createChangeReceiver(context: Context, onChange: () -> Unit): RuntimeBroadcastReceiver =
        RuntimeBroadcastReceiver(
            IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION),
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    onChange()
                }
            },
            context
        )
}

val httpServerServiceNotificationTemplate =
    NotificationTemplate(
        NotificationChannelTemplate(
            "http_server",
            R.string.notification_channel_http_server_name,
            NotificationManagerCompat.IMPORTANCE_LOW,
            descriptionRes = R.string.notification_channel_http_server_description,
            showBadge = false
        ),
        colorRes = R.color.color_primary,
        smallIcon = R.drawable.notification_icon,
        contentTitleRes = R.string.http_server_title,
        ongoing = true,
        onlyAlertOnce = true,
        category = NotificationCompat.CATEGORY_SERVICE,
        priority = NotificationCompat.PRIORITY_LOW
    )

class HttpServerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        HttpServerService.stop(context)
    }

    companion object {
        fun createIntent(): Intent = Intent(application, HttpServerReceiver::class.java)
    }
}

class HttpServerService : Service() {
    private var state = State.STOPPED
        set(value) {
            field = value
            _stateLiveData.value = value
        }

    private lateinit var wakeWifiLock: WakeWifiLock
    private lateinit var networkReceiver: RuntimeBroadcastReceiver
    private val executorService = Executors.newSingleThreadExecutor()
    private var server: LanHttpServer? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleHelper.wrapContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        wakeWifiLock = WakeWifiLock(HttpServerService::class.java.simpleName)
        networkReceiver = HttpServerUrl.createChangeReceiver(this) { updateForegroundNotification() }
        executeStart()
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        super.onDestroy()
        executeStop()
        executorService.shutdown()
    }

    private fun executeStart() {
        if (state == State.STARTING || state == State.RUNNING) return
        wakeWifiLock.isAcquired = true
        updateForegroundNotification()
        networkReceiver.register()
        state = State.STARTING
        executorService.execute {
            val homePath = Settings.HTTP_SERVER_HOME_DIRECTORY.valueCompat
            val rootDir = if (homePath.isLinuxPath) {
                homePath.toFile()
            } else {
                @Suppress("DEPRECATION")
                android.os.Environment.getExternalStorageDirectory()
            }
            val port = Settings.HTTP_SERVER_PORT.valueCompat.coerceIn(1024, 65535)
            val writable = Settings.HTTP_SERVER_WRITABLE.valueCompat
            val instance = LanHttpServer(rootDir, port, writable)
            try {
                instance.start()
                server = instance
                mainExecutorCompat.execute { state = State.RUNNING }
            } catch (e: Exception) {
                e.printStackTrace()
                mainExecutorCompat.execute {
                    state = State.STOPPED
                    showToast(e.toString())
                    networkReceiver.unregister()
                    stopForegroundCompat(ServiceCompat.STOP_FOREGROUND_REMOVE)
                    wakeWifiLock.isAcquired = false
                    stopSelf()
                }
            }
        }
    }

    private fun executeStop() {
        if (state == State.STOPPING || state == State.STOPPED) return
        state = State.STOPPING
        executorService.execute {
            server?.stop()
            server = null
            mainExecutorCompat.execute { state = State.STOPPED }
        }
        networkReceiver.unregister()
        stopForegroundCompat(ServiceCompat.STOP_FOREGROUND_REMOVE)
        wakeWifiLock.isAcquired = false
    }

    private fun updateForegroundNotification() {
        val urlText = HttpServerUrl.getUrl()
            ?: getString(R.string.ftp_server_url_summary_no_local_inet_address)
        val contentIntent = HttpServerActivity::class.createIntent()
        val contentPendingIntent = PendingIntent.getActivity(
            this, HttpServerActivity::class.hashCode(), contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPendingIntent = PendingIntent.getBroadcast(
            this, HttpServerReceiver::class.hashCode(), HttpServerReceiver.createIntent(),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = httpServerServiceNotificationTemplate.createBuilder(this)
            .setContentText(urlText)
            .setContentIntent(contentPendingIntent)
            .addAction(R.drawable.stop_icon_white_24dp, getString(R.string.stop), stopPendingIntent)
            .build()
        startForeground(NotificationIds.HTTP_SERVER, notification)
    }

    companion object {
        private val _stateLiveData = MutableLiveData(State.STOPPED)
        val stateLiveData: LiveData<State>
            get() = _stateLiveData

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, HttpServerService::class.java)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, HttpServerService::class.java))
        }
    }

    enum class State {
        STARTING,
        RUNNING,
        STOPPING,
        STOPPED
    }
}
