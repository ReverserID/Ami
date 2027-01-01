package io.github.reverserid.ami.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import io.github.reverserid.ami.R
import io.github.reverserid.ami.app.MainActivity

/**
 * Foreground service that keeps the bridge process alive so the HTTP bridge and the
 * engine-to-app provider stay reachable even when the user leaves the UI. Infinix/Transsion
 * and other OEMs aggressively kill the process as soon as the last activity is gone, which
 * breaks long-running hooks. A foreground notification is the only reliable mitigation that
 * does not require hidden APIs.
 */
class BridgeKeepAliveService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        val notif = buildNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "dx_bridge_keepalive"
        const val NOTIF_ID = 0xDB1

        /** Idempotent: safe to call from App.onCreate. */
        fun start(context: Context) {
            val intent = Intent(context.applicationContext, BridgeKeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.applicationContext.startForegroundService(intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.applicationContext.stopService(
                Intent(context.applicationContext, BridgeKeepAliveService::class.java)
            )
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Bridge keep-alive",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Keeps the Ami bridge and hook engine reachable in the background."
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        private fun buildNotification(context: Context): Notification {
            val pending = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_logo_foreground)
                .setContentTitle("Ami bridge active")
                .setContentText("HTTP bridge :8791 · tap to manage")
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(pending)
                .setPriority(Notification.PRIORITY_MIN)
            return builder.build()
        }
    }
}
