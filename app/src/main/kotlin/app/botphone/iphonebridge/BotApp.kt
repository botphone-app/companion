package app.botphone.iphonebridge

import android.app.Application

class BotApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReport.install(this)
        CrashReport.send("app process start")
    }
}
