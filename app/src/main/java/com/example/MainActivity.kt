package com.example

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.budsai.core.ai.OfficeDocumentExtractor
import com.example.budsai.core.ai.configureAppCheck
import com.example.budsai.core.permissions.MicrophonePermissionAction
import com.example.budsai.core.permissions.MicrophoneRationaleDecision
import com.example.budsai.core.permissions.PermissionManager
import com.example.budsai.services.BootCompletedReceiver
import com.example.budsai.services.BudsAiVoiceInteractionService
import com.example.budsai.services.BudsAiWidgetProvider
import com.example.budsai.ui.components.MicrophonePermissionRationaleDialog
import com.example.budsai.ui.screens.AiStudioScreen
import com.example.budsai.ui.screens.AiStudioTab
import com.example.budsai.ui.screens.AutomationHubScreen
import com.example.budsai.ui.screens.BluetoothScreen
import com.example.budsai.ui.screens.DashboardScreen
import com.example.budsai.ui.screens.FeatureControlScreen
import com.example.budsai.ui.screens.HubTab
import com.example.budsai.ui.screens.PdfReaderScreen
import com.example.budsai.ui.screens.SettingsAndPermissionsScreen
import com.example.budsai.ui.screens.SettingsTab
import com.example.budsai.ui.screens.ShortcutsScreen
import com.example.budsai.ui.screens.ToolsHubScreen
import com.example.budsai.ui.screens.WakeWordControlScreen
import com.example.budsai.viewmodel.BudsAiAiStudioViewModel
import com.example.budsai.viewmodel.BudsAiViewModel
import com.example.ui.theme.BudsAiTheme

private data class TopDestination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val TopDestinations = listOf(
    TopDestination("dashboard", "BUDS AI", Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq),
    TopDestination("controls", "Controls", Icons.Rounded.Tune, Icons.Outlined.Tune),
    TopDestination("pdf", "PDF", Icons.Rounded.PictureAsPdf, Icons.Outlined.PictureAsPdf),
    TopDestination("hub", "Hub", Icons.Rounded.Apps, Icons.Outlined.Apps),
    TopDestination("settings", "Settings", Icons.Rounded.Settings, Icons.Outlined.Settings)
)

class MainActivity : ComponentActivity() {

    private val autoListenTrigger = mutableStateOf(false)
    private val resumeHeyGammaTrigger = mutableStateOf(false)
    private val deepRouteTrigger = mutableStateOf<String?>(null)
    private val pendingVoiceCommandTrigger = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        enableEdgeToEdge()
        consumeIntentExtras(intent)

        setContent {
            val vm: BudsAiViewModel = viewModel()
            val aiVm: BudsAiAiStudioViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()

            BudsAiTheme(themeMode = settings.themeMode) {
                BudsAiRootScaffold(
                    viewModel = vm,
                    aiStudioViewModel = aiVm,
                    autoListenNow = autoListenTrigger.value,
                    onAutoListenConsumed = { autoListenTrigger.value = false },
                    resumeHeyGammaNow = resumeHeyGammaTrigger.value,
                    onResumeHeyGammaConsumed = { resumeHeyGammaTrigger.value = false },
                    deepRoute = deepRouteTrigger.value,
                    onDeepRouteConsumed = { deepRouteTrigger.value = null },
                    pendingVoiceCommand = pendingVoiceCommandTrigger.value,
                    onPendingVoiceCommandConsumed = { pendingVoiceCommandTrigger.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeIntentExtras(intent)
    }

    private fun consumeIntentExtras(intent: Intent?) {
        if (intent == null) return
        val pendingCmd = intent.getStringExtra(BudsAiVoiceInteractionService.EXTRA_PENDING_VOICE_COMMAND)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (pendingCmd != null) {
            pendingVoiceCommandTrigger.value = pendingCmd
        } else if (intent.getBooleanExtra(BudsAiWidgetProvider.EXTRA_AUTO_LISTEN, false) ||
            intent.action == Intent.ACTION_ASSIST ||
            intent.action == Intent.ACTION_VOICE_COMMAND
        ) {
            autoListenTrigger.value = true
        }
        if (intent.getBooleanExtra(BootCompletedReceiver.EXTRA_RESUME_HEY_GAMMA, false)) {
            resumeHeyGammaTrigger.value = true
        }
        intent.getStringExtra("open_route")?.let {
            deepRouteTrigger.value = it
        }
    }
}

@Composable
private fun BudsAiRootScaffold(
    viewModel: BudsAiViewModel,
    aiStudioViewModel: BudsAiAiStudioViewModel,
    autoListenNow: Boolean,
    onAutoListenConsumed: () -> Unit,
    resumeHeyGammaNow: Boolean,
    onResumeHeyGammaConsumed: () -> Unit,
    deepRoute: String?,
    onDeepRouteConsumed: () -> Unit,
    pendingVoiceCommand: String?,
    onPendingVoiceCommandConsumed: () -> Unit
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: "dashboard"

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val assistantState by viewModel.assistantState.collectAsStateWithLifecycle()
    val speechState by viewModel.speechState.collectAsStateWithLifecycle()
    val wakeWordState by viewModel.wakeWordState.collectAsStateWithLifecycle()
    val micServiceState by viewModel.micServiceState.collectAsStateWithLifecycle()
    val bluetoothState by viewModel.bluetoothState.collectAsStateWithLifecycle()
    val earbudsBluetoothState by viewModel.earbudsBluetoothState.collectAsStateWithLifecycle()
    val devicePowerState by viewModel.devicePowerState.collectAsStateWithLifecycle()
    val shizukuState by viewModel.shizukuState.collectAsStateWithLifecycle()
    val shizukuPowerState by viewModel.shizukuPowerState.collectAsStateWithLifecycle()
    val shizukuAutoUnlockReport by viewModel.shizukuAutoUnlockReport.collectAsStateWithLifecycle()
    val pendingConfirmation by viewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val missingFileQuery by viewModel.missingFileQueryForSafWizard.collectAsStateWithLifecycle()
    val indexedLocalFilesCount by viewModel.indexedLocalFilesCount.collectAsStateWithLifecycle()
    val indexedAppsCount by viewModel.indexedAppsCount.collectAsStateWithLifecycle()
    val accessibilityAgentState by viewModel.accessibilityAgentState.collectAsStateWithLifecycle()
    val lastResponseLatencyMs by viewModel.lastResponseLatencyMs.collectAsStateWithLifecycle()
    val isNewPipeInstalled by viewModel.isNewPipeInstalled.collectAsStateWithLifecycle()
    val assistantIntegrationState by viewModel.assistantIntegrationState.collectAsStateWithLifecycle()
    val ttsState by viewModel.ttsState.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val recentCommands by viewModel.recentCommands.collectAsStateWithLifecycle()
    val pdfUiState by viewModel.pdfUiState.collectAsStateWithLifecycle()
    val pdfByName by viewModel.pdfDocumentsByName.collectAsStateWithLifecycle()
    val pdfByDate by viewModel.pdfDocumentsByDate.collectAsStateWithLifecycle()
    val recentPdfs by viewModel.recentPdfDocuments.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val favoriteApps by viewModel.favoriteApps.collectAsStateWithLifecycle()
    val liveNotifications by viewModel.liveNotifications.collectAsStateWithLifecycle()
    val notificationTtsQueue by viewModel.notificationTtsQueue.collectAsStateWithLifecycle()
    val notificationTtsState by viewModel.notificationTtsState.collectAsStateWithLifecycle()
    val storedNotifications by viewModel.storedNotifications.collectAsStateWithLifecycle()
    val listenerConnected by viewModel.notificationListenerConnected.collectAsStateWithLifecycle()
    val customAliases by viewModel.customAliases.collectAsStateWithLifecycle()
    val navEvent by viewModel.navigationEvent.collectAsStateWithLifecycle()
    val headlessState by viewModel.headlessState.collectAsStateWithLifecycle()
    val workingMemoryState by viewModel.workingMemoryState.collectAsStateWithLifecycle()
    val macroRecorderState by viewModel.macroRecorderState.collectAsStateWithLifecycle()
    val voiceShortcuts by viewModel.voiceShortcuts.collectAsStateWithLifecycle()
    val recordedMacros by viewModel.recordedMacros.collectAsStateWithLifecycle()
    val smartRoutines by viewModel.smartRoutines.collectAsStateWithLifecycle()
    val quickNotes by viewModel.quickNotes.collectAsStateWithLifecycle()

    val aiSearchState by aiStudioViewModel.searchUiState.collectAsStateWithLifecycle()
    val aiSearchAttachment by aiStudioViewModel.searchAttachment.collectAsStateWithLifecycle()
    val aiCustomNotes by aiStudioViewModel.customNotes.collectAsStateWithLifecycle()
    val aiLoadedDoc by aiStudioViewModel.loadedDocument.collectAsStateWithLifecycle()
    val aiDocAnalysisState by aiStudioViewModel.docAnalysisUiState.collectAsStateWithLifecycle()
    val aiDocQaState by aiStudioViewModel.docQaUiState.collectAsStateWithLifecycle()
    val aiQaHistory by aiStudioViewModel.qaHistory.collectAsStateWithLifecycle()

    var selectedHubTab by rememberSaveable { mutableStateOf(HubTab.APPS) }
    var selectedSettingsTab by rememberSaveable { mutableStateOf(SettingsTab.SETTINGS) }
    var selectedAiTab by rememberSaveable { mutableStateOf(AiStudioTab.SMART_SEARCH) }
    var pendingMicAction by rememberSaveable { mutableStateOf<MicrophonePermissionAction?>(null) }
    var showMicRationaleDialog by rememberSaveable { mutableStateOf(false) }
    var micPermanentlyDenied by rememberSaveable { mutableStateOf(false) }
    var hasAskedMicPermission by rememberSaveable { mutableStateOf(false) }
    var pickedShortcutFileName by rememberSaveable { mutableStateOf<String?>(null) }
    var pickedShortcutFileUri by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(settings.excludeFromRecents) {
        runCatching {
            val am = context.getSystemService(ActivityManager::class.java)
            am?.appTasks?.firstOrNull()?.setExcludeFromRecents(settings.excludeFromRecents)
        }
    }

    // Refresh permissions & Bluetooth whenever user returns from Android Settings
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemStates()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshSystemStates()
    }

    val assistantRoleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshSystemStates()
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasAskedMicPermission = true
        viewModel.refreshSystemStates()
        val granted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            viewModel.permissionManager.inspect().recordAudioGranted
        val actionToRun = pendingMicAction
        pendingMicAction = null
        if (granted) {
            when (actionToRun) {
                MicrophonePermissionAction.START_VOICE_COMMAND -> viewModel.startListening()
                MicrophonePermissionAction.ENABLE_HEY_GAMMA_WAKE_WORD -> viewModel.setWakeWordEnabled(true)
                MicrophonePermissionAction.GRANT_ONLY, null -> Unit
            }
        }
    }

    fun requestMicrophoneWithRationale(action: MicrophonePermissionAction) {
        val snapshot = viewModel.permissionManager.inspect()
        val activity = context as? Activity
        val shouldShowSystemRationale = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.RECORD_AUDIO
        )
        when (
            PermissionManager.evaluateMicrophonePermissionFlow(
                recordAudioGranted = snapshot.recordAudioGranted,
                hasAskedPreviously = hasAskedMicPermission,
                shouldShowSystemRationale = shouldShowSystemRationale
            )
        ) {
            MicrophoneRationaleDecision.PROCEED_DIRECTLY -> {
                when (action) {
                    MicrophonePermissionAction.START_VOICE_COMMAND -> viewModel.toggleListening()
                    MicrophonePermissionAction.ENABLE_HEY_GAMMA_WAKE_WORD -> viewModel.setWakeWordEnabled(true)
                    MicrophonePermissionAction.GRANT_ONLY -> viewModel.refreshSystemStates()
                }
            }
            MicrophoneRationaleDecision.SHOW_RATIONALE_BEFORE_REQUEST -> {
                pendingMicAction = action
                micPermanentlyDenied = false
                showMicRationaleDialog = true
            }
            MicrophoneRationaleDecision.SHOW_PERMANENTLY_DENIED_SETTINGS -> {
                pendingMicAction = action
                micPermanentlyDenied = true
                showMicRationaleDialog = true
            }
        }
    }

    val pdfFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.importPdfFolder(uri)
        }
    }

    val studyFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.grantStudyFolderUri(uri)
        }
    }

    val singlePdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importSinglePdf(uri)
        }
    }

    val aiSearchImagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            aiStudioViewModel.attachImageForSearch(uri)
        }
    }

    val aiSearchAudioPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            aiStudioViewModel.attachAudioForSearch(uri)
        }
    }

    val aiDocumentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            aiStudioViewModel.loadAndAnalyzeDocument(uri, settings.voiceLanguage)
        }
    }

    val shortcutFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val displayName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment ?: "Local File"
            pickedShortcutFileName = displayName
            pickedShortcutFileUri = uri.toString()
        }
    }

    fun navigateSmart(target: String) {
        when (target) {
            "ai_search" -> {
                selectedAiTab = AiStudioTab.SMART_SEARCH
                navController.navigate("ai_studio") { launchSingleTop = true }
            }
            "ai_docs" -> {
                selectedAiTab = AiStudioTab.ANALYZE_DOCS
                navController.navigate("ai_studio") { launchSingleTop = true }
            }
            "permissions" -> {
                selectedSettingsTab = SettingsTab.PERMISSIONS
                navController.navigate("settings") { launchSingleTop = true }
            }
            "privacy" -> {
                selectedSettingsTab = SettingsTab.PRIVACY
                navController.navigate("settings") { launchSingleTop = true }
            }
            "apps" -> {
                selectedHubTab = HubTab.APPS
                navController.navigate("hub") { launchSingleTop = true }
            }
            "hub_messages" -> {
                selectedHubTab = HubTab.MESSAGES
                navController.navigate("hub") { launchSingleTop = true }
            }
            "hub_keyboard", "keyboard" -> {
                selectedHubTab = HubTab.KEYBOARD
                navController.navigate("hub") { launchSingleTop = true }
            }
            else -> {
                navController.navigate(target) {
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }
    }

    LaunchedEffect(navEvent) {
        navEvent?.let {
            navigateSmart(it)
            viewModel.consumeNavigationEvent()
        }
    }

    LaunchedEffect(deepRoute) {
        deepRoute?.let {
            navigateSmart(it)
            onDeepRouteConsumed()
        }
    }

    LaunchedEffect(autoListenNow) {
        if (autoListenNow) {
            onAutoListenConsumed()
            if (viewModel.permissionManager.inspect().recordAudioGranted) {
                viewModel.startListening()
            } else {
                requestMicrophoneWithRationale(MicrophonePermissionAction.START_VOICE_COMMAND)
            }
        }
    }

    LaunchedEffect(resumeHeyGammaNow) {
        if (resumeHeyGammaNow) {
            onResumeHeyGammaConsumed()
            if (viewModel.permissionManager.inspect().recordAudioGranted) {
                viewModel.resumeWakeListening()
            } else {
                requestMicrophoneWithRationale(MicrophonePermissionAction.ENABLE_HEY_GAMMA_WAKE_WORD)
            }
        }
    }

    LaunchedEffect(pendingVoiceCommand) {
        val cmd = pendingVoiceCommand
        if (!cmd.isNullOrBlank()) {
            onPendingVoiceCommandConsumed()
            viewModel.handleTypedCommand(cmd)
        }
    }

    if (showMicRationaleDialog) {
        val activeAction = pendingMicAction ?: MicrophonePermissionAction.GRANT_ONLY
        MicrophonePermissionRationaleDialog(
            action = activeAction,
            permanentlyDenied = micPermanentlyDenied,
            onConfirmAllow = {
                showMicRationaleDialog = false
                micPermissionLauncher.launch(
                    viewModel.permissionManager.runtimePermissionsForFeature("voice")
                )
            },
            onOpenAppSettings = {
                showMicRationaleDialog = false
                pendingMicAction = null
                runCatching { context.startActivity(viewModel.permissionManager.createAppSettingsIntent()) }
            },
            onDismiss = {
                showMicRationaleDialog = false
                pendingMicAction = null
            }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 680.dp

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        TopDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateSmart(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label, maxLines = 1) },
                                modifier = Modifier.testTag("nav_${dest.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        TopDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateSmart(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) }
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .statusBarsPadding(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = "dashboard",
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 760.dp)
                    ) {
                        composable("dashboard") {
                            DashboardScreen(
                                assistantState = assistantState,
                                speechState = speechState,
                                wakeWordState = wakeWordState,
                                bluetoothState = bluetoothState,
                                earbudsBluetoothState = earbudsBluetoothState,
                                ttsState = ttsState,
                                settings = settings,
                                permissions = permissions,
                                recentCommands = recentCommands,
                                onToggleMic = {
                                    requestMicrophoneWithRationale(MicrophonePermissionAction.START_VOICE_COMMAND)
                                },
                                onStopAllListening = { viewModel.stopAllListening() },
                                onStopSpeaking = { viewModel.stopSpeaking() },
                                onSubmitTextCommand = { viewModel.handleTypedCommand(it) },
                                onSelectLanguage = { viewModel.setVoiceLanguage(it) },
                                onConfirmDialog = { viewModel.confirmPendingDialog() },
                                onCancelDialog = { viewModel.cancelPendingDialog() },
                                onRefreshStatus = { viewModel.refreshSystemStates() },
                                onToggleEarbudsScan = {
                                    if (!earbudsBluetoothState.hasScanPermission || !earbudsBluetoothState.hasConnectPermission) {
                                        val btPerms = viewModel.permissionManager.runtimePermissionsForFeature("bluetooth")
                                        if (btPerms.isNotEmpty()) {
                                            runtimePermLauncher.launch(btPerms)
                                        }
                                    } else {
                                        viewModel.toggleEarbudsDiscovery()
                                    }
                                },
                                onPairEarbud = { address -> viewModel.pairEarbudDevice(address) },
                                onOpenBluetoothSettings = {
                                    runCatching { context.startActivity(viewModel.createBluetoothSettingsIntent()) }
                                },
                                onNavigateTo = { navigateSmart(it) },
                                pendingConfirmation = pendingConfirmation,
                                missingFileQuery = missingFileQuery,
                                indexedLocalFilesCount = indexedLocalFilesCount,
                                onApprovePendingAction = { viewModel.approvePendingConfirmation() },
                                onNextPendingAction = { viewModel.nextPendingConfirmation() },
                                onCancelPendingAction = { viewModel.cancelPendingConfirmation(timedOut = false) },
                                onGrantStudyFolder = { studyFolderPicker.launch(null) },
                                onReindexLocalFiles = { viewModel.reindexLocalFiles(silent = false) },
                                onDismissMissingFileBanner = { viewModel.dismissMissingFileBanner() },
                                headlessState = headlessState,
                                shortcutsCount = voiceShortcuts.size,
                                routinesCount = smartRoutines.size,
                                onSelectActivationMode = { viewModel.setActivationMode(it) },
                                onInstantStopOmniAgent = { viewModel.instantStopOmniAgent() },
                                onTriggerHeadlessCapture = { viewModel.triggerHeadlessOnDemandNow() }
                            )
                        }

                        composable("shortcuts") {
                            ShortcutsScreen(
                                shortcuts = voiceShortcuts,
                                installedApps = installedApps,
                                recordedMacros = recordedMacros,
                                smartRoutines = smartRoutines,
                                isTeachingShortcut = headlessState.isTeachingShortcut,
                                pickedShortcutFileName = pickedShortcutFileName,
                                pickedShortcutFileUri = pickedShortcutFileUri,
                                onClearPickedFile = {
                                    pickedShortcutFileName = null
                                    pickedShortcutFileUri = null
                                },
                                onPickLocalFileForShortcut = { shortcutFilePicker.launch(arrayOf("*/*")) },
                                onStartSpeakToTeach = { cb -> viewModel.startTeachShortcutListening(cb) },
                                onSaveShortcut = { viewModel.saveVoiceShortcut(it) },
                                onDeleteShortcut = { viewModel.deleteVoiceShortcut(it) },
                                onExportJson = { viewModel.exportShortcutsJson() },
                                onImportJson = { json, cb -> viewModel.importShortcutsJson(json, cb) },
                                onBack = { navController.popBackStack() }
                            )
                        }

                        composable("automation_hub") {
                            AutomationHubScreen(
                                settings = settings,
                                macroRecorderState = macroRecorderState,
                                recordedMacros = recordedMacros,
                                smartRoutines = smartRoutines,
                                quickNotes = quickNotes,
                                workingMemory = workingMemoryState,
                                isAccessibilityConnected = accessibilityAgentState.isConnected,
                                onStartMacroRecording = { viewModel.startMacroRecording(it) },
                                onStopAndSaveMacro = { viewModel.stopAndSaveMacro(it) },
                                onCancelMacroRecording = { viewModel.cancelMacroRecording() },
                                onReplayMacro = { viewModel.replayMacro(it) },
                                onDeleteMacro = { viewModel.deleteMacro(it) },
                                onRunRoutine = { viewModel.runSmartRoutine(it) },
                                onToggleRoutine = { id, en -> viewModel.toggleSmartRoutine(id, en) },
                                onSaveCustomRoutine = { viewModel.saveSmartRoutine(it) },
                                onDeleteCustomRoutine = { viewModel.deleteCustomRoutine(it) },
                                onAddQuickNote = { t, b -> viewModel.addQuickNote(t, b) },
                                onDeleteQuickNote = { viewModel.deleteQuickNote(it) },
                                onCopyOtp = { viewModel.copyWorkingMemoryOtp() },
                                onFollowUpSecondsChange = { viewModel.setFollowUpWindowSeconds(it) },
                                onToggleHybridAiBrain = { viewModel.setHybridAiBrainEnabled(it) },
                                onSaveHybridApiKey = { viewModel.setHybridAiUserApiKey(it) },
                                onOpenAccessibilitySettings = { viewModel.openAccessibilitySettings() },
                                onBack = { navController.popBackStack() }
                            )
                        }

                        composable("ai_studio") {
                            AiStudioScreen(
                                selectedTab = selectedAiTab,
                                onSelectTab = { selectedAiTab = it },
                                onNavigateBack = { navController.popBackStack() },
                                searchUiState = aiSearchState,
                                searchAttachment = aiSearchAttachment,
                                customNotes = aiCustomNotes,
                                corpusCount = installedApps.size + pdfByName.size + storedNotifications.size +
                                    recentCommands.size + customAliases.size + aiCustomNotes.size,
                                onRunSmartSearch = { query ->
                                    aiStudioViewModel.runSmartSearch(
                                        query = query,
                                        installedApps = installedApps,
                                        pdfDocuments = pdfByName,
                                        recentCommands = recentCommands,
                                        recentNotifications = storedNotifications,
                                        customAliases = customAliases
                                    )
                                },
                                onPickSearchImage = {
                                    aiSearchImagePicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onPickSearchAudio = {
                                    aiSearchAudioPicker.launch(arrayOf("audio/*"))
                                },
                                onClearSearchAttachment = { aiStudioViewModel.clearSearchAttachment() },
                                onAddCustomNote = { title, body -> aiStudioViewModel.addCustomNote(title, body) },
                                onRemoveCustomNote = { id -> aiStudioViewModel.removeCustomNote(id) },
                                onActOnSearchMatch = { match ->
                                    when (match.category.uppercase()) {
                                        "APP" -> {
                                            val matchedApp = installedApps.firstOrNull {
                                                it.packageName == match.actionTarget ||
                                                    it.label.equals(match.title, ignoreCase = true)
                                            }
                                            if (matchedApp != null) {
                                                viewModel.launchInstalledApp(matchedApp)
                                            } else {
                                                viewModel.handleTypedCommand("Open ${match.title}")
                                            }
                                        }
                                        "DOCUMENT" -> {
                                            val matchedPdf = pdfByName.firstOrNull {
                                                it.uriString == match.actionTarget ||
                                                    it.fileName.equals(match.title, ignoreCase = true)
                                            }
                                            if (matchedPdf != null) {
                                                viewModel.openPdfDocument(matchedPdf)
                                                navigateSmart("pdf")
                                            }
                                        }
                                        "COMMAND", "ALIAS" -> {
                                            val cmdText = match.actionTarget.ifBlank { match.title }
                                            viewModel.handleTypedCommand(cmdText)
                                        }
                                        else -> {
                                            val speakText = match.actionTarget.ifBlank {
                                                "${match.title}: ${match.matchReason}"
                                            }
                                            aiStudioViewModel.speakThroughEarbuds(speakText, settings.voiceLanguage)
                                        }
                                    }
                                },
                                loadedDocument = aiLoadedDoc,
                                docAnalysisUiState = aiDocAnalysisState,
                                docQaUiState = aiDocQaState,
                                qaHistory = aiQaHistory,
                                onPickDocument = {
                                    aiDocumentPicker.launch(OfficeDocumentExtractor.SUPPORTED_DOCUMENT_MIME_TYPES)
                                },
                                onRetryDocAnalysis = {
                                    aiStudioViewModel.retryDocumentAnalysis(settings.voiceLanguage)
                                },
                                onClearDocument = { aiStudioViewModel.clearLoadedDocument() },
                                onAskDocQuestion = { question -> aiStudioViewModel.askDocumentQuestion(question) },
                                onSpeakAloud = { text ->
                                    aiStudioViewModel.speakThroughEarbuds(text, settings.voiceLanguage)
                                }
                            )
                        }

                        composable("bluetooth") {
                            BluetoothScreen(
                                earbudsState = earbudsBluetoothState,
                                audioState = bluetoothState,
                                onNavigateBack = { navController.popBackStack() },
                                onRefresh = { viewModel.refreshSystemStates() },
                                onToggleDiscovery = {
                                    if (!earbudsBluetoothState.hasScanPermission || !earbudsBluetoothState.hasConnectPermission) {
                                        val btPerms = viewModel.permissionManager.runtimePermissionsForFeature("bluetooth")
                                        if (btPerms.isNotEmpty()) runtimePermLauncher.launch(btPerms)
                                    } else {
                                        viewModel.toggleEarbudsDiscovery()
                                    }
                                },
                                onRequestPermissions = {
                                    val btPerms = viewModel.permissionManager.runtimePermissionsForFeature("bluetooth")
                                    if (btPerms.isNotEmpty()) runtimePermLauncher.launch(btPerms)
                                },
                                onPairDevice = { address -> viewModel.pairEarbudDevice(address) },
                                onOpenBluetoothSettings = {
                                    runCatching { context.startActivity(viewModel.createBluetoothSettingsIntent()) }
                                }
                            )
                        }

                        composable("wake_word") {
                            WakeWordControlScreen(
                                wakeSettings = settings.wakeWord,
                                selectedLanguage = settings.voiceLanguage,
                                wakeState = wakeWordState,
                                micServiceState = micServiceState,
                                permissions = permissions,
                                bluetoothState = bluetoothState,
                                powerState = devicePowerState,
                                shizukuState = shizukuState,
                                assistantIntegrationState = assistantIntegrationState,
                                onNavigateBack = { navController.popBackStack() },
                                onToggleEnabled = { enabled ->
                                    if (enabled && !permissions.recordAudioGranted) {
                                        requestMicrophoneWithRationale(MicrophonePermissionAction.ENABLE_HEY_GAMMA_WAKE_WORD)
                                    } else {
                                        viewModel.setWakeWordEnabled(enabled)
                                    }
                                },
                                onPauseListening = { viewModel.pauseWakeListening() },
                                onResumeListening = { viewModel.resumeWakeListening() },
                                onStopListeningNow = { viewModel.stopAllListening() },
                                onSaveWakePhrase = { phrase -> viewModel.setWakePhrase(phrase) },
                                onToggleBareGamma = { enabled -> viewModel.setAllowBareGamma(enabled) },
                                onSensitivityChange = { value -> viewModel.setWakeWordSensitivity(value) },
                                onSelectVadSampleRate = { hz -> viewModel.setVadSampleRateHz(hz) },
                                onSelectMicSource = { source -> viewModel.setMicSourcePreference(source) },
                                onToggleAutoEnableOnBtConnect = { enabled -> viewModel.setAutoEnableOnBluetoothConnect(enabled) },
                                onToggleVoiceConfirmation = { enabled -> viewModel.setWakeVoiceConfirmation(enabled) },
                                onToggleSoundChime = { enabled -> viewModel.setWakeSoundChime(enabled) },
                                onToggleVibration = { enabled -> viewModel.setWakeVibrationEnabled(enabled) },
                                onSelectLanguage = { mode -> viewModel.setVoiceLanguage(mode) },
                                onToggleListeningIndicator = { enabled -> viewModel.setWakeListeningIndicator(enabled) },
                                onToggleBatterySaving = { enabled -> viewModel.setWakeBatterySaving(enabled) },
                                onToggleAllowNetworkFallback = { enabled -> viewModel.setAllowNetworkSpeechFallback(enabled) },
                                onToggleSaveVoiceHistory = { enabled -> viewModel.setSaveVoiceHistory(enabled) },
                                onSetDefaultAssistant = {
                                    val roleIntent = viewModel.createDefaultAssistantRoleIntent()
                                    runCatching { assistantRoleLauncher.launch(roleIntent) }
                                        .onFailure {
                                            runCatching { context.startActivity(viewModel.permissionManager.createAssistantSettingsIntent()) }
                                        }
                                },
                                onLaunchAssistantOverlay = { viewModel.launchSystemAssistantOverlay() },
                                onAllowUnrestrictedBattery = {
                                    runCatching { context.startActivity(viewModel.createUnrestrictedBatteryIntent()) }
                                },
                                onToggleAutoStartOnBoot = { enabled -> viewModel.setAutoStartOnBootEnabled(enabled) },
                                onAuthorizeShizuku = { viewModel.requestShizukuPermission() },
                                onOpenShizukuApp = {
                                    runCatching { context.startActivity(viewModel.createOpenShizukuIntent()) }
                                },
                                onApplyShizukuBackgroundRelief = { viewModel.applyShizukuBackgroundRelief() },
                                onRunShizukuAutoUnlock = { viewModel.runShizukuAutoPermissionUnlock() },
                                onToggleShizukuAppClose = { enabled -> viewModel.setShizukuAppCloseEnabled(enabled) },
                                onToggleShizukuDirectCall = { enabled -> viewModel.setShizukuDirectCallEnabled(enabled) },
                                onRequestMicPermission = {
                                    requestMicrophoneWithRationale(MicrophonePermissionAction.ENABLE_HEY_GAMMA_WAKE_WORD)
                                },
                                onOpenAppSettings = {
                                    runCatching { context.startActivity(viewModel.permissionManager.createAppSettingsIntent()) }
                                },
                                userSettings = settings,
                                shizukuPowerState = shizukuPowerState,
                                isNewPipeInstalled = isNewPipeInstalled,
                                onUnblockAllViaShizukuPower = { viewModel.unblockAllViaShizukuPowerMode() },
                                onSelectPreferredVideoPlayer = { viewModel.setPreferredVideoPlayer(it) },
                                onToggleKeepNewPipeAlive = { viewModel.setKeepNewPipeAlive(it) },
                                onToggleShizukuFullPdfStorage = { viewModel.setShizukuFullPdfStorage(it) },
                                onToggleShizukuAutoAllowNotifListener = { viewModel.setShizukuAutoAllowNotificationListener(it) },
                                onToggleWakeScreenOfficialYouTube = { viewModel.setWakeScreenForOfficialYouTube(it) },
                                speechState = speechState,
                                accessibilityAgentState = accessibilityAgentState,
                                indexedAppsCount = indexedAppsCount,
                                indexedFilesCount = indexedLocalFilesCount,
                                lastResponseLatencyMs = lastResponseLatencyMs,
                                onToggleSoftVoiceBoost = { viewModel.setSoftVoiceBoostEnabled(it) },
                                onSelectSoftVoicePreset = { viewModel.setSoftVoicePreset(it) },
                                onSoftVoiceGainChange = { viewModel.setSoftVoiceGain(it) },
                                onSelectMicAudioSource = { viewModel.setMicAudioSource(it) },
                                onOpenAccessibilitySettings = { viewModel.openAccessibilitySettings() },
                                onRefreshAppIndex = { viewModel.refreshInstalledApps(); viewModel.reindexLocalFiles(silent = false) },
                                onToggleQuickExecuteSafeControls = { viewModel.setQuickExecuteSafeControls(it) }
                            )
                        }

                        composable("controls") {
                            FeatureControlScreen(
                                settings = settings,
                                activeMediaInfo = assistantState.activeMediaInfo,
                                onToggleFeature = { key, enabled -> viewModel.updateFeatureToggle(key, enabled) },
                                onMediaAction = { cmd -> viewModel.handleTypedCommand(cmd) },
                                onNavigateTo = { navigateSmart(it) }
                            )
                        }

                        composable("pdf") {
                            PdfReaderScreen(
                                uiState = pdfUiState,
                                docsByName = pdfByName,
                                docsByDate = pdfByDate,
                                recentDocs = recentPdfs,
                                speechSpeed = settings.speechSpeed,
                                onPickFolder = { pdfFolderPicker.launch(null) },
                                onPickSinglePdf = { singlePdfPicker.launch(arrayOf("application/pdf")) },
                                onSpeakFileList = { viewModel.speakPdfFileList() },
                                onSearchChange = { viewModel.setPdfSearchQuery(it) },
                                onSortChange = { viewModel.setPdfSortOrder(it) },
                                onOpenPdf = { doc -> viewModel.openPdfDocument(doc) },
                                onClosePdf = { viewModel.closeActivePdf() },
                                onPrevPage = {
                                    pdfUiState.activePage?.let { p ->
                                        if (p.pageIndex > 0) {
                                            viewModel.loadPdfPageByIndex(p.uriString, p.fileName, p.pageIndex - 1)
                                        }
                                    }
                                },
                                onNextPage = {
                                    pdfUiState.activePage?.let { p ->
                                        if (p.pageIndex + 1 < p.totalPages) {
                                            viewModel.loadPdfPageByIndex(p.uriString, p.fileName, p.pageIndex + 1)
                                        }
                                    }
                                },
                                onReadAloud = { viewModel.startPdfReadingCurrentPage() },
                                onPauseReading = { viewModel.pausePdfReading() },
                                onStopReading = { viewModel.stopPdfReading() },
                                onSpeedChange = { viewModel.setSpeechSpeed(it) }
                            )
                        }

                        composable("hub") {
                            ToolsHubScreen(
                                selectedTab = selectedHubTab,
                                onSelectTab = { selectedHubTab = it },
                                installedApps = installedApps,
                                favoriteApps = favoriteApps,
                                liveNotifications = liveNotifications,
                                storedNotifications = storedNotifications,
                                listenerConnected = listenerConnected,
                                permissions = permissions,
                                settings = settings,
                                onLaunchApp = { viewModel.launchInstalledApp(it) },
                                onToggleFavoriteApp = { viewModel.toggleFavoriteApp(it) },
                                onReadNotification = { s, a, t -> viewModel.readNotificationAloud(s, a, t) },
                                onSendDirectReply = { item, body -> viewModel.sendQuickReplyToNotification(item, body) },
                                onClearNotifications = { viewModel.clearNotificationHistory() },
                                onOpenNotificationSettings = {
                                    runCatching { context.startActivity(viewModel.permissionManager.createNotificationAccessIntent()) }
                                },
                                onOpenKeyboardSettings = {
                                    runCatching { context.startActivity(viewModel.permissionManager.createInputMethodSettingsIntent()) }
                                },
                                onShowKeyboardPicker = { viewModel.permissionManager.showKeyboardPicker() },
                                ttsQueue = notificationTtsQueue,
                                onSpeakTtsQueue = { viewModel.speakPreparedNotificationQueue() },
                                onClearTtsQueue = { viewModel.clearNotificationTtsQueue() },
                                notificationTtsState = notificationTtsState,
                                onSkipNotificationSpeech = { viewModel.skipCurrentNotificationSpeech() },
                                onStopNotificationSpeech = { viewModel.stopNotificationSpeech() }
                            )
                        }

                        composable("settings") {
                            SettingsAndPermissionsScreen(
                                selectedTab = selectedSettingsTab,
                                onSelectTab = { selectedSettingsTab = it },
                                settings = settings,
                                permissions = permissions,
                                ttsState = ttsState,
                                customAliases = customAliases,
                                lastCrashReport = assistantState.lastCrashReport,
                                onThemeChange = { viewModel.setThemeMode(it) },
                                onLanguageChange = { viewModel.setVoiceLanguage(it) },
                                onSpeechSpeedChange = { viewModel.setSpeechSpeed(it) },
                                onVolumeChange = { viewModel.setAssistantVolume(it) },
                                onRequireConfirmationChange = { viewModel.setRequireConfirmation(it) },
                                onPreferBtMicChange = { viewModel.setPreferBluetoothMic(it) },
                                onAutoReadNotifChange = { viewModel.setAutoReadNotifications(it) },
                                onLowPowerMotionChange = { viewModel.setLowPowerMotion(it) },
                                onTestTts = { viewModel.testTtsVoice() },
                                onAddAlias = { a, t -> viewModel.addCustomAlias(a, t) },
                                onDeleteAlias = { viewModel.deleteCustomAlias(it) },
                                onRequestCorePermissions = {
                                    runtimePermLauncher.launch(
                                        viewModel.permissionManager.runtimePermissionsForFeature("all_core")
                                    )
                                },
                                onRequestMicPermission = {
                                    requestMicrophoneWithRationale(MicrophonePermissionAction.GRANT_ONLY)
                                },
                                onRequestNotificationsPermission = {
                                    val notifPerms = viewModel.permissionManager.runtimePermissionsForFeature("notifications")
                                    if (notifPerms.isNotEmpty() && !permissions.postNotificationsGranted) {
                                        runtimePermLauncher.launch(notifPerms)
                                    } else {
                                        runCatching {
                                            context.startActivity(viewModel.permissionManager.createAppNotificationSettingsIntent())
                                        }
                                    }
                                },
                                onRequestBluetoothPermission = {
                                    val perms = viewModel.permissionManager.runtimePermissionsForFeature("bluetooth")
                                    if (perms.isNotEmpty()) runtimePermLauncher.launch(perms)
                                },
                                onOpenNotificationSettings = {
                                    runCatching { context.startActivity(viewModel.permissionManager.createNotificationAccessIntent()) }
                                },
                                onOpenMediaAudioSettings = {
                                    runCatching { context.startActivity(viewModel.permissionManager.createSoundAndAudioSettingsIntent()) }
                                },
                                onRequestBatteryOptimizationExempt = {
                                    runCatching { context.startActivity(viewModel.createUnrestrictedBatteryIntent()) }
                                },
                                onOpenKeyboardSettings = {
                                    runCatching { context.startActivity(viewModel.permissionManager.createInputMethodSettingsIntent()) }
                                },
                                onOpenAssistantSettings = {
                                    val roleIntent = viewModel.createDefaultAssistantRoleIntent()
                                    runCatching { assistantRoleLauncher.launch(roleIntent) }
                                        .onFailure {
                                            runCatching { context.startActivity(viewModel.permissionManager.createAssistantSettingsIntent()) }
                                        }
                                },
                                onLaunchAssistantOverlay = { viewModel.launchSystemAssistantOverlay() },
                                shizukuState = shizukuState,
                                shizukuUnlockReport = shizukuAutoUnlockReport,
                                assistantState = assistantIntegrationState,
                                onAuthorizeShizuku = { viewModel.requestShizukuPermission() },
                                onOpenShizukuApp = {
                                    runCatching { context.startActivity(viewModel.createOpenShizukuIntent()) }
                                },
                                onRunShizukuAutoUnlock = { viewModel.runShizukuAutoPermissionUnlock() },
                                onOpenAppSettings = {
                                    runCatching { context.startActivity(viewModel.permissionManager.createAppSettingsIntent()) }
                                },
                                onTogglePrivacyMode = { viewModel.updateFeatureToggle("privacy", it) },
                                onClearAllData = { viewModel.clearAllLocalData() },
                                onDismissCrashReport = { viewModel.dismissCrashReport() },
                                indexedLocalFilesCount = indexedLocalFilesCount,
                                onAlwaysAskBeforeOpeningChange = { viewModel.setAlwaysAskBeforeOpening(it) },
                                onPreferredVideoPlayerChange = { viewModel.setPreferredVideoPlayer(it) },
                                onOpenPdfInBuiltInReaderChange = { viewModel.setOpenPdfInBuiltInReader(it) },
                                onGrantStudyFolder = { studyFolderPicker.launch(null) },
                                onReindexLocalFiles = { viewModel.reindexLocalFiles(silent = false) },
                                onToggleHeadlessDaemonArmed = { viewModel.setHeadlessDaemonArmed(it) },
                                onToggleExcludeFromRecents = { viewModel.setExcludeFromRecents(it) },
                                onToggleVolumeKeyTrigger = { viewModel.setVolumeKeyTriggerEnabled(it) },
                                onToggleShakeTrigger = { viewModel.setShakeTriggerEnabled(it) },
                                onToggleProximityWaveTrigger = { viewModel.setProximityWaveTriggerEnabled(it) },
                                onTogglePocketGuard = { viewModel.setPocketGuardEnabled(it) },
                                onToggleLowBatteryGuard = { viewModel.setLowBatteryGuardEnabled(it) },
                                onToggleFloatingHud = { viewModel.setFloatingHudEnabled(it) },
                                onToggleSmartVerify = { viewModel.setSmartVerifyEnabled(it) },
                                onToggleSkipVerifyForInstantMedia = { viewModel.setSkipVerifyForInstantMedia(it) },
                                onOpenOemAutoStartSettings = { viewModel.openOemAutoStartSettings() }
                            )
                        }
                    }
                }
            }
        }
    }
}
