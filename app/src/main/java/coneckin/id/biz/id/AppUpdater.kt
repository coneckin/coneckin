package coneckin.id.biz.id

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : UpdateUiState()
    data class NeedPermission(val apkFile: File) : UpdateUiState()
    data class ReadyToInstall(val apkFile: File) : UpdateUiState()
    data class Failed(val message: String) : UpdateUiState()
}

object AppUpdater {
    private const val UPDATES_DIR = "updates"
    private const val APK_FILE_NAME = "coneckin-update.apk"
    private const val PART_FILE_NAME = "coneckin-update.apk.part"

    private fun updatesDir(context: Context): File = File(context.cacheDir, UPDATES_DIR)

    fun cleanupOldUpdates(context: Context) {
        runCatching {
            val dir = updatesDir(context)
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        val packageIntent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            "package:${context.packageName}".toUri()
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(packageIntent) }.onFailure {
            val fallback = Intent(Settings.ACTION_SECURITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(fallback) }
        }
    }

    /**
     * Memanggil installer sistem Android (bukan silent install); pengguna tetap
     * mengonfirmasi satu kali pada dialog Update sistem.
     */
    fun launchInstaller(context: Context, apkFile: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    suspend fun downloadAndVerify(
        context: Context,
        startUrl: String = APK_URL,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): UpdateUiState = withContext(Dispatchers.IO) {
        if (!isHttpsUrl(startUrl)) {
            return@withContext UpdateUiState.Failed("URL pembaruan tidak valid atau bukan HTTPS.")
        }

        val dir = updatesDir(context).apply { mkdirs() }
        cleanupOldUpdates(context)
        val partFile = File(dir, PART_FILE_NAME)
        val finalFile = File(dir, APK_FILE_NAME)

        var conn: HttpURLConnection? = null
        try {
            var currentUrl = startUrl
            var redirects = 0
            while (true) {
                coroutineContext.ensureActive()
                conn?.disconnect()
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    setRequestProperty("Accept-Encoding", "identity")
                    setRequestProperty("Accept", "application/vnd.android.package-archive, */*")
                }
                val code = conn.responseCode
                if (isRedirectCode(code)) {
                    if (redirects >= UPDATE_MAX_REDIRECTS) {
                        return@withContext UpdateUiState.Failed("Terlalu banyak pengalihan saat mengunduh.")
                    }
                    val nextUrl = resolveHttpsRedirect(currentUrl, conn.getHeaderField("Location"))
                        ?: return@withContext UpdateUiState.Failed(
                            "Pengalihan unduhan ditolak karena tidak memakai HTTPS."
                        )
                    currentUrl = nextUrl
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    return@withContext UpdateUiState.Failed("Gagal mengunduh pembaruan (HTTP $code).")
                }
                break
            }

            val connection = conn!!
            val totalBytes = connection.contentLengthLong
            if (totalBytes > UPDATE_MAX_BYTES) {
                return@withContext UpdateUiState.Failed("Ukuran file pembaruan melebihi batas aman.")
            }

            var downloaded = 0L
            var lastReported = 0L
            connection.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        downloaded += read
                        if (downloaded > UPDATE_MAX_BYTES) {
                            return@withContext UpdateUiState.Failed("Ukuran file pembaruan melebihi batas aman.")
                        }
                        output.write(buffer, 0, read)
                        if (downloaded - lastReported >= 64 * 1024 ||
                            (totalBytes > 0 && downloaded >= totalBytes)
                        ) {
                            lastReported = downloaded
                            withContext(Dispatchers.Main) {
                                onProgress(downloaded, totalBytes)
                            }
                        }
                    }
                }
            }
            if (downloaded != lastReported) {
                withContext(Dispatchers.Main) {
                    onProgress(downloaded, totalBytes)
                }
            }

            finalFile.delete()
            if (!isValidApkSize(downloaded) || !partFile.renameTo(finalFile)) {
                partFile.delete()
                return@withContext UpdateUiState.Failed("Berkas pembaruan tidak lengkap.")
            }

            when (val trust = verifyDownloadedApk(context, finalFile)) {
                is ApkTrustCheck.Rejected -> {
                    finalFile.delete()
                    return@withContext UpdateUiState.Failed(trust.message)
                }
                ApkTrustCheck.Trusted -> Unit
            }

            if (canInstallPackages(context)) {
                UpdateUiState.ReadyToInstall(finalFile)
            } else {
                UpdateUiState.NeedPermission(finalFile)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            partFile.delete()
            finalFile.delete()
            throw e
        } catch (e: Exception) {
            partFile.delete()
            finalFile.delete()
            UpdateUiState.Failed("Tidak dapat mengunduh pembaruan. Periksa koneksi internet Anda.")
        } finally {
            conn?.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyDownloadedApk(context: Context, apkFile: File): ApkTrustCheck {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        val installedInfo = runCatching {
            pm.getPackageInfo(context.packageName, flags)
        }.getOrNull() ?: return ApkTrustCheck.Rejected("Gagal membaca informasi aplikasi terpasang.")

        val archiveInfo = runCatching {
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        }.getOrNull() ?: return ApkTrustCheck.Rejected("Berkas APK pembaruan rusak atau tidak valid.")

        return verifyApkTrust(
            expectedPackage = context.packageName,
            archivePackage = archiveInfo.packageName,
            installedSigners = signerDigests(installedInfo),
            archiveSigners = signerDigests(archiveInfo),
            installedVersionCode = installedInfo.longVersionCode,
            archiveVersionCode = archiveInfo.longVersionCode
        )
    }

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signingInfo = info.signingInfo
        val signers = if (signingInfo != null) {
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            info.signatures
        } ?: return emptySet()

        val md = MessageDigest.getInstance("SHA-256")
        return signers.map { sig ->
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
