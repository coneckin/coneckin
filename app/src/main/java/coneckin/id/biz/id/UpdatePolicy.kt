package coneckin.id.biz.id

import java.net.URI
import java.util.Locale

const val UPDATE_MAX_REDIRECTS = 5
const val UPDATE_MAX_BYTES = 25L * 1024L * 1024L

sealed class ApkTrustCheck {
    data object Trusted : ApkTrustCheck()
    data class Rejected(val message: String) : ApkTrustCheck()
}

/** Memastikan URL memakai HTTPS dan memiliki host yang valid. */
fun isHttpsUrl(url: String): Boolean {
    val parsed = runCatching { URI(url.trim()) }.getOrNull() ?: return false
    return parsed.scheme.equals("https", ignoreCase = true) && !parsed.host.isNullOrBlank()
}

fun isRedirectCode(code: Int): Boolean =
    code == 301 || code == 302 || code == 303 || code == 307 || code == 308

/**
 * Menyelesaikan target redirect terhadap [currentUrl] dan menolak skema selain HTTPS
 * agar pengunduhan APK tidak pernah diturunkan ke HTTP biasa.
 */
fun resolveHttpsRedirect(currentUrl: String, location: String?): String? {
    val raw = location?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val resolved = runCatching { URI(currentUrl).resolve(raw) }.getOrNull() ?: return null
    if (!resolved.scheme.equals("https", ignoreCase = true)) return null
    if (resolved.host.isNullOrBlank()) return null
    return resolved.toString()
}

fun isValidApkSize(bytes: Long): Boolean = bytes in 1L..UPDATE_MAX_BYTES

/**
 * Memverifikasi kecocokan package ID, sertifikat penandatangan (signing key), dan versi APK
 * sebelum diserahkan ke Package Installer sistem Android.
 */
fun verifyApkTrust(
    expectedPackage: String,
    archivePackage: String?,
    installedSigners: Set<String>,
    archiveSigners: Set<String>,
    installedVersionCode: Long,
    archiveVersionCode: Long
): ApkTrustCheck {
    if (archivePackage != expectedPackage) {
        return ApkTrustCheck.Rejected("Paket APK pembaruan tidak cocok dengan aplikasi ini.")
    }
    if (installedSigners.isEmpty() || archiveSigners.isEmpty() ||
        installedSigners.intersect(archiveSigners).isEmpty()
    ) {
        return ApkTrustCheck.Rejected(
            "Tanda tangan APK pembaruan tidak cocok dengan aplikasi yang terpasang " +
                "(misalnya build debug vs rilis). Pasang APK rilis resmi secara manual sekali."
        )
    }
    if (archiveVersionCode < installedVersionCode) {
        return ApkTrustCheck.Rejected("Versi APK pembaruan lebih lama dari versi yang terpasang.")
    }
    return ApkTrustCheck.Trusted
}

fun downloadFraction(downloadedBytes: Long, totalBytes: Long): Float? {
    if (totalBytes <= 0L) return null
    return (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
}

fun formatDownloadProgress(downloadedBytes: Long, totalBytes: Long): String {
    val mbDown = String.format(Locale.US, "%.2f", downloadedBytes / (1024.0 * 1024.0))
    if (totalBytes <= 0L) return "Mengunduh $mbDown MB..."
    val mbTotal = String.format(Locale.US, "%.2f", totalBytes / (1024.0 * 1024.0))
    val pct = ((downloadedBytes * 100L) / totalBytes).coerceIn(0L, 100L)
    return "Mengunduh $mbDown / $mbTotal MB ($pct%)"
}
