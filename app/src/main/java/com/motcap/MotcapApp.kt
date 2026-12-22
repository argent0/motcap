package com.motcap

import android.app.Application
import com.motcap.diag.FieldLog

/** Starts the on-phone diagnostic log before any screen or background job runs. */
class MotcapApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FieldLog.init(this)
        com.motcap.results.RecipeStore.init(this)
    }
}
