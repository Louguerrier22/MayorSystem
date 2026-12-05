package mayorSystem.service

import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateNotifierTest {
    @Test
    fun `detects when installed is older`() {
        assertTrue(VersionComparator.isInstalledOlder("1.0.4", "1.0.5"))
        assertTrue(VersionComparator.isInstalledOlder("1.0.9", "1.0.10"))
        assertTrue(VersionComparator.isInstalledOlder("1.0.3", "v1.0.4"))
    }

    @Test
    fun `does not mark equal versions as older`() {
        assertFalse(VersionComparator.isInstalledOlder("1.0.4", "1.0.4"))
    }

    @Test
    fun `treats pre-release text as older than release`() {
        assertTrue(VersionComparator.isInstalledOlder("1.0.4-SNAPSHOT", "1.0.4"))
        assertFalse(VersionComparator.isInstalledOlder("1.0.4", "1.0.4-SNAPSHOT"))
    }

    @Test
    fun `beta is older than its release and newer than the previous release`() {
        assertTrue(VersionComparator.isInstalledOlder("1.1.10-beta", "1.1.10"))
        assertFalse(VersionComparator.isInstalledOlder("1.1.10-beta", "1.1.9"))
    }

    @Test
    fun `latest modrinth release ignores newer betas`() {
        val json = """[
            {"version_number":"1.1.10-beta","version_type":"beta","date_published":"2026-12-06T00:00:00Z"},
            {"version_number":"1.1.7","version_type":"release","date_published":"2026-06-01T00:00:00Z"},
            {"version_number":"1.1.9","version_type":"release","date_published":"2026-12-05T00:00:00Z"}
        ]"""

        assertEquals("1.1.9", ModrinthVersions.latestRelease(json))
        assertNull(ModrinthVersions.latestRelease("[]"))
    }
}
