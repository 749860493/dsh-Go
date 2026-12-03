package io.github.ccch1mneyyy.dsh_app.phone.a11y

import io.github.ccch1mneyyy.dsh_app.phone.RuntimePermissionRequest
import java.util.Locale

// Ordinary Settings pages remain operable. Sensitive page titles and dedicated system packages
// stay read-only, apart from a native runtime request for the app currently being operated.

object ProtectedPages {
    private val permissionControllers = setOf(
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.lbe.security.miui", "com.coloros.securitypermission", "com.oplus.securitypermission",
        "com.vivo.permissionmanager",
    )

    fun isPermissionController(packageName: String?): Boolean = packageName in permissionControllers

    private val permissionButtons = setOf(
        "permission_allow_button", "permission_allow_always_button",
        "permission_allow_foreground_only_button", "permission_allow_one_time_button",
    )

    fun isRuntimePermissionButton(packageName: String?, viewId: String?): Boolean =
        isPermissionController(packageName) && viewId?.startsWith("$packageName:id/") == true &&
            viewId.substringAfterLast('/') in permissionButtons

    /** Native controller ids and its own message, with candidates from this capture's app windows. */
    fun runtimePermission(window: UiWindow, targetRef: Int, appLabels: Map<String, String>): RuntimePermissionRequest? {
        val controller = window.packageName ?: return null
        if (!isPermissionController(controller)) return null
        var allow = false
        val messages = mutableListOf<String>()
        fun walk(node: UiNode) {
            val id = node.viewId?.takeIf { it.startsWith("$controller:id/") }?.substringAfterLast('/')
            if (node.ref == targetRef && isRuntimePermissionButton(controller, node.viewId) && node.enabled && !node.editable) allow = true
            if (id == "permission_message") node.text?.trim()?.takeIf { it.isNotEmpty() }?.let(messages::add)
            node.children.forEach(::walk)
        }
        window.root?.let(::walk)
        if (!allow) return null
        return runtimePermission(controller, messages.singleOrNull(), appLabels)
    }

    /** Shared with the privileged tree walk; message and labels come from the same native read. */
    fun runtimePermission(controller: String?, message: String?, appLabels: Map<String, String>): RuntimePermissionRequest? {
        if (!isPermissionController(controller) || message.isNullOrBlank()) return null
        val recipients = appLabels.filter { (pkg, label) ->
            !isPermissionController(pkg) && label.isNotBlank() && namesRecipient(message, label)
        }
        val recipient = recipients.entries.singleOrNull() ?: return null
        return RuntimePermissionRequest(recipient.key, recipient.value, message)
    }

    private fun namesRecipient(message: String, label: String): Boolean {
        // AOSP's English template has an explicit app-name slot before "to".
        Regex("^(?:Always )?Allow\\s+(.+?)\\s+to\\b", RegexOption.IGNORE_CASE)
            .find(message)?.let { return it.groupValues[1].trim() == label }
        // Chinese controller strings use quoted names or put the name immediately after 允许.
        // Require the following permission verb as well: a label occurring in the permission
        // description (e.g. 相机), or a prefix of another app's name, is not the recipient.
        val prefix = Regex("^(?:是否|要)?(?:一律)?允许\\s*").find(message) ?: return false // l10n:keep external UI matcher
        val rest = message.substring(prefix.range.last + 1)
        val quotes = listOf('“' to '”', '「' to '」', '"' to '"')
        for ((open, close) in quotes) if (rest.startsWith(open)) {
            val end = rest.indexOf(close, 1)
            return end > 1 && rest.substring(1, end) == label
        }
        if (!rest.startsWith(label)) return false
        val action = rest.substring(label.length).trimStart()
        return listOf("访问", "获取", "使用", "拍摄", "录制", "录音", "查找", "发送", "读取", "拨打", "查看", "管理", "连接")
            .any(action::startsWith) // l10n:keep external permission-message matcher
    }

    /** Whole packages that only ever show install / permission / security UI. */
    val packages: Set<String> = setOf(
        "com.android.packageinstaller", "com.google.android.packageinstaller", "com.miui.packageinstaller",
        "com.samsung.android.packageinstaller", "com.oplus.packageinstaller", "com.coloros.packageinstaller",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.lbe.security.miui", "com.miui.securitycenter", "com.miui.securityadd",
        "com.coloros.securitypermission", "com.oplus.securitypermission", "com.coloros.safecenter", "com.oplus.safecenter",
        "com.iqoo.secure", "com.vivo.permissionmanager", "com.vivo.safecenter",
        "com.huawei.systemmanager", "com.hihonor.systemmanager", "com.huawei.securitymgr",
        "com.android.settings.intelligence",
    )

    /** Settings apps: protected only on the pages whose title matches [titleWords]. */
    val settingsPackages: Set<String> = setOf(
        "com.android.settings", "com.miui.settings", "com.coloros.settings", "com.oplus.settings",
        "com.vivo.settings", "com.huawei.settings", "com.hihonor.settings", "com.samsung.android.settings",
    )

    val titleWords: List<String> = listOf(
        // l10n:keep external UI matcher
        "无障碍", "辅助功能", "开发者选项", "开发人员选项", "设备管理", "权限", "安装未知应用", "未知来源",
        // l10n:keep external UI matcher
        "安装外部来源", "特殊应用权限", "锁屏", "屏幕锁定", "密码", "指纹", "人脸", "生物识别", "安全", "隐私",
        // l10n:keep external UI matcher
        "账户", "账号", "帐号", "恢复出厂", "安装来源",
        "Accessibility", "Developer options", "Device admin", "Permission", "Install unknown", "Security", "Privacy",
        "Lock screen", "Screen lock", "Password", "Fingerprint", "Face recognition", "Biometrics", "Account", "Factory reset",
    )

    /**
     * [titles]: the window title and [titleTexts] — where Settings names the page it shows.
     */
    fun isProtected(packageName: String?, titles: List<String>, systemLanguage: String? = null): Boolean {
        if (packageName == null) return false
        if (packageName in packages) return true
        if (packageName !in settingsPackages) return false
        if (systemLanguage != null) {
            val locale = Locale.forLanguageTag(systemLanguage)
            val translated = locale.language == "en" || locale.language == "zh" &&
                (locale.script.isEmpty() || locale.script == "Hans") &&
                locale.country !in listOf("TW", "HK", "MO")
            if (!translated) return true
        }
        return titles.any { t -> titleWords.any { t.contains(it, ignoreCase = true) } }
    }

    /**
     * Where a page names itself: headings in the top 30% of the screen, and texts in the top
     * 20% outside interactive controls or scrollables (list rows scrolled up under the toolbar are
     * content, not the title — Settings' home list says "Security & privacy" there).
     */
    fun titleText(text: String?, editable: Boolean, heading: Boolean, centerY: Int,
                  screenHeight: Int, inScroll: Boolean, inControl: Boolean = false): String? = text?.takeIf {
        it.isNotBlank() && !editable && !inControl &&
            (heading && centerY < screenHeight * 0.3 || !inScroll && centerY < screenHeight * 0.2)
    }

    fun titleTexts(root: UiNode?, screenHeight: Int, limit: Int = 8): List<String> {
        val out = mutableListOf<String>()
        fun walk(n: UiNode, inScroll: Boolean, inControl: Boolean) {
            if (out.size >= limit) return
            val control = inControl || n.clickable || n.longClickable || n.checkable || n.editable
            titleText(n.text ?: n.desc, n.editable, n.heading, n.bounds.centerY, screenHeight, inScroll, control)?.let(out::add)
            n.children.forEach { walk(it, inScroll || n.scrollable, control) }
        }
        root?.let { walk(it, false, false) }
        return out
    }
}
