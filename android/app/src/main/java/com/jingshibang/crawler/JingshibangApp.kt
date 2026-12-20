package com.jingshibang.crawler

import android.app.Application
import android.content.Context
import com.jingshibang.crawler.auth.AuthManager
import com.jingshibang.crawler.config.AppDirs
import com.jingshibang.crawler.config.AppSettingsStore
import com.jingshibang.crawler.crawler.CrawlJobController
import com.jingshibang.crawler.crawler.CrawlerEngine
import com.jingshibang.crawler.data.AppDatabase
import com.jingshibang.crawler.data.Repository
import com.jingshibang.crawler.data.StudyRepository
import com.jingshibang.crawler.exporter.MarkdownExporter
import com.jingshibang.crawler.study.TargetedPracticeEngine
import com.jingshibang.crawler.ui.components.DuoSoundPlayer
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val dirs: AppDirs = AppDirs(appContext.filesDir).apply { ensureAll() }
    val settingsStore: AppSettingsStore = AppSettingsStore(appContext)
    val database: AppDatabase = AppDatabase(appContext, dirs.databaseFile)
    val repository: Repository = Repository(database)
    val studyRepository: StudyRepository = StudyRepository(database, repository).apply {
        ensureSyllabusSeeded()
    }
    val targetedEngine: TargetedPracticeEngine = TargetedPracticeEngine(studyRepository)
    val authManager: AuthManager = AuthManager(dirs.authStateFile, dirs.pendingQrFile)
    val crawlerEngine: CrawlerEngine = CrawlerEngine(authManager, repository, studyRepository, dirs)
    val jobController: CrawlJobController = CrawlJobController(
        context = appContext,
        engine = crawlerEngine,
        repository = repository,
        dirs = dirs,
        settingsStore = settingsStore,
    )
    val exporter: MarkdownExporter = MarkdownExporter(repository, dirs)
}

class JingshibangApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
        DuoSoundPlayer.preload(applicationContext)
        container = AppContainer(this)
    }
}
