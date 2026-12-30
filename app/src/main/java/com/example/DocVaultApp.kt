package com.example

import android.app.Application
import com.example.data.processing.ProcessingNotificationHelper
import com.example.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DocVaultApp : Application() {
    lateinit var container: AppContainer
        private set

    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ProcessingNotificationHelper.ensureChannels(this)
        startupScope.launch {
            runCatching { container.processingManager.reconcileAndResumeIfNeeded() }
        }
    }
}
