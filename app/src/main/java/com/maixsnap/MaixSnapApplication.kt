package com.maixsnap

import android.app.Application
import com.maixsnap.camera.MaixCameraController
import com.maixsnap.comm.MaixAudioBridge
import com.maixsnap.comm.MaixUartManager
import com.maixsnap.python.DefaultWorkspaceSeed
import com.maixsnap.python.PythonRunner
import com.maixsnap.server.WebIdeServer
import com.maixsnap.vision.VirtualFs

class MaixSnapApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        VirtualFs.init(filesDir)
        DefaultWorkspaceSeed.seedIfEmpty()
        MaixCameraController.init(this)
        MaixUartManager.init(this)
        MaixAudioBridge.init(this)
        PythonRunner.init(this)
        WebIdeServer.start(this)
    }

    override fun onTerminate() {
        PythonRunner.stopScript()
        WebIdeServer.stop()
        super.onTerminate()
    }
}
