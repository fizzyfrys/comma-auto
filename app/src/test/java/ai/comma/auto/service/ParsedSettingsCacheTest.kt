package ai.comma.auto.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ParsedSettingsCacheTest {

    private val home = SavedPlace("Home", "", 37.0, -122.0)

    @Test
    fun readsReuseTheParsedValueUntilItChanges() {
        val repo = CommaSettingsRepository(RuntimeEnvironment.getApplication())
        assertTrue(repo.getSavedHosts().isEmpty())
        assertNull(repo.getHomePlace())

        repo.saveHost(SavedCommaHost("car", "192.168.1.5"))
        repo.setHomePlace(home)
        assertSame(repo.getSavedHosts(), repo.getSavedHosts())
        assertSame(repo.getHomePlace(), repo.getHomePlace())
        assertEquals("Home", repo.getHomePlace()?.name)
        assertNull(repo.getWorkPlace())

        repo.saveHost(SavedCommaHost("van", "192.168.1.6"))
        assertEquals(listOf("van", "car"), repo.getSavedHosts().map { it.name })
        repo.setHomePlace(null)
        assertNull(repo.getHomePlace())
    }

    @Test
    fun seesChangesMadeThroughAnotherInstance() {
        val first = CommaSettingsRepository(RuntimeEnvironment.getApplication())
        val second = CommaSettingsRepository(RuntimeEnvironment.getApplication())
        first.setHomePlace(home)
        assertEquals("Home", second.getHomePlace()?.name)
        first.setHomePlace(home.copy(name = "New home"))
        assertEquals("New home", second.getHomePlace()?.name)
    }

    @Test
    fun parkedSpotDisappearsWhenLocationIsTurnedOff() {
        val repo = CommaSettingsRepository(RuntimeEnvironment.getApplication())
        repo.update { it.copy(vehicleLocationEnabled = true) }
        repo.saveParkedLocation(ParkedLocation(37.0, -122.0, 5L))
        assertEquals(5L, repo.getParkedLocation()?.timestampMs)
        repo.update { it.copy(vehicleLocationEnabled = false) }
        assertNull(repo.getParkedLocation())
    }
}
