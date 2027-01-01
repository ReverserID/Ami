package io.github.reverserid.ami.app

import android.app.Application
import io.github.reverserid.ami.app.bridge.BridgeController
import io.github.reverserid.ami.app.service.BridgeKeepAliveService
import io.github.reverserid.ami.app.service.XposedRepo

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        XposedRepo.start(this)
        BridgeController.start(this)
        BridgeKeepAliveService.start(this)
    }
}
