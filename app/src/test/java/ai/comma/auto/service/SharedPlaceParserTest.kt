package ai.comma.auto.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SharedPlaceParserTest {

    @Test
    fun parsesGeoUriMapsUrlsAndPlainCoordinates() {
        val geo = SharedPlaceParser.parseSharedText(
            "geo:0,0?q=37.774929,-122.419416(Ferry+Building)",
        )
        assertNotNull(geo)
        assertEquals("Ferry Building", geo!!.name)
        assertEquals(37.774929, geo.latitude, 1e-5)
        assertEquals(-122.419416, geo.longitude, 1e-5)

        val bangUrl = SharedPlaceParser.parseSharedText(
            "https://www.google.com/maps/place/Space+Needle/@47.6205,-122.3493,17z/data=!3d47.620506!4d-122.349277",
        )
        assertNotNull(bangUrl)
        assertEquals("Space Needle", bangUrl!!.name)
        assertEquals(47.620506, bangUrl.latitude, 1e-5)
        assertEquals(-122.349277, bangUrl.longitude, 1e-5)

        val queryUrl = SharedPlaceParser.parseSharedText(
            "https://maps.google.com/?q=34.0522,-118.2437",
            fallbackName = "LA",
        )
        assertNotNull(queryUrl)
        assertEquals(34.0522, queryUrl!!.latitude, 1e-5)
        assertEquals(-118.2437, queryUrl.longitude, 1e-5)

        val plain = SharedPlaceParser.parseSharedText("37.3318, -122.0312", fallbackName = "Cupertino")
        assertNotNull(plain)
        assertEquals("Cupertino", plain!!.name)
        assertEquals(37.3318, plain.latitude, 1e-5)
        assertEquals(-122.0312, plain.longitude, 1e-5)

        assertNull(SharedPlaceParser.parseSharedText("Meet at the coffee shop around 5pm"))
    }
}
