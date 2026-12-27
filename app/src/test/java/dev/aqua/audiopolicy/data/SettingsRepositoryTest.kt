package dev.aqua.audiopolicy.data

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class SettingsRepositoryTest {
    @Test fun bootMetadataRoundTripsAndClearRemovesItWithoutChangingAutomation() = runTest {
        val store = SettingsRepository(RuntimeEnvironment.getApplication())
        store.setAutomationEnabled(true)
        store.setTargets(setOf("camera.a"))
        val saved = RestoreRecord(11, true, owner = OverrideOwner.AUTOMATIC, bootCount = 10)
        store.write(saved)
        assertEquals(saved, SettingsRepository(RuntimeEnvironment.getApplication()).read())
        store.write(RestoreRecord())
        assertEquals(RestoreRecord(), store.read())
        val settings = store.automation.first()
        assertTrue(settings.enabled)
        assertEquals(setOf("camera.a"), settings.packages)
    }
}
