package dev.lfm.mobile.tools

import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class ToolLogicTest {
    private val apps = listOf("WhatsApp" to "com.whatsapp", "WhatsApp Business" to "com.whatsapp.w4b", "Spotify" to "com.spotify.music",
        "Google Maps" to "com.google.android.apps.maps", "Maps.me" to "com.mapswithme", "Clock" to "com.android.deskclock")

    @Test fun exactLabelWinsOverLongerLabels() = assertEquals("com.whatsapp", ToolLogic.matchApp("whatsapp", apps))
    @Test fun caseAndPunctuationIgnored() = assertEquals("com.spotify.music", ToolLogic.matchApp("  SPOTIFY! ", apps))
    @Test fun prefixMatch() = assertEquals("com.android.deskclock", ToolLogic.matchApp("clo", apps))
    @Test fun containsMatchNeedsThreeChars() {
        assertEquals("com.google.android.apps.maps", ToolLogic.matchApp("google maps", apps))
        assertNull(ToolLogic.matchApp("ap", apps))
    }
    @Test fun ambiguousMatchRefused() = assertNull(ToolLogic.matchApp("whats", apps))  // WhatsApp vs WhatsApp Business
    @Test fun prefixBeatsContains() = assertEquals("com.mapswithme", ToolLogic.matchApp("maps", apps))
    @Test fun unknownAppRefused() = assertNull(ToolLogic.matchApp("Uber", apps))

    @Test fun phoneNumbersRecognised() {
        assertEquals("0825550173", ToolLogic.phoneNumber("082 555 0173"))
        assertEquals("+27825550173", ToolLogic.phoneNumber("+27 (82) 555-0173"))
        assertNull(ToolLogic.phoneNumber("Mom"))
        assertNull(ToolLogic.phoneNumber("Thabo 082"))
    }
    @Test fun waMeNeedsCountryCode() {
        assertEquals("27825550173", ToolLogic.internationalDigits("+27825550173"))
        assertNull(ToolLogic.internationalDigits("0825550173"))
    }
    @Test fun alarmDaysMapToCalendar() =
        assertEquals(arrayListOf(Calendar.MONDAY, Calendar.FRIDAY), ToolLogic.alarmDays(listOf("mon", "fri", "mon")))

    @Test fun volumeRoundTrips() {
        assertEquals(0, ToolLogic.volumeIndex(0, 15))
        assertEquals(15, ToolLogic.volumeIndex(100, 15))
        assertEquals(11, ToolLogic.volumeIndex(70, 15))
        assertEquals(73, ToolLogic.volumePercent(11, 15))
        assertEquals(0, ToolLogic.volumePercent(3, 0))
    }
}
