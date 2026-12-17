package com.alkaidlab.sunshine.ui

import com.alkaidlab.sunshine.i18n.tr
import com.alkaidlab.sunshine.i18n.SunshineLanguage

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.graphics.drawable.toBitmap
import com.alkaidlab.sunshine.controller.ControllerAdapter
import com.alkaidlab.sunshine.service.SunshineRuntimeManager
import com.alkaidlab.sunshine.ui.desktop.DesktopArtwork
import com.alkaidlab.sunshine.ui.desktop.DesktopArtworkCache
import com.alkaidlab.sunshine.ui.desktop.DesktopBackground
import com.alkaidlab.sunshine.ui.desktop.DesktopAppCatalogCache
import com.alkaidlab.sunshine.ui.desktop.DesktopSessionCache
import com.alkaidlab.sunshine.ui.desktop.DesktopPosition
import com.alkaidlab.sunshine.ui.desktop.desktopFocus
import com.alkaidlab.sunshine.ui.theme.SunshineTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Temporary HOME for the owned ordinary secondary display; OEM DeX HOME is untouched. */
class VirtualDesktopActivity : ComponentActivity() {
    private val trustedKeyguard = com.alkaidlab.sunshine.service.TrustedKeyguardDismissal()
    companion object { @Volatile var foregroundDisplayId = -1; private set }
    override fun onResume() { super.onResume(); trustedKeyguard.onForeground(this); @Suppress("DEPRECATION") foregroundDisplayId = windowManager.defaultDisplay.displayId }
    override fun onPause() { foregroundDisplayId = -1; super.onPause() }
    private var desktopWindowFocused by mutableStateOf(false)
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); desktopWindowFocused = hasFocus; if (hasFocus) trustedKeyguard.onForeground(this) }
    private var page by mutableStateOf("apps")
    private var navigationRevision by mutableIntStateOf(0)
    private var resumePosition = true
    private fun onRequestedDisplay(intent: Intent): Boolean {
        val expected = intent.getIntExtra("desktop_display_id", -1)
        @Suppress("DEPRECATION") val actual = windowManager.defaultDisplay.displayId
        if (actual == 0 || (expected >= 0 && expected != actual)) { finish(); return false }
        return true
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!onRequestedDisplay(intent)) return
        setIntent(intent)
        val requested = intent.getStringExtra("desktop_page") ?: "resume"
        resumePosition = requested == "resume"
        if (!resumePosition) page = requested
        navigationRevision++
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!onRequestedDisplay(intent)) return
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        @Suppress("DEPRECATION") val display = windowManager.defaultDisplay.displayId
        val requested = intent.getStringExtra("desktop_page") ?: "resume"
        page = savedInstanceState?.getString("desktop_page")
            ?: if (requested == "resume") DesktopSessionCache.read(display).page else requested
        setContent {
            val language by SunshineLanguage.state.collectAsState()
            SunshineTheme(darkTheme = true) { key(language) { Desktop() } }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("desktop_page", page)
        super.onSaveInstanceState(outState)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    @Composable private fun Desktop() {
        val runtime = SunshineRuntimeManager.getInstance()
        val state by runtime.virtualScreenState.collectAsState()
        val adapter by ControllerAdapter.status.collectAsState()
        var joinedSession by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        @Suppress("DEPRECATION") val displayId = windowManager.defaultDisplay.displayId
        val position = remember { DesktopSessionCache.read(displayId) }
        val inputModeManager = LocalInputModeManager.current
        val snacks = remember { SnackbarHostState() }
        var apps by remember { mutableStateOf(DesktopAppCatalogCache.peek()) }
        var tasks by remember { mutableStateOf<List<Pair<Int, ComponentName>>>(emptyList()) }
        var query by rememberSaveable { mutableStateOf(position.query) }
        var search by rememberSaveable { mutableStateOf(position.search) }
        var refresh by remember { mutableIntStateOf(0) }
        var selected by rememberSaveable { mutableIntStateOf(position.selected) }
        var selectedKey by rememberSaveable { mutableStateOf(position.selectedKey) }
        var loading by remember { mutableStateOf(apps.isEmpty()) }
        var clock by remember { mutableStateOf("") }
        val rail = androidx.compose.foundation.lazy.rememberLazyListState(position.railIndex, position.railOffset)
        val focus = remember { mutableMapOf<String, FocusRequester>() }
        val playFocus = remember { FocusRequester() }
        val moreFocus = remember { FocusRequester() }
        val exitFocus = remember { FocusRequester() }
        val quickFocus = remember { List(5) { FocusRequester() } }
        val taskFocus = remember { mutableMapOf<Int, FocusRequester>() }
        val taskGrid = rememberLazyGridState()
        var taskColumns by remember { mutableIntStateOf(1) }
        val topFocus = remember { List(5) { FocusRequester() } }
        val searchFieldFocus = remember { FocusRequester() }
        var focusRequest by remember { mutableIntStateOf(0) }
        fun requestFocus(target: () -> FocusRequester?) {
            val generation = ++focusRequest
            scope.launch {
                repeat(4) {
                    withFrameNanos { }
                    if (generation != focusRequest) return@launch
                    val requester = target()
                    if (requester != null) {
                        inputModeManager.requestInputMode(InputMode.Keyboard)
                        if (runCatching { requester.requestFocus() }.isSuccess) return@launch
                    }
                }
            }
        }
        var topIndex by rememberSaveable { mutableIntStateOf(position.topIndex) }
        var zone by rememberSaveable { mutableStateOf(position.zone) }
        var actionIndex by rememberSaveable { mutableIntStateOf(position.actionIndex) }
        var frame by remember { mutableStateOf(Rect.Zero) }
        val frameX by animateFloatAsState(frame.left, tween(180), label = "focus x")
        val frameY by animateFloatAsState(frame.top, tween(180), label = "focus y")
        val frameWidth by animateFloatAsState(frame.width, tween(180), label = "focus width")
        val frameHeight by animateFloatAsState(frame.height, tween(180), label = "focus height")
        fun Modifier.tracked(group: String) = desktopFocus(group, { zone = it }, { frame = it })
        var taskSelected by rememberSaveable { mutableIntStateOf(position.taskSelected) }
        var quickSelected by rememberSaveable { mutableIntStateOf(position.quickSelected) }
        val filtered = remember(apps, query) { apps.filter { it.loadLabel(packageManager).toString().contains(query, true) || it.activityInfo.packageName.contains(query, true) } }
        val current = filtered.getOrNull(selected.coerceIn(0, (filtered.size - 1).coerceAtLeast(0)))
        val currentKey = current?.let { "${it.activityInfo.packageName}/${it.activityInfo.name}" }
        var artwork by remember { mutableStateOf(DesktopArtworkCache.peek(currentKey)) }
        val color = artwork?.palette?.color?.let { Color(it) } ?: Color(0xff1b3355)
        fun exit() { scope.launch {
            val result = runtime.leaveSunshineDesktop()
            if (result.applied) finish() else snacks.showSnackbar(result.message)
        } }
        fun launch(component: ComponentName) { scope.launch {
            if (!runtime.launchVirtualApp(component.flattenToString())) snacks.showSnackbar(tr("应用未能在此屏幕打开，请重试或从最近任务切换", "Could not open the app on this display. Try again or switch from Recents."))
        } }
        fun settings(action: String) {
            val component = Intent(action).resolveActivity(packageManager)
            if (component != null) launch(component) else scope.launch { snacks.showSnackbar(tr("此设备没有对应的设置入口", "This device does not offer that settings page")) }
        }
        fun select(index: Int, moveFocus: Boolean = true) {
            selected = index.coerceIn(0, (filtered.size - 1).coerceAtLeast(0))
            selectedKey = filtered.getOrNull(selected)?.let { "${it.activityInfo.packageName}/${it.activityInfo.name}" }
            if (filtered.isEmpty()) {
                if (moveFocus) requestFocus { exitFocus }
                return
            }
            scope.launch {
                rail.animateScrollToItem(selected); withFrameNanos { }
                if (moveFocus) requestFocus { filtered.getOrNull(selected)?.let { focus["${it.activityInfo.packageName}/${it.activityInfo.name}"] } }
            }
        }
        fun showTop(index: Int) {
            zone = "tabs"
            topIndex = (index + 5) % 5
            when (topIndex) {
                0 -> { page = "apps"; search = false }
                1 -> { page = "tasks"; search = false }
                2 -> { page = "quick"; search = false }
                3 -> { page = "apps"; search = true }
                4 -> { page = "apps"; search = false }
            }
        }
        fun focusTop(index: Int) {
            showTop(index)
            val target = topIndex
            requestFocus { topFocus[target] }
        }
        fun focusTask(index: Int) {
            if (tasks.isEmpty()) return
            taskSelected = index.coerceIn(0, tasks.lastIndex)
            scope.launch {
                taskGrid.animateScrollToItem(taskSelected)
                withFrameNanos { }
                requestFocus { tasks.getOrNull(taskSelected)?.let { taskFocus[it.first] } }
            }
        }
        fun restoreFocus() {
            if (loading || !desktopWindowFocused) return
            val group = zone
            requestFocus { when (group) {
                "tabs" -> topFocus.getOrNull(topIndex)
                "actions" -> if (actionIndex == 1) moreFocus else playFocus
                "quick" -> quickFocus.getOrNull(quickSelected)
                "tasks" -> tasks.getOrNull(taskSelected)?.let { taskFocus[it.first] } ?: topFocus[1]
                "search" -> searchFieldFocus
                "footer" -> exitFocus
                else -> currentKey?.let { focus[it] }
            } }
        }
        fun parentMenu(delta: Int) {
            if (zone == "tabs") focusTop(topIndex + delta)
            else if (zone == "actions" && page == "apps") select(selected + delta, false)
            else {
                val parent = when { zone == "search" || search -> 3; page == "tasks" -> 1; page == "quick" -> 2; else -> 0 }
                focusTop(parent + delta)
            }
        }
        fun heroTitle(): String = when (page) {
            "apps" -> when {
                zone == "tabs" && topIndex == 3 || zone == "search" -> tr("搜索应用", "Search apps")
                zone == "tabs" && topIndex == 4 -> tr("系统设置", "System settings")
                else -> current?.loadLabel(packageManager)?.toString() ?: tr("Sunshine 桌面", "Sunshine desktop")
            }
            "tasks" -> tasks.getOrNull(taskSelected)?.second?.let { component ->
                runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(component.packageName, 0)).toString() }.getOrDefault(tr("最近任务", "Recents"))
            } ?: tr("最近任务", "Recents")
            else -> listOf(tr("网络设置", "Network settings"), tr("显示设置", "Display settings"), tr("声音设置", "Sound settings"), tr("系统设置", "System settings"), tr("刷新应用与任务", "Refresh apps and tasks")).getOrNull(quickSelected) ?: tr("快捷控制", "Quick controls")
        }
        LaunchedEffect(state.active, state.busy) {
            if (state.active) joinedSession = true
            if (joinedSession && !state.active && !state.busy) { DesktopSessionCache.clear(displayId); finishAndRemoveTask() }
        }
        LaunchedEffect(Unit) { while (true) { clock = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date()); delay(15000) } }
        LaunchedEffect(refresh) {
            if (apps.isEmpty()) loading = true
            apps = withContext(Dispatchers.IO) {
                DesktopAppCatalogCache.load(this@VirtualDesktopActivity, force = refresh > 0)
            }
            selectedKey?.let { key -> apps.filter { it.loadLabel(packageManager).toString().contains(query, true) || it.activityInfo.packageName.contains(query, true) }
                .indexOfFirst { "${it.activityInfo.packageName}/${it.activityInfo.name}" == key }
                .takeIf { it >= 0 }?.let { selected = it } }
            loading = false
        }
        var previousQuery by rememberSaveable { mutableStateOf(query) }
        LaunchedEffect(query) {
            if (query != previousQuery) { previousQuery = query; selected = 0; selectedKey = null; rail.scrollToItem(0) }
        }
        LaunchedEffect(loading, desktopWindowFocused) {
            if (desktopWindowFocused && !loading) { withFrameNanos { }; withFrameNanos { }; restoreFocus() }
        }
        LaunchedEffect(navigationRevision) {
            if (navigationRevision > 0) {
                if (resumePosition) restoreFocus()
                else {
                    frame = Rect.Zero
                    zone = "tabs"
                    topIndex = when (page) { "tasks" -> 1; "quick" -> 2; else -> 0 }
                    requestFocus { topFocus[topIndex] }
                }
            }
        }
        LaunchedEffect(currentKey, refresh) {
            artwork = current?.let { app -> withContext(Dispatchers.Default) { runCatching { DesktopArtworkCache.get(currentKey!!) { app.loadIcon(packageManager) } }.getOrNull() } }
        }
        LaunchedEffect(page, refresh, desktopWindowFocused, navigationRevision) {
            if (page == "tasks" && desktopWindowFocused) {
                val result = org.json.JSONArray(runtime.virtualDesktopTasks())
                tasks = (0 until result.length()).mapNotNull { index -> result.getJSONObject(index).let { item ->
                    ComponentName.unflattenFromString(item.optString("component"))?.let { item.getInt("id") to it }
                } }
                if (zone == "tasks") restoreFocus()
            }
        }
        SideEffect {
            if (state.active && state.displayId == displayId)
                DesktopSessionCache.save(displayId, DesktopPosition(page, query, search, selected, currentKey, zone, topIndex,
                    actionIndex, taskSelected, quickSelected, rail.firstVisibleItemIndex, rail.firstVisibleItemScrollOffset))
        }
        DisposableEffect(Unit) {
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context, intent: Intent) {
                    intent.data?.schemeSpecificPart?.let(DesktopArtworkCache::invalidate)
                    DesktopAppCatalogCache.invalidate()
                    refresh++
                }
            }
            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
            androidx.core.content.ContextCompat.registerReceiver(this@VirtualDesktopActivity, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
            onDispose { unregisterReceiver(receiver) }
        }
        BackHandler { if (search || query.isNotEmpty()) { query = ""; search = false } else restoreFocus() }
        BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xff040912)).onPreviewKeyEvent { key ->
            if (key.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) false
            else when (key.nativeKeyEvent.keyCode) {
                KeyEvent.KEYCODE_BUTTON_L1 -> { parentMenu(-1); true }
                KeyEvent.KEYCODE_BUTTON_R1 -> { parentMenu(1); true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val delta = if (key.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                    when {
                        zone == "tabs" -> { focusTop(topIndex + delta); true }
                        zone == "rail" -> { select(selected + delta); true }
                        zone == "tasks" -> { focusTask(taskSelected + delta); true }
                        else -> false
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP -> when (zone) {
                    "rail" -> { focusTop(0); true }
                    "search" -> { focusTop(3); true }
                    "tasks" -> { if (taskSelected < taskColumns) focusTop(1) else focusTask(taskSelected - taskColumns); true }
                    "quick" -> { if (quickSelected == 0) focusTop(2) else requestFocus { quickFocus[quickSelected - 1] }; true }
                    "footer" -> { when(page) { "apps" -> requestFocus { playFocus }; "tasks" -> if (tasks.isEmpty()) focusTop(1) else focusTask(taskSelected); else -> requestFocus { quickFocus.last() } }; true }
                    "actions" -> { select(selected); true }
                    else -> false
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> when (zone) {
                    "tabs" -> when {
                        page == "apps" && topIndex == 3 && search -> { requestFocus { searchFieldFocus }; true }
                        page == "apps" -> { select(selected); true }
                        page == "quick" -> { requestFocus { quickFocus[quickSelected] }; true }
                        tasks.isNotEmpty() -> { focusTask(taskSelected); true }
                        else -> { requestFocus { exitFocus }; true }
                    }
                    "rail" -> { requestFocus { playFocus }; true }
                    "search" -> { select(selected); true }
                    "actions" -> { requestFocus { exitFocus }; true }
                    "tasks" -> { if (taskSelected + taskColumns < tasks.size) focusTask(taskSelected + taskColumns) else requestFocus { exitFocus }; true }
                    "quick" -> { if (quickSelected < 4) requestFocus { quickFocus[quickSelected + 1] } else requestFocus { exitFocus }; true }
                    else -> false
                }
                else -> false
            }
        }) {
            val compact = maxWidth < 600.dp
            val columns = maxOf(1, ((maxWidth - (if (compact) 48.dp else 88.dp) + 12.dp) / 212.dp).toInt())
            SideEffect { taskColumns = columns }
            val margin = if (compact) 24.dp else 44.dp
            val headerColor = if (color.luminance() > .45f) Color(0xff111724) else Color.White
            DesktopBackground(artwork, color)
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(top = 14.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 20.dp)) {
                    listOf("apps" to tr("应用", "Apps"), "tasks" to tr("最近任务", "Recents"), "quick" to tr("控制", "Controls")).forEachIndexed { index, (tab, title) ->
                        DesktopButton(onClick = { focusTop(index); if (tab == "tasks") refresh++ }, modifier = Modifier.focusRequester(topFocus[index]).onFocusChanged { if (it.isFocused) showTop(index) }.tracked("tabs"), contentColor = if (page == tab) headerColor else headerColor.copy(alpha = .72f), contentPadding = PaddingValues(horizontal = if (compact) 6.dp else 10.dp, vertical = 5.dp)) {
                            Text(title, fontSize = if (compact) 18.sp else 22.sp, fontWeight = if (page == tab) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    DesktopButton(onClick = { showTop(3); scope.launch { withFrameNanos { }; requestFocus { searchFieldFocus } } }, modifier = Modifier.size(44.dp).focusRequester(topFocus[3]).onFocusChanged { if (it.isFocused) showTop(3) }.tracked("tabs"), contentPadding = PaddingValues(0.dp)) { DesktopHeaderIcon(Icons.Default.Search, tr("搜索应用", "Search apps")) }
                    DesktopButton(onClick = { focusTop(4); settings(android.provider.Settings.ACTION_SETTINGS) }, modifier = Modifier.size(44.dp).focusRequester(topFocus[4]).onFocusChanged { if (it.isFocused) showTop(4) }.tracked("tabs"), contentPadding = PaddingValues(0.dp)) { DesktopHeaderIcon(Icons.Default.Settings, tr("系统设置", "System settings")) }
                    Text(clock, fontSize = if (compact) 18.sp else 24.sp, color = Color.White,
                        style = TextStyle(shadow = Shadow(Color(0xd0111724), Offset(1f, 1f), 4f)))
                }
                if (search && page == "apps") OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = margin).focusRequester(searchFieldFocus).tracked("search").background(Color.Black.copy(alpha = .48f), RoundedCornerShape(12.dp)), singleLine = true, label = { Text(tr("搜索应用", "Search apps")) })
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (page == "apps") {
                    LazyRow(state = rail, contentPadding = PaddingValues(horizontal = margin, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth().height(if (compact) 146.dp else 194.dp)) {
                        itemsIndexed(filtered, key = { _, app -> "${app.activityInfo.packageName}/${app.activityInfo.name}" }) { index, app ->
                            val key = "${app.activityInfo.packageName}/${app.activityInfo.name}"
                            val requester = remember(key) { FocusRequester().also { focus[key] = it } }
                            val tile by animateDpAsState(if (selected == index) { if (compact) 120.dp else 164.dp } else { if (compact) 80.dp else 104.dp }, label = "application tile")
                            var icon by remember(key) { mutableStateOf(DesktopArtworkCache.peek(key)) }
                            LaunchedEffect(key) { icon = withContext(Dispatchers.Default) { runCatching { DesktopArtworkCache.get(key) { app.loadIcon(packageManager) } }.getOrNull() } }
                            Box(Modifier.size(tile).focusRequester(requester).tracked("rail").onFocusChanged { if (it.isFocused) { selected = index; selectedKey = key } }
                                .clip(RoundedCornerShape(18.dp))
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = tr("打开 ${app.loadLabel(packageManager)}", "Open ${app.loadLabel(packageManager)}")) { selected = index; launch(ComponentName(app.activityInfo.packageName, app.activityInfo.name)) }, contentAlignment = Alignment.Center) {
                                icon?.let { Image(it.image, app.loadLabel(packageManager).toString(), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            }
                        }
                    }
                    if (filtered.isEmpty() && !loading) Text(if (query.isBlank()) tr("未读取到应用，可以刷新或打开系统设置", "No apps found. Refresh or open system settings.") else tr("没有匹配的应用", "No matching apps"), Modifier.padding(horizontal = margin), color = Color.White)
                    Spacer(Modifier.weight(1f))
                    Column(Modifier.padding(horizontal = margin).fillMaxWidth(if (compact) 1f else .75f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("SUNSHINE", fontSize = 12.sp, letterSpacing = 4.sp, color = headerColor.copy(alpha = .84f))
                        Text(heroTitle(), fontSize = if (compact) 30.sp else 42.sp, lineHeight = if (compact) 38.sp else 50.sp,
                            fontWeight = FontWeight.SemiBold, color = headerColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(tr("你的应用，随时开始", "Your apps, ready to go"), fontSize = if (compact) 14.sp else 17.sp, color = headerColor.copy(alpha = .86f))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            DesktopButton(onClick = { current?.let { launch(ComponentName(it.activityInfo.packageName, it.activityInfo.name)) } }, enabled = current != null,
                                modifier = Modifier.width(if (compact) 150.dp else 230.dp).height(52.dp).focusRequester(playFocus).tracked("actions").onFocusChanged { if (it.isFocused) actionIndex = 0 },
                                containerColor = Color.White, contentColor = Color(0xff111724)) { Text(tr("打开应用", "Open app"), fontSize = 17.sp) }
                            DesktopButton(onClick = { focusTop(2) }, Modifier.size(64.dp, 52.dp).focusRequester(moreFocus).tracked("actions").onFocusChanged { if (it.isFocused) actionIndex = 1 }, borderColor = Color.White.copy(alpha = .5f)) { Icon(Icons.Default.MoreHoriz, tr("更多操作", "More actions"), tint = Color.White) }
                        }
                    }
                    Spacer(Modifier.height(if (compact) 18.dp else 30.dp))
                } else if (page == "tasks") {
                    Text(heroTitle(), Modifier.padding(horizontal = margin), color = headerColor, fontSize = 26.sp)
                    Text(tr("此屏幕的最近任务", "Recent tasks on this display"), Modifier.padding(horizontal = margin), color = headerColor.copy(alpha = .8f), fontSize = 14.sp)
                    if (tasks.isEmpty()) Text(tr("还没有其他应用任务", "No other app tasks yet"), Modifier.padding(horizontal = margin), color = headerColor.copy(alpha = .86f))
                    LazyVerticalGrid(GridCells.Fixed(columns), Modifier.weight(1f).padding(horizontal = margin), state = taskGrid, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        gridItemsIndexed(tasks, key = { _, item -> item.first }) { index, (id, component) ->
                            val label = remember(component) { runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(component.packageName, 0)).toString() }.getOrDefault(component.packageName) }
                            val icon = remember(component) { runCatching { packageManager.getApplicationInfo(component.packageName, 0).loadIcon(packageManager) }.getOrNull() }
                            val requester = remember(id) { FocusRequester().also { taskFocus[id] = it } }
                            Box(Modifier.height(150.dp).fillMaxWidth().focusRequester(requester).onFocusChanged { if (it.isFocused) taskSelected = index }.tracked("tasks").border(1.dp, Color.White.copy(alpha = .45f), RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { taskSelected = index; scope.launch { if (!runtime.virtualDesktopAction("focus", id)) snacks.showSnackbar(tr("任务已结束或无法切换，请刷新", "Task ended or could not be switched. Refresh to try again.")) } }) {
                                icon?.let { Image(it.toBitmap(240, 240).asImageBitmap(), label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .86f)))))
                                Text(label, Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .62f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 5.dp), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = margin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(heroTitle(), fontSize = 28.sp, color = Color.White, modifier = Modifier.background(Color.Black.copy(alpha = .58f), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 5.dp))
                        Text(adapter.detail, color = Color.White.copy(alpha = .86f), modifier = Modifier.background(Color.Black.copy(alpha = .48f), RoundedCornerShape(8.dp)).padding(8.dp))
                        for ((index, pair) in listOf(tr("网络设置", "Network settings") to android.provider.Settings.ACTION_WIFI_SETTINGS, tr("显示设置", "Display settings") to android.provider.Settings.ACTION_DISPLAY_SETTINGS, tr("声音设置", "Sound settings") to android.provider.Settings.ACTION_SOUND_SETTINGS, tr("系统设置", "System settings") to android.provider.Settings.ACTION_SETTINGS).withIndex()) {
                            val (label, action) = pair
                            DesktopButton(onClick = { quickSelected = index; settings(action) }, Modifier.fillMaxWidth().heightIn(min = 56.dp).focusRequester(quickFocus[index]).onFocusChanged { if (it.isFocused) quickSelected = index }.tracked("quick"), containerColor = Color.Black.copy(alpha = .56f), borderColor = Color.White.copy(alpha = .38f)) { Text(label, color = Color.White) }
                        }
                        DesktopButton(onClick = { refresh++ }, Modifier.fillMaxWidth().heightIn(min = 56.dp).focusRequester(quickFocus[4]).onFocusChanged { if (it.isFocused) quickSelected = 4 }.tracked("quick"), containerColor = Color.Black.copy(alpha = .56f), borderColor = Color.White.copy(alpha = .38f)) { Text(tr("刷新应用与任务", "Refresh apps and tasks"), color = Color.White) }
                        Text(tr("L3 切换鼠标 · R3 游戏原生\n游戏中：Start＋B 返回 · Start＋X 最近任务\n长按 Start＋Select 恢复导航并回主页", "L3: Mouse · R3: Native gamepad\nIn-game: Start + B: Back · Start + X: Recents\nHold Start + Select to return to navigation and Home"), color = Color.White.copy(alpha = .9f), modifier = Modifier.background(Color.Black.copy(alpha = .55f), RoundedCornerShape(10.dp)).padding(9.dp))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = margin), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (compact) tr("A 确定 · B 返回 · L3 鼠标", "A Confirm · B Back · L3 Mouse") else tr("A 确定     B 返回     方向键 / 左摇杆 选择     L3 鼠标     R3 游戏原生", "A Confirm     B Back     D-pad / Left stick Select     L3 Mouse     R3 Native gamepad"), Modifier.weight(1f), fontSize = 12.sp, color = Color.White.copy(alpha = .9f))
                    DesktopButton(onClick = { exit() }, enabled = !state.busy, modifier = Modifier.focusRequester(exitFocus).tracked("footer")) { Text(tr("退出桌面", "Exit desktop"), color = Color.White) }
                }
            }
            if (frame != Rect.Zero) Canvas(Modifier.fillMaxSize()) {
                drawRoundRect(Color(0xc0111724), Offset(frameX - 3.dp.toPx(), frameY - 3.dp.toPx()),
                    Size(frameWidth + 6.dp.toPx(), frameHeight + 6.dp.toPx()), CornerRadius(16.dp.toPx()), style = Stroke(4.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = .94f), Offset(frameX - 3.dp.toPx(), frameY - 3.dp.toPx()),
                    Size(frameWidth + 6.dp.toPx(), frameHeight + 6.dp.toPx()), CornerRadius(16.dp.toPx()), style = Stroke(2.dp.toPx()))
            }
            SnackbarHost(snacks, Modifier.align(Alignment.BottomCenter).padding(bottom = 70.dp))
        }
    }
}

/** Glyph outline stays legible over both the artwork and its colour extension. */
@Composable
private fun DesktopHeaderIcon(vector: ImageVector, description: String) {
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        Icon(vector, null, Modifier.size(28.dp), tint = Color(0xc0111724))
        Icon(vector, description, Modifier.size(24.dp), tint = Color.White)
    }
}

/** Only the shared animated outline indicates controller focus; no additional focus tint. */
@Composable
private fun DesktopButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = Color.Transparent,
    contentColor: Color = Color.White,
    borderColor: Color = Color.Transparent,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    val source = remember { MutableInteractionSource() }
    Row(modifier.clip(shape).background(containerColor).border(1.dp, borderColor, shape)
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(contentPadding), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CompositionLocalProvider(LocalContentColor provides contentColor.copy(alpha = if (enabled) 1f else .4f)) { content() }
    }
}
