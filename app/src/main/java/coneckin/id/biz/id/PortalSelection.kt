package coneckin.id.biz.id

import java.net.URI

sealed class PortalPick {
    data class Found(val account: Account, val portal: Portal) : PortalPick()
    data class Unknown(val host: String) : PortalPick()
    data class Failed(val message: String) : PortalPick()
}

/**
 * Memilih portal dan akun untuk login. Bila host redirect diketahui, hanya portal
 * dengan host itu yang dipertimbangkan. Akun yang dipilih pengguna diutamakan;
 * bila portal itu bukan miliknya, dipakai akun pemilik portal.
 */
fun pickPortal(data: AppData, redirectHost: String?): PortalPick {
    val active = data.activeAccount()
    val candidates = if (redirectHost != null) {
        data.portals.filter { it.host == redirectHost }
    } else {
        data.portals
    }
    if (candidates.isEmpty()) {
        return if (redirectHost != null) PortalPick.Unknown(redirectHost)
        else PortalPick.Failed("Belum ada portal tersimpan.")
    }
    val portal = candidates.firstOrNull { it.accountId == active?.id } ?: candidates.first()
    val account = data.accounts.firstOrNull { it.id == portal.accountId }
        ?: return PortalPick.Failed("Akun untuk portal ini tidak ditemukan.")
    return PortalPick.Found(account, portal)
}

/**
 * Menentukan URL halaman login portal tanpa menurunkan koneksi HTTPS ke HTTP.
 * Hanya mempertahankan URL redirect bila skemanya http/https dan host-nya cocok persis.
 */
fun resolvePortalLoginUrl(redirectUrl: String?, expectedHost: String): String {
    val cleanHost = expectedHost.trim().lowercase()
    val raw = redirectUrl?.trim().orEmpty()
    if (raw.isNotEmpty()) {
        val uri = runCatching { URI(raw) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        val host = uri?.host?.lowercase()
        if ((scheme == "http" || scheme == "https") && host == cleanHost) {
            return raw
        }
    }
    return "http://$cleanHost/login"
}

/**
 * Memeriksa apakah target pengiriman formulir (action / formaction) tetap berada
 * pada host portal yang terdaftar (mencegah eksfiltrasi kredensial via cross-origin POST).
 */
fun isAllowedFormTarget(pageUrl: String, rawAction: String?, expectedHost: String): Boolean {
    val cleanHost = expectedHost.trim().lowercase()
    val pageUri = runCatching { URI(pageUrl.trim()) }.getOrNull() ?: return false
    val pageScheme = pageUri.scheme?.lowercase()
    if ((pageScheme != "http" && pageScheme != "https") || pageUri.host?.lowercase() != cleanHost) {
        return false
    }
    val action = rawAction?.trim().orEmpty()
    if (action.isEmpty() || action.startsWith("#")) return true
    if (action.lowercase().startsWith("javascript:")) return true

    val resolved = runCatching { pageUri.resolve(action) }.getOrNull() ?: return false
    val scheme = resolved.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return false
    return resolved.host?.lowercase() == cleanHost
}
