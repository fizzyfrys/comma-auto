package ai.comma.auto.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteGrouperTest {
    private fun folder(name: String, at: Long = 0) = RouteGrouper.Folder(name, at)

    @Test
    fun groupsOldAndNewNamesAndIgnoresOtherFolders() {
        val drives = RouteGrouper.group(
            listOf(
                folder("00000012--0a1b2c3d4e--10", 2600), folder("00000012--0a1b2c3d4e--2", 2100),
                folder("2023-06-01--12-30-00--0", 1000), folder("2023-06-01--12-30-00--1", 1060),
                folder("boot"), folder("crash"), folder("00000012--0a1b2c3d4e"), folder("00000012--0a1b2c3d4e--x"),
            ),
        )
        assertEquals(listOf("00000012--0a1b2c3d4e", "2023-06-01--12-30-00"), drives.map { it.route })
        assertEquals(listOf(2, 10), drives[0].segments.map { it.number })
        assertTrue(drives[0].hasGaps)
        assertEquals(2100L, drives[0].savedAt)
        assertFalse(drives[1].hasGaps)
        assertEquals(2, drives[1].minutes)
    }

    @Test
    fun unknownTimesStayUnknown() {
        assertNull(RouteGrouper.group(listOf(folder("00000001--abcdefghij--0"))).single().savedAt)
        assertTrue(RouteGrouper.group(emptyList()).isEmpty())
    }
}
