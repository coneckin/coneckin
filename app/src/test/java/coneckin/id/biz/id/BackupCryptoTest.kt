package coneckin.id.biz.id

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.Base64

class BackupCryptoTest {

    private fun sampleData(): AppData = AppData(
        accounts = listOf(
            Account("id-1", "ULBI", "714250042", "rahasia!2026"),
            Account("id-2", "Lab Jaringan", "user.lab", "sandi#lab")
        ),
        portals = listOf(
            Portal("ypbpi.hotspot", "id-1"),
            Portal("lab.ulbi.ac.id", "id-2")
        ),
        activeAccountId = "id-1"
    )

    @Test
    fun checkPassphrase_validatesEmptyLengthAndConfirmation() {
        assertEquals(BackupPassphraseCheck.Empty, BackupCrypto.checkPassphrase("", ""))
        assertEquals(BackupPassphraseCheck.TooShort, BackupCrypto.checkPassphrase("12345", "12345"))
        assertEquals(BackupPassphraseCheck.Mismatch, BackupCrypto.checkPassphrase("rahasia1", "rahasia2"))
        assertEquals(BackupPassphraseCheck.Valid, BackupCrypto.checkPassphrase("rahasia1", "rahasia1"))
    }

    @Test
    fun encryptAndDecrypt_roundTripPreservesAllAccountsAndHidesSecrets() {
        val original = sampleData()
        val encrypted = BackupCrypto.encrypt(original, "sandi-aman-123", iterations = 10_000)

        assertFalse(encrypted.contains("rahasia!2026"))
        assertFalse(encrypted.contains("714250042"))
        assertFalse(encrypted.contains("ypbpi.hotspot"))
        assertEquals(BackupInspectResult.Encrypted, BackupCrypto.inspect(encrypted))

        val result = BackupCrypto.decrypt(encrypted, "sandi-aman-123")
        assertEquals(BackupDecryptResult.Success(original), result)
    }

    @Test
    fun encrypt_usesUniqueSaltAndIvEachTime() {
        val data = sampleData()
        val first = BackupCrypto.encrypt(data, "sandi-sama", iterations = 10_000)
        val second = BackupCrypto.encrypt(data, "sandi-sama", iterations = 10_000)

        assertNotEquals(first, second)
        val j1 = JSONObject(first)
        val j2 = JSONObject(second)
        assertNotEquals(j1.getString("salt"), j2.getString("salt"))
        assertNotEquals(j1.getString("iv"), j2.getString("iv"))
        assertNotEquals(j1.getString("ciphertext"), j2.getString("ciphertext"))
    }

    @Test
    fun decrypt_wrongPassphraseOrTamperedCiphertextReturnsWrongPassphrase() {
        val encrypted = BackupCrypto.encrypt(sampleData(), "benar123", iterations = 10_000)

        assertEquals(BackupDecryptResult.WrongPassphrase, BackupCrypto.decrypt(encrypted, ""))
        assertEquals(BackupDecryptResult.WrongPassphrase, BackupCrypto.decrypt(encrypted, "salah123"))

        // Modifikasi 1 bit ciphertext harus ditolak oleh tag autentikasi AES-GCM
        val obj = JSONObject(encrypted)
        val ct = Base64.getDecoder().decode(obj.getString("ciphertext"))
        ct[0] = (ct[0].toInt() xor 0x01).toByte()
        obj.put("ciphertext", Base64.getEncoder().encodeToString(ct))
        assertEquals(
            BackupDecryptResult.WrongPassphrase,
            BackupCrypto.decrypt(obj.toString(), "benar123")
        )
    }

    @Test
    fun inspect_supportsLegacyPlaintextBackupAndRejectsMalformedInput() {
        val data = sampleData()
        val legacyJson = AppDataJson.toJson(data)

        assertEquals(BackupInspectResult.Plaintext(data), BackupCrypto.inspect(legacyJson))
        assertEquals(BackupInspectResult.Invalid, BackupCrypto.inspect(""))
        assertEquals(BackupInspectResult.Invalid, BackupCrypto.inspect("bukan-json"))
        assertEquals(BackupInspectResult.Invalid, BackupCrypto.inspect("""{"foo":"bar"}"""))

        val badVersion = JSONObject()
            .put("format", BackupCrypto.FORMAT_NAME)
            .put("version", 99)
            .put("kdf", BackupCrypto.KDF_ALGORITHM)
            .put("iterations", 10_000)
            .put("cipher", BackupCrypto.CIPHER_TRANSFORMATION)
            .put("salt", "AA==")
            .put("iv", "AA==")
            .put("ciphertext", "AA==")
            .toString()
        assertEquals(BackupInspectResult.Invalid, BackupCrypto.inspect(badVersion))
    }

    @Test
    fun decrypt_rejectsInvalidEnvelopeFieldsAndOutOfRangeIterations() {
        assertEquals(BackupDecryptResult.InvalidFormat, BackupCrypto.decrypt("bukan-json", "sandi123"))
        assertEquals(BackupDecryptResult.InvalidFormat, BackupCrypto.decrypt("", "sandi123"))

        val base = JSONObject(BackupCrypto.encrypt(sampleData(), "sandi123", iterations = 10_000))

        // Iterasi di luar rentang aman (mencegah DoS PBKDF2)
        val highIter = JSONObject(base.toString()).put("iterations", 99_999_999)
        assertEquals(BackupDecryptResult.InvalidFormat, BackupCrypto.decrypt(highIter.toString(), "sandi123"))

        // Panjang salt atau IV salah
        val badSalt = JSONObject(base.toString()).put("salt", Base64.getEncoder().encodeToString(ByteArray(4)))
        assertEquals(BackupDecryptResult.InvalidFormat, BackupCrypto.decrypt(badSalt.toString(), "sandi123"))

        val badIv = JSONObject(base.toString()).put("iv", Base64.getEncoder().encodeToString(ByteArray(4)))
        assertEquals(BackupDecryptResult.InvalidFormat, BackupCrypto.decrypt(badIv.toString(), "sandi123"))

        // Ciphertext terlalu pendek (kurang dari tag GCM 16 byte)
        val shortCt = JSONObject(base.toString()).put("ciphertext", Base64.getEncoder().encodeToString(ByteArray(8)))
        assertEquals(BackupDecryptResult.InvalidFormat, BackupCrypto.decrypt(shortCt.toString(), "sandi123"))

        // Base64 rusak
        val badB64 = JSONObject(base.toString()).put("ciphertext", "!!!tidak-valid!!!")
        assertEquals(BackupDecryptResult.InvalidFormat, BackupCrypto.decrypt(badB64.toString(), "sandi123"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun encrypt_rejectsShortPassphrase() {
        BackupCrypto.encrypt(sampleData(), "12345")
    }

    @Test(expected = IllegalArgumentException::class)
    fun encrypt_rejectsTooLowIterations() {
        BackupCrypto.encrypt(sampleData(), "sandi123", iterations = 100)
    }

    @Test
    fun readBoundedUtf8_enforcesStrictMaxBytesLimit() {
        val small = ByteArrayInputStream("halo-coneckin".toByteArray(Charsets.UTF_8))
        assertEquals("halo-coneckin", BackupCrypto.readBoundedUtf8(small, maxBytes = 64))

        val exact = ByteArrayInputStream(ByteArray(32) { 'a'.code.toByte() })
        assertEquals("a".repeat(32), BackupCrypto.readBoundedUtf8(exact, maxBytes = 32))

        val oversized = ByteArrayInputStream(ByteArray(33) { 'b'.code.toByte() })
        assertNull(BackupCrypto.readBoundedUtf8(oversized, maxBytes = 32))
    }
}
