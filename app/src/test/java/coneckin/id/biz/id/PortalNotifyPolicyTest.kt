package coneckin.id.biz.id

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeMonitorStore : KeyValueStore {
    val map = mutableMapOf<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }
}

class PortalNotifyPolicyTest {

    private fun sampleData(): AppData = AppData(
        accounts = listOf(
            Account("a1", "ULBI", "714250042", "rahasia"),
            Account("a2", "Lab", "labuser", "sandi")
        ),
        portals = listOf(
            Portal("ypbpi.hotspot", "a1"),
            Portal("lab.ulbi.ac.id", "a2")
        ),
        activeAccountId = "a1"
    )

    @Test
    fun extractRedirectHost_parsesAbsoluteRelativeAndIgnores204OrInvalid() {
        assertEquals("ypbpi.hotspot", extractRedirectHost(302, "http://YPBPI.hotspot/login?dst=a"))
        assertEquals("portal.ulbi.ac.id", extractRedirectHost(302, "https://portal.ulbi.ac.id/auth"))
        assertEquals(
            "connectivitycheck.gstatic.com",
            extractRedirectHost(302, "/login")
        )
        assertNull(extractRedirectHost(204, "http://ypbpi.hotspot/login"))
        assertNull(extractRedirectHost(302, null))
        assertNull(extractRedirectHost(302, "   "))
        assertNull(extractRedirectHost(302, "http://[invalid"))
        assertNull(extractRedirectHost(302, "mailto:admin@ulbi.ac.id"))
    }

    @Test
    fun decidePortalNotification_skipsWhenDisabledEmptyOrAlreadyOnline() {
        val data = sampleData()
        assertEquals(
            PortalNotifyDecision.SkipDisabled,
            decidePortalNotification(false, data, 302, "ypbpi.hotspot", null, 0L, 100_000L)
        )
        assertEquals(
            PortalNotifyDecision.SkipNoAccounts,
            decidePortalNotification(true, AppData(), 302, "ypbpi.hotspot", null, 0L, 100_000L)
        )
        assertEquals(
            PortalNotifyDecision.SkipAlreadyOnline,
            decidePortalNotification(true, data, 204, null, null, 0L, 100_000L)
        )
    }

    @Test
    fun decidePortalNotification_showsMatchedPortalAndSkipsUnregisteredPortal() {
        val data = sampleData()
        val shown = decidePortalNotification(
            enabled = true,
            data = data,
            probeCode = 302,
            redirectHost = "ypbpi.hotspot",
            lastNotifiedHost = null,
            lastNotifiedAtMs = 0L,
            nowMs = 100_000L
        )
        assertTrue(shown is PortalNotifyDecision.Show)
        val content = (shown as PortalNotifyDecision.Show).content
        assertEquals("Portal ULBI terdeteksi", content.title)
        assertEquals("Ketuk untuk login otomatis ke ypbpi.hotspot.", content.text)
        assertEquals("ULBI", content.accountName)
        assertEquals("ypbpi.hotspot", content.portalHost)
        assertEquals("ypbpi.hotspot", content.cooldownKey)

        // Portal asing (mis. WiFi kafe) tidak boleh memicu spam notifikasi
        val foreign = decidePortalNotification(
            enabled = true,
            data = data,
            probeCode = 302,
            redirectHost = "cafe.hotspot",
            lastNotifiedHost = null,
            lastNotifiedAtMs = 0L,
            nowMs = 100_000L
        )
        assertEquals(PortalNotifyDecision.SkipUnregisteredPortal, foreign)
    }

    @Test
    fun decidePortalNotification_fallsBackToGenericAlertWhenRedirectHostUnknown() {
        val data = sampleData()
        val shown = decidePortalNotification(
            enabled = true,
            data = data,
            probeCode = null,
            redirectHost = null,
            lastNotifiedHost = null,
            lastNotifiedAtMs = 0L,
            nowMs = 100_000L
        )
        assertTrue(shown is PortalNotifyDecision.Show)
        val content = (shown as PortalNotifyDecision.Show).content
        assertEquals("Portal WiFi terdeteksi", content.title)
        assertEquals("Ketuk untuk login otomatis dengan akun ULBI.", content.text)
        assertNull(content.portalHost)
        assertEquals(GENERIC_PORTAL_KEY, content.cooldownKey)
    }

    @Test
    fun decidePortalNotification_enforcesCooldownForSamePortalAndAllowsAfterWindowOrOtherPortal() {
        val data = sampleData()
        val now = 200_000L

        // Masih dalam jendela 60 detik untuk host yang sama -> dilewati
        assertEquals(
            PortalNotifyDecision.SkipCooldown,
            decidePortalNotification(
                enabled = true,
                data = data,
                probeCode = 302,
                redirectHost = "ypbpi.hotspot",
                lastNotifiedHost = "ypbpi.hotspot",
                lastNotifiedAtMs = now - 30_000L,
                nowMs = now
            )
        )

        // Host berbeda tetap ditampilkan
        val otherPortal = decidePortalNotification(
            enabled = true,
            data = data,
            probeCode = 302,
            redirectHost = "lab.ulbi.ac.id",
            lastNotifiedHost = "ypbpi.hotspot",
            lastNotifiedAtMs = now - 10_000L,
            nowMs = now
        )
        assertTrue(otherPortal is PortalNotifyDecision.Show)

        // Setelah jeda 60 detik lewat, host sama boleh tampil lagi
        val afterCooldown = decidePortalNotification(
            enabled = true,
            data = data,
            probeCode = 302,
            redirectHost = "ypbpi.hotspot",
            lastNotifiedHost = "ypbpi.hotspot",
            lastNotifiedAtMs = now - PORTAL_NOTIFY_COOLDOWN_MS,
            nowMs = now
        )
        assertTrue(afterCooldown is PortalNotifyDecision.Show)

        // Jam mundur atau lastNotifiedAtMs <= 0 tidak memblokir notifikasi
        assertFalse(isInPortalNotifyCooldown("ypbpi.hotspot", "ypbpi.hotspot", 0L, now))
        assertFalse(isInPortalNotifyCooldown("ypbpi.hotspot", "ypbpi.hotspot", now + 5_000L, now))
    }

    @Test
    fun buildTestPortalAlert_formatsWithAndWithoutPortalAndHandlesEmptyData() {
        assertNull(buildTestPortalAlert(AppData()))

        val withPortal = buildTestPortalAlert(sampleData())!!
        assertEquals("Portal ULBI terdeteksi", withPortal.title)
        assertEquals("ypbpi.hotspot", withPortal.portalHost)

        val accountOnly = AppData(
            accounts = listOf(Account("a1", "ULBI", "user", "pass")),
            portals = emptyList(),
            activeAccountId = "a1"
        )
        val withoutPortal = buildTestPortalAlert(accountOnly)!!
        assertEquals("Portal WiFi terdeteksi", withoutPortal.title)
        assertNull(withoutPortal.portalHost)
    }

    @Test
    fun portalMonitorStateStore_persistsEnabledAndCooldownState() {
        val backing = FakeMonitorStore()
        val store = PortalMonitorStateStore(backing)

        assertFalse(store.isEnabled())
        assertNull(store.lastNotifiedHost())
        assertEquals(0L, store.lastNotifiedAtMs())

        store.setEnabled(true)
        assertTrue(store.isEnabled())

        store.recordNotified("ypbpi.hotspot", 123_456L)
        assertEquals("ypbpi.hotspot", store.lastNotifiedHost())
        assertEquals(123_456L, store.lastNotifiedAtMs())

        store.clearCooldown()
        assertNull(store.lastNotifiedHost())
        assertEquals(0L, store.lastNotifiedAtMs())

        // Menonaktifkan fitur juga membersihkan status cooldown
        store.recordNotified("ypbpi.hotspot", 999_999L)
        store.setEnabled(false)
        assertFalse(store.isEnabled())
        assertNull(store.lastNotifiedHost())
        assertEquals(0L, store.lastNotifiedAtMs())
    }
}
