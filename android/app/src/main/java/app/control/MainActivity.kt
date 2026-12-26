package app.control

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.control.claude.ChatScreen
import app.control.claude.SessionsScreen
import app.control.home.Clock
import app.control.home.HomeScreen
import app.control.laptop.ControlScreen
import app.control.net.Link
import app.control.net.OpException
import app.control.nonton.NontonScreen
import app.control.pairing.PairLink
import app.control.pairing.PairPanel
import app.control.pairing.PairingHelp
import app.control.remote.RemoteScreen
import app.control.screen.ScreenScreen
import app.control.service.WatchService
import app.control.terminal.TerminalScreen
import app.control.ui.Big
import app.control.ui.ControlTheme
import app.control.ui.EaseDrawer
import app.control.ui.EaseOut
import app.control.ui.LocalSheet
import app.control.ui.Mark
import app.control.ui.Pill
import app.control.ui.SheetHost
import app.control.ui.SheetState
import app.control.ui.Type
import app.control.ui.palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private const val LOCK_AFTER = 60_000L

enum class Page { Home, Sessions, Chat, Terminal, Screen, Nonton, Remote, Control }

class MainActivity : FragmentActivity() {
    private var unlocked by mutableStateOf(false)
    private var pairLink by mutableStateOf<PairLink?>(null)
    private var openRequest by mutableStateOf<Pair<String, String>?>(null)
    private var leftAt = 0L
    private var prompting = false
    private var home by mutableStateOf(true)

    /** Diisi halaman Remote dan Nonton: tombol volume HP mengatur suara laptop. */
    private var volumeKeys: ((Int) -> Unit)? = null

    private fun volumeStep(code: Int) = when (code) { KeyEvent.KEYCODE_VOLUME_UP -> 1; KeyEvent.KEYCODE_VOLUME_DOWN -> -1; else -> 0 }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val step = volumeStep(keyCode)
        val use = volumeKeys?.takeIf { step != 0 && unlocked } ?: return super.onKeyDown(keyCode, event)
        use(step)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent) =
        if (volumeKeys != null && volumeStep(keyCode) != 0) true else super.onKeyUp(keyCode, event)
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { WatchService.sync(app) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        if (savedInstanceState == null) handle(intent)
        setContent {
            val look = app.look
            ControlTheme(look.palette) {
                val p = palette
                val view = androidx.compose.ui.platform.LocalView.current
                // Di beranda dan layar kunci, status bar berada di atas wallpaper yang digelapkan
                val onWall = (!unlocked || home) && look.wallpaper != null
                LaunchedEffect(p.light, onWall) {
                    WindowCompat.getInsetsController(window, view).apply { isAppearanceLightStatusBars = p.light && !onWall; isAppearanceLightNavigationBars = p.light }
                }
                Box(Modifier.fillMaxSize().background(p.bg)) { if (unlocked) Main() else Locked() }
            }
        }
    }

    @Composable
    private fun Locked() {
        val wall = app.look.wallpaper
        Box(Modifier.fillMaxSize()) {
            wall?.let { Image(it, null, Modifier.fillMaxSize().blur(28.dp).drawWithContent { drawContent(); drawRect(Color.Black, alpha = .5f) }, contentScale = ContentScale.Crop) }
            Mark(
                44.dp, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 20.dp),
                if (wall != null) Color.White else palette.text, if (wall != null) Color.White else palette.accent,
            )
            Box(Modifier.align(BiasAlignment(0f, -.35f)).padding(horizontal = 32.dp)) { Clock(0, wall == null) }
            Pill("Buka", ::unlock, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 48.dp).width(180.dp), bg = palette.raised.copy(alpha = .9f))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent) {
        PairLink.parse(i.data)?.let { pairLink = it }
        val s = i.getStringExtra("session")
        val cwd = i.getStringExtra("cwd")
        if (s != null && cwd != null) openRequest = s to cwd
    }

    override fun onStart() {
        super.onStart()
        if (unlocked && SystemClock.elapsedRealtime() - leftAt > LOCK_AFTER) unlocked = false
        if (!unlocked) unlock()
    }

    override fun onStop() {
        super.onStop()
        leftAt = SystemClock.elapsedRealtime()
    }

    private fun unlock() {
        if (prompting) return
        // Tanpa kunci layar di HP tidak ada yang bisa diminta
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) { unlocked = true; return }
        prompting = true
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { prompting = false; unlocked = true }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { prompting = false }
        }).authenticate(
            BiometricPrompt.PromptInfo.Builder().setTitle("Buka me-mote").setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL).build(),
        )
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Composable
    private fun Main() {
        val conn = app.conn
        val claude = app.claude
        val link by conn.link.collectAsStateWithLifecycle()
        // App sempat terkunci selagi suara laptop diputar: kembali ke halamannya
        val stack = remember { mutableStateListOf(Page.Home).apply { if (app.player.active) add(Page.Nonton) } }
        val sheet = remember { SheetState() }
        var notice by remember { mutableStateOf<String?>(null) }
        val onError: (String) -> Unit = { notice = it }
        LaunchedEffect(notice) { if (notice != null) { delay(4000); notice = null } }

        fun go(p: Page) { if (stack.last() != p) stack += p }
        fun back() {
            if (stack.last() == Page.Chat) claude.leave()
            if (stack.last() == Page.Nonton) app.player.stop()
            if (stack.size > 1) stack.removeAt(stack.lastIndex)
        }

        CompositionLocalProvider(LocalSheet provides sheet) {
            LaunchedEffect(pairLink) {
                val l = pairLink ?: return@LaunchedEffect
                sheet.content = { PairPanel(l) { sheet.hide(); WatchService.sync(app) } }
                pairLink = null
            }
            if (link == Link.Unpaired) {
                home = false
                LaunchedEffect(Unit) { while (stack.size > 1) stack.removeAt(stack.lastIndex) }
                PairingHelp()
            } else {
                val features by conn.features.collectAsStateWithLifecycle()
                LaunchedEffect("claude" in features) { if (WatchService.enabled(app)) askNotifications() }
                LaunchedEffect(openRequest) {
                    val (s, cwd) = openRequest ?: return@LaunchedEffect
                    conn.link.first { it == Link.Online }
                    try { claude.open(s, cwd); go(Page.Chat) } catch (e: OpException) { onError(e.message!!) }
                    openRequest = null
                }
                BackHandler(stack.size > 1) { back() }
                val page = stack.last()
                home = page == Page.Home
                val depth = stack.size
                AnimatedContent(
                    page to depth,
                    transitionSpec = {
                        if (targetState.second > initialState.second)
                            (slideInVertically(tween(280, easing = EaseDrawer)) { it / 12 } + fadeIn(tween(180))) togetherWith fadeOut(tween(120))
                        else fadeIn(tween(160)) togetherWith (slideOutVertically(tween(200, easing = EaseOut)) { it / 12 } + fadeOut(tween(140)))
                    }, contentKey = { it.first }, label = "halaman",
                ) { (to, _) ->
                    val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
                    // Beranda mengatur status bar sendiri karena wallpaper-nya sampai ke tepi atas
                    val pad = when (to) {
                        Page.Home -> Modifier.navigationBarsPadding().imePadding()
                        Page.Chat, Page.Control -> Modifier.statusBarsPadding().imePadding()
                        Page.Screen -> if (land) Modifier.imePadding() else Modifier.systemBarsPadding().imePadding()
                        Page.Nonton -> Modifier.imePadding()
                        else -> Modifier.systemBarsPadding().imePadding()
                    }
                    Box(Modifier.fillMaxSize().background(palette.bg).then(pad)) {
                        when (to) {
                            Page.Home -> HomeScreen(::go, onError)
                            Page.Sessions -> SessionsScreen(::go, ::back, onError)
                            Page.Chat -> {
                                // Ditahan supaya isinya tidak hilang saat animasi keluar
                                var held by remember { mutableStateOf(claude.chat) }
                                claude.chat?.let { held = it }
                                held?.let { ChatScreen(it, ::back, onError) }
                            }
                            Page.Terminal -> TerminalScreen(::back, onError)
                            Page.Screen -> ScreenScreen(::back, onError)
                            Page.Nonton -> NontonScreen(::back, onError) { volumeKeys = it }
                            Page.Remote -> RemoteScreen(::back, onError) { volumeKeys = it }
                            Page.Control -> ControlScreen(::back, onError, ::askNotifications) { go(Page.Screen) }
                        }
                    }
                }
                Immersive(page == Page.Nonton || page == Page.Screen && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE)
            }
            SheetHost(sheet)
            Notice(notice) { notice = null }
        }
    }

    /** Layar laptop memakai seluruh layar HP saat landscape, dan selalu di halaman Nonton. */
    @Composable
    private fun Immersive(on: Boolean) {
        val view = androidx.compose.ui.platform.LocalView.current
        LaunchedEffect(on) {
            WindowCompat.getInsetsController(window, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (on) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    @Composable
    private fun Notice(text: String?, onClose: () -> Unit) {
        var last by remember { mutableStateOf("") }
        if (text != null) last = text
        AnimatedVisibility(text != null, enter = slideInVertically(tween(280, easing = EaseDrawer)) { -it } + fadeIn(tween(140)), exit = slideOutVertically(tween(180, easing = EaseOut)) { -it } + fadeOut(tween(140))) {
            Text(
                last,
                Modifier.statusBarsPadding().padding(12.dp).fillMaxWidth().clickable(onClick = onClose).clip(Big).background(palette.raised).padding(horizontal = 20.dp, vertical = 16.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = Type.label,
            )
        }
    }
}
