package io.github.ccch1mneyyy.dsh_app.phone.trace

import io.github.ccch1mneyyy.dsh_app.phone.Json
import io.github.ccch1mneyyy.dsh_app.phone.ToolOutput
import org.junit.Assert.*
import org.junit.Test

class PhoneTraceStoreTest {
    @Test fun storesTheMostRecentFiftyTasksAcrossReloads() {
        var disk: String? = null
        val store = PhoneTraceStore({ disk }, { disk = it; true })
        val trace = PhoneTrace({ 100L }, { assertTrue(store.append(it)) }, "00000000-0000-0000-0000-000000000001")
        repeat(55) { trace.call(null, null, "screen", 100) { ToolOutput("private") } }
        val reloaded = PhoneTraceStore({ disk }, { true }).all()
        assertEquals(50, reloaded.size)
        assertTrue((reloaded.first()["trace_id"] as String).endsWith("-6"))
        assertTrue((reloaded.last()["trace_id"] as String).endsWith("-55"))
        assertFalse(disk!!.contains("private"))
    }

    @Test fun failedCommitPreservesThePreviousDiskRingAndTheLiveRecord() {
        var disk: String? = null
        var canWrite = true
        val store = PhoneTraceStore({ disk }, { if (canWrite) { disk = it; true } else false })
        val trace = PhoneTrace({ 100L }, { store.append(it) })
        trace.call(null, null, "screen", 100) { ToolOutput("one") }
        val before = disk
        canWrite = false
        val result = trace.call(null, null, "screen", 100) { ToolOutput("two") }
        assertEquals("two", result.text)
        assertEquals(before, disk)
        assertTrue(store.failed)
        assertEquals(2, trace.current().size)
        assertEquals(1, PhoneTraceStore({ disk }, { true }).all().size)
    }

    @Test fun unknownPersistedFieldsNeverReturnFromARead() {
        var row: Map<String, Any?>? = null
        PhoneTrace({ 100L }, { row = it }).call(null, null, "screen", 100) { ToolOutput("body") }
        val dirty = checkNotNull(row) + mapOf("screen_text" to "secret")
        val disk = Json.write(mapOf("schema_version" to 1, "tasks" to listOf(dirty)))
        val value = PhoneTraceStore({ disk }, { true }).all()
        assertFalse(Json.write(value).contains("secret"))
        assertFalse(Json.write(value).contains("screen_text"))
    }

    @Test fun corruptStorageIsReportedWithoutReplacingIt() {
        var writes = 0
        val store = PhoneTraceStore({ "broken" }, { writes++; true })
        var row: Map<String, Any?>? = null
        PhoneTrace({ 100L }, { row = it }).call(null, null, "screen", 100) { ToolOutput("body") }
        assertFalse(store.append(checkNotNull(row)))
        assertTrue(store.failed)
        assertEquals(0, writes)
    }
}
