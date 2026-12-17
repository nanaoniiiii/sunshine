package com.alkaidlab.sunshine.ui.components

import com.alkaidlab.sunshine.i18n.tr
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.alkaidlab.sunshine.BuildConfig
import com.alkaidlab.sunshine.update.AppUpdater
import kotlinx.coroutines.launch

@Composable
fun AppUpdateCard() {
    val state by AppUpdater.state.collectAsState()
    SectionCard(tr("软件更新", "Software updates"), Icons.Default.SystemUpdate) {
        Text(tr("当前版本 ${BuildConfig.VERSION_NAME}", "Current version ${BuildConfig.VERSION_NAME}"), style = MaterialTheme.typography.bodyMedium)
        Text(state.message, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = { AppUpdater.open() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (state.ready) tr("安装已下载的更新", "Install downloaded update") else if (state.release != null) tr("查看新版本", "View new version") else tr("检查更新", "Check for updates"))
        }
        Text(tr("启动时和后台定期检查官网更新，发现后通知；在应用内下载安装。历史版本保留在 GitHub。", "Check the official site at startup and periodically in the background. Updates appear in notifications and can be installed in the app. Older releases are on GitHub."),
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun AppUpdateDialog() {
    val open by AppUpdater.dialogOpen.collectAsState()
    if (!open) return
    val context = LocalContext.current
    val state by AppUpdater.state.collectAsState()
    val scope = rememberCoroutineScope()
    var installing by remember { mutableStateOf(false) }
    fun install() {
        scope.launch {
            installing = true
            try {
                val file = AppUpdater.installationFile() ?: return@launch
                context.startActivity(com.alkaidlab.sunshine.update.UpdateInstaller.intent(context, file))
            } catch (e: Exception) { AppUpdater.installationError(tr("无法打开安装界面：${e.message}", "Could not open the installer: ${e.message}")) }
            finally { installing = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else AppUpdater.installationError(tr("请允许 Sunshine 安装更新后，再点安装更新。", "Allow Sunshine to install updates, then tap Install update again."))
    }
    LaunchedEffect(Unit) { if (state.release == null) AppUpdater.checkNow() }
    AlertDialog(onDismissRequest = { AppUpdater.dismiss() },
        title = { Text(state.release?.let { "Sunshine ${it.tag}" } ?: tr("软件更新", "Software updates")) },
        text = { Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr("当前版本 ${BuildConfig.VERSION_NAME}", "Current version ${BuildConfig.VERSION_NAME}"))
            Text(state.message)
            if (state.downloading) {
                if (state.progress >= 0) {
                    LinearProgressIndicator(progress = state.progress / 100f, modifier = Modifier.fillMaxWidth())
                    Text("${state.progress}%")
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = { AppUpdater.cancelDownload() }) { Text(tr("暂停下载，保留断点", "Pause download and keep progress")) }
            }
            state.release?.let { release ->
                val size = if (release.size > 0) " · ${"%.1f".format(release.size / 1048576.0)} MB" else ""
                Text(tr("${release.name}$size${if (release.prerelease) " · 预览版" else ""}", "${release.name}$size${if (release.prerelease) " · Preview" else ""}"), style = MaterialTheme.typography.bodySmall)
                if (release.notes.isNotBlank()) Text(release.notes)
            }
            if (state.ready) {
                Text(tr("安装会重启 Sunshine，当前串流将断开。已开启“开机即连”时，更新后服务自动恢复。", "Installing restarts Sunshine and disconnects active streams. If Connect on boot is on, the service restarts automatically after the update."), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { AppUpdater.download(force = true) }) { Text(tr("重新下载", "Download again")) }
            }
        } },
        confirmButton = {
            Button(enabled = !state.checking && !state.downloading && !installing, onClick = {
                when {
                    state.ready -> {
                        if (context.packageManager.canRequestPackageInstalls()) install()
                        else try { permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }
                        catch (e: Exception) { AppUpdater.installationError(tr("无法打开安装授权：${e.message}", "Could not open the installation permission screen: ${e.message}")) }
                    }
                    state.release != null -> AppUpdater.download()
                    else -> AppUpdater.checkNow()
                }
            }) { Text(when { installing -> tr("正在校验…", "Verifying…"); state.ready -> tr("安装更新", "Install update"); state.downloading -> tr("正在下载…", "Downloading…"); state.checking -> tr("正在检查…", "Checking…"); state.release != null && state.downloadedBytes > 0 -> tr("继续下载", "Resume download"); state.release != null -> tr("下载更新", "Download update"); else -> tr("重新检查", "Check again") }) }
        },
        dismissButton = { TextButton(onClick = { AppUpdater.dismiss() }) { Text(tr("关闭", "Close")) } })
}
