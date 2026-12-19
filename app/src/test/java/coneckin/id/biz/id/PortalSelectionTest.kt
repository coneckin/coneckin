package coneckin.id.biz.id

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalSelectionTest {
    private val a = Account("1", "A", "ua", "pa")
    private val b = Account("2", "B", "ub", "pb")

    private fun data(active: String?, vararg portals: Portal) =
        AppData(listOf(a, b), portals.toList(), active)

    @Test
    fun unknownRedirectHostIsReported() {
        val r = pickPortal(data("1", Portal("a.com", "1")), "lain.com")
        assertEquals(PortalPick.Unknown("lain.com"), r)
    }

    @Test
    fun noPortalsAndNoRedirectFails() {
        val r = pickPortal(AppData(listOf(a), emptyList(), "1"), null)
        assertEquals(PortalPick.Failed("Belum ada portal tersimpan."), r)
    }

    @Test
    fun matchingHostUsesItsAccount() {
        val r = pickPortal(data(null, Portal("a.com", "2")), "a.com")
        assertEquals(PortalPick.Found(b, Portal("a.com", "2")), r)
    }

    @Test
    fun activeAccountIsPreferredWhenSeveralOwnTheHost() {
        val d = data("2", Portal("a.com", "1"), Portal("a.com", "2"))
        assertEquals(PortalPick.Found(b, Portal("a.com", "2")), pickPortal(d, "a.com"))
    }

    @Test
    fun fallsBackToFirstCandidateWhenActiveDoesNotOwnHost() {
        val d = data("1", Portal("a.com", "2"), Portal("b.com", "1"))
        assertEquals(PortalPick.Found(b, Portal("a.com", "2")), pickPortal(d, "a.com"))
    }

    @Test
    fun withoutRedirectHostUsesActiveAccountsFirstPortal() {
        val d = data("2", Portal("a.com", "1"), Portal("b.com", "2"))
        assertEquals(PortalPick.Found(b, Portal("b.com", "2")), pickPortal(d, null))
    }

    @Test
    fun withoutRedirectHostAndNoActiveUsesFirstAccountThenFirstPortal() {
        val d = data(null, Portal("a.com", "1"), Portal("b.com", "2"))
        assertEquals(PortalPick.Found(a, Portal("a.com", "1")), pickPortal(d, null))
    }

    @Test
    fun portalWhoseAccountWasDeletedFails() {
        val d = AppData(listOf(a), listOf(Portal("a.com", "hilang")), "1")
        val r = pickPortal(d, "a.com")
        assertEquals(PortalPick.Failed("Akun untuk portal ini tidak ditemukan."), r)
    }

    @Test
    fun hostMatchIsExactNotSubstring() {
        val d = data("1", Portal("a.com", "1"))
        assertTrue(pickPortal(d, "x.a.com") is PortalPick.Unknown)
    }

    @Test
    fun resolvePortalLoginUrl_preservesHttpsAndRejectsMismatchedOrNonHttpSchemes() {
        assertEquals(
            "https://ypbpi.hotspot/login?dst=abc",
            resolvePortalLoginUrl("https://ypbpi.hotspot/login?dst=abc", "ypbpi.hotspot")
        )
        assertEquals(
            "http://ypbpi.hotspot/auth",
            resolvePortalLoginUrl("http://ypbpi.hotspot/auth", "ypbpi.hotspot")
        )
        assertEquals(
            "http://ypbpi.hotspot/login",
            resolvePortalLoginUrl("https://evil.example/login", "ypbpi.hotspot")
        )
        assertEquals(
            "http://ypbpi.hotspot/login",
            resolvePortalLoginUrl("javascript:alert(1)", "ypbpi.hotspot")
        )
        assertEquals(
            "http://ypbpi.hotspot/login",
            resolvePortalLoginUrl(null, "ypbpi.hotspot")
        )
    }

    @Test
    fun isAllowedFormTarget_blocksCrossOriginAndAllowsSameHostActions() {
        val page = "https://ypbpi.hotspot/login"
        assertTrue(isAllowedFormTarget(page, null, "ypbpi.hotspot"))
        assertTrue(isAllowedFormTarget(page, "", "ypbpi.hotspot"))
        assertTrue(isAllowedFormTarget(page, "#", "ypbpi.hotspot"))
        assertTrue(isAllowedFormTarget(page, "/do-login", "ypbpi.hotspot"))
        assertTrue(isAllowedFormTarget(page, "https://ypbpi.hotspot/auth", "ypbpi.hotspot"))
        assertTrue(isAllowedFormTarget(page, "http://YPBPI.hotspot/login", "ypbpi.hotspot"))
        assertTrue(isAllowedFormTarget(page, "javascript:void(0)", "ypbpi.hotspot"))

        assertFalse(isAllowedFormTarget(page, "https://evil.example/steal", "ypbpi.hotspot"))
        assertFalse(isAllowedFormTarget(page, "//evil.example/steal", "ypbpi.hotspot"))
        assertFalse(isAllowedFormTarget(page, "ftp://ypbpi.hotspot/login", "ypbpi.hotspot"))
        assertFalse(isAllowedFormTarget("https://evil.example/login", "/login", "ypbpi.hotspot"))
        assertFalse(isAllowedFormTarget("file:///android_asset/a.html", "/login", "ypbpi.hotspot"))
    }
}
