package dev.aqua.audiopolicy.data

import dev.aqua.audiopolicy.shizuku.AudioPolicyPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BootRecoveryTest {
    private class Store(var record: RestoreRecord) : RestoreStore {
        var failWrite = false
        override suspend fun read() = record
        override suspend fun write(record: RestoreRecord) { check(!failWrite); this.record = record }
    }
    private class Port(var current: Int = 11) : AudioPolicyPort {
        val writes = mutableListOf<Int>()
        var onRead: (() -> Unit)? = null
        override suspend fun getForceUse(): Int { val result = current; onRead?.invoke(); return result }
        override suspend fun setForceUse(config: Int): Int { writes += config; current = config; return 0 }
    }
    @Test fun newBootAndConfirmedOriginalRetireManualOrAutomaticRecordWithoutWritingAudio() = runTest {
        for (owner in OverrideOwner.entries) {
            val store = Store(RestoreRecord(11, true, owner = owner, bootCount = 10))
            val port = Port()
            val snapshot = OverrideController(port, store, bootCount = { 11 }).read()
            assertEquals(RestoreRecord(), snapshot.record)
            assertEquals(RestoreRecord(), store.record)
            assertTrue(port.writes.isEmpty())
        }
    }
    @Test fun unknownSameOrOlderBootNeverRetiresRecord() = runTest {
        for (saved in listOf(null, -1, 10)) for (current in listOf(null, -1, 9, 10)) {
            val record = RestoreRecord(11, true, bootCount = saved)
            val store = Store(record)
            OverrideController(Port(), store, bootCount = { current }).read()
            assertEquals(record, store.record)
        }
        val legacy = RestoreRecord(11, true)
        val store = Store(legacy)
        OverrideController(Port(), store, bootCount = { 11 }).read()
        assertEquals(legacy, store.record)
    }
    @Test fun pendingRestoreIntentInvalidRecordAndUnchangedOverrideSurviveNewBoot() = runTest {
        for (record in listOf(
            RestoreRecord(11, true, true, bootCount = 10),
            RestoreRecord(11, true, restoreRequested = true, bootCount = 10),
            RestoreRecord(11, false, bootCount = 10),
            RestoreRecord(7, true, bootCount = 10),
            RestoreRecord(overrideActive = true, bootCount = 10))) {
            val store = Store(record)
            OverrideController(Port(), store, bootCount = { 11 }).read()
            assertEquals(record, store.record)
        }
        for (current in listOf(0, 7)) {
            val record = RestoreRecord(11, true, bootCount = 10)
            val store = Store(record)
            OverrideController(Port(current), store, bootCount = { 11 }).read()
            assertEquals(record, store.record)
        }
    }
    @Test fun secondReadMismatchNeverClearsOriginalBackup() = runTest {
        val record = RestoreRecord(11, true, bootCount = 10)
        val store = Store(record)
        val port = Port().apply { onRead = { current = 0 } }
        val actual = OverrideController(port, store, bootCount = { 11 }).read()
        assertEquals(0, actual.current)
        assertEquals(record, store.record)
        assertTrue(port.writes.isEmpty())
    }
    @Test fun retirementSaveFailureKeepsBackupAndNeverWritesAudio() = runTest {
        val record = RestoreRecord(11, true, bootCount = 10)
        val store = Store(record).apply { failWrite = true }
        val port = Port()
        assertTrue(runCatching { OverrideController(port, store, bootCount = { 11 }).read() }.isFailure)
        assertEquals(record, store.record)
        assertTrue(port.writes.isEmpty())
    }
    @Test fun bootReadFailureIsUnknownAndEnableStillPreservesOriginal() = runTest {
        val port = Port()
        val store = Store(RestoreRecord())
        val controller = OverrideController(port, store, bootCount = { error("unavailable") })
        controller.enable()
        assertNull(store.record.bootCount)
        assertEquals(11, store.record.originalForceUse)
        controller.restore()
        assertEquals(RestoreRecord(), store.record)
        assertEquals(listOf(0, 11), port.writes)
    }
    @Test fun enablePersistsBootCountThroughOwnershipTransferAndRestore() = runTest {
        val port = Port()
        val store = Store(RestoreRecord())
        val controller = OverrideController(port, store, bootCount = { 10 })
        controller.enable(OverrideOwner.AUTOMATIC)
        assertEquals(10, store.record.bootCount)
        controller.enable(OverrideOwner.MANUAL)
        assertEquals(10, store.record.bootCount)
        assertEquals(11, store.record.originalForceUse)
        controller.restore()
        assertNull(store.record.bootCount)
    }
    @Test fun originalNoneOnNewBootRemainsVerifiedManualOverride() = runTest {
        val saved = RestoreRecord(0, true, bootCount = 10)
        val store = Store(saved)
        val port = Port(0)
        val actual = OverrideController(port, store, bootCount = { 11 }).read()
        assertTrue(actual.enabled)
        assertEquals(OverrideOwner.MANUAL, actual.record.owner)
        assertEquals(saved, store.record)
        assertTrue(port.writes.isEmpty())
    }

}
