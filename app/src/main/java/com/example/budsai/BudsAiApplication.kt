package com.example.budsai

import android.app.Application
import com.example.budsai.core.agent.HeadlessAgentRuntime
import com.example.budsai.core.audio.SmartAudioAndTtsEngine
import com.example.budsai.core.bluetooth.BluetoothAudioManager
import com.example.budsai.core.bluetooth.BluetoothManager
import com.example.budsai.core.command.DialogStateMachine
import com.example.budsai.core.command.NaturalLanguageCommandEngine
import com.example.budsai.core.command.WorkingContextMemory
import com.example.budsai.core.language.LanguageManager
import com.example.budsai.core.permissions.PermissionManager
import com.example.budsai.core.security.CrashGuard
import com.example.budsai.core.system.DevicePowerMonitor
import com.example.budsai.core.system.DeviceSettingsController
import com.example.budsai.core.system.ShizukuCommandRunner
import com.example.budsai.core.system.ShizukuSystemBridge
import com.example.budsai.data.database.BudsAiDatabase
import com.example.budsai.data.preferences.BudsAiPreferences
import com.example.budsai.data.repositories.BudsAiRepository
import com.example.budsai.features.applications.AppLauncherEngine
import com.example.budsai.features.applications.InstalledAppIndexer
import com.example.budsai.features.automation.MacroAndRoutineEngine
import com.example.budsai.features.files.LocalSmartFileIndexer
import com.example.budsai.features.media.MediaAndSearchEngine
import com.example.budsai.features.media.SmartPlaybackExecutor
import com.example.budsai.features.media.YouTubeSmartSearchEngine
import com.example.budsai.features.notifications.NotificationTtsEngine
import com.example.budsai.features.pdf.PdfSmartReaderEngine
import com.example.budsai.features.toolkit.DailyOsToolkit

class BudsAiApplication : Application() {

    lateinit var database: BudsAiDatabase
        private set
    lateinit var preferences: BudsAiPreferences
        private set
    lateinit var repository: BudsAiRepository
        private set
    lateinit var permissionManager: PermissionManager
        private set
    lateinit var bluetoothManager: BluetoothManager
        private set
    lateinit var bluetoothAudioManager: BluetoothAudioManager
        private set
    lateinit var audioTtsEngine: SmartAudioAndTtsEngine
        private set
    lateinit var notificationTtsEngine: NotificationTtsEngine
        private set
    lateinit var languageManager: LanguageManager
        private set
    lateinit var commandEngine: NaturalLanguageCommandEngine
        private set
    lateinit var dialogStateMachine: DialogStateMachine
        private set
    lateinit var workingContextMemory: WorkingContextMemory
        private set
    lateinit var dailyOsToolkit: DailyOsToolkit
        private set
    lateinit var macroAndRoutineEngine: MacroAndRoutineEngine
        private set
    lateinit var appLauncherEngine: AppLauncherEngine
        private set
    lateinit var installedAppIndexer: InstalledAppIndexer
        private set
    lateinit var mediaAndSearchEngine: MediaAndSearchEngine
        private set
    lateinit var pdfSmartReaderEngine: PdfSmartReaderEngine
        private set
    lateinit var devicePowerMonitor: DevicePowerMonitor
        private set
    lateinit var shizukuBridge: ShizukuSystemBridge
        private set
    lateinit var youTubeSmartSearchEngine: YouTubeSmartSearchEngine
        private set
    lateinit var localSmartFileIndexer: LocalSmartFileIndexer
        private set
    lateinit var shizukuCommandRunner: ShizukuCommandRunner
        private set
    lateinit var deviceSettingsController: DeviceSettingsController
        private set
    lateinit var smartPlaybackExecutor: SmartPlaybackExecutor
        private set
    lateinit var headlessRuntime: HeadlessAgentRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        CrashGuard.install(this)

        database = BudsAiDatabase.getInstance(this)
        preferences = BudsAiPreferences(this)
        repository = BudsAiRepository(database, preferences)
        permissionManager = PermissionManager(this)
        bluetoothManager = BluetoothManager(this)
        bluetoothAudioManager = BluetoothAudioManager(this)
        audioTtsEngine = SmartAudioAndTtsEngine(this, bluetoothAudioManager)
        notificationTtsEngine = NotificationTtsEngine(this)
        languageManager = LanguageManager(this)
        commandEngine = NaturalLanguageCommandEngine()
        dialogStateMachine = DialogStateMachine()
        workingContextMemory = WorkingContextMemory()
        dailyOsToolkit = DailyOsToolkit(this)
        macroAndRoutineEngine = MacroAndRoutineEngine()
        appLauncherEngine = AppLauncherEngine(this)
        installedAppIndexer = InstalledAppIndexer(this).also { it.startMonitoring() }
        mediaAndSearchEngine = MediaAndSearchEngine(this)
        pdfSmartReaderEngine = PdfSmartReaderEngine(this)
        devicePowerMonitor = DevicePowerMonitor(this)
        shizukuBridge = ShizukuSystemBridge(this)
        youTubeSmartSearchEngine = YouTubeSmartSearchEngine()
        localSmartFileIndexer = LocalSmartFileIndexer(this)
        shizukuCommandRunner = ShizukuCommandRunner(this)
        deviceSettingsController = DeviceSettingsController(this, shizukuCommandRunner)
        smartPlaybackExecutor = SmartPlaybackExecutor(
            context = this,
            bluetoothAudioManager = bluetoothAudioManager,
            shizukuCommandRunner = shizukuCommandRunner,
            appLauncherEngine = appLauncherEngine
        )
        headlessRuntime = HeadlessAgentRuntime(
            context = this,
            repository = repository,
            bluetoothAudioManager = bluetoothAudioManager,
            audioTtsEngine = audioTtsEngine,
            commandEngine = commandEngine,
            workingContextMemory = workingContextMemory,
            dailyOsToolkit = dailyOsToolkit,
            macroAndRoutineEngine = macroAndRoutineEngine,
            appLauncherEngine = appLauncherEngine,
            installedAppIndexer = installedAppIndexer,
            mediaAndSearchEngine = mediaAndSearchEngine,
            youTubeSmartSearchEngine = youTubeSmartSearchEngine,
            localSmartFileIndexer = localSmartFileIndexer,
            smartPlaybackExecutor = smartPlaybackExecutor,
            pdfSmartReaderEngine = pdfSmartReaderEngine,
            deviceSettingsController = deviceSettingsController,
            devicePowerMonitor = devicePowerMonitor,
            shizukuCommandRunner = shizukuCommandRunner,
            shizukuBridge = shizukuBridge,
            permissionManager = permissionManager
        )
    }

    override fun onTerminate() {
        super.onTerminate()
        headlessRuntime.shutdown()
        installedAppIndexer.stopMonitoring()
        smartPlaybackExecutor.stopLocalSongPlayback()
        bluetoothManager.stop()
        bluetoothAudioManager.stopMonitoring()
        devicePowerMonitor.stopMonitoring()
        shizukuBridge.stopMonitoring()
        shizukuCommandRunner.stopMonitoring()
        audioTtsEngine.shutdown()
        notificationTtsEngine.shutdown()
        languageManager.shutdown()
    }
}
