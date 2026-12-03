package io.github.ccch1mneyyy.dsh_app.phone.a11y

import android.app.LocaleManager
import android.content.Context
import android.os.Build

/** Settings belong to the device language, independently of DSH's UI language. */
internal fun isProtectedPage(context: Context, packageName: String?, titles: List<String>): Boolean {
    val language = if (packageName in ProtectedPages.settingsPackages) {
        val locales = if (Build.VERSION.SDK_INT >= 33)
            context.getSystemService(LocaleManager::class.java)?.systemLocales
        else context.resources.configuration.locales
        locales?.get(0)?.toLanguageTag().orEmpty()
    } else null
    return ProtectedPages.isProtected(packageName, titles, language)
}
