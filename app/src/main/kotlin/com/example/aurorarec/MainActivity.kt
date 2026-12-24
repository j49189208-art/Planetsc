package com.lbc.liblcat.planetsc.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import com.lbc.liblcat.planetsc.app.data.SettingsStore
import com.lbc.liblcat.planetsc.app.i18n.Lang
import com.lbc.liblcat.planetsc.app.media.CapturableApp
import com.lbc.liblcat.planetsc.app.media.CapturableApps
import com.lbc.liblcat.planetsc.app.media.CapturableAppsResult
import com.lbc.liblcat.planetsc.app.media.SavedVideo
import com.lbc.liblcat.planetsc.app.media.VideoLibrary
import com.lbc.liblcat.planetsc.app.root.MagiskModule
import com.lbc.liblcat.planetsc.app.root.RootShell
import com.lbc.liblcat.planetsc.app.root.ShizukuBridge
import com.lbc.liblcat.planetsc.app.service.OverlayController
import com.lbc.liblcat.planetsc.app.service.RecordController
import com.lbc.liblcat.planetsc.app.service.RecordPhase
import com.lbc.liblcat.planetsc.app.service.RecordService
import com.lbc.liblcat.planetsc.app.ui.AppPickerDialog
import com.lbc.liblcat.planetsc.app.ui.Caps
import com.lbc.liblcat.planetsc.app.ui.MainScreen
import com.lbc.liblcat.planetsc.app.ui.PendingUndo
import com.lbc.liblcat.planetsc.app.ui.UNDO_WINDOW_MS
import com.lbc.liblcat.planetsc.app.ui.prettyVideoName
import com.lbc.liblcat.planetsc.app.ui.theme.AuroraTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {

    private lateinit var settings: SettingsStore

    /** 权限被拒后，等用户授权完再自动继续发起录屏。 */
    private var pendingStart = false

    /** root/Shizuku 探测结果，后台线程写入，供 startRecording 快速判断。 */
    private var capsState = androidx.compose.runtime.mutableStateOf(Caps())

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data: Intent? = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            try {
                // 必须走 startForegroundService：Android 14+ 要求先有
                // mediaProjection 类型的前台服务，才能调用 getMediaProjection。
                startForegroundService(
                    RecordService.startIntent(this, result.resultCode, data),
                )
            } catch (t: Throwable) {
                post(Lang.f("无法启动录制服务：%s", t.message), error = true)
            }
        } else {
            post(Lang.s("已取消录屏授权"))
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        val audioOk = granted[Manifest.permission.RECORD_AUDIO]
            ?: (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED)
        if (pendingStart) {
            pendingStart = false
            val config = settings.get()
            if (!audioOk && config.usesMic) {
                post(
                    Lang.s("没有麦克风权限，请授权或切换声音来源。"),
                    error = true,
                )
            } else if (config.silentCapture && RootShell.isAvailable()) {
                // 免弹窗路径：授权完直接起服务，不弹录屏框。
                startSilentService()
            } else {
                launchCaptureIntent()
            }
        }
    }

    private val shizukuListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            val ok = grantResult == PackageManager.PERMISSION_GRANTED
            post(
                Lang.s(if (ok) "Shizuku 授权成功" else "Shizuku 授权被拒绝"),
                error = !ok,
            )
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settings = SettingsStore(this)
        Lang.init(this)

        try {
            ShizukuBridge.addResultListener(shizukuListener)
        } catch (_: Throwable) {
        }

        setContent {
            AuroraTheme {
                AppRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 注意：这里不要清理 RecordController 的消息。
        // 权限回调 / 分享返回都可能刚设置了提示，若在此消费掉，顶部横幅会一闪而过。
        // 从系统设置授权悬浮窗返回时，需要重查状态让界面刷新。
        overlayResumeTick++
    }

    /** 每次 onResume 自增，Compose 侧据此重查悬浮窗权限。 */
    private var overlayResumeTick by androidx.compose.runtime.mutableIntStateOf(0)

    override fun onDestroy() {
        try {
            ShizukuBridge.removeResultListener(shizukuListener)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    @Composable
    private fun AppRoot() {
        val config by settings.config.collectAsState()
        val state by RecordController.state.collectAsState()
        val scope = rememberCoroutineScope()

        // caps 用 Activity 字段而不是局部 state：startRecording 在主线程被调用，
        // 需要不阻塞地拿到 root 探测结果。
        val caps by capsState
        var videos by remember { mutableStateOf<List<SavedVideo>>(emptyList()) }
        var refreshKey by remember { mutableIntStateOf(0) }

        // 应用选择器：列表需要查包管理器，放到打开时再加载，避免启动变慢。
        var pickerApps by remember { mutableStateOf<List<CapturableApp>?>(null) }
        var showPicker by remember { mutableStateOf(false) }

        // 已安装应用清单，用于把 targetUids 还原成名字显示在录制键下方。
        // 启动时后台加载一次，之后复用。
        var allApps by remember { mutableStateOf<List<CapturableApp>>(emptyList()) }
        // 扫描诊断，选择器里显示「扫描到 N 个应用」，便于判断是否被系统限制。
        var scanInfo by remember { mutableStateOf<CapturableAppsResult?>(null) }
        LaunchedEffect(Unit) {
            val result = withContext(Dispatchers.IO) {
                CapturableApps.list(this@MainActivity)
            }
            allApps = result.apps
            scanInfo = result
        }
        val selectedApps = remember(config.targetUids, allApps) {
            val byUid = allApps.associateBy { it.uid }
            config.targetUids.mapNotNull { byUid[it] }
        }

        // 悬浮窗权限。用户去系统设置授权后返回，需要重新检查一次。
        //
        // 之前的写法是 `remember { mutableIntStateOf(overlayResumeTick) }`：
        // remember 只在首次组合时取一次值，onResume 自增 overlayResumeTick 后
        // overlayCheckKey 根本不会跟着变，于是「去系统设置授予悬浮窗权限再返回」
        // 这个流程永远不会重新检查权限，悬浮条也就永远挂不出来。
        // 现在把 overlayResumeTick 直接作为 LaunchedEffect 的 key。
        var overlayAllowed by remember { mutableStateOf(false) }
        var overlayCheckKey by remember { mutableIntStateOf(0) }
        LaunchedEffect(overlayResumeTick, overlayCheckKey) {
            val allowed = android.provider.Settings.canDrawOverlays(this@MainActivity)
            overlayAllowed = allowed
            // 一进 App 就挂出待机态悬浮球：用户希望在别的应用里也能随手开始录制，
            // 而不是先回到本应用点录制。有权限才挂，没权限等用户去授权。
            if (allowed) {
                OverlayController.attach(this@MainActivity)
            }
        }

        // 能力探测要跑 root 命令，必须放到 IO 线程，否则首帧会卡住。
        LaunchedEffect(Unit) {
            capsState.value = withContext(Dispatchers.IO) {
                val rooted = RootShell.isAvailable()
                Caps(
                    rootAvailable = rooted,
                    privilegedAudio = RootShell.hasPrivilegedAudioCapture(this@MainActivity),
                    shizuku = ShizukuBridge.status(this@MainActivity),
                    rootType = if (rooted) RootShell.implementation() else "",
                    rootHint = if (rooted) "" else (RootShell.lastReason() ?: ""),
                    remoteSubmixHal = if (rooted) RootShell.hasRemoteSubmixHal() else false,
                )
            }
        }

        // 录制结束后相册里会多一条，靠 phase 变化触发刷新。
        LaunchedEffect(refreshKey, state.phase) {
            if (state.phase == RecordPhase.IDLE) {
                videos = withContext(Dispatchers.IO) {
                    VideoLibrary.list(this@MainActivity)
                }
            }
        }

        // ---- 可撤销删除 ----
        //
        // 点删除时先只把录像挂起：界面立刻看不到它，但 MediaStore 里的条目还在，
        // 倒计时内点「撤销」就是把挂起状态清掉（什么都没删）。
        // 倒计时结束才真正删，并刷新列表。
        //
        // 若在挂起期间又删了别的录像，就先把上一批立刻落盘再挂起新的：
        // 只允许存在一份可撤销状态，横幅也只有一条。
        var pendingUndo by remember { mutableStateOf<PendingUndo?>(null) }
        var undoToken by remember { mutableIntStateOf(0) }

        fun commitPendingUndo(pending: PendingUndo) {
            pendingUndo = null
            scope.launch {
                withContext(Dispatchers.IO) {
                    pending.videos.forEach { deleteVideo(it) }
                }
                refreshKey++
            }
        }

        fun requestDelete(list: List<SavedVideo>) {
            if (list.isEmpty()) return
            // 撤销横幅要占掉横幅那一个位置，所以把「已保存到相册」这类旧提示消费掉；
            // 否则撤销横幅走完（5s 后）那条旧提示会重新冒出来。
            RecordController.consumeMessage()
            // 先落盘上一批（如有），避免两份待撤销并存。
            pendingUndo?.let { commitPendingUndo(it) }
            undoToken += 1
            pendingUndo = PendingUndo(
                message = if (list.size == 1) {
                    Lang.f("已删除 %s", prettyVideoName(list[0].displayName))
                } else {
                    Lang.f("已删除 %d 个录像", list.size)
                },
                token = undoToken,
                videos = list,
            )
        }

        // 倒计时：pendingUndo 换一批就重启，撤销（置 null）就自然取消。
        LaunchedEffect(pendingUndo?.token) {
            val pending = pendingUndo ?: return@LaunchedEffect
            delay(UNDO_WINDOW_MS.toLong())
            commitPendingUndo(pending)
        }

        val pendingIds = pendingUndo?.videos?.map { it.uri }?.toSet() ?: emptySet()
        val visibleVideos = videos.filterNot { it.uri in pendingIds }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(Modifier.safeDrawingPadding()) {
                MainScreen(
                    state = state,
                    config = config,
                    caps = caps,
                    videos = visibleVideos,
                    onStart = ::startRecording,
                    onStop = {
                        startService(
                            Intent(this@MainActivity, RecordService::class.java)
                                .setAction(RecordService.ACTION_STOP),
                        )
                    },
                    onTogglePause = {
                        val action = if (state.phase == RecordPhase.PAUSED) {
                            RecordService.ACTION_RESUME
                        } else {
                            RecordService.ACTION_PAUSE
                        }
                        startService(
                            Intent(this@MainActivity, RecordService::class.java)
                                .setAction(action),
                        )
                    },
                    onChangeConfig = { transform -> settings.update(transform) },
                    onRefreshVideos = { refreshKey++ },
                    onExportModule = {
                        scope.launch {
                            val uri = withContext(Dispatchers.IO) { exportModule() }
                            if (uri != null) {
                                post(Lang.s("特权模块已保存到 下载/Planetsc"))
                                shareFile(uri, "application/zip")
                            } else {
                                post(Lang.s("生成特权模块失败"), error = true)
                            }
                        }
                    },
                    onRequestShizuku = {
                        if (!ShizukuBridge.requestPermission()) {
                            post(Lang.s("Shizuku 未运行或已授权"), error = true)
                        }
                        capsState.value =
                            caps.copy(shizuku = ShizukuBridge.status(this@MainActivity))
                    },
                    // 删除走「可撤销」流程：这里只挂起，倒计时结束才真正落盘。
                    onDeleteVideos = { list -> requestDelete(list) },
                    onShareVideos = { list -> shareFiles(list) },
                    pendingUndo = pendingUndo,
                    onUndoDelete = { pendingUndo = null },
                    onOpenVideoUri = { uri -> openInGallery(uri) },
                    onDismissMessage = { RecordController.consumeMessage() },
                    overlayAllowed = overlayAllowed,
                    onRequestOverlay = {
                        if (android.provider.Settings.canDrawOverlays(this@MainActivity)) {
                            overlayCheckKey++
                            post(Lang.s("悬浮控制条已授权"))
                        } else {
                            try {
                                startActivity(
                                    Intent(
                                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        android.net.Uri.parse("package:$packageName"),
                                    ),
                                )
                            } catch (t: Throwable) {
                                post(Lang.f("无法打开悬浮窗设置：%s", t.message), error = true)
                            }
                        }
                    },
                    onOpenAppPicker = {
                        scope.launch {
                            // 优先复用启动时已加载的清单，避免每次打开都扫一遍包管理器。
                            if (allApps.isEmpty()) {
                                val result = withContext(Dispatchers.IO) {
                                    CapturableApps.list(this@MainActivity)
                                }
                                allApps = result.apps
                                scanInfo = result
                            }
                            pickerApps = allApps
                            showPicker = true
                        }
                    },
                    selectedApps = selectedApps,
                )

                if (showPicker) {
                    AppPickerDialog(
                        apps = pickerApps ?: emptyList(),
                        selected = config.targetUids,
                        scanInfo = scanInfo,
                        onConfirm = { picked ->
                            settings.update { current -> current.copy(targetUids = picked) }
                            showPicker = false
                        },
                        onDismiss = { showPicker = false },
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ 录屏

    private fun startRecording() {
        val config = settings.get()

        // 免弹窗路径：不碰 MediaProjection，直接起服务去跑 root screenrecord。
        // 必须先判断，否则会先弹出授权框，免弹窗的意义就没了。
        // 用已探测缓存的值，避免在主线程同步跑 su（可能阻塞数秒导致 ANR）。
        if (config.silentCapture && capsState.value.rootAvailable) {
            val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (config.usesMic && !granted) {
                pendingStart = true
                permissionLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                return
            }
            startSilentService()
            return
        }

        val missing = mutableListOf<String>()

        // 麦克风：只有选了含麦克风的音源才必须授权。
        if (config.usesMic &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            missing += Manifest.permission.RECORD_AUDIO
        }
        // 通知：前台服务要显示通知，13+ 需要显式授权。
        // 媒体读取：录像列表要靠它查询 MediaStore，否则列表永远是空的。
        // 这两项与麦克风无关，之前只在需要麦克风时才申请，导致「仅系统内录」下
        // 一个权限都拿不到，列表一直显示「还没有录像」。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                missing += Manifest.permission.POST_NOTIFICATIONS
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                missing += Manifest.permission.READ_MEDIA_VIDEO
            }
        }

        if (missing.isNotEmpty()) {
            pendingStart = true
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        launchCaptureIntent()
    }

    /** 不经过 MediaProjection，直接把服务拉起来跑 root 录制。 */
    private fun startSilentService() {
        try {
            startForegroundService(
                Intent(this, RecordService::class.java)
                    .setAction(RecordService.ACTION_START)
                    .putExtra(RecordService.EXTRA_SILENT, true),
            )
        } catch (t: Throwable) {
            post(Lang.f("无法启动免弹窗录制：%s", t.message), error = true)
        }
    }

    private fun launchCaptureIntent() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            captureLauncher.launch(manager.createScreenCaptureIntent())
        } catch (t: Throwable) {
            post(Lang.f("无法打开录屏授权：%s", t.message), error = true)
        }
    }

    // -------------------------------------------------------------- 录像操作

    private fun deleteVideo(video: SavedVideo): Boolean = try {
        contentResolver.delete(video.uri, null, null) > 0
    } catch (_: Throwable) {
        false
    }

    private fun exportModule(): Uri? {
        val zip = MagiskModule.build(this) ?: return null
        return MagiskModule.saveToDownloads(this, zip)
    }

    /**
     * 跳到系统相册/播放器观看某段录像。
     *
     * 先用 ACTION_VIEW + 具体 uri 打开那一条（相册/系统播放器会直接播它）；
     * 若没有应用能接管单个视频，退一步打开「相册」列表本身，而不是只弹一个报错。
     */
    private fun openInGallery(uriString: String) {
        val uri = Uri.parse(uriString)
        val direct = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(direct)
            return
        } catch (_: Throwable) {
        }
        try {
            // 退路：打开系统媒体库里的视频集合（相册列表）。
            startActivity(
                Intent(Intent.ACTION_VIEW, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).apply {
                    setType("video/*")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            )
        } catch (t: Throwable) {
            post(Lang.f("无法打开相册：%s", t.message), error = true)
        }
    }

    private fun shareFile(uri: Uri, mime: String) {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, Lang.s("分享")))
        } catch (t: Throwable) {
            post(Lang.f("分享失败：%s", t.message), error = true)
        }
    }

    /**
     * 分享一条或多条录像。
     *
     * 单条复用 [shareFile]（ACTION_SEND）；多条必须用 ACTION_SEND_MULTIPLE 并带
     * `EXTRA_STREAM` 的 Uri 列表，否则接收方只能拿到第一条。
     * 同样加 FLAG_GRANT_READ_URI_PERMISSION，否则对方应用读不到我们的 media uri。
     */
    private fun shareFiles(list: List<SavedVideo>) {
        if (list.isEmpty()) return
        if (list.size == 1) {
            shareFile(list[0].uri, "video/mp4")
            return
        }
        try {
            val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "video/*"
                putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM,
                    ArrayList<Uri>(list.map { it.uri }),
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, Lang.s("分享")))
        } catch (t: Throwable) {
            post(Lang.f("分享失败：%s", t.message), error = true)
        }
    }

    // ------------------------------------------------------------------ 提示

    /** 所有提示统一走状态总线，界面顶部横幅显示。 */
    private fun post(message: String, error: Boolean = false) {
        RecordController.update { it.copy(message = message, isError = error) }
    }
}
