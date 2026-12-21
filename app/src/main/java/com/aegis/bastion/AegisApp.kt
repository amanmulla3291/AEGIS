package com.aegis.bastion

import android.app.Application
import com.aegis.bastion.alerts.AlertNotifier
import com.aegis.bastion.alerts.AlertScheduler
import com.aegis.bastion.data.ClusterRepository
import com.aegis.bastion.data.TokenStore

/** Manual DI container - the app is small enough not to need Hilt. */
class AegisApp : Application() {

    val repository: ClusterRepository by lazy { ClusterRepository() }
    val tokenStore: TokenStore by lazy { TokenStore(applicationContext) }

    override fun onCreate() {
        super.onCreate()
        AlertNotifier(this).ensureChannels()
        AlertScheduler.schedule(this)      // KEEP policy: a no-op when already scheduled
    }
}
