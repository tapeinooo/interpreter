package app.interpreter

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        AppLog.add("起動", "v${BuildConfig.VERSION_NAME}")
        Store.init(this)
        Speaker.init(this)
        Settings(this).let { Hue.current.value = it.myHue to it.partnerHue }
    }
}
