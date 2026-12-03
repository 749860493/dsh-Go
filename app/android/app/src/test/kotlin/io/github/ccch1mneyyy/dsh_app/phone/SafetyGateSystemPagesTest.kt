package io.github.ccch1mneyyy.dsh_app.phone

import io.github.ccch1mneyyy.dsh_app.phone.a11y.ProtectedPages
import org.junit.Assert.*
import org.junit.Test

class SafetyGateSystemPagesTest {
    @Test fun unrecognizedDeviceLanguageUsesTheExistingSystemUnlockOnBothScreens() {
        val pkg = "com.android.settings"
        val tasks = PhoneTasks().apply { begin(); approve(pkg) }
        var policy = PhonePolicies(confirmMode = ConfirmMode.ALWAYS)
        val gate = SafetyGate({ policy }, tasks, { null })
        val protected = ProtectedPages.isProtected(pkg, listOf("Options pour les développeurs"), "fr")
        for (screen in PhoneScreen.entries) {
            assertEquals("system-page", (gate.checkWrite(WriteKind.TAP, target(pkg, "Wi-Fi"), pkg, null,
                screen = screen, protectedPage = protected) as SafetyGate.Verdict.Refuse).rule)
        }
        policy = policy.copy(unlocks = PhoneUnlocks(systemPages = true))
        for (screen in PhoneScreen.entries) {
            assertSame(SafetyGate.Verdict.Allow, gate.checkWrite(WriteKind.TAP, target(pkg, "Wi-Fi"), pkg, null,
                screen = screen, protectedPage = protected))
        }
    }

    private fun target(pkg: String, label: String) =
        TargetInfo("s1", 1, "开关", label, pkg, null, false, false, false)

    @Test fun wifiAndNotificationShadeUseOrdinaryAppConsent() {
        val tasks = PhoneTasks().apply { begin(); approve("com.android.settings"); approve("com.android.systemui") }
        val gate = SafetyGate({ PhonePolicies() }, tasks, { null })
        for ((pkg, label) in listOf("com.android.settings" to "Wi-Fi", "com.android.systemui" to "蓝牙")) {
            assertSame(SafetyGate.Verdict.Allow, gate.checkWrite(WriteKind.TAP, target(pkg, label), pkg, null))
            assertFalse(ProtectedPages.isProtected(pkg, listOf(label)))
        }
        val first = SafetyGate({ PhonePolicies() }, PhoneTasks().apply { begin() }, { null })
        assertTrue(first.checkWrite(WriteKind.TAP, target("com.android.settings", "Wi-Fi"),
            "com.android.settings", null) is SafetyGate.Verdict.Confirm)
    }

    @Test fun ordinarySettingsTitlesAreOperableButSensitiveTitlesRemainProtected() {
        for (title in listOf("网络和互联网", "蓝牙", "显示", "声音", "电池", "通知", "应用信息", "Wi-Fi"))
            assertFalse(title, ProtectedPages.isProtected("com.android.settings", listOf(title)))
        for (title in listOf("隐私", "锁屏密码", "安全", "权限管理", "账户", "开发者选项", "恢复出厂设置",
            "安装来源", "Privacy", "Screen lock", "Passwords and accounts", "Factory reset"))
            assertTrue(title, ProtectedPages.isProtected("com.android.settings", listOf(title)))
    }

    @Test fun installersAndPermissionManagementKeepTheSystemBoundary() {
        val tasks = PhoneTasks().apply { begin() }
        val gate = SafetyGate({ PhonePolicies() }, tasks, { null })
        val pkg = "com.android.packageinstaller"
        assertEquals("system-page", (gate.checkWrite(WriteKind.TAP, target(pkg, "安装"), pkg, null)
            as SafetyGate.Verdict.Refuse).rule)
        assertTrue(ProtectedPages.isProtected(pkg, emptyList()))
        assertTrue(ProtectedPages.isProtected("com.android.permissioncontroller", emptyList()))
        val unlocked = SafetyGate({ PhonePolicies(unlocks = PhoneUnlocks(systemPages = true)) }, tasks, { null })
        assertTrue(unlocked.checkWrite(WriteKind.TAP, target(pkg, "安装"), pkg, null) is SafetyGate.Verdict.Confirm)
    }


    @Test fun titleFactsProtectBothMainAndBackgroundWithoutBlockingOrdinaryAppApproval() {
        val tasks = PhoneTasks().apply { begin(); approve("com.android.settings") }
        var policy = PhonePolicies(confirmMode = ConfirmMode.ALWAYS)
        val gate = SafetyGate({ policy }, tasks, { null })
        for (screen in PhoneScreen.entries) {
            assertEquals("system-page", (gate.checkWrite(WriteKind.TAP, target("com.android.settings", "开启"),
                "com.android.settings", "设置", screen = screen, protectedPage = true) as SafetyGate.Verdict.Refuse).rule)
            assertSame(SafetyGate.Verdict.Allow, gate.checkWrite(WriteKind.TAP, target("com.android.settings", "Wi-Fi"),
                "com.android.settings", "设置", screen = screen, protectedPage = false))
        }
        policy = policy.copy(unlocks = PhoneUnlocks(systemPages = true))
        assertSame(SafetyGate.Verdict.Allow, gate.checkWrite(WriteKind.TAP, target("com.android.settings", "开启"),
            "com.android.settings", "设置", protectedPage = true))
    }

    @Test fun runtimePermissionDoesNotBorrowHistoricalAppApprovals() {
        val tasks = PhoneTasks().apply { begin(); approve("old.app"); approve("current.app") }
        val owner = tasks.activeOwner()!!
        tasks.setAppIfCurrent(owner, "Current", "current.app")
        tasks.setAppIfCurrent(owner, "Permission controller", "com.android.permissioncontroller")
        assertEquals("current.app", tasks.operatingPackage())
        val gate = SafetyGate({ PhonePolicies(confirmMode = ConfirmMode.ALWAYS) }, tasks, { null })
        fun request(pkg: String) = target("com.android.permissioncontroller", "允许").copy(
            runtimePermission = RuntimePermissionRequest(pkg, pkg, "Allow $pkg to use location?"))
        val own = gate.checkWrite(WriteKind.TAP, request("current.app"), "com.android.permissioncontroller", null)
            as SafetyGate.Verdict.Confirm
        assertEquals("runtime-permission", own.reason)
        assertTrue(own.onlyOnce)
        assertFalse(own.request.allowRound)
        assertEquals("system-page", (gate.checkWrite(WriteKind.TAP, request("old.app"),
            "com.android.permissioncontroller", null) as SafetyGate.Verdict.Refuse).rule)
        assertEquals("system-page", (gate.checkWrite(WriteKind.LONG_TAP, request("current.app"),
            "com.android.permissioncontroller", null) as SafetyGate.Verdict.Refuse).rule)
    }

    @Test fun recipientOwnAppAndDenyListRemainIndependentOfSystemUnlock() {
        val tasks = PhoneTasks().apply { begin() }
        val gate = SafetyGate({ PhonePolicies(confirmMode = ConfirmMode.ALWAYS,
            unlocks = PhoneUnlocks(systemPages = true), denyPackages = listOf("blocked.app")) }, tasks, { null })
        for ((pkg, rule) in listOf(SafetyRules.OWN_PACKAGE to "own-app", "blocked.app" to "deny-list")) {
            val permission = target("com.android.permissioncontroller", "允许").copy(
                runtimePermission = RuntimePermissionRequest(pkg, "Example", "Allow Example to use location?"))
            assertEquals(rule, (gate.checkWrite(WriteKind.TAP, permission, "com.android.permissioncontroller", null)
                as SafetyGate.Verdict.Refuse).rule)
        }
    }

    @Test fun operatingPackageEndsWithItsTaskAndAnOldOwnerCannotReplaceIt() {
        var now = 0L
        val tasks = PhoneTasks(clock = { now })
        tasks.begin()
        val owner = tasks.activeOwner()!!
        assertTrue(tasks.setAppIfCurrent(owner, "Same label", "one.app"))
        assertTrue(tasks.setAppIfCurrent(owner, "Same label", "two.app"))
        assertEquals("two.app", tasks.operatingPackage())
        tasks.endTask()
        assertNull(tasks.operatingPackage())
        tasks.begin()
        assertFalse(tasks.setAppIfCurrent(owner, "Old", "one.app"))
        assertNull(tasks.operatingPackage())
        assertTrue(tasks.setAppIfCurrent(tasks.activeOwner()!!, "New", "three.app"))
        now += tasks.idleMs + 1
        tasks.begin()
        assertNull(tasks.operatingPackage())
    }
}
