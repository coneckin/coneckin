package coneckin.id.biz.id

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Pengelola deteksi captive portal otomatis berbasis ConnectivityManager NetworkCallback
 * (PendingIntent) tanpa foreground service yang menguras baterai.
 */
object PortalMonitor {
    const val ACTION_PORTAL_DETECTED = "coneckin.id.biz.id.action.PORTAL_DETECTED"
    private const val PREFS = "coneckin_settings"
    private const val CHANNEL_ID = "coneckin_portal_alerts"
    private const val NOTIFICATION_ID = 2001
    private const val REQUEST_CODE_CALLBACK = 2101
    private const val REQUEST_CODE_LOGIN = 2102
    private const val TAG = "PortalMonitor"
    private const val PROBE_URL = "http://connectivitycheck.gstatic.com/generate_204"

    private val probeExecutor = Executors.newSingleThreadExecutor()

    private fun stateStore(context: Context): PortalMonitorStateStore =
        PortalMonitorStateStore(
            PrefsStore(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
        )

    fun isEnabled(context: Context): Boolean = stateStore(context).isEnabled()

    fun hasRuntimeNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (!hasRuntimeNotificationPermission(context)) return false
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java)
            ?: return false
        if (!nm.areNotificationsEnabled()) return false
        val channel = nm.getNotificationChannel(CHANNEL_ID)
        if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) {
            return false
        }
        return true
    }

    fun openNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            val fallback = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                "package:${context.packageName}".toUri()
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback) }
        }
    }

    fun setEnabled(context: Context, enabled: Boolean): Boolean {
        val appCtx = context.applicationContext
        return if (enabled) {
            ensureChannel(appCtx)
            val registered = registerCallback(appCtx)
            stateStore(appCtx).setEnabled(registered)
            registered
        } else {
            stateStore(appCtx).setEnabled(false)
            unregisterCallback(appCtx)
            dismissNotification(appCtx)
            true
        }
    }

    /** Menyelaraskan pendaftaran callback OS dengan preferensi pengguna saat app dibuka / reboot. */
    fun syncRegistration(context: Context) {
        val appCtx = context.applicationContext
        if (isEnabled(appCtx) && hasNotificationPermission(appCtx)) {
            ensureChannel(appCtx)
            registerCallback(appCtx)
        } else {
            unregisterCallback(appCtx)
        }
    }

    /** Dipanggil saat login berhasil atau koneksi sudah online: tutup notifikasi dan reset jeda. */
    fun onConnected(context: Context) {
        val appCtx = context.applicationContext
        dismissNotification(appCtx)
        stateStore(appCtx).clearCooldown()
    }

    fun dismissNotification(context: Context) {
        val nm = context.applicationContext.getSystemService(NotificationManager::class.java)
        nm?.cancel(NOTIFICATION_ID)
    }

    /** Menampilkan notifikasi uji langsung dari Pengaturan untuk demo dan verifikasi izin. */
    fun showTestNotification(context: Context, data: AppData): Boolean {
        val appCtx = context.applicationContext
        if (!hasNotificationPermission(appCtx)) return false
        val alert = buildTestPortalAlert(data) ?: return false
        ensureChannel(appCtx)
        postNotification(appCtx, alert)
        return true
    }

    internal fun handlePortalBroadcast(
        context: Context,
        network: Network?,
        onDone: () -> Unit
    ) {
        val appCtx = context.applicationContext
        probeExecutor.execute {
            try {
                val store = stateStore(appCtx)
                if (!store.isEnabled() || !hasNotificationPermission(appCtx)) return@execute

                val data = AccountStore(appCtx).load()
                val targetNet = network ?: findCaptiveWifiNetwork(appCtx)
                val probe = targetNet?.let { quickProbe(it) }
                val redirectHost = probe?.let { extractRedirectHost(it.first, it.second) }
                val now = System.currentTimeMillis()

                when (val decision = decidePortalNotification(
                    enabled = true,
                    data = data,
                    probeCode = probe?.first,
                    redirectHost = redirectHost,
                    lastNotifiedHost = store.lastNotifiedHost(),
                    lastNotifiedAtMs = store.lastNotifiedAtMs(),
                    nowMs = now
                )) {
                    is PortalNotifyDecision.Show -> {
                        ensureChannel(appCtx)
                        postNotification(appCtx, decision.content)
                        store.recordNotified(decision.content.cooldownKey, now)
                    }
                    PortalNotifyDecision.SkipAlreadyOnline -> {
                        dismissNotification(appCtx)
                        store.clearCooldown()
                    }
                    else -> Unit
                }
            } finally {
                onDone()
            }
        }
    }

    private fun callbackPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, PortalMonitorReceiver::class.java).apply {
            action = ACTION_PORTAL_DETECTED
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, REQUEST_CODE_CALLBACK, intent, flags)
    }

    private fun registerCallback(context: Context): Boolean = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (cm == null) {
            false
        } else {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
                .build()
            cm.registerNetworkCallback(request, callbackPendingIntent(context))
            true
        }
    } catch (e: Exception) {
        Log.w(TAG, "Gagal mendaftarkan network callback: ${e.javaClass.simpleName}")
        false
    }

    private fun unregisterCallback(context: Context) {
        runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
            cm.unregisterNetworkCallback(callbackPendingIntent(context))
        }
    }

    private fun findCaptiveWifiNetwork(context: Context): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val active = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(active) ?: return null
        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val isPortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        return if (isWifi && isPortal) active else null
    }

    private fun quickProbe(network: Network): Pair<Int, String?>? {
        var conn: HttpURLConnection? = null
        return try {
            conn = network.openConnection(URL(PROBE_URL)) as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 4_000
            conn.readTimeout = 4_000
            conn.responseCode to conn.getHeaderField("Location")
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Deteksi Portal WiFi",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Memberi tahu saat jaringan WiFi kampus memerlukan login portal."
        }
        nm.createNotificationChannel(channel)
    }

    private fun postNotification(context: Context, content: PortalAlertContent) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val loginIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_AUTO_LOGIN, true)
        }
        val pendingLogin = PendingIntent.getActivity(
            context,
            REQUEST_CODE_LOGIN,
            loginIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_wifi)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(pendingLogin)
            .addAction(R.drawable.ic_tile_wifi, "Login Sekarang", pendingLogin)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }
}

/**
 * Menerima callback OS ketika jaringan WiFi captive portal terdeteksi serta mendaftarkan
 * ulang pemantauan setelah perangkat menyala ulang atau aplikasi diperbarui.
 */
class PortalMonitorReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                PortalMonitor.syncRegistration(context)
            }

            PortalMonitor.ACTION_PORTAL_DETECTED -> {
                @Suppress("DEPRECATION")
                val network: Network? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK, Network::class.java)
                } else {
                    intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK)
                }
                val pendingResult = goAsync()
                PortalMonitor.handlePortalBroadcast(context, network) {
                    pendingResult.finish()
                }
            }
        }
    }
}
