package io.github.ccch1mneyyy.dsh_app.phone.a11y

import org.junit.Assert.*
import org.junit.Test

class ProtectedPagesTest {
    @Test fun otherDeviceLanguagesKeepAllSettingsPagesReadOnly() {
        for (language in listOf("fr", "de", "ja", "")) {
            for (pkg in ProtectedPages.settingsPackages) {
                assertTrue(ProtectedPages.isProtected(pkg, listOf("Options pour les développeurs"), language))
                assertTrue(ProtectedPages.isProtected(pkg, listOf("Wi-Fi"), language))
                assertTrue(ProtectedPages.isProtected(pkg, emptyList(), language))
            }
        }
    }

    @Test fun chineseAndEnglishSettingsStillUsePageTitles() {
        for (language in listOf("zh", "en")) {
            assertFalse(ProtectedPages.isProtected("com.android.settings", listOf("Wi-Fi"), language))
            assertFalse(ProtectedPages.isProtected("com.android.settings", listOf("显示"), language))
            assertTrue(ProtectedPages.isProtected("com.android.settings", listOf("Developer options"), language))
            assertTrue(ProtectedPages.isProtected("com.android.settings", listOf("安全与隐私"), language))
        }
    }

    @Test fun traditionalChineseSettingsStayReadOnlyForRegionAndScriptTags() {
        for (locale in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-CN", "zh-Hans-TW")) {
            for (pkg in ProtectedPages.settingsPackages) {
                assertTrue(locale, ProtectedPages.isProtected(pkg, listOf("開發人員選項"), locale))
                assertTrue(locale, ProtectedPages.isProtected(pkg, listOf("Wi-Fi"), locale))
                assertTrue(locale, ProtectedPages.isProtected(pkg, emptyList(), locale))
            }
        }
    }

    @Test fun simplifiedChineseAndEnglishLocaleTagsKeepOrdinarySettingsOperable() {
        for (locale in listOf("zh", "zh-CN", "zh-SG", "zh-Hans", "zh-Hans-CN", "en-US", "en-GB")) {
            assertFalse(locale, ProtectedPages.isProtected("com.android.settings", listOf("Wi-Fi"), locale))
            assertTrue(locale, ProtectedPages.isProtected("com.android.settings", listOf("Developer options"), locale))
        }
    }

    @Test fun deviceLanguageFallbackDoesNotProtectOrdinaryAppsOrSystemUi() {
        assertFalse(ProtectedPages.isProtected("com.android.systemui", listOf("Notifications"), "fr"))
        assertFalse(ProtectedPages.isProtected("weather.app", listOf("Security"), "fr"))
        assertFalse(ProtectedPages.isProtected(null, emptyList(), "fr"))
        assertTrue(ProtectedPages.isProtected("com.android.packageinstaller", emptyList(), "en"))
    }

    private val controller = "com.android.permissioncontroller"
    private val bounds = Box(0, 0, 800, 1200)
    private fun window(message: String, pkg: String = controller,
                       button: String = "permission_allow_foreground_only_button",
                       idPackage: String = pkg) = UiWindow(7, WindowKind.APP, pkg, "权限请求", bounds,
        UiNode(bounds = bounds, children = listOf(
            UiNode(ref = 1, viewId = "$idPackage:id/permission_message", text = message, bounds = Box(0, 20, 800, 150)),
            UiNode(ref = 2, viewId = "$idPackage:id/$button", text = "允许", clickable = true, bounds = Box(0, 500, 800, 580)),
        )))

    @Test fun aospChineseQuotedAndUnquotedMessagesBindTheNativeAppAndFullPermissionText() {
        for (message in listOf("要允许天气拍摄照片和录制视频吗？", "要允许“天气”获取此设备的位置信息吗？",
            "允许天气访问您的日历吗？", "要一律允许天气访问您的位置吗？")) {
            val request = ProtectedPages.runtimePermission(window(message), 2, mapOf("weather.app" to "天气"))!!
            assertEquals("weather.app", request.packageName)
            assertEquals("天气", request.appLabel)
            assertEquals(message, request.description)
        }
    }

    @Test fun englishAppNameSlotIsExactAndDoesNotMatchNamesInsideThePermissionDescription() {
        val apps = mapOf("weather.app" to "Weather", "camera.app" to "camera")
        assertEquals("weather.app", ProtectedPages.runtimePermission(
            window("Allow Weather to take photos with the camera?"), 2, apps)?.packageName)
        assertNull(ProtectedPages.runtimePermission(window("Allow Weather Pro to use the camera?"), 2, apps))
        assertNull(ProtectedPages.runtimePermission(window("要允许天气专业版使用相机吗？"), 2,
            mapOf("weather.app" to "天气", "camera.app" to "相机")))
    }

    @Test fun oneTimeAndAlwaysButtonsAreStillBoundToTheSameActualRequest() {
        for (button in listOf("permission_allow_button", "permission_allow_always_button",
            "permission_allow_foreground_only_button", "permission_allow_one_time_button"))
            assertNotNull(ProtectedPages.runtimePermission(window("Allow Weather to use location?", button = button),
                2, mapOf("weather.app" to "Weather")))
    }

    @Test fun ordinaryAppTextAndPermissionManagementControlsDoNotBecomeRuntimeRequests() {
        val labels = mapOf("weather.app" to "Weather")
        val text = "Allow Weather to use location?"
        assertNull(ProtectedPages.runtimePermission(window(text, pkg = "example.app"), 2, labels))
        assertNull(ProtectedPages.runtimePermission(window(text, button = "switch_widget"), 2, labels))
        assertNull(ProtectedPages.runtimePermission(window(text, button = "permission_deny_button"), 2, labels))
        assertNull(ProtectedPages.runtimePermission(window(text, idPackage = "example.app"), 2, labels))
        assertNull(ProtectedPages.runtimePermission(window(text), 1, labels))
    }

    @Test fun unknownOrAmbiguousRecipientDoesNotCreateAnAppSpecificException() {
        val w = window("Allow Weather to use location?")
        assertNull(ProtectedPages.runtimePermission(w, 2, emptyMap()))
        assertNull(ProtectedPages.runtimePermission(w, 2, mapOf("one.app" to "Weather", "two.app" to "Weather")))
        assertNull(ProtectedPages.runtimePermission(window("No requester name; access location?"), 2,
            mapOf("weather.app" to "Weather")))
    }

    @Test fun aNewRecipientOrPermissionIsADifferentRequestEvenWhenAllowButtonIsUnchanged() {
        val apps = mapOf("weather.app" to "Weather", "maps.app" to "Maps")
        val before = ProtectedPages.runtimePermission(window("Allow Weather to use location?"), 2, apps)
        assertNotEquals(before, ProtectedPages.runtimePermission(window("Allow Maps to use location?"), 2, apps))
        assertNotEquals(before, ProtectedPages.runtimePermission(window("Allow Weather to record audio?"), 2, apps))
    }

    @Test fun scrollRowsAreNotPageTitlesButToolbarAndHeadingTitlesAre() {
        val securityRow = UiNode(text = "安全与隐私", bounds = Box(0, 80, 800, 180))
        val home = UiNode(bounds = bounds, children = listOf(
            UiNode(text = "设置", bounds = Box(0, 0, 800, 60)),
            UiNode(scrollable = true, bounds = bounds, children = listOf(securityRow))))
        assertFalse(ProtectedPages.isProtected("com.android.settings", ProtectedPages.titleTexts(home, 1200)))
        val protected = UiNode(bounds = bounds, children = listOf(securityRow))
        assertTrue(ProtectedPages.isProtected("com.android.settings", ProtectedPages.titleTexts(protected, 1200)))
        assertEquals("隐私", ProtectedPages.titleText("隐私", false, true, 280, 1200, true))
        assertNull(ProtectedPages.titleText("隐私", true, true, 80, 1200, false))
    }


    @Test fun appInformationPermissionEntryAndItsChildLabelAreNotPageTitles() {
        for (entry in listOf(
            UiNode(text = "权限", clickable = true, bounds = Box(0, 80, 800, 180)),
            UiNode(clickable = true, bounds = Box(0, 80, 800, 180), children = listOf(
                UiNode(text = "权限", bounds = Box(0, 80, 800, 180)))),
        )) {
            val root = UiNode(bounds = bounds, children = listOf(
                UiNode(text = "应用信息", bounds = Box(0, 0, 800, 60)), entry))
            assertFalse(ProtectedPages.isProtected("com.android.settings", ProtectedPages.titleTexts(root, 1200)))
        }
        val permissionTitle = UiNode(text = "权限管理", bounds = Box(0, 0, 800, 60))
        assertTrue(ProtectedPages.isProtected("com.android.settings", ProtectedPages.titleTexts(permissionTitle, 1200)))
    }

    @Test fun backgroundNativeMessageUsesTheSameRecipientClassification() {
        val message = "要允许天气获取此设备的位置信息吗？"
        val labels = mapOf("weather.app" to "天气")
        assertEquals(ProtectedPages.runtimePermission(window(message), 2, labels),
            ProtectedPages.runtimePermission(controller, message, labels))
        assertTrue(ProtectedPages.isRuntimePermissionButton(controller, "$controller:id/permission_allow_button"))
        assertFalse(ProtectedPages.isRuntimePermissionButton(controller, "example.app:id/permission_allow_button"))
        assertNull(ProtectedPages.runtimePermission("example.app", message, labels))
    }
}
