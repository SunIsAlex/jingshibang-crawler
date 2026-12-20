package com.jingshibang.crawler.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jingshibang.crawler.ui.components.DuoSound
import com.jingshibang.crawler.ui.components.DuoSoundPlayer
import com.jingshibang.crawler.ui.screens.AnalyticsScreen
import com.jingshibang.crawler.ui.screens.DiscoverScreen
import com.jingshibang.crawler.ui.screens.LibraryScreen
import com.jingshibang.crawler.ui.screens.MistakeBookScreen
import com.jingshibang.crawler.ui.screens.PaperDetailScreen
import com.jingshibang.crawler.ui.screens.PracticeScreen
import com.jingshibang.crawler.ui.screens.ReviewScreen
import com.jingshibang.crawler.ui.screens.SettingsScreen
import com.jingshibang.crawler.ui.screens.TasksScreen
import com.jingshibang.crawler.ui.screens.TrainHomeScreen
import com.jingshibang.crawler.ui.theme.DuoPalette

private enum class NavTab(val label: String, val icon: ImageVector) {
    TRAIN("训练", Icons.Outlined.FitnessCenter),
    BANK("题库", Icons.AutoMirrored.Outlined.LibraryBooks),
    MISTAKES("错题本", Icons.Outlined.Book),
    ANALYTICS("学情", Icons.Outlined.Analytics),
    ME("我的", Icons.Outlined.Person),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigation(
    viewModel: MainViewModel,
    onEnsureNotificationPermission: () -> Unit,
) {
    val context = LocalContext.current
    val discover by viewModel.discover.collectAsState()
    val library by viewModel.library.collectAsState()
    val study by viewModel.study.collectAsState()
    val activePractice by viewModel.activePractice.collectAsState()
    val reviews by viewModel.reviews.collectAsState()
    val runs by viewModel.runs.collectAsState()
    val authUi by viewModel.authUi.collectAsState()
    val storage by viewModel.storage.collectAsState()
    val jobState by viewModel.jobState.collectAsState()
    val logs by viewModel.logs.collectAsState()
    val config by viewModel.config.collectAsState()

    var currentTab by rememberSaveable { mutableStateOf(NavTab.TRAIN) }
    var bankSubTab by rememberSaveable { mutableIntStateOf(0) }
    var meSubTab by rememberSaveable { mutableIntStateOf(0) }
    var soundEnabled by rememberSaveable { mutableStateOf(true) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(soundEnabled) {
        DuoSoundPlayer.enabled = soundEnabled
    }

    LaunchedEffect(Unit) {
        viewModel.uiMessages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val navigateToTasks = {
        onEnsureNotificationPermission()
        currentTab = NavTab.ME
        meSubTab = 1
    }

    val navigateToDiscover = {
        currentTab = NavTab.BANK
        bankSubTab = 1
    }

    val navigateToSettings = {
        currentTab = NavTab.ME
        meSubTab = 0
    }

    // 1. Fullscreen Duolingo Practice Session
    val practice = activePractice
    if (practice != null) {
        Scaffold(
            containerColor = DuoPalette.White,
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { inner ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(DuoPalette.White)
                    .padding(inner),
            ) {
                PracticeScreen(
                    state = practice,
                    soundEnabled = soundEnabled,
                    onToggleSound = {
                        val next = !soundEnabled
                        soundEnabled = next
                        DuoSoundPlayer.enabled = next
                        if (next) DuoSoundPlayer.play(context, DuoSound.TAP)
                    },
                    onExit = viewModel::exitPractice,
                    onAnswerChange = viewModel::updatePracticeAnswer,
                    onToggleEliminateOption = viewModel::togglePracticeEliminate,
                    onSubmitCurrent = viewModel::submitCurrentPracticeQuestion,
                    onSelfMarkSubjective = viewModel::selfMarkSubjective,
                    onGradePhoto = viewModel::gradeCurrentHandwrittenPhoto,
                    onRequestHint = viewModel::requestPracticeHint,
                    onGenerateFallbackAnswer = viewModel::generateFallbackAnswerForCurrent,
                    onAnalyzeMistake = viewModel::analyzeCurrentPracticeMistake,
                    onPracticeSimilarFromDiagnosis = viewModel::startSimilarFromDiagnosis,
                    onGenerateVariantAndAppend = viewModel::generateVariantAndAppend,
                    onExplainWord = viewModel::explainWordInContext,
                    onDismissWordLookup = viewModel::dismissWordLookup,
                    onUpdateQuestionTagOverride = viewModel::overrideQuestionScratchpadAndDifficulty,
                    onNextQuestion = viewModel::nextPracticeQuestion,
                    onPrevQuestion = viewModel::prevPracticeQuestion,
                )
            }
        }
        return
    }

    // 2. Fullscreen Paper Detail Screen
    val selectedPaper = library.selectedPaper
    if (selectedPaper != null) {
        Scaffold(
            containerColor = DuoPalette.White,
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { inner ->
            Box(modifier = Modifier.padding(inner)) {
                PaperDetailScreen(
                    paper = selectedPaper,
                    questions = library.paperQuestions,
                    aiCleanStageText = if (library.aiCleaningPaperId == selectedPaper.remoteId) library.aiCleanStageText else null,
                    onBack = viewModel::closePaperDetail,
                    onStartPracticePaper = { viewModel.startPaperPractice(selectedPaper.remoteId) },
                    onAiRecleanPaper = { viewModel.recleanLocalPaperWithAi(selectedPaper) },
                    onExportMdZip = { includeAnswer, saveToDownloads ->
                        viewModel.exportPaperMarkdownZip(context, selectedPaper.remoteId, includeAnswer, saveToDownloads)
                    },
                    onExportJson = { includeAnswer, saveToDownloads ->
                        viewModel.exportPaperJson(context, selectedPaper.remoteId, includeAnswer, saveToDownloads)
                    },
                    onExportPdf = { saveToDownloads ->
                        viewModel.exportPaperPdf(context, selectedPaper, saveToDownloads)
                    },
                    onRefineAssets = {
                        viewModel.refinePaperAssets(selectedPaper, navigateToTasks)
                    },
                    onRefreshCrawl = {
                        viewModel.refreshPaperCrawl(selectedPaper, navigateToTasks)
                    },
                    onDelete = { viewModel.deletePaper(selectedPaper.remoteId) },
                )
            }
        }
        return
    }

    // 3. Main 5-Tab Duolingo Shell
    val xpPoints = study.analytics.correctAttempts * 10
    val streakVal = maxOf(1, study.analytics.attemptedCount)

    Scaffold(
        containerColor = DuoPalette.White,
        topBar = {
            Column(modifier = Modifier.fillMaxWidth().background(DuoPalette.White)) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = DuoPalette.White,
                        titleContentColor = DuoPalette.Gray500,
                    ),
                    title = {
                        Text(
                            text = when (currentTab) {
                                NavTab.TRAIN -> "题刷刷 · 多邻国特训"
                                NavTab.BANK -> "北京真题库"
                                NavTab.MISTAKES -> "错题本"
                                NavTab.ANALYTICS -> "学情成就"
                                NavTab.ME -> "我的与 AI"
                            },
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoPalette.Gray500,
                        )
                    },
                    actions = {
                        // Duolingo Streak Flame + XP Bolt + Sound Toggle
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(end = 6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(DuoPalette.OrangeLight)
                                    .padding(horizontal = 7.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.LocalFireDepartment,
                                    contentDescription = "已刷题数",
                                    tint = DuoPalette.Orange,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = streakVal.toString(),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DuoPalette.OrangeDark,
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(DuoPalette.BlueLight)
                                    .padding(horizontal = 7.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    Icons.Outlined.Bolt,
                                    contentDescription = "经验值",
                                    tint = DuoPalette.Blue,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "$xpPoints XP",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = DuoPalette.BlueDark,
                                )
                            }
                            IconButton(
                                onClick = {
                                    val next = !soundEnabled
                                    soundEnabled = next
                                    DuoSoundPlayer.enabled = next
                                    if (next) DuoSoundPlayer.play(context, DuoSound.TAP)
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    if (soundEnabled) Icons.Outlined.VolumeUp else Icons.Outlined.VolumeOff,
                                    contentDescription = "开关音效",
                                    tint = if (soundEnabled) DuoPalette.Blue else DuoPalette.Gray300,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    },
                )
                HorizontalDivider(thickness = 1.5.dp, color = DuoPalette.Gray200)
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth().background(DuoPalette.White)) {
                HorizontalDivider(thickness = 1.5.dp, color = DuoPalette.Gray200)
                NavigationBar(
                    containerColor = DuoPalette.White,
                    tonalElevation = 0.dp,
                ) {
                    for (tab in NavTab.entries) {
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = {
                                DuoSoundPlayer.play(context, DuoSound.TAP)
                                currentTab = tab
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = DuoPalette.BlueDark,
                                selectedTextColor = DuoPalette.BlueDark,
                                indicatorColor = DuoPalette.BlueLight,
                                unselectedIconColor = DuoPalette.Gray400,
                                unselectedTextColor = DuoPalette.Gray400,
                            ),
                            icon = {
                                when (tab) {
                                    NavTab.MISTAKES -> {
                                        val due = study.analytics.dueReviewCount
                                        if (due > 0) {
                                            BadgedBox(
                                                badge = {
                                                    Badge(containerColor = DuoPalette.Red, contentColor = DuoPalette.White) {
                                                        Text(due.toString())
                                                    }
                                                },
                                            ) {
                                                Icon(tab.icon, contentDescription = tab.label)
                                            }
                                        } else {
                                            Icon(tab.icon, contentDescription = tab.label)
                                        }
                                    }
                                    NavTab.ME -> {
                                        if (jobState.running || reviews.isNotEmpty()) {
                                            BadgedBox(badge = { Badge(containerColor = DuoPalette.Orange) }) {
                                                Icon(tab.icon, contentDescription = tab.label)
                                            }
                                        } else {
                                            Icon(tab.icon, contentDescription = tab.label)
                                        }
                                    }
                                    else -> Icon(tab.icon, contentDescription = tab.label)
                                }
                            },
                            label = {
                                Text(
                                    tab.label,
                                    fontWeight = if (currentTab == tab) FontWeight.ExtraBold else FontWeight.Bold,
                                    fontSize = 11.5.sp,
                                )
                            },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(DuoPalette.White)
                .padding(innerPadding),
        ) {
            when (currentTab) {
                NavTab.TRAIN -> TrainHomeScreen(
                    activeSubject = config.activeSubject,
                    sceneMode = config.studySceneMode,
                    analytics = study.analytics,
                    localPapers = library.papers,
                    selectedPaperIds = study.trainingPaperScopeBySubject[config.activeSubject].orEmpty(),
                    aiCleaningPaperId = library.aiCleaningPaperId,
                    aiCleanStageText = library.aiCleanStageText,
                    isAiTagging = study.isAiTagging,
                    autoSupplyStatus = study.autoSupplyStatus,
                    onSelectSubject = viewModel::selectActiveSubject,
                    onSelectSceneMode = viewModel::selectStudySceneMode,
                    onUpdatePaperScope = viewModel::updateTrainingPaperScope,
                    onCleanPaperWithAi = viewModel::recleanLocalPaperWithAi,
                    onCleanPapersWithAi = viewModel::recleanLocalPapersWithAi,
                    onStartTargetedPractice = viewModel::startTargetedPractice,
                    onStartDueReview = viewModel::startDueReviewPractice,
                    onStartNodeDrill = viewModel::startNodeDrillPractice,
                    onStartPrescriptionDrill = viewModel::startPrescriptionPractice,
                    onResolvePrescription = viewModel::resolvePrescription,
                    onBatchAiTag = viewModel::batchAiTagUntaggedQuestions,
                    onAiAutoFindAndCrawl = viewModel::aiAutoFindAndCrawl,
                    onGoSupplySearch = { opts -> viewModel.jumpToSupplySearch(opts, navigateToDiscover) },
                )
                NavTab.BANK -> Column(modifier = Modifier.fillMaxSize()) {
                    PrimaryTabRow(
                        selectedTabIndex = bankSubTab,
                        containerColor = DuoPalette.White,
                        contentColor = DuoPalette.BlueDark,
                        indicator = {
                            TabRowDefaults.PrimaryIndicator(
                                modifier = Modifier.tabIndicatorOffset(bankSubTab),
                                color = DuoPalette.Blue,
                                height = 3.dp,
                            )
                        },
                    ) {
                        Tab(
                            selected = bankSubTab == 0,
                            onClick = { bankSubTab = 0 },
                            text = { Text("本地题库 (${library.papers.size})", fontWeight = FontWeight.ExtraBold) },
                        )
                        Tab(
                            selected = bankSubTab == 1,
                            onClick = { bankSubTab = 1 },
                            text = { Text("菁师帮北京补卷", fontWeight = FontWeight.ExtraBold) },
                        )
                    }
                    if (bankSubTab == 0) {
                        LibraryScreen(
                            state = library,
                            scopedPaperIds = study.trainingPaperScopeBySubject[config.activeSubject].orEmpty(),
                            onTogglePaperInScope = viewModel::toggleTrainingPaperInScope,
                            onClearPaperScope = viewModel::clearTrainingPaperScope,
                            onStartScopedTraining = viewModel::startTargetedPracticeWithPapers,
                            onCleanPaperWithAi = viewModel::recleanLocalPaperWithAi,
                            onCleanPapersWithAi = viewModel::recleanLocalPapersWithAi,
                            onOpenPaper = viewModel::openPaperDetail,
                            onTopicSearch = viewModel::searchTopicQuestions,
                            onExportTopicZip = { kw, saveToDownloads ->
                                viewModel.exportTopicMarkdownZip(context, kw, saveToDownloads)
                            },
                        )
                    } else {
                        DiscoverScreen(
                            state = discover,
                            loggedIn = authUi.status.valid,
                            onKeywordChange = viewModel::updateKeyword,
                            onDirectIdChange = viewModel::updateDirectPaperId,
                            onSelectSubject = viewModel::updateSubject,
                            onSelectGrade = viewModel::updateGrade,
                            onSelectYear = viewModel::updateYear,
                            onSelectRegion = viewModel::updateRegion,
                            onClearFilters = viewModel::clearFilters,
                            onToggleFilters = viewModel::toggleFilters,
                            onSearch = viewModel::searchPapers,
                            onAiSmartDiscover = viewModel::aiSmartDiscover,
                            onShowDryRun = viewModel::showDryRunForSearch,
                            onDismissDryRun = viewModel::dismissDryRun,
                            onToggleSelectPaper = viewModel::toggleSelectPaper,
                            onToggleSelectAll = viewModel::selectAllDiscovered,
                            onFetchPdf = { item -> viewModel.fetchSinglePdf(item, navigateToTasks) },
                            onCrawlPaper = { item -> viewModel.crawlSinglePaper(item, navigateToTasks) },
                            onBatchFetchPdf = { viewModel.batchFetchSelectedPdfs(navigateToTasks) },
                            onBatchCrawl = { viewModel.batchCrawlSelected(navigateToTasks) },
                            onDirectFetchPdf = { viewModel.fetchDirectPaperPdf(navigateToTasks) },
                            onDirectCrawl = { viewModel.crawlDirectPaper(navigateToTasks) },
                            onResumeCheckpoint = { viewModel.resumeCheckpointCrawl(navigateToTasks) },
                            onClearCheckpoint = viewModel::clearSavedCheckpoint,
                            onGoSettings = navigateToSettings,
                        )
                    }
                }
                NavTab.MISTAKES -> MistakeBookScreen(
                    activeSubject = config.activeSubject,
                    commuteOnly = study.mistakeCommuteOnly,
                    mistakes = study.mistakes,
                    isClusterAnalyzing = study.isClusterAnalyzing,
                    onToggleCommuteOnly = viewModel::toggleMistakeCommuteOnly,
                    onClusterDiagnoseAll = viewModel::clusterDiagnoseMistakes,
                    onAnalyzeSingleMistake = viewModel::analyzeSingleMistakeFromBook,
                    onRedoMistake = viewModel::startSingleQuestionPractice,
                    onPracticeSimilar = viewModel::startSimilarFromDiagnosis,
                )
                NavTab.ANALYTICS -> AnalyticsScreen(
                    activeSubject = config.activeSubject,
                    analytics = study.analytics,
                    onSelectSubject = viewModel::selectActiveSubject,
                )
                NavTab.ME -> Column(modifier = Modifier.fillMaxSize()) {
                    PrimaryTabRow(
                        selectedTabIndex = meSubTab,
                        containerColor = DuoPalette.White,
                        contentColor = DuoPalette.BlueDark,
                        indicator = {
                            TabRowDefaults.PrimaryIndicator(
                                modifier = Modifier.tabIndicatorOffset(meSubTab),
                                color = DuoPalette.Blue,
                                height = 3.dp,
                            )
                        },
                    ) {
                        Tab(
                            selected = meSubTab == 0,
                            onClick = { meSubTab = 0 },
                            text = { Text("账号与 AI", fontWeight = FontWeight.ExtraBold) },
                        )
                        Tab(
                            selected = meSubTab == 1,
                            onClick = { meSubTab = 1 },
                            text = { Text(if (jobState.running) "任务 (运行中)" else "采卷任务", fontWeight = FontWeight.ExtraBold) },
                        )
                        Tab(
                            selected = meSubTab == 2,
                            onClick = { meSubTab = 2 },
                            text = { Text("人工复核 (${reviews.size})", fontWeight = FontWeight.ExtraBold) },
                        )
                    }
                    when (meSubTab) {
                        0 -> SettingsScreen(
                            authUi = authUi,
                            config = config,
                            storage = storage,
                            onStartQrLogin = viewModel::startQrLogin,
                            onCancelQrPolling = viewModel::cancelQrPolling,
                            onSaveQrToGallery = { viewModel.saveQrToGallery(context) },
                            onShareQrImage = { viewModel.shareQrImage(context) },
                            onImportToken = viewModel::importToken,
                            onImportAuthJson = viewModel::importAuthStateJson,
                            onLogout = viewModel::logout,
                            onUpdateConfig = viewModel::updateSettings,
                            onTestDeepSeek = viewModel::testDeepSeekConnection,
                            onTestVision = viewModel::testVisionConnection,
                            onExportDb = { viewModel.exportDatabaseToDownloads(context) },
                            onClearCaches = viewModel::clearCaches,
                        )
                        1 -> TasksScreen(
                            jobState = jobState,
                            logs = logs,
                            runs = runs,
                            onCancelJob = viewModel::cancelActiveTask,
                            onClearLogs = viewModel::clearLogs,
                            onCopiedMessage = viewModel::emitMessage,
                        )
                        else -> ReviewScreen(
                            items = reviews,
                            onConfirm = viewModel::confirmQuestion,
                            onSaveAndConfirm = viewModel::saveAndConfirmQuestion,
                        )
                    }
                }
            }
        }
    }
}
