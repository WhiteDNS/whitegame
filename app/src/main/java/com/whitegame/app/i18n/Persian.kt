package com.whitegame.app.i18n

/** Persian text for every user-facing English string. TranslationCoverageTest keeps it complete. */
internal val PERSIAN: Map<String, String> by lazy {
    PERSIAN_CORE + PERSIAN_ANDROID + PERSIAN_ANDROID_MORE + PERSIAN_DESKTOP
}
