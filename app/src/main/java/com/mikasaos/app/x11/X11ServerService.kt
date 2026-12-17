package com.mikasaos.app.x11

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import com.termux.x11.CmdEntryPoint
import java.io.File
import java.util.concurrent.CountDownLatch

class X11ServerService : Service() {
    private lateinit var serverThread: HandlerThread
    private lateinit var serverHandler: Handler
    private val stateLock = Any()
    private val cmdEntryPoint = CmdEntryPoint()
    private var startLatch: CountDownLatch? = null
    @Volatile private var started = false
    @Volatile private var startSucceeded = false

    private val binder = object : IX11Service.Stub() {
        override fun startServer(): Boolean = ensureStarted()
        override fun getXConnection(): ParcelFileDescriptor? =
            if (ensureStarted()) cmdEntryPoint.xConnection else null
        override fun getLogcatOutput(): ParcelFileDescriptor? =
            if (ensureStarted()) cmdEntryPoint.logcatOutput else null
    }

    override fun onCreate() {
        super.onCreate()
        serverThread = HandlerThread("MikasaX11Server").apply { start() }
        serverHandler = Handler(serverThread.looper)
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        serverThread.quitSafely()
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun ensureStarted(): Boolean {
        if (started) return startSucceeded
        val latch: CountDownLatch
        synchronized(stateLock) {
            if (started) return startSucceeded
            latch = startLatch ?: CountDownLatch(1).also { created ->
                startLatch = created
                serverHandler.post {
                    val success = try {
                        configureEnvironment()
                        cmdEntryPoint.start(arrayOf(":0", "-nolock", "-legacy-drawing"))
                    } catch (error: Throwable) {
                        Log.e(TAG, "Native X server failed", error)
                        false
                    }
                    startSucceeded = success
                    started = true
                    created.countDown()
                    Log.i(TAG, "X server start result: $success")
                }
            }
        }
        return try {
            latch.await()
            startSucceeded
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun configureEnvironment() {
        val tmp = File(filesDir, "tmp").apply { mkdirs() }
        val sockets = File(tmp, ".X11-unix").apply { mkdirs() }
        File(sockets, "X0").delete()
        Os.setenv("TMPDIR", tmp.absolutePath, true)
        Os.setenv("XDG_RUNTIME_DIR", tmp.absolutePath, true)
        Os.setenv("PREFIX", File(filesDir, "usr").absolutePath, true)
        Os.setenv("HOME", filesDir.absolutePath, true)
        val xkb = File(filesDir, "rootfs/usr/share/X11/xkb")
        if (xkb.exists()) Os.setenv("XKB_CONFIG_ROOT", xkb.absolutePath, true)
    }

    private companion object {
        const val TAG = "MikasaOS.X11Server"
    }
}
