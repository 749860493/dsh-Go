package io.github.ccch1mneyyy.dsh_app.phone

import io.github.ccch1mneyyy.dsh_app.phone.a11y.ProtectedPages
import org.junit.Assert.*
import org.junit.Test

class SafetyGateSystemPagesTest {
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
}
