package app.tailguard.ui

import app.tailguard.AppIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLinksTest {
    @Test
    fun policiesLiveOnTheHostWalletsVerify() {
        assertEquals("https://tailguard-api.vercel.app/privacy", AppLinks.PRIVACY)
        assertEquals("https://tailguard-api.vercel.app/terms", AppLinks.TERMS)
        for (url in listOf(AppLinks.PRIVACY, AppLinks.TERMS)) {
            assertTrue(url, url.startsWith(AppIdentity.IDENTITY_URI + "/"))
        }
        assertTrue(AppLinks.COINGECKO_API.startsWith("https://"))
    }
}
