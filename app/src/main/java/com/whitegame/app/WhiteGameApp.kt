package com.whitegame.app

import android.app.Application
import com.whitegame.app.ui.theme.LanguageMode
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class WhiteGameApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Before any activity or service builds text, notifications included.
        LanguageMode.load(this)
    }
}
