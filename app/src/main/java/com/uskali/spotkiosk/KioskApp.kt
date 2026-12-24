package com.uskali.spotkiosk

import android.app.Activity
import android.app.Application
import android.os.Bundle

/** Knows whether one of our own screens is showing. If not, and the screen is on, an app is. */
class KioskApp : Application(), Application.ActivityLifecycleCallbacks {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityStarted(a: Activity) { started++; GuardService.poke() }
    override fun onActivityStopped(a: Activity) { started--; GuardService.poke() }
    override fun onActivityCreated(a: Activity, s: Bundle?) {}
    override fun onActivityResumed(a: Activity) {}
    override fun onActivityPaused(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, s: Bundle) {}
    override fun onActivityDestroyed(a: Activity) {}

    companion object {
        private var started = 0
        val ownScreenShowing get() = started > 0
    }
}
