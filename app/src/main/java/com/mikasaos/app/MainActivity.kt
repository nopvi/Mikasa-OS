package com.mikasaos.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.mikasaos.app.runtime.ChrootManager
import com.mikasaos.app.runtime.ParrotInstaller
import com.mikasaos.app.runtime.TerminalKind
import com.mikasaos.app.ui.ImmersiveMode
import com.mikasaos.app.ui.TerminalLogView
import com.mikasaos.app.x11.X11InputController
import com.mikasaos.app.x11.X11ServiceClient
import com.termux.x11.LorieView
import com.termux.x11.MainActivity as TermuxMainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class MainActivity : AppCompatActivity() {

    private lateinit var installer: ParrotInstaller
    private lateinit var chrootManager: ChrootManager
    private var x11Client: X11ServiceClient? = null
    private var desktopView: LorieView? = null
    private var desktopRunning = false
    private var desktopStarting = false
    private val volumeTaps = mutableListOf<Long>()
    private var lastBackPress = 0L

    private lateinit var root: FrameLayout
    private lateinit var setupScroll: NestedScrollView
    private lateinit var terminal: TerminalLogView
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var progress: ProgressBar
    private lateinit var flavorGroup: RadioGroup
    private lateinit var installButton: Button
    private lateinit var launchButton: Button
    private lateinit var desktopOverlay: LinearLayout
    private lateinit var launchStatus: TextView
    private lateinit var menuButton: TextView
    private lateinit var menuPanel: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installer = ParrotInstaller(applicationContext)
        chrootManager = ChrootManager(applicationContext)
        ImmersiveMode.apply(this)
        buildUi()
        checkInitialState()
    }

    override fun onResume() {
        super.onResume()
        ImmersiveMode.reapply(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) ImmersiveMode.reapply(this)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            val now = SystemClock.elapsedRealtime()
            volumeTaps.add(now)
            volumeTaps.removeAll { now - it > 3000L }
            if (volumeTaps.size >= 5) {
                volumeTaps.clear()
                runOnUiThread(::toggleMenu)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onBackPressed() {
        if (desktopRunning) {
            showMenu(true)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackPress < 2000L) finishAffinity() else {
            lastBackPress = now
            Toast.makeText(this, "Press back again to exit MikasaOS", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        chrootManager.stop()
        x11Client?.disconnect()
        super.onDestroy()
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(resources.getColor(R.color.mikasa_black, null)) }

        setupScroll = NestedScrollView(this).apply {
            setBackgroundColor(resources.getColor(R.color.mikasa_black, null))
            setPadding(dp(20), dp(32), dp(20), dp(28))
        }
        val setupContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setupScroll.addView(setupContent)

        setupContent.addView(label("MikasaOS", 29f, R.color.mikasa_text, true))
        setupContent.addView(label("ParrotOS running directly on Android", 13f, R.color.mikasa_muted).apply {
            setPadding(0, dp(2), 0, dp(18))
        })

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(resources.getColor(R.color.mikasa_surface, null))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        statusTitle = label("Checking device", 16f, R.color.mikasa_text, true)
        statusDetail = label("Waiting for installer state...", 12f, R.color.mikasa_muted).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, dp(9))
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        statusCard.addView(statusTitle)
        statusCard.addView(statusDetail)
        statusCard.addView(progress, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = dp(2)
        })
        setupContent.addView(statusCard)

        setupContent.addView(label("DESKTOP EDITION", 11f, R.color.mikasa_green, true).apply {
            setPadding(0, dp(18), 0, dp(6))
        })
        val flavors = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            id = View.generateViewId()
        }
        flavorGroup = flavors
        ParrotInstaller.Desktop.entries.forEach { desktop ->
            flavors.addView(RadioButton(this).apply {
                text = desktop.label
                id = View.generateViewId()
                isChecked = desktop == ParrotInstaller.Desktop.XFCE
                setTextColor(resources.getColor(R.color.mikasa_text, null))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            })
        }
        setupContent.addView(flavors)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, dp(12))
        }
        installButton = button("Install ParrotOS", enabled = true).also {
            it.layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        }
        launchButton = button("Open desktop", enabled = false).also {
            it.layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(8) }
        }
        actions.addView(installButton)
        actions.addView(launchButton)
        setupContent.addView(actions)

        val creditsButton = Button(this).apply {
            text = "Credits & Acknowledgements"
            setTextColor(resources.getColor(R.color.mikasa_accent, null))
            setBackgroundColor(Color.TRANSPARENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, 0)
            setOnClickListener { startActivity(Intent(this@MainActivity, CreditsActivity::class.java)) }
        }
        setupContent.addView(creditsButton)

        setupContent.addView(label("INSTALL LOG", 11f, R.color.mikasa_green, true).apply {
            setPadding(0, dp(12), 0, dp(6))
        })
        terminal = TerminalLogView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(360))
        }
        setupContent.addView(terminal)

        desktopOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(resources.getColor(R.color.mikasa_black, null))
            isVisible = false
        }
        launchStatus = label("Preparing ParrotOS desktop...", 15f, R.color.mikasa_text, true)
        desktopOverlay.addView(launchStatus)
        desktopOverlay.addView(ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(16) }
        })

        menuButton = TextView(this).apply {
            text = "⋮"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(resources.getColor(R.color.mikasa_text, null))
            setBackgroundColor(Color.argb(150, 10, 14, 22))
            setPadding(dp(12), dp(2), dp(12), dp(8))
            alpha = 0.45f
            isVisible = false
            setOnClickListener { toggleMenu() }
        }
        menuPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(235, 10, 14, 22))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isVisible = false
        }
        menuButton.layoutParams = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(14)
            rightMargin = dp(14)
        }
        menuPanel.layoutParams = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(58)
            rightMargin = dp(14)
        }

        root.addView(setupScroll, MATCH, MATCH)
        root.addView(desktopOverlay, MATCH, MATCH)
        root.addView(menuPanel)
        root.addView(menuButton)
        setContentView(root)

        installButton.setOnClickListener {
            val selected = findViewById<RadioButton>(flavorGroup.checkedRadioButtonId)
            val flavor = ParrotInstaller.Desktop.entries
                .firstOrNull { it.label == selected?.text?.toString() }
                ?: ParrotInstaller.Desktop.XFCE
            installParrot(flavor)
        }
        launchButton.setOnClickListener { startDesktop() }
        addMenuActions()
    }

    private fun addMenuActions() {
        val actions = listOf(
            "Keyboard" to {
                TermuxMainActivity.toggleKeyboardVisibility(this)
                hideMenu()
            },
            "Android home" to {
                hideMenu()
                val home = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(home)
            },
            "Restart desktop" to {
                hideMenu()
                restartDesktop()
            },
            "Credits" to {
                hideMenu()
                startActivity(Intent(this, CreditsActivity::class.java))
            },
            "Exit MikasaOS" to {
                finishAffinity()
            },
        )
        actions.forEach { (title, action) ->
            menuPanel.addView(Button(this).apply {
                text = title
                isAllCaps = false
                setTextColor(resources.getColor(R.color.mikasa_text, null))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setBackgroundColor(Color.TRANSPARENT)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(4), dp(10), dp(4))
                setOnClickListener { action() }
            })
        }
    }

    private fun checkInitialState() {
        lifecycleScope.launch(Dispatchers.IO) {
            val ready = installer.isReady()
            withContext(Dispatchers.Main) {
                if (ready) {
                    log("ParrotOS installation found.", TerminalKind.SUCCESS)
                    launchButton.isEnabled = true
                    installButton.text = "Reinstall ParrotOS"
                    startDesktop()
                } else {
                    log("MikasaOS setup — ParrotOS is not installed yet.", TerminalKind.INFO)
                    checkRoot()
                }
            }
        }
    }

    private fun checkRoot() {
        lifecycleScope.launch(Dispatchers.IO) {
            log("su -c id -u", TerminalKind.COMMAND)
            val hasRoot = runCatching { installer.executeRootCheck() }.getOrDefault(false)
            withContext(Dispatchers.Main) {
                if (hasRoot) {
                    statusTitle.text = "Ready to install"
                    statusDetail.text = "Root access granted — choose a desktop edition."
                    log("Root access granted.", TerminalKind.SUCCESS)
                    installButton.isEnabled = true
                } else {
                    statusTitle.text = "Root access required"
                    statusDetail.text = "Grant su access to MikasaOS, then retry."
                    log("Root access denied. Grant su permission in your root manager.", TerminalKind.ERROR)
                    installButton.isEnabled = false
                }
            }
        }
    }

    private fun installParrot(flavor: ParrotInstaller.Desktop) {
        if (desktopStarting) return
        installButton.isEnabled = false
        launchButton.isEnabled = false
        terminal.clear()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                installer.install(
                    flavor,
                    onLog = { message, kind -> log(message, kind) },
                    onStep = { step ->
                        runOnUiThread {
                            progress.progress = step.percent
                            statusTitle.text = step.title
                            statusDetail.text = "Installing ParrotOS ${flavor.label}"
                        }
                    },
                )
                withContext(Dispatchers.Main) {
                    launchButton.isEnabled = true
                    installButton.isEnabled = true
                    startDesktop()
                }
            } catch (error: Exception) {
                log("Installation failed: ${error.message ?: error::class.simpleName}", TerminalKind.ERROR)
                withContext(Dispatchers.Main) {
                    statusTitle.text = "Installation failed"
                    statusDetail.text = "Review the log below and retry."
                    installButton.isEnabled = true
                    launchButton.isEnabled = installer.isReady()
                }
            }
        }
    }

    private fun startDesktop() {
        if (desktopStarting || desktopRunning) return
        desktopStarting = true
        desktopOverlay.isVisible = true
        launchStatus.text = "Starting ParrotOS desktop..."
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val view = prepareLorieView()
                attachRenderer(view)
                val rendererDeadline = SystemClock.elapsedRealtime() + 6000L
                while (!view.connected() && SystemClock.elapsedRealtime() < rendererDeadline) {
                    Thread.sleep(50)
                }
                if (!view.connected()) throw IllegalStateException("Display renderer did not become ready")

                log("chroot: mounting ParrotOS runtime", TerminalKind.COMMAND)
                chrootManager.ensureMounts()
                chrootManager.startDesktop(installer.installedDesktop()) { line ->
                    log(line, TerminalKind.DETAIL)
                }
                withContext(Dispatchers.Main) {
                    launchStatus.text = "Waiting for ${installer.installedDesktop().label} session..."
                }
                if (!chrootManager.awaitDesktopReady(installer.installedDesktop())) {
                    throw IllegalStateException("ParrotOS desktop session did not start")
                }
                withContext(Dispatchers.Main) {
                    setupScroll.visibility = View.GONE
                    desktopOverlay.visibility = View.GONE
                    menuButton.isVisible = true
                    desktopView = view
                    desktopRunning = true
                    log("ParrotOS desktop is running.", TerminalKind.SUCCESS)
                    ImmersiveMode.reapply(this@MainActivity)
                }
            } catch (error: Exception) {
                log("Desktop start failed: ${error.message ?: error::class.simpleName}", TerminalKind.ERROR)
                withContext(Dispatchers.Main) {
                    desktopOverlay.visibility = View.GONE
                    setupScroll.visibility = View.VISIBLE
                    menuButton.isVisible = false
                    hideMenu()
                    statusTitle.text = "Could not start desktop"
                    statusDetail.text = "Review the install log and try again."
                }
            } finally {
                desktopStarting = false
            }
        }
    }

    private suspend fun prepareLorieView(): LorieView = suspendCancellableCoroutine { continuation ->
        runOnUiThread {
            try {
                val shim = TermuxMainActivity.getInstance()
                shim.initLorieView(this@MainActivity)
                val view = shim.lorieView
                val resumed = AtomicBoolean(false)
                val complete = {
                    if (resumed.compareAndSet(false, true)) continuation.resume(view)
                }
                view.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = complete()
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = complete()
                    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                })
                if (view.holder.surface?.isValid == true) complete()
                (view.parent as? ViewGroup)?.removeView(view)
                view.layoutParams = FrameLayout.LayoutParams(MATCH, MATCH)
                view.setZOrderOnTop(false)
                root.addView(view, 0)
            } catch (error: Throwable) {
                continuation.resumeWithException(error)
            }
        }
    }

    private suspend fun attachRenderer(view: LorieView) = suspendCancellableCoroutine { continuation ->
        val resumed = AtomicBoolean(false)
        val client = X11ServiceClient(
            context = this,
            onConnected = { connection, logs ->
                try {
                    view.connect(connection.detachFd())
                    logs?.let { view.startLogcat(it.detachFd()) }
                    X11InputController(view)
                    view.requestFocus()
                    if (resumed.compareAndSet(false, true)) continuation.resume(Unit)
                    log("Embedded X server connected.", TerminalKind.SUCCESS)
                } catch (error: Throwable) {
                    if (resumed.compareAndSet(false, true)) continuation.resumeWithException(error)
                }
            },
            onError = { message, error ->
                if (resumed.compareAndSet(false, true)) {
                    continuation.resumeWithException(IllegalStateException(message, error))
                }
            },
        )
        x11Client = client
        client.connect()
    }

    private fun restartDesktop() {
        lifecycleScope.launch(Dispatchers.IO) {
            chrootManager.stop()
            x11Client?.disconnect()
            withContext(Dispatchers.Main) {
                desktopRunning = false
                desktopView?.let { root.removeView(it) }
                desktopView = null
                startDesktop()
            }
        }
    }

    @Volatile private var lastDetailUiAt = 0L

    private fun log(message: String, kind: TerminalKind) {
        val mapped = when (kind) {
            TerminalKind.COMMAND -> TerminalLogView.Kind.COMMAND
            TerminalKind.INFO -> TerminalLogView.Kind.INFO
            TerminalKind.DETAIL -> TerminalLogView.Kind.DETAIL
            TerminalKind.SUCCESS -> TerminalLogView.Kind.SUCCESS
            TerminalKind.WARNING -> TerminalLogView.Kind.WARNING
            TerminalKind.ERROR -> TerminalLogView.Kind.ERROR
        }
        val now = SystemClock.elapsedRealtime()
        val important = kind != TerminalKind.DETAIL
        if (!important && now - lastDetailUiAt < 200) return
        if (!important) lastDetailUiAt = now
        runOnUiThread {
            terminal.append(message, mapped)
            if (important || SystemClock.elapsedRealtime() - lastDetailUiAt < 250) {
                statusDetail.text = message.take(140)
            }
        }
    }

    private fun toggleMenu() = showMenu(!menuPanel.isVisible)

    private fun showMenu(visible: Boolean) {
        menuPanel.isVisible = visible
        menuButton.alpha = if (visible) 1f else 0.45f
        if (visible) ImmersiveMode.reapply(this)
    }

    private fun hideMenu() = showMenu(false)

    private fun label(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false,
    ): TextView = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(resources.getColor(color, null))
        if (bold) setTypeface(null, Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
    }

    private fun button(value: String, enabled: Boolean): Button = Button(this).apply {
        text = value
        isEnabled = enabled
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(resources.getColor(if (enabled) R.color.mikasa_black else R.color.mikasa_muted, null))
        setBackgroundColor(resources.getColor(if (enabled) R.color.mikasa_green else R.color.mikasa_surface_raised, null))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
