package com.sharan.tubenest

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Keeps downloads going when the screen is off or you switch apps. */
class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() { super.onCreate(); instance = this }
    override fun onDestroy() { instance = null; running = false; super.onDestroy() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = build(this)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, n)
        if (Engine.activeCount() == 0) {
            @Suppress("DEPRECATION") stopForeground(true); running = false; stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val ID = 7
        @Volatile private var running = false
        @Volatile private var instance: DownloadService? = null
        private var lastKick = 0L

        fun kick(ctx: Context) {
            val active = Engine.activeCount()
            if (active > 0 && !running) {
                running = true
                try { ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java)) } catch (_: Exception) { running = false }
            } else if (active == 0 && running) {
                running = false
                instance?.let {
                    @Suppress("DEPRECATION") it.stopForeground(true)
                    it.stopSelf()
                }
                NotificationManagerCompat.from(ctx).cancel(ID)
            } else if (running) {
                val now = System.currentTimeMillis()
                if (now - lastKick < 900) return
                lastKick = now
                try { NotificationManagerCompat.from(ctx).notify(ID, build(ctx)) } catch (_: SecurityException) { }
            }
        }

        private fun openApp(ctx: Context) = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        fun build(ctx: Context): Notification {
            val running = synchronized(Engine.jobs) { Engine.jobs.filter { it.status == "running" } }
            val waiting = Engine.activeCount() - running.size
            val first = running.firstOrNull()
            val title = if (first != null) first.title.take(60) else "Getting ready…"
            val text = buildString {
                if (first != null) append("${first.stage} · ${first.progress.toInt()}%")
                if (first?.item?.isNotEmpty() == true) append(" · item ${first.item}")
                if (running.size > 1) append(" · +${running.size - 1} more")
                if (waiting > 0) append(" · $waiting waiting")
            }
            return NotificationCompat.Builder(ctx, App.CH_PROGRESS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(100, first?.progress?.toInt() ?: 0, first == null)
                .setContentIntent(openApp(ctx))
                .build()
        }

        fun notifyDone(ctx: Context, job: Job) {
            val nid = job.id.hashCode()
            val auto = Cloud.auto
            // Auto-send: if TubeNest is open, jump straight to the Drive/OneDrive upload screen.
            if (auto.isNotEmpty()) {
                val act = MainActivity.visible
                val i = Cloud.forJob(ctx, auto, job)
                if (act != null && i != null) {
                    act.runOnUiThread { try { act.startActivity(i) } catch (_: Exception) { } }
                }
            }
            val b = NotificationCompat.Builder(ctx, App.CH_DONE)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(if (job.kind == "audio") "Audio saved on phone" else "Video saved on phone")
                .setContentText(job.title.take(80))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx))
            var req = nid * 4
            for (id in Cloud.targets.keys) {
                val i = Cloud.forJob(ctx, id, job) ?: continue
                val pi = PendingIntent.getActivity(ctx, ++req, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                b.addAction(0, "Save to " + Cloud.label(id), pi)
                // App in the background with auto-send on: tapping the notification uploads.
                if (id == auto && MainActivity.visible == null) {
                    b.setContentIntent(pi).setContentText("Tap to save to ${Cloud.label(id)} · " + job.title.take(60))
                }
            }
            try { NotificationManagerCompat.from(ctx).notify(nid, b.build()) } catch (_: SecurityException) { }
        }
    }
}
