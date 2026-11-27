package com.fraczekkrzysztof.kamerad

import android.app.Application
import com.fraczekkrzysztof.kamerad.camera.EventLog
import com.fraczekkrzysztof.kamerad.camera.CameraController

class KameradApp : Application() {
    override fun onCreate() {
        super.onCreate()
        EventLog.init(this)
        CameraController.init(this)
    }
}
