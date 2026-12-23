package com.nova.iptv.data.source

import com.nova.iptv.ui.profiles.subscriptionDetails
import com.nova.iptv.ui.profiles.subscriptionExpiry
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class XtreamAccountInfoTest {
    private fun info(json: String): XtreamClient.AccountInfo = MockWebServer().use { server ->
        server.enqueue(MockResponse().setBody(json))
        XtreamClient(OkHttpClient()).accountInfo(XtreamClient.Credentials(server.url("/").toString(), "u", "p"))
    }

    @Test
    fun readsExpiryAndConnectionsFromStringsOrNumbers() {
        val info = info("""{"user_info":{"auth":1,"status":"Active","exp_date":"1893456000","is_trial":"0","active_cons":1,"max_connections":"2"},"server_info":{}}""")
        assertEquals(1_893_456_000_000L, info.expiresAtMs)
        assertEquals("Actif · Connexions : 1/2", subscriptionDetails(info))
    }

    @Test
    fun missingExpiryStaysNull() {
        assertNull(info("""{"user_info":{"auth":1,"exp_date":null}}""").expiresAtMs)
        assertEquals("Abonnement : aucune date d'expiration fournie", subscriptionExpiry(null, 0))
    }

    @Test
    fun remainingDaysAreCounted() {
        val day = 86_400_000L
        assertTrue(subscriptionExpiry(10 * day, 0).endsWith("(10 jours restants)"))
        assertTrue(subscriptionExpiry(day + 1, 0).endsWith("(1 jour restant)"))
        assertTrue(subscriptionExpiry(0, day).startsWith("Abonnement expiré le"))
    }
}
