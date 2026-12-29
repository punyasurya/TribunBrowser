package com.surya.videodownloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Layanan latar (foreground service) selama ada unduhan, supaya Android tidak menghentikan
 * aplikasi saat HP dikunci atau layar mati. Menampilkan satu notifikasi progres gabungan.
 * Antreannya sendiri dijalankan oleh DownloaderViewModel; layanan ini hanya menjaga prosesnya hidup.
 */
class DownloadService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // CPU tetap bangun (tanpa menyalakan layar) supaya antrean bisa lanjut ke video berikutnya.
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VideoDownloader:download")
            .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        @Suppress("DEPRECATION")
        wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "VideoDownloader:download")
            .apply { setReferenceCounted(false); runCatching { acquire() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = build(this, lastTitle, lastText, ongoing = true)
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        runCatching { ServiceCompat.startForeground(this, ONGOING_ID, n, type) }
            .onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    /** Android 15: batas waktu layanan dataSync habis. Unduhan di DownloadManager tetap lanjut. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { wakeLock?.release() }
        runCatching { wifiLock?.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ONGOING_ID = 1
        private const val DONE_ID = 2

        @Volatile private var running = false
        private var lastTitle = "Menyiapkan download…"
        private var lastText = ""

        fun start(context: Context) {
            if (running) return
            ensureChannel(context)
            lastTitle = "Menyiapkan download…"
            lastText = ""
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
                running = true
            }
        }

        fun update(context: Context, title: String, text: String) {
            lastTitle = title
            lastText = text
            if (!running) return
            runCatching { manager(context).notify(ONGOING_ID, build(context, title, text, ongoing = true)) }
        }

        /** Hentikan layanan dan tampilkan ringkasan "selesai". */
        fun finish(context: Context, summary: String) {
            if (!running) return
            running = false
            context.stopService(Intent(context, DownloadService::class.java))
            runCatching { manager(context).notify(DONE_ID, build(context, "Download selesai", summary, ongoing = false)) }
        }

        private fun manager(context: Context) =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val ch = NotificationChannel(CHANNEL, "Download", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Progres download video"
            manager(context).createNotificationChannel(ch)
        }

        private fun build(context: Context, title: String, text: String, ongoing: Boolean): Notification {
            val open = PendingIntent.getActivity(
                context,
                0,
                // Sama seperti membuka dari ikon aplikasi: kembali ke layar yang sedang terbuka.
                Intent(context, MainActivity::class.java)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(if (ongoing) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }
}
