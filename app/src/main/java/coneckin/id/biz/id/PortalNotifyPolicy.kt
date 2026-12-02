package coneckin.id.biz.id

import java.net.URI

const val PORTAL_NOTIFY_COOLDOWN_MS = 60_000L
const val GENERIC_PORTAL_KEY = "*"

/** Isi notifikasi deteksi captive portal siap tampil. */
data class PortalAlertContent(
    val title: String,
    val text: String,
    val accountName: String,
    val portalHost: String?,
    val cooldownKey: String
)

/** Keputusan apakah notifikasi captive portal perlu ditampilkan atau dilewati. */
sealed class PortalNotifyDecision {
    data class Show(val content: PortalAlertContent) : PortalNotifyDecision()
    data object SkipDisabled : PortalNotifyDecision()
    data object SkipNoAccounts : PortalNotifyDecision()
    data object SkipCooldown : PortalNotifyDecision()
    data object SkipAlreadyOnline : PortalNotifyDecision()
    data object SkipUnregisteredPortal : PortalNotifyDecision()
}

/**
 * Mengekstrak dan menormalisasi host tujuan dari header Location hasil probe generate_204.
 * Mengembalikan null bila kode 204 (sudah online) atau header tidak valid.
 */
fun extractRedirectHost(
    probeCode: Int,
    location: String?,
    baseUrl: String = "http://connectivitycheck.gstatic.com/generate_204"
): String? {
    if (probeCode == 204) return null
    val raw = location?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val resolved = runCatching { URI(baseUrl).resolve(raw) }.getOrNull() ?: return null
    val host = resolved.host ?: return null
    return normalizeHost(host)
}

/** Memeriksa apakah notifikasi untuk portal yang sama masih dalam masa jeda anti-spam. */
fun isInPortalNotifyCooldown(
    hostKey: String,
    lastNotifiedHost: String?,
    lastNotifiedAtMs: Long,
    nowMs: Long,
    cooldownMs: Long = PORTAL_NOTIFY_COOLDOWN_MS
): Boolean {
    if (lastNotifiedHost != hostKey || lastNotifiedAtMs <= 0L) return false
    val elapsed = nowMs - lastNotifiedAtMs
    return elapsed in 0L until cooldownMs
}

/**
 * Menentukan apakah notifikasi login cepat perlu ditampilkan ketika OS mendeteksi
 * jaringan WiFi dengan kapabilitas captive portal.
 */
fun decidePortalNotification(
    enabled: Boolean,
    data: AppData,
    probeCode: Int?,
    redirectHost: String?,
    lastNotifiedHost: String?,
    lastNotifiedAtMs: Long,
    nowMs: Long,
    cooldownMs: Long = PORTAL_NOTIFY_COOLDOWN_MS
): PortalNotifyDecision {
    if (!enabled) return PortalNotifyDecision.SkipDisabled
    if (data.accounts.isEmpty()) return PortalNotifyDecision.SkipNoAccounts
    if (probeCode == 204) return PortalNotifyDecision.SkipAlreadyOnline

    val content = if (redirectHost != null) {
        when (val pick = pickPortal(data, redirectHost)) {
            is PortalPick.Found -> PortalAlertContent(
                title = "Portal ${pick.account.name} terdeteksi",
                text = "Ketuk untuk login otomatis ke ${pick.portal.host}.",
                accountName = pick.account.name,
                portalHost = pick.portal.host,
                cooldownKey = pick.portal.host
            )
            is PortalPick.Unknown, is PortalPick.Failed ->
                return PortalNotifyDecision.SkipUnregisteredPortal
        }
    } else {
        val active = data.activeAccount() ?: return PortalNotifyDecision.SkipNoAccounts
        PortalAlertContent(
            title = "Portal WiFi terdeteksi",
            text = "Ketuk untuk login otomatis dengan akun ${active.name}.",
            accountName = active.name,
            portalHost = null,
            cooldownKey = GENERIC_PORTAL_KEY
        )
    }

    if (isInPortalNotifyCooldown(content.cooldownKey, lastNotifiedHost, lastNotifiedAtMs, nowMs, cooldownMs)) {
        return PortalNotifyDecision.SkipCooldown
    }
    return PortalNotifyDecision.Show(content)
}

/** Membangun konten notifikasi uji menggunakan akun aktif dan portal pertamanya. */
fun buildTestPortalAlert(data: AppData): PortalAlertContent? {
    val active = data.activeAccount() ?: return null
    val portal = data.portals.firstOrNull { it.accountId == active.id }
    return if (portal != null) {
        PortalAlertContent(
            title = "Portal ${active.name} terdeteksi",
            text = "Ketuk untuk login otomatis ke ${portal.host}.",
            accountName = active.name,
            portalHost = portal.host,
            cooldownKey = portal.host
        )
    } else {
        PortalAlertContent(
            title = "Portal WiFi terdeteksi",
            text = "Ketuk untuk login otomatis dengan akun ${active.name}.",
            accountName = active.name,
            portalHost = null,
            cooldownKey = GENERIC_PORTAL_KEY
        )
    }
}

/** Penyimpanan preferensi dan status cooldown deteksi portal berbasis KeyValueStore. */
class PortalMonitorStateStore(private val storage: KeyValueStore) {
    fun isEnabled(): Boolean = storage.getString(KEY_ENABLED) == "true"

    fun setEnabled(enabled: Boolean) {
        storage.putString(KEY_ENABLED, if (enabled) "true" else "false")
        if (!enabled) clearCooldown()
    }

    fun lastNotifiedHost(): String? = storage.getString(KEY_LAST_HOST)?.ifEmpty { null }

    fun lastNotifiedAtMs(): Long = storage.getString(KEY_LAST_AT)?.toLongOrNull() ?: 0L

    fun recordNotified(hostKey: String, nowMs: Long) {
        storage.putString(KEY_LAST_HOST, hostKey)
        storage.putString(KEY_LAST_AT, nowMs.toString())
    }

    fun clearCooldown() {
        storage.putString(KEY_LAST_HOST, "")
        storage.putString(KEY_LAST_AT, "0")
    }

    companion object {
        const val KEY_ENABLED = "portal_notify_enabled"
        const val KEY_LAST_HOST = "portal_notify_last_host"
        const val KEY_LAST_AT = "portal_notify_last_at"
    }
}
