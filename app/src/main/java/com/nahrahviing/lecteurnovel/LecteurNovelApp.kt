package com.nahrahviing.lecteurnovel

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.nahrahviing.lecteurnovel.data.network.parsers.dynamic.DynamicParserManager
import com.nahrahviing.lecteurnovel.data.translation.ModelOrchestrator
import com.nahrahviing.lecteurnovel.util.AutoDriveBackupManager
import com.nahrahviing.lecteurnovel.util.ChapterUpdateManager
import com.nahrahviing.lecteurnovel.util.DownloadQueueManager
import com.nahrahviing.lecteurnovel.util.DrivePreferences
import com.nahrahviing.lecteurnovel.util.NotificationHelper
import com.nahrahviing.lecteurnovel.util.UpdatePreferences
import com.nahrahviing.lecteurnovel.util.WebViewHtmlFetcher
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class LecteurNovelApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var modelOrchestrator: dagger.Lazy<ModelOrchestrator>

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.initChannels(this)
        WebViewHtmlFetcher.init(this)
        DynamicParserManager.init(this)
        DownloadQueueManager.syncWithWorkManager(this)
        if (UpdatePreferences.isAutoUpdateEnabled(this)) {
            ChapterUpdateManager.scheduleDailyUpdate(this)
        }
        if (DrivePreferences.isAutoBackupEnabled(this)) {
            AutoDriveBackupManager.schedulePeriodicBackup(this)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::modelOrchestrator.isInitialized && ModelOrchestrator.hasActiveInstance) {
            modelOrchestrator.get().onTrimMemory(level)
        }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}
