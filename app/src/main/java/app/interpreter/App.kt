package app.interpreter

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Speaker.init(this)
        Settings(this).let { Hue.current.value = it.myHue to it.partnerHue }
    }
}
