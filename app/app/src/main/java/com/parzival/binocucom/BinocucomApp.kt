package com.parzival.binocucom

import android.app.Application
import com.parzival.binocucom.builds.ApkInstaller
import com.parzival.binocucom.builds.InstallEvents
import com.parzival.binocucom.data.ProjectRepository
import com.parzival.binocucom.data.db.AppDatabase
import com.parzival.binocucom.data.net.BinocucomApi
import com.parzival.binocucom.data.prefs.ConnectionStore
import com.parzival.binocucom.data.prefs.FeedbackPrefs
import com.parzival.binocucom.data.prefs.LastProjectStore
import com.parzival.binocucom.data.prefs.TrackpadPrefs
import com.parzival.binocucom.outbox.DropFiles
import com.parzival.binocucom.outbox.OutboxRepository
import com.parzival.binocucom.outbox.OutboxScheduler
import com.parzival.binocucom.outbox.OutboxSender
import com.parzival.binocucom.outbox.UriImporter
import com.parzival.binocucom.sound.FeedbackPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Hand-wired dependencies; the app is too small for a DI framework. */
class BinocucomApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val api by lazy { BinocucomApi() }
    val connectionStore by lazy { ConnectionStore(this) }
    val lastProjectStore by lazy { LastProjectStore(this) }
    private val database by lazy { AppDatabase.create(this) }
    val projectRepository by lazy { ProjectRepository(database.projectDao(), api) }

    val dropFiles by lazy { DropFiles(filesDir) }
    val fileImporter by lazy { UriImporter(this, dropFiles) }
    val outboxScheduler by lazy { OutboxScheduler(this, appScope) }
    val outboxRepository by lazy { OutboxRepository(database.outboxDao(), dropFiles, outboxScheduler::kick) }
    val outboxSender by lazy { OutboxSender(database.outboxDao(), dropFiles, api) }

    val apkInstaller by lazy { ApkInstaller(this) }
    val installEvents = InstallEvents()

    val feedbackPrefs by lazy { FeedbackPrefs(this) }
    val feedback by lazy { FeedbackPlayer(this, feedbackPrefs) }
    val trackpadPrefs by lazy { TrackpadPrefs(this) }
    val lockPrefs by lazy { com.parzival.binocucom.security.LockPrefs(this) }
    val lockSession = com.parzival.binocucom.security.LockSession()

    override fun onCreate() {
        super.onCreate()
        feedback // preload SoundPool buffers once
        appScope.launch { outboxRepository.sweep() }
    }
}
