package app.interpreter

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Speaker.init(this)
        ThemeColor.current.value = Settings(this).themeColor
    }
}
