package com.galleryai.film

import android.app.Notification
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FilmExportNotificationsTest {
    @Test
    fun runningNotificationUsesTheAvailableSystemStyle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val notifications = FilmExportNotifications(context)
        val progress = FilmExportProgress().rendered(0.5f)
        val notification = notifications.running("胶片显影", progress, "first", focusVersion = 0)
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("取消导出", notification.actions.single().title.toString())
        val other = notifications.running("胶片显影", progress, "second", focusVersion = 0)
        assertNotEquals(notification.actions.single().actionIntent, other.actions.single().actionIntent)
        if (Build.VERSION.SDK_INT >= 36) {
            assertTrue(notification.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
            assertEquals("49%", notification.shortCriticalText)
            assertTrue(notification.hasPromotableCharacteristics())
        } else {
            assertEquals(49, notification.extras.getInt(Notification.EXTRA_PROGRESS))
            assertFalse(notification.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
        }
    }

    @Test
    fun xiaomiUsesTheSharedProtocolAndAddsIslandAreasOnHyperOs3() {
        val progress = FilmExportProgress().rendered(0.5f)
        val focus2 = JSONObject(HyperIsland.buildParam(2, "胶片显影", progress)).getJSONObject("param_v2")
        assertEquals(1, focus2.getInt("protocol"))
        assertEquals("显影中 49%", focus2.getString("ticker"))
        assertFalse(focus2.has("param_island"))

        val focus3 = JSONObject(HyperIsland.buildParam(3, "胶片显影", progress)).getJSONObject("param_v2")
        val island = focus3.getJSONObject("param_island")
        val big = island.getJSONObject("bigIslandArea").getJSONObject("imageTextInfoLeft")
        assertEquals("49%", big.getJSONObject("textInfo").getString("title"))
        assertEquals(big.getJSONObject("picInfo").getString("pic"),
            island.getJSONObject("smallIslandArea").getJSONObject("picInfo").getString("pic"))
    }
}
