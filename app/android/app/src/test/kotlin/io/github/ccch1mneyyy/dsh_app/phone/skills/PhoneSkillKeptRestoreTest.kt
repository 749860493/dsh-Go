package io.github.ccch1mneyyy.dsh_app.phone.skills

import io.github.ccch1mneyyy.dsh_app.phone.Json
import io.github.ccch1mneyyy.dsh_app.runtime.ResetKeep
import io.github.ccch1mneyyy.dsh_app.runtime.restoreKept
import io.github.ccch1mneyyy.dsh_app.runtime.retireRuntime
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneSkillKeptRestoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base get() = File(tmp.root, "runtime")
    private val rootfs get() = File(base, "rootfs")
    private val retired get() = File(tmp.root, "runtime.reset")
    private val keep get() = File(tmp.root, "runtime-keep")
    private val privateDir get() = File(tmp.root, "phone-skills")
    private val from = PhoneSkillOrigin("kept-skills", 7)
    private val service = PhoneSkillService(PhoneSkillRuns(PhoneTaskTrace()), { true }, {}, { true },
        { "Draft a procedure" }, {})
    private val script = PhoneSkillScript.parse(mapOf("version" to 1, "revision" to 1,
        "parameters" to emptyList<Any>(), "apps" to listOf(mapOf("package" to "example.notes")),
        "steps" to listOf(mapOf("do" to "tap", "on" to mapOf("text" to "Read"),
            "expect" to mapOf("app" to "example.notes"))))).toMap()

    private fun store() = PhoneSkillStore(rootfs, privateDir, PhoneSkillValidation::clean,
        PhoneSkillValidation::redactLegacy) { 1000L }
    private fun document(name: String) = PhoneSkillDocument(name, "Read notes", "Find a note", "When reading notes",
        listOf("example.notes"), PhoneSkillDocument.englishHeadings.mapValues { "Check the app." }, true)
    private fun guest(name: String, file: String = "SKILL.md") = File(rootfs, "root/.dsh/skills/$name/$file")
    private fun record(name: String) = File(privateDir, "records/$name.json")
    private fun pending(name: String) = File(privateDir, "records/$name.pending")
    private fun File.textOrNull() = takeIf { it.isFile }?.readText()

    private fun retireWithPendingSkill(): Pair<PhoneSkillSaved, PhoneSkillPending> {
        File(rootfs, "root/.dsh/dsh-go").also { assertTrue(it.mkdirs()) }.resolve("ui.json").writeText("{}")
        val before = store()
        val first = before.putDraft(document("phone-kept-notes"), from, script = script)
        service.ui("skills.accept", mapOf("draftId" to first.id), before)
        val old = before.get(first.document.name)
        val next = before.putDraft(document("phone-new-notes"), from, script = script)
        assertEquals("trial", old.status.state)
        assertEquals(first.id, old.status.lastAccepted)
        assertNull(next.baseFingerprint)
        assertEquals(listOf(next.id), before.list().drafts.map { it.id })
        val oldRecord = record(old.document.name).readBytes()

        retireRuntime(base, retired, keep, ResetKeep.UI_AND_SKILLS.paths, sync = {})

        assertFalse(base.exists())
        assertFalse(retired.exists())
        assertEquals(old.body, File(keep, "root/.dsh/skills/${old.document.name}/SKILL.md").readText())
        assertArrayEquals(oldRecord, record(old.document.name).readBytes())
        assertTrue(File(privateDir, "drafts.json").isFile)
        return old to next
    }

    private fun acceptPendingSkill(draft: PhoneSkillPending): PhoneSkillSaved {
        val reopened = store()
        val listing = service.ui("skills.list", emptyMap<String, Any?>(), reopened)
        val listed = (listing["drafts"] as List<*>).map { (it as Map<*, *>)["id"] }
        assertEquals(listOf(draft.id), listed)
        val reply = service.ui("skills.accept", mapOf("draftId" to draft.id), reopened)
        val accepted = reopened.get(draft.document.name)
        assertEquals(draft.document.name, reply["name"])
        assertEquals(draft.id, accepted.status.lastAccepted)
        assertNotNull(accepted.script)
        assertEquals(accepted.body, guest(draft.document.name).readText())
        assertEquals(Json.write(accepted.script), guest(draft.document.name, "script.json").readText())
        assertTrue(record(draft.document.name).isFile)
        assertFalse(pending(draft.document.name).exists())
        assertTrue(reopened.list().drafts.isEmpty())
        assertEquals("[]", File(privateDir, "drafts.json").readText())
        return accepted
    }

    private fun assertRecoveredSkillCanBeSaved(old: PhoneSkillSaved, accepted: PhoneSkillSaved, privateBefore: ByteArray) {
        val name = accepted.document.name
        val reopened = store()
        val oldBody = guest(old.document.name).textOrNull()
        val oldScript = guest(old.document.name, "script.json").textOrNull()
        val guestBody = guest(name).textOrNull()
        val guestScript = guest(name, "script.json").textOrNull()
        val privateAfter = record(name).readBytes()
        val confirmed = reopened.get(name)
        val staged = pending(name).exists()
        val drafts = reopened.list().drafts
        val draftsBody = File(privateDir, "drafts.json").readText()
        // Collect the actual save result before any final projection assertion can fail.
        val save = runCatching { service.ui("skills.save", mapOf("name" to name,
            "display" to "Updated accepted skill"), reopened) }
        val savedBody = guest(name).textOrNull()
        val savedScript = guest(name, "script.json").textOrNull()
        val saveError = (save.exceptionOrNull() as? PhoneSkillProblem)?.code
            ?: save.exceptionOrNull()?.javaClass?.name
        val evidence = Json.write(mapOf("guestBodyPresent" to (guestBody != null),
            "guestScriptPresent" to (guestScript != null), "privateUnchanged" to privateBefore.contentEquals(privateAfter),
            "privateReadable" to (confirmed == accepted), "pending" to staged, "draftCount" to drafts.size,
            "saveError" to saveError, "saveName" to save.getOrNull()?.get("name")))
        println("kept skill restore: $evidence")

        assertEquals(old.body, oldBody)
        assertEquals(Json.write(old.script), oldScript)
        assertArrayEquals(privateBefore, privateAfter)
        assertEquals(accepted, confirmed)
        assertFalse(staged)
        assertTrue(drafts.isEmpty())
        assertEquals("[]", draftsBody)
        assertEquals("The accepted skill's guest document must survive restore: $evidence", accepted.body, guestBody)
        assertEquals(Json.write(accepted.script), guestScript)
        assertTrue("Saving the restored accepted skill must succeed: $evidence", save.isSuccess)
        assertEquals("Updated accepted skill", save.getOrThrow()["display"])
        assertEquals(save.getOrThrow()["body"], savedBody)
        assertEquals(Json.write(accepted.script), savedScript)
    }

    @Test fun acceptingWhileKeptSkillsAwaitRestorePreservesThePublishedSkill() {
        val (old, draft) = retireWithPendingSkill()
        val first = ResetKeep.ALL.first()
        assertEquals("root/.dsh/dsh-go", first)
        // The persisted prefix after restore's first rename, before the kept skills move.
        // This models ordinary directory operations, not an Android kill or a full install.
        assertTrue(File(rootfs, first).parentFile.mkdirs())
        assertTrue(File(keep, first).renameTo(File(rootfs, first)))
        assertTrue(File(keep, "root/.dsh/skills").isDirectory)
        assertFalse(File(rootfs, "root/.dsh/skills").exists())
        assertFalse(File(base, "rootfs.version").exists())
        val accepted = acceptPendingSkill(draft)
        val privateBefore = record(accepted.document.name).readBytes()

        restoreKept(keep, rootfs)

        assertRecoveredSkillCanBeSaved(old, accepted, privateBefore)
    }

    @Test fun acceptingAfterKeptSkillsAreRestoredCanBeSaved() {
        val (old, draft) = retireWithPendingSkill()
        restoreKept(keep, rootfs)
        val accepted = acceptPendingSkill(draft)
        val privateBefore = record(accepted.document.name).readBytes()

        assertRecoveredSkillCanBeSaved(old, accepted, privateBefore)
    }
}
