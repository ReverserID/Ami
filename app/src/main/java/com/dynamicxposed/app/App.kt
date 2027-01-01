package com.dynamicxposed.app

import android.app.Application
import com.dynamicxposed.app.bridge.BridgeController
import com.dynamicxposed.app.service.BridgeKeepAliveService
import com.dynamicxposed.app.service.XposedRepo

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        XposedRepo.start(this)
        BridgeController.start(this)
        BridgeKeepAliveService.start(this)
    }
}
