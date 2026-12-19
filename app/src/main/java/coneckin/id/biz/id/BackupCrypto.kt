package coneckin.id.biz.id

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Hasil validasi kata sandi untuk enkripsi berkas cadangan. */
sealed class BackupPassphraseCheck {
    data object Valid : BackupPassphraseCheck()
    data object Empty : BackupPassphraseCheck()
    data object TooShort : BackupPassphraseCheck()
    data object Mismatch : BackupPassphraseCheck()
}

/** Hasil inspeksi awal format berkas cadangan saat impor. */
sealed class BackupInspectResult {
    data object Encrypted : BackupInspectResult()
    data class Plaintext(val data: AppData) : BackupInspectResult()
    data object Invalid : BackupInspectResult()
}

/** Hasil dekripsi berkas cadangan terenkripsi. */
sealed class BackupDecryptResult {
    data class Success(val data: AppData) : BackupDecryptResult()
    data object WrongPassphrase : BackupDecryptResult()
    data object InvalidFormat : BackupDecryptResult()
}

/**
 * Enkripsi dan dekripsi berkas cadangan akun menggunakan PBKDF2WithHmacSHA256
 * dan AES-256 GCM dengan salt 16-byte serta IV 12-byte acak per ekspor.
 * Tidak bergantung pada Android SDK sehingga dapat diuji penuh di JVM.
 */
object BackupCrypto {
    const val FORMAT_NAME = "coneckin-backup"
    const val FORMAT_VERSION = 1
    const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    const val DEFAULT_ITERATIONS = 100_000
    const val MIN_ITERATIONS = 10_000
    const val MAX_ITERATIONS = 1_000_000
    const val MIN_PASSPHRASE_LENGTH = 6
    const val MAX_BACKUP_BYTES = 1024 * 1024

    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val TAG_BITS = 128

    /**
     * Membaca stream UTF-8 dengan batas ukuran ketat untuk mencegah OutOfMemoryError
     * ketika pengguna memilih berkas berukuran besar di pemilih dokumen.
     * Mengembalikan null bila ukuran melebihi [maxBytes].
     */
    fun readBoundedUtf8(input: InputStream, maxBytes: Int = MAX_BACKUP_BYTES): String? {
        require(maxBytes > 0) { "Batas ukuran baca harus positif" }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    fun checkPassphrase(passphrase: String, confirm: String): BackupPassphraseCheck {
        if (passphrase.isEmpty()) return BackupPassphraseCheck.Empty
        if (passphrase.length < MIN_PASSPHRASE_LENGTH) return BackupPassphraseCheck.TooShort
        if (passphrase != confirm) return BackupPassphraseCheck.Mismatch
        return BackupPassphraseCheck.Valid
    }

    fun encrypt(
        data: AppData,
        passphrase: String,
        iterations: Int = DEFAULT_ITERATIONS
    ): String {
        require(passphrase.length >= MIN_PASSPHRASE_LENGTH) {
            "Kata sandi cadangan minimal $MIN_PASSPHRASE_LENGTH karakter"
        }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
            "Jumlah iterasi PBKDF2 di luar batas aman"
        }

        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val keyBytes = deriveKey(passphrase, salt, iterations)

        val ciphertext = try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, iv))
            cipher.doFinal(AppDataJson.toJson(data).toByteArray(Charsets.UTF_8))
        } finally {
            keyBytes.fill(0)
        }

        val encoder = Base64.getEncoder()
        return JSONObject()
            .put("format", FORMAT_NAME)
            .put("version", FORMAT_VERSION)
            .put("kdf", KDF_ALGORITHM)
            .put("iterations", iterations)
            .put("cipher", CIPHER_TRANSFORMATION)
            .put("salt", encoder.encodeToString(salt))
            .put("iv", encoder.encodeToString(iv))
            .put("ciphertext", encoder.encodeToString(ciphertext))
            .toString()
    }

    fun inspect(raw: String): BackupInspectResult {
        if (raw.isBlank() || raw.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_BYTES) {
            return BackupInspectResult.Invalid
        }
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return BackupInspectResult.Invalid
        if (root.optString("format", "") == FORMAT_NAME) {
            return if (hasValidEncryptedEnvelope(root)) {
                BackupInspectResult.Encrypted
            } else {
                BackupInspectResult.Invalid
            }
        }
        val legacy = runCatching { AppDataJson.parse(raw) }.getOrNull()
        return if (legacy != null) {
            BackupInspectResult.Plaintext(legacy)
        } else {
            BackupInspectResult.Invalid
        }
    }

    fun decrypt(raw: String, passphrase: String): BackupDecryptResult {
        if (passphrase.isEmpty()) return BackupDecryptResult.WrongPassphrase
        if (raw.isBlank() || raw.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_BYTES) {
            return BackupDecryptResult.InvalidFormat
        }
        val root = runCatching { JSONObject(raw) }.getOrNull()
            ?: return BackupDecryptResult.InvalidFormat
        if (!hasValidEncryptedEnvelope(root)) return BackupDecryptResult.InvalidFormat

        val iterations = root.optInt("iterations", -1)
        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(root.getString("salt")) }.getOrNull()
            ?: return BackupDecryptResult.InvalidFormat
        val iv = runCatching { decoder.decode(root.getString("iv")) }.getOrNull()
            ?: return BackupDecryptResult.InvalidFormat
        val ciphertext = runCatching { decoder.decode(root.getString("ciphertext")) }.getOrNull()
            ?: return BackupDecryptResult.InvalidFormat

        if (salt.size != SALT_BYTES || iv.size != IV_BYTES || ciphertext.size <= TAG_BITS / 8) {
            return BackupDecryptResult.InvalidFormat
        }

        val keyBytes = deriveKey(passphrase, salt, iterations)
        val plainBytes = try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, iv))
            cipher.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            return BackupDecryptResult.WrongPassphrase
        } catch (e: Exception) {
            return BackupDecryptResult.InvalidFormat
        } finally {
            keyBytes.fill(0)
        }

        val parsed = runCatching { AppDataJson.parse(String(plainBytes, Charsets.UTF_8)) }.getOrNull()
        return if (parsed != null) {
            BackupDecryptResult.Success(parsed)
        } else {
            BackupDecryptResult.InvalidFormat
        }
    }

    private fun hasValidEncryptedEnvelope(root: JSONObject): Boolean {
        if (root.optString("format", "") != FORMAT_NAME) return false
        if (root.optInt("version", -1) != FORMAT_VERSION) return false
        if (root.optString("kdf", "") != KDF_ALGORITHM) return false
        if (root.optString("cipher", "") != CIPHER_TRANSFORMATION) return false
        val iterations = root.optInt("iterations", -1)
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) return false
        return root.optString("salt", "").isNotBlank() &&
            root.optString("iv", "").isNotBlank() &&
            root.optString("ciphertext", "").isNotBlank()
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
