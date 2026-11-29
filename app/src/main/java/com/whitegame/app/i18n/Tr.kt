package com.whitegame.app.i18n

import java.util.Locale

enum class Language(val tag: String, val nativeName: String) {
    ENGLISH("en", "English"),
    PERSIAN("fa", "فارسی");

    companion object {
        fun fromTag(tag: String?): Language? = entries.firstOrNull { it.tag == tag }

        /** The device or OS language when it is one we translate, else English. */
        fun system(): Language = fromTag(Locale.getDefault().language) ?: ENGLISH
    }
}

/**
 * One translation table shared by Android, the desktop app and the shared core, keyed by the
 * English text. Untranslated text falls back to English, so data such as tunnel names, IPs and
 * hosts passes through unchanged. Templates use `%s`-style placeholders and always format with
 * Latin digits, so measurements, addresses and ports stay copyable.
 */
object Tr {
    @Volatile
    var language: Language = Language.ENGLISH

    val isRtl: Boolean get() = language == Language.PERSIAN

    fun t(text: String): String = if (language == Language.PERSIAN) PERSIAN[text] ?: text else text

    fun t(template: String, vararg args: Any?): String = String.format(Locale.US, t(template), *args)
}

/** True when the text has Persian/Arabic-script letters (code-point ranges, so it works on Android 6). */
fun hasPersian(text: CharSequence): Boolean = text.any {
    it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F || it.code in 0xFB50..0xFDFF || it.code in 0xFE70..0xFEFE
}

fun tr(text: String): String = Tr.t(text)

fun tr(template: String, vararg args: Any?): String = Tr.t(template, *args)
