package coneckin.id.biz.id

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun isHttpsUrl_acceptsHttpsAndRejectsHttpOrMalformed() {
        assertTrue(isHttpsUrl("https://github.com/coneckin/coneckin/releases/latest/download/coneckin.apk"))
        assertFalse(isHttpsUrl("http://github.com/coneckin/coneckin.apk"))
        assertFalse(isHttpsUrl("file:///sdcard/coneckin.apk"))
        assertFalse(isHttpsUrl("https:///no-host"))
        assertFalse(isHttpsUrl("not a valid url"))
    }

    @Test
    fun resolveHttpsRedirect_allowsRelativeAndHttpsAndBlocksDowngrade() {
        val base = "https://github.com/coneckin/coneckin/releases/latest/download/coneckin.apk"
        assertEquals(
            "https://objects.githubusercontent.com/apk/coneckin.apk",
            resolveHttpsRedirect(base, "https://objects.githubusercontent.com/apk/coneckin.apk")
        )
        assertEquals(
            "https://github.com/coneckin/coneckin/releases/download/v1.0.22/coneckin.apk",
            resolveHttpsRedirect(base, "/coneckin/coneckin/releases/download/v1.0.22/coneckin.apk")
        )
        assertNull(resolveHttpsRedirect(base, "http://objects.githubusercontent.com/apk/coneckin.apk"))
        assertNull(resolveHttpsRedirect(base, "ftp://example.com/a.apk"))
        assertNull(resolveHttpsRedirect(base, " "))
        assertNull(resolveHttpsRedirect(base, null))
        assertNull(resolveHttpsRedirect(base, "https:///missing-host"))
        assertNull(resolveHttpsRedirect(base, "http://[invalid"))
    }

    @Test
    fun isRedirectCode_and_isValidApkSize_enforceBounds() {
        assertTrue(isRedirectCode(301))
        assertTrue(isRedirectCode(302))
        assertTrue(isRedirectCode(303))
        assertTrue(isRedirectCode(307))
        assertTrue(isRedirectCode(308))
        assertFalse(isRedirectCode(200))
        assertFalse(isRedirectCode(404))

        assertFalse(isValidApkSize(0L))
        assertFalse(isValidApkSize(-1L))
        assertTrue(isValidApkSize(2_370_484L))
        assertTrue(isValidApkSize(UPDATE_MAX_BYTES))
        assertFalse(isValidApkSize(UPDATE_MAX_BYTES + 1L))
    }

    @Test
    fun verifyApkTrust_enforcesPackageSignatureAndVersion() {
        val sigA = setOf("aaaa")
        val sigB = setOf("bbbb")

        assertEquals(
            ApkTrustCheck.Trusted,
            verifyApkTrust("coneckin.id.biz.id", "coneckin.id.biz.id", sigA, sigA, 20L, 21L)
        )
        assertEquals(
            ApkTrustCheck.Trusted,
            verifyApkTrust("coneckin.id.biz.id", "coneckin.id.biz.id", sigA, sigA, 20L, 20L)
        )

        val wrongPkg = verifyApkTrust("coneckin.id.biz.id", "evil.app", sigA, sigA, 20L, 21L)
        assertTrue(wrongPkg is ApkTrustCheck.Rejected)

        val wrongSig = verifyApkTrust("coneckin.id.biz.id", "coneckin.id.biz.id", sigA, sigB, 20L, 21L)
        assertTrue(wrongSig is ApkTrustCheck.Rejected)

        val emptySig = verifyApkTrust("coneckin.id.biz.id", "coneckin.id.biz.id", emptySet(), sigA, 20L, 21L)
        assertTrue(emptySig is ApkTrustCheck.Rejected)

        val emptyArchiveSig = verifyApkTrust("coneckin.id.biz.id", "coneckin.id.biz.id", sigA, emptySet(), 20L, 21L)
        assertTrue(emptyArchiveSig is ApkTrustCheck.Rejected)

        val downgrade = verifyApkTrust("coneckin.id.biz.id", "coneckin.id.biz.id", sigA, sigA, 21L, 20L)
        assertTrue(downgrade is ApkTrustCheck.Rejected)
    }

    @Test
    fun progressHelpers_formatDeterminateAndIndeterminate() {
        assertNull(downloadFraction(100L, 0L))
        assertNull(downloadFraction(100L, -1L))
        assertEquals(0.5f, downloadFraction(512L, 1024L)!!, 0.001f)
        assertEquals(1.0f, downloadFraction(2048L, 1024L)!!, 0.001f)

        val unknownTotal = formatDownloadProgress(1_048_576L, -1L)
        assertEquals("Mengunduh 1.00 MB...", unknownTotal)

        val half = formatDownloadProgress(1_048_576L, 2_097_152L)
        assertEquals("Mengunduh 1.00 / 2.00 MB (50%)", half)
    }
}
