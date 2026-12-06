package org.opentreadecg.app.ui

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.opentreadecg.app.AppContainer
import org.opentreadecg.app.R
import org.opentreadecg.app.model.AppSettings
import org.opentreadecg.app.model.DeviceKind
import org.opentreadecg.app.model.LiveRecordingSnapshot
import org.opentreadecg.app.model.RecordingMode
import org.opentreadecg.app.model.ScannedDevice
import org.opentreadecg.app.model.SessionMetadata
import org.opentreadecg.app.service.RecordingForegroundService
import org.opentreadecg.app.ui.components.DeviceScanSheet
import org.opentreadecg.app.ui.components.InclineProfileDialog
import org.opentreadecg.app.ui.screens.AppLanguage
import org.opentreadecg.app.ui.screens.DisclaimerDialog
import org.opentreadecg.app.ui.screens.HistoryScreen
import org.opentreadecg.app.ui.screens.HomeActions
import org.opentreadecg.app.ui.screens.HomeScreen
import org.opentreadecg.app.ui.screens.RecordingActions
import org.opentreadecg.app.ui.screens.RecordingScreen
import org.opentreadecg.app.ui.screens.SettingsActions
import org.opentreadecg.app.ui.screens.SettingsScreen
import org.opentreadecg.app.ui.screens.SummaryActions
import org.opentreadecg.app.ui.screens.SummaryScreen
import org.opentreadecg.app.ui.theme.KeepScreenOnEffect
import org.opentreadecg.app.ui.theme.OpenTreadEcgTheme
import org.opentreadecg.app.ui.theme.RecordingTheme
import org.opentreadecg.app.ui.theme.SystemBarIconsEffect
import org.opentreadecg.core.ftms.InclineScaleProfile
import org.opentreadecg.core.workout.WorkoutState

private object Routes {
    const val RECORD = "record"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
    const val RECORDING = "recording"
    const val SUMMARY = "summary/{sessionId}"
    fun summary(sessionId: String) = "summary/$sessionId"
}

private enum class Tab(val route: String, @param:StringRes val label: Int, val icon: ImageVector) {
    RECORD(Routes.RECORD, R.string.tab_record, Icons.Rounded.FiberManualRecord),
    HISTORY(Routes.HISTORY, R.string.tab_history, Icons.Rounded.History),
    SETTINGS(Routes.SETTINGS, R.string.tab_settings, Icons.Rounded.Settings),
}

private const val START_TIMEOUT_MS = 8_000L

private fun AppContainer.updateSettings(transform: (AppSettings) -> AppSettings) {
    applicationScope.launch { settingsStore.update(transform) }
}

/** Replaces whatever is open above the start screen. */
private fun NavHostController.navigateFromRoot(route: String) = navigate(route) {
    popUpTo(Routes.RECORD)
    launchSingleTop = true
}

@Composable
fun OpenTreadEcgRoot(container: AppContainer) {
    val navController = rememberNavController()
    val route = navController.currentBackStackEntryAsState().value?.destination?.route
    SystemBarIconsEffect(darkBackground = isSystemInDarkTheme() || route == Routes.RECORDING)
    OpenTreadEcgTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // Null until the first read, so nothing flashes before the saved choices are known.
            val settings = container.settingsStore.settings.collectAsStateWithLifecycle(null).value ?: return@Surface
            Scaffold(
                bottomBar = { if (Tab.entries.any { it.route == route }) TabBar(route, navController) },
            ) { padding -> AppNavHost(container, settings, navController, padding) }
            SessionNavigationEffect(container, navController)
            if (!settings.disclaimerAccepted) {
                DisclaimerDialog(
                    confirm = stringResource(R.string.disclaimer_accept),
                    onConfirm = { container.updateSettings { it.copy(disclaimerAccepted = true) } },
                    onDismiss = {},
                )
            }
        }
    }
}

@Composable
private fun TabBar(route: String?, navController: NavHostController) {
    NavigationBar {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = route == tab.route,
                onClick = { if (route != tab.route) navController.navigateFromRoot(tab.route) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(stringResource(tab.label)) },
            )
        }
    }
}

/** The active and the last finished session. */
private fun sessionIds(live: LiveRecordingSnapshot): Pair<String?, String?> =
    live.activeSessionId to live.lastFinishedSession?.sessionId

/**
 * Follows the recording engine: an active session always shows the recording screen, also when the app is
 * reopened, and a finished one opens its summary.
 */
@Composable
private fun SessionNavigationEffect(container: AppContainer, navController: NavHostController) {
    val initial = remember(container) { sessionIds(container.recordingState.value) }
    val ids by remember(container) { container.recordingState.map(::sessionIds).distinctUntilChanged() }
        .collectAsStateWithLifecycle(initial)
    LaunchedEffect(ids) {
        val (activeId, finishedId) = ids
        val current = navController.currentDestination?.route
        when {
            activeId != null -> if (current != Routes.RECORDING) navController.navigateFromRoot(Routes.RECORDING)
            finishedId != null -> {
                navController.navigateFromRoot(Routes.summary(finishedId))
                container.recordingActor.dismissFinished()
            }
            // Saving failed, or the process was restarted. The start screen shows any warning.
            current == Routes.RECORDING -> {
                navController.popBackStack(Routes.RECORD, inclusive = false)
                container.recordingActor.dismissFinished()
            }
        }
    }
}

@Composable
private fun AppNavHost(
    container: AppContainer,
    settings: AppSettings,
    navController: NavHostController,
    padding: PaddingValues,
) {
    val context = LocalContext.current
    val history by container.sessionRepository.history.collectAsStateWithLifecycle()
    NavHost(
        navController,
        startDestination = Routes.RECORD,
        enterTransition = { fadeIn(tween(180)) },
        exitTransition = { fadeOut(tween(120)) },
    ) {
        composable(Routes.RECORD) { HomeRoute(container, settings, history, padding) }
        composable(Routes.HISTORY) {
            HistoryScreen(
                sessions = history,
                onOpen = { navController.navigate(Routes.summary(it.sessionId)) { launchSingleTop = true } },
                onShare = { context.shareFiles(container, it.sessionId) },
                contentPadding = padding,
            )
        }
        composable(Routes.SETTINGS) { SettingsRoute(container, settings, padding) }
        composable(Routes.RECORDING) { RecordingRoute(container, settings) }
        composable(Routes.SUMMARY) { entry ->
            val sessionId = entry.arguments?.getString("sessionId").orEmpty()
            SummaryRoute(container, settings, history.find { it.sessionId == sessionId }, sessionId, navController)
        }
    }
}

/** The last recorded mode, or else the one that fits the paired devices. */
private fun defaultMode(settings: AppSettings, history: List<SessionMetadata>): RecordingMode =
    history.firstOrNull()?.mode ?: when {
        settings.ftmsAddress == null -> RecordingMode.H10_ONLY
        settings.h10DeviceId == null -> RecordingMode.TREADMILL_ONLY
        else -> RecordingMode.H10_AND_TREADMILL
    }

@Composable
private fun HomeRoute(
    container: AppContainer,
    settings: AppSettings,
    history: List<SessionMetadata>,
    padding: PaddingValues,
) {
    val context = LocalContext.current
    val live by container.recordingState.collectAsStateWithLifecycle()
    val bluetooth = rememberBluetoothAccess()
    var chosenMode by rememberSaveable { mutableStateOf<RecordingMode?>(null) }
    var scanning by rememberSaveable { mutableStateOf<DeviceKind?>(null) }
    var editingIncline by rememberSaveable { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    val mode = chosenMode ?: defaultMode(settings, history)
    val ready = bluetooth.status == BluetoothStatus.READY

    // A connected sensor stops advertising, so it is released while its scan sheet is open.
    SensorPreviewEffect(
        container = container,
        h10Id = settings.h10DeviceId.takeIf { ready && mode.usesH10 && scanning != DeviceKind.POLAR_H10 },
        treadmill = settings.ftmsAddress.takeIf { ready && mode.usesTreadmill && scanning != DeviceKind.FTMS_TREADMILL },
        profile = settings.inclineProfileFor(settings.ftmsAddress),
    )
    LaunchedEffect(starting, live.warningKey) {
        if (!starting) return@LaunchedEffect
        if (live.warningKey == null) delay(START_TIMEOUT_MS)
        starting = false
    }

    fun setIncline(profile: InclineScaleProfile) {
        val address = settings.ftmsAddress ?: return
        container.applicationScope.launch { container.settingsStore.setInclineProfile(address, profile) }
    }

    HomeScreen(
        mode = mode,
        settings = settings,
        live = live,
        bluetooth = bluetooth.status,
        starting = starting,
        actions = HomeActions(
            selectMode = { if (!starting) chosenMode = it },
            scan = { scanning = it },
            editIncline = { editingIncline = true },
            applyIncline = ::setIncline,
            resolveBluetooth = bluetooth.resolve,
            dismissWarning = { container.recordingActor.warn(null) },
            start = {
                chosenMode = mode
                container.recordingActor.warn(null)
                container.reserveSensorsForRecording()
                val launched = RecordingForegroundService.start(context, mode)
                if (!launched) container.releaseSensorsFromRecording()
                starting = launched
            },
        ),
        contentPadding = padding,
    )
    scanning?.takeIf { ready }?.let { kind ->
        DeviceScanSheet(
            kind = kind,
            scan = {
                when (kind) {
                    DeviceKind.POLAR_H10 -> container.polarController.scanDevices()
                    DeviceKind.FTMS_TREADMILL -> container.ftmsController.scanTreadmills()
                }
            },
            onSelect = { device, profile ->
                scanning = null
                container.updateSettings { it.withDevice(device, profile) }
            },
            onDismiss = { scanning = null },
        )
    }
    if (editingIncline) {
        InclineProfileDialog(
            current = settings.inclineProfileFor(settings.ftmsAddress),
            onSave = {
                editingIncline = false
                setIncline(it)
            },
            onDismiss = { editingIncline = false },
        )
    }
}

private fun AppSettings.withDevice(device: ScannedDevice, profile: InclineScaleProfile?): AppSettings =
    when (device.kind) {
        DeviceKind.POLAR_H10 -> copy(h10DeviceId = device.id, h10DeviceName = device.name)
        DeviceKind.FTMS_TREADMILL -> copy(
            ftmsAddress = device.id,
            ftmsName = device.name,
            inclineProfiles = if (profile == null) inclineProfiles else inclineProfiles + (device.id to profile),
        )
    }

/**
 * Connects the paired sensors while the start screen is visible, so battery, contact and heart rate can be
 * checked before recording. Once a session is active the service owns the connections and they are left
 * alone. Both sides run on the main thread and the service connects only after the session became active,
 * so a preview that ends can never cut off a recording that has just started.
 */
@Composable
private fun SensorPreviewEffect(
    container: AppContainer,
    h10Id: String?,
    treadmill: String?,
    profile: InclineScaleProfile,
) {
    fun recording() = container.isRecordingSensorOwner || container.recordingState.value.activeSessionId != null
    val currentProfile by rememberUpdatedState(profile)
    LifecycleStartEffect(h10Id) {
        if (h10Id != null && !recording()) container.polarController.connect(h10Id)
        onStopOrDispose { if (h10Id != null && !recording()) container.polarController.disconnect() }
    }
    LifecycleStartEffect(treadmill) {
        if (treadmill != null && !recording()) container.ftmsController.connect(treadmill, currentProfile)
        onStopOrDispose { if (treadmill != null && !recording()) container.ftmsController.disconnect() }
    }
    // For the same treadmill this only changes the scale and keeps the connection.
    LaunchedEffect(profile) {
        if (treadmill != null && !recording()) container.ftmsController.connect(treadmill, profile)
    }
}

@Composable
private fun RecordingRoute(container: AppContainer, settings: AppSettings) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val live by container.recordingState.collectAsStateWithLifecycle()
    KeepScreenOnEffect(live.workoutState == WorkoutState.RECORDING || live.workoutState == WorkoutState.PAUSED)
    RecordingTheme {
        // Keeps the last picture while the summary fades in.
        var shown by remember { mutableStateOf<LiveRecordingSnapshot?>(null) }
        if (live.mode != null) shown = live
        val snapshot = shown
        val mode = snapshot?.mode
        if (mode == null) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
        } else {
            val actor = container.recordingActor
            RecordingScreen(
                live = snapshot,
                mode = mode,
                ecgBuffer = container.ecgRingBuffer,
                autoLapDistanceM = settings.autoLapDistanceM.takeIf { settings.autoLapEnabled },
                actions = RecordingActions(
                    pause = actor::pause,
                    resume = actor::resume,
                    lap = actor::manualLap,
                    finish = { RecordingForegroundService.finish(context) },
                    addMarker = actor::addMarker,
                    dismissWarning = { actor.warn(null) },
                    continueInBackground = { activity?.moveTaskToBack(true) },
                ),
            )
        }
    }
}

@Composable
private fun SummaryRoute(
    container: AppContainer,
    settings: AppSettings,
    session: SessionMetadata?,
    sessionId: String,
    navController: NavHostController,
) {
    val context = LocalContext.current
    val pickFolder = rememberFolderPicker(container) { container.exportPending(sessionId, it) }
    SummaryScreen(
        session = session,
        settings = settings,
        actions = SummaryActions(
            back = { navController.popBackStack() },
            export = { artifact ->
                val type = artifact.export.targetType
                if (settings.folderUri(type) == null) {
                    pickFolder(type)
                } else {
                    container.exportFile(sessionId, artifact.fileName)
                }
            },
            changeFolder = pickFolder,
            share = { context.shareFiles(container, sessionId, it?.fileName) },
            openSync = { navController.navigate(Routes.SETTINGS) { launchSingleTop = true } },
            delete = {
                navController.popBackStack()
                container.applicationScope.launch { container.sessionRepository.deleteSession(sessionId) }
            },
        ),
    )
}

@Composable
private fun SettingsRoute(container: AppContainer, settings: AppSettings, padding: PaddingValues) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pickFolder = rememberFolderPicker(container)
    SettingsScreen(
        settings = settings,
        language = currentLanguage(context),
        actions = SettingsActions(
            pickFolder = pickFolder,
            clearFolder = { type ->
                val app = context.applicationContext
                container.applicationScope.launch { app.replaceFolder(container, type, uri = null, label = null) }
            },
            setAutoExport = { on -> container.updateSettings { it.copy(autoExportOnFinish = on) } },
            setZones = { zones -> container.updateSettings { it.copy(hrZones = zones) } },
            setAutoLap = { on -> container.updateSettings { it.copy(autoLapEnabled = on) } },
            setIncline = { profile ->
                settings.ftmsAddress?.let { address ->
                    container.applicationScope.launch { container.settingsStore.setInclineProfile(address, profile) }
                }
            },
            setLanguage = { language ->
                // Android stores the choice and recreates the activity.
                context.getSystemService(LocaleManager::class.java).applicationLocales =
                    language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
            },
            setDiagnostics = { on -> container.updateSettings { it.copy(diagnosticLoggingEnabled = on) } },
            shareDiagnostics = {
                scope.launch {
                    val intent = container.shareIntents.shareDiagnostics()
                    if (intent == null) context.toast(R.string.diagnostics_empty) else context.safeStartShare(intent)
                }
            },
            clearDiagnostics = {
                scope.launch {
                    container.diagnosticLogger.clear()
                    context.toast(R.string.diagnostics_cleared)
                }
            },
        ),
        contentPadding = padding,
    )
}

private fun currentLanguage(context: Context): AppLanguage {
    val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
    val language = if (locales.isEmpty) null else locales[0].language
    return AppLanguage.entries.find { it.tag?.substringBefore('-') == language } ?: AppLanguage.SYSTEM
}
