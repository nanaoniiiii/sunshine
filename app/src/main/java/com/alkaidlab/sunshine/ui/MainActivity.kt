package com.alkaidlab.sunshine.ui

import com.alkaidlab.sunshine.i18n.tr
import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withTimeout
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import com.alkaidlab.sunshine.ui.components.PinField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alkaidlab.sunshine.service.SunshineService
import com.alkaidlab.sunshine.ui.screens.*
import com.alkaidlab.sunshine.ui.theme.*
import com.alkaidlab.sunshine.ui.viewmodel.SunshineViewModel
import rikka.shizuku.Shizuku

enum class NavigationTab(private val chinese: String, private val english: String, val icon: ImageVector) {
    DASHBOARD("首页", "Home", Icons.Default.Dashboard),
    PAIRING("设备", "Devices", Icons.Default.VpnKey),
    APPS("应用", "Apps", Icons.Default.Apps),
    SETTINGS("设置", "Settings", Icons.Default.Tune);
    val title: String get() = tr(chinese, english)
}

class MainActivity : ComponentActivity() {
    private val trustedKeyguard = com.alkaidlab.sunshine.service.TrustedKeyguardDismissal()

    private val viewModel: SunshineViewModel by viewModels()
    private var projectionRequestPending = false
    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == 1001) {
            if (result == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().initShizukuInput()
            }
            viewModel.checkSystemPermissions()
        }
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        projectionRequestPending = false
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            SunshineService.start(this, result.data!!)
            viewModel.checkSystemPermissions()
        }
    }

    private val generalPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.checkSystemPermissions()
        // Keep first-install system prompts sequential. Starting capture
        // consent over an active runtime-permission dialog can cancel it.
        if (com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().getMediaProjection() == null)
            requestMediaProjection()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }

        // Request basic permissions
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        permissions.add(android.Manifest.permission.RECORD_AUDIO)
        // Locale changes recreate this activity without starting a new permission flow.
        if (savedInstanceState == null) generalPermissionsLauncher.launch(permissions.toTypedArray())

        ensureAppOpsPermissions()
        SunshineService.start(this)

        lifecycleScope.launch {
            combine(viewModel.serviceStartup, viewModel.isServiceRunning) { startup, running ->
                MainTaskRetentionPolicy.shouldHide(startup.keepAlive, running)
            }.distinctUntilChanged().collect { hide -> updateMainTaskRecents(hide) }
        }

        lifecycleScope.launch {
            val reset = com.alkaidlab.sunshine.service.DesktopUiResetGate()
            var desktopWasVisible = false
            com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().virtualScreenState.collect { state ->
                if (state.active && !state.busy && state.mode == "desktop") desktopWasVisible = true
                if (desktopWasVisible && state.active && !state.busy && state.mode == "screen_off" && state.retainedDisplayId > 0) {
                    desktopWasVisible = false
                    // Samsung's always-on-top host popup can survive a primary
                    // HOME key. Hide our UI as well so the phone HOME is visible.
                    @Suppress("DEPRECATION")
                    if (windowManager.defaultDisplay.displayId == 0) moveTaskToBack(true)
                }
                if (!state.active && !state.busy) desktopWasVisible = false
                if (reset.update(state.active, state.busy, state.mode)) {
                    // Samsung can restore a freeform activity with a stale
                    // input root after DeX. Recreate only the UI; capture and
                    // consent belong to the foreground service.
                    window.decorView.post { if (!isFinishing && !isChangingConfigurations) recreate() }
                }
            }
        }

        setContent {
            val systemDark = isSystemInDarkTheme()
            val themePreferences = remember { getSharedPreferences("appearance", Context.MODE_PRIVATE) }
            var themeOverride by rememberSaveable { mutableStateOf<Boolean?>(
                when (themePreferences.getString("theme", "system")) { "dark" -> true; "light" -> false; else -> null }) }
            val darkTheme = themeOverride ?: systemDark
            SunshineTheme(darkTheme = darkTheme) {
                MainContent(
                    viewModel = viewModel,
                    darkTheme = darkTheme,
                    onToggleTheme = { themeOverride = !darkTheme; themePreferences.edit().putString("theme", if (!darkTheme) "dark" else "light").apply() },
                    onFollowSystemTheme = { themeOverride = null; themePreferences.edit().putString("theme", "system").apply() },
                    onRequestMediaProjection = { requestMediaProjection(explicitRequest = true) },
                    onRequestShizuku = { requestShizukuPermission() },
                    onRequestBatteryOptimization = { requestIgnoreBatteryOptimization() },
                    onExitKeepingService = { exitKeepingService() }
                )
                com.alkaidlab.sunshine.ui.components.AppUpdateDialog()
            }
        }
        if (intent?.getBooleanExtra(com.alkaidlab.sunshine.update.AppUpdater.OPEN_UPDATE, false) == true)
            com.alkaidlab.sunshine.update.AppUpdater.open()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(com.alkaidlab.sunshine.update.AppUpdater.OPEN_UPDATE, false) == true)
            com.alkaidlab.sunshine.update.AppUpdater.open()
        // Reopening the UI must not recreate capture or restart an active engine.
        SunshineService.start(this)
        if (com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().getMediaProjection() == null) {
            requestMediaProjection()
        }
    }

    override fun onResume() {
        super.onResume()
        trustedKeyguard.onForeground(this)
        ensureAppOpsPermissions()
        viewModel.checkSystemPermissions()
        viewModel.fetchAll()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) trustedKeyguard.onForeground(this)
    }

    private fun ensureAppOpsPermissions() {
        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                val cmd = "appops set $packageName PROJECT_MEDIA allow && appops set $packageName SYSTEM_ALERT_WINDOW allow && dumpsys deviceidle whitelist +$packageName && appops set $packageName RUN_IN_BACKGROUND allow"
                val method = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
                method.isAccessible = true
                val p = method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as? java.lang.Process
                p?.waitFor()
            }
        } catch (_: Throwable) {}
    }

    private fun requestMediaProjection(explicitRequest: Boolean = false) {
        if (!explicitRequest && com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().hasIndependentDesktopCapture()) return
        if (projectionRequestPending || com.alkaidlab.sunshine.service.BootCaptureBootstrap.pending) return
        projectionRequestPending = true
        lifecycleScope.launch {
            try {
                // Android 13 can revoke this UID's grant if a newly starting
                // sibling process announces a dataSync FGS afterwards. Finish
                // engine startup before asking for the first capture grant.
                withTimeout(12000) { com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().engineReady.first { it } }
                if (com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().getMediaProjection() != null) {
                    projectionRequestPending = false
                    return@launch
                }
                if (com.alkaidlab.sunshine.service.ServiceStartupSettings.read(this@MainActivity).instantConnect) {
                    val recovered = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().captureRecovery?.ensureForStream(explicitRequest) == true
                    }
                    if (!explicitRequest || recovered || com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().getMediaProjection() != null) {
                        projectionRequestPending = false
                        viewModel.checkSystemPermissions()
                        return@launch
                    }
                }
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjectionLauncher.launch(if (Build.VERSION.SDK_INT >= 34)
                    mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
                else mpm.createScreenCaptureIntent())
            } catch (error: Exception) {
                projectionRequestPending = false
                if (error is kotlinx.coroutines.CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
                android.widget.Toast.makeText(this@MainActivity, tr("串流服务尚未就绪，请稍后点击允许屏幕录制重试", "The streaming service isn't ready yet. Tap Allow screen capture again in a moment."), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun requestShizukuPermission() {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Shizuku.requestPermission(1001)
                } else {
                    com.alkaidlab.sunshine.service.SunshineRuntimeManager.getInstance().initShizukuInput()
                    viewModel.checkSystemPermissions()
                }
            } else {
                android.widget.Toast.makeText(this, tr("Shizuku 服务尚未连接，请先在 Shizuku 中启动服务", "Shizuku is not connected. Start the service in the Shizuku app."), android.widget.Toast.LENGTH_LONG).show()
            }
        } catch (_: Exception) {}
    }

    private fun updateMainTaskRecents(hide: Boolean) {
        // Only the launcher UI task. The virtual desktop and capture-consent
        // tasks have separate affinities and must retain their own lifecycle.
        // HyperOS SwipeUpClean can kill even foreground services by package;
        // excluding this card avoids that destructive gesture, not OS kills.
        val manager = getSystemService(ActivityManager::class.java)
        try {
            manager.appTasks.firstOrNull { task ->
                val info = task.taskInfo
                MainTaskRetentionPolicy.isMainTask(taskId, info.taskId, info.baseActivity?.className,
                    MainActivity::class.java.name)
            }?.setExcludeFromRecents(hide)
        } catch (error: RuntimeException) {
            com.alkaidlab.sunshine.service.SunshineLogManager.log("SERVICE", "Could not update launcher task visibility: ${error.javaClass.simpleName}")
        }
    }

    private fun exitKeepingService() {
        if (!MainTaskRetentionPolicy.shouldHide(viewModel.serviceStartup.value.keepAlive, SunshineService.isRunning)) return
        updateMainTaskRecents(true)
        // Finishing the UI is not stopping the foreground service or removing
        // the entire task via the launcher's force-clean operation.
        finish()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
    }

    private fun requestIgnoreBatteryOptimization() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        } catch (_: Exception) {}
    }
}

@Composable
fun MainContent(
    viewModel: SunshineViewModel,
    onRequestMediaProjection: () -> Unit,
    onRequestShizuku: () -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    darkTheme: Boolean = false,
    onToggleTheme: () -> Unit = {},
    onFollowSystemTheme: () -> Unit = {},
    onExitKeepingService: () -> Unit = {}
) {
    val experimentalDir = androidx.compose.ui.platform.LocalContext.current.noBackupFilesDir
    var experimentalUnlocked by remember(experimentalDir) { mutableStateOf(ExperimentalMenuGate.isUnlocked(experimentalDir)) }
    var experimentalTaps by remember { mutableStateOf(ExperimentalMenuGate.TapState()) }
    var showExperimentalPassword by remember { mutableStateOf(false) }
    var experimentalPassword by remember { mutableStateOf("") }
    var experimentalPasswordError by remember { mutableStateOf(false) }
    val onVersionTap: () -> Unit = {
        if (!experimentalUnlocked && !showExperimentalPassword) {
            experimentalTaps = ExperimentalMenuGate.tap(experimentalTaps, android.os.SystemClock.elapsedRealtime())
            if (ExperimentalMenuGate.shouldPrompt(experimentalTaps)) {
                experimentalTaps = ExperimentalMenuGate.TapState()
                experimentalPassword = ""
                experimentalPasswordError = false
                showExperimentalPassword = true
            }
        }
    }
    var selectedTab by rememberSaveable { mutableStateOf(NavigationTab.DASHBOARD) }
    var settingsPage by rememberSaveable { mutableStateOf("settings") }
    LaunchedEffect(experimentalUnlocked, settingsPage) {
        if (!experimentalUnlocked && settingsPage == "experimental") settingsPage = "settings"
    }
    BackHandler(enabled = selectedTab == NavigationTab.SETTINGS && settingsPage != "settings") { settingsPage = "settings" }
    val statusMessage by viewModel.statusMessage.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val pageStates = rememberSaveableStateHolder()
    LaunchedEffect(statusMessage) {
        statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearStatusMessage()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 840.dp
        Scaffold(snackbarHost = { SnackbarHost(snackbarHostState) }, bottomBar = {
            if (!wide) NavigationBar(containerColor = CardBg, tonalElevation = 0.dp) {
                NavigationTab.values().forEach { tab ->
                    NavigationBarItem(selected = selectedTab == tab, onClick = { selectedTab = tab; settingsPage = "settings" },
                        icon = { Icon(tab.icon, null) }, label = { Text(tab.title) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedTextColor = PrimaryCyan, indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = TextSecondary, unselectedTextColor = TextSecondary))
                }
            }
        }) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide) NavigationRail(containerColor = CardBg) {
                    Spacer(Modifier.height(24.dp))
                    NavigationTab.values().forEach { tab ->
                        NavigationRailItem(selected = selectedTab == tab, onClick = { selectedTab = tab; settingsPage = "settings" },
                            icon = { Icon(tab.icon, null) }, label = { Text(tab.title) },
                            modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                        pageStates.SaveableStateProvider(if (selectedTab == NavigationTab.SETTINGS) settingsPage else selectedTab.name) {
                            when (selectedTab) {
                                NavigationTab.DASHBOARD -> DashboardScreen(viewModel, onRequestMediaProjection,
                                    onRequestShizuku, onRequestBatteryOptimization, onOpenPairing = { selectedTab = NavigationTab.PAIRING }, onToggleTheme = onToggleTheme, darkTheme = darkTheme, onVersionTap = onVersionTap, onExitKeepingService = onExitKeepingService)
                                NavigationTab.PAIRING -> PairingScreen(viewModel)
                                NavigationTab.APPS -> AppsScreen(viewModel)
                                NavigationTab.SETTINGS -> when (settingsPage) {
                                    "logs" -> LogsScreen(viewModel, onBack = { settingsPage = "settings" })
                                    "faq" -> FaqScreen(onBack = { settingsPage = "settings" })
                                    "experimental" -> if (experimentalUnlocked) ExperimentalScreen(viewModel, onBack = { settingsPage = "settings" }) else Unit
                                    else -> SettingsScreen(viewModel, onOpenLogs = { settingsPage = "logs" },
                                        onOpenFaq = { settingsPage = "faq" }, onFollowSystemTheme = onFollowSystemTheme,
                                        onOpenExperimental = { if (experimentalUnlocked) settingsPage = "experimental" },
                                        experimentalUnlocked = experimentalUnlocked, onVersionTap = onVersionTap)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showExperimentalPassword) {
        AlertDialog(
            onDismissRequest = { showExperimentalPassword = false },
            title = { Text(tr("解锁实验性功能", "Unlock experimental features")) },
            text = {
                OutlinedTextField(
                    value = experimentalPassword,
                    onValueChange = { next ->
                        if (next.length <= 6 && next.all { it in '0'..'9' }) experimentalPassword = next
                        experimentalPasswordError = false
                    },
                    label = { Text(tr("六位密码", "Six-digit passcode")) },
                    singleLine = true,
                    isError = experimentalPasswordError,
                    supportingText = { if (experimentalPasswordError) Text(tr("密码错误或无法保存，请重试", "Incorrect passcode or unable to save. Try again.")) },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword),
                )
            },
            confirmButton = {
                TextButton(enabled = experimentalPassword.length == 6, onClick = {
                    if (ExperimentalMenuGate.unlock(experimentalDir, experimentalPassword)) {
                        experimentalUnlocked = true
                        showExperimentalPassword = false
                        experimentalPassword = ""
                        selectedTab = NavigationTab.SETTINGS
                        settingsPage = "experimental"
                    } else experimentalPasswordError = true
                }) { Text(tr("解锁", "Unlock")) }
            },
            dismissButton = { TextButton(onClick = { showExperimentalPassword = false }) { Text(tr("取消", "Cancel")) } },
        )
    }

    val encoderError by viewModel.encoderError.collectAsState()
    if (encoderError != null) {
        AlertDialog(onDismissRequest = { viewModel.dismissEncoderError() },
            title = { Text(tr("编码器启动或运行失败", "Encoder could not start or stopped working")) },
            text = { Text(encoderError.orEmpty()) },
            confirmButton = { TextButton(onClick = { viewModel.dismissEncoderError(); selectedTab = NavigationTab.SETTINGS }) { Text(tr("切换编码器", "Switch encoder")) } },
            dismissButton = { TextButton(onClick = { viewModel.dismissEncoderError() }) { Text(tr("关闭", "Close")) } })
    }

    val pinRequested by viewModel.pinRequested.collectAsState()
    var pinDialogInput by remember { mutableStateOf("") }

    if (pinRequested != null) {
        AlertDialog(
            onDismissRequest = {
                viewModel.dismissPinRequest()
                pinDialogInput = ""
            },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.VpnKey, contentDescription = null, tint = PrimaryCyan)
                    Text(tr("Moonlight 配对请求", "Moonlight pairing request"), color = TextPrimary, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr("检测到 Moonlight 客户端正在发起配对连接。请输入客户端屏幕上显示的 4 位数字配对码：", "A Moonlight client is requesting to pair. Enter the four-digit code shown on the client."),
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    PinField(pinDialogInput, { pinDialogInput = it }, Modifier.fillMaxWidth()) {
                        viewModel.submitPin(pinDialogInput)
                        pinDialogInput = ""
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (pinDialogInput.length == 4) {
                            viewModel.submitPin(pinDialogInput)
                            pinDialogInput = ""
                        }
                    },
                    enabled = pinDialogInput.length == 4
                ) {
                    Text(tr("确认配对", "Pair"))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    viewModel.dismissPinRequest()
                    pinDialogInput = ""
                }) {
                    Text(tr("取消", "Cancel"), color = TextSecondary)
                }
            },
            containerColor = CardBg
        )
    }
}
