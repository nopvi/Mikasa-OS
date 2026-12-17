package com.mikasaos.app.runtime

import android.content.Context
import java.io.File

class ChrootManager(private val context: Context) {

    private val rootShell = RootShell()
    private val rootfsDir = File(context.filesDir, "rootfs")
    private val hostTmp = File(context.filesDir, "tmp")
    private val sharedDir = File(context.filesDir, "shared")
    private var sessionProcess: Process? = null

    fun isReady(): Boolean =
        File(rootfsDir, "usr/bin/bash").exists() && File(rootfsDir, "etc/os-release").exists()

    fun ensureMounts() {
        if (!rootShell.hasRoot()) {
            throw RootShell.RootUnavailable("Root access is required to start ParrotOS")
        }
        val root = rootfsDir.absolutePath
        val mounts = rootShell.exec("mount").lines()
        fun mounted(path: String) = mounts.any { it.contains(" on $path ") }

        rootShell.exec("chmod 755 ${sh(root)} && mkdir -p ${sh(hostTmp.absolutePath)} " +
            "${sh(File(hostTmp, ".X11-unix").absolutePath)} ${sh(sharedDir.absolutePath)}")

        if (!mounted(root)) {
            val result = rootShell.exec("mount --bind ${sh(root)} ${sh(root)}")
            if (result.contains("Permission denied", ignoreCase = true)) {
                throw IllegalStateException("Cannot bind-mount rootfs: $result")
            }
        }

        val bindings = listOf(
            "/dev" to File(rootfsDir, "dev"),
            "/proc" to File(rootfsDir, "proc"),
            "/sys" to File(rootfsDir, "sys"),
            context.filesDir.absolutePath to File(rootfsDir, context.filesDir.absolutePath.trimStart('/')),
            sharedDir.absolutePath to File(rootfsDir, "mnt/android"),
        )
        bindings.forEach { (source, target) ->
            if (!mounted(target.absolutePath)) {
                rootShell.exec(
                    "mkdir -p ${sh(target.absolutePath)} && " +
                        "mount --bind ${sh(source)} ${sh(target.absolutePath)}",
                )
            }
        }

        val temporaryMounts = listOf(File(rootfsDir, "tmp"), File(rootfsDir, "run"))
        temporaryMounts.forEach { target ->
            if (!mounted(target.absolutePath)) {
                rootShell.exec("mkdir -p ${sh(target.absolutePath)} && " +
                    "mount -t tmpfs tmpfs ${sh(target.absolutePath)}")
            }
        }

        val devPts = File(rootfsDir, "dev/pts")
        if (!mounted(devPts.absolutePath)) {
            rootShell.exec("mkdir -p ${sh(devPts.absolutePath)} && " +
                "mount -t devpts devpts ${sh(devPts.absolutePath)}")
        }

        rootShell.exec("chmod -R 0777 ${sh(sharedDir.absolutePath)}")
        rootShell.exec("mkdir -p ${sh(File(rootfsDir, "tmp/.X11-unix").absolutePath)} " +
            "${sh(File(rootfsDir, "tmp/runtime-root").absolutePath)} && " +
            "chmod 0700 ${sh(File(rootfsDir, "tmp/runtime-root").absolutePath)}")
    }

    fun startDesktop(desktop: ParrotInstaller.Desktop, onLog: (String) -> Unit) {
        val sessionName = when (desktop) {
            ParrotInstaller.Desktop.XFCE -> "XFCE"
            ParrotInstaller.Desktop.LXQT -> "LXQt"
            ParrotInstaller.Desktop.MATE -> "MATE"
        }
        val script = """
            mkdir -p /tmp/runtime-root /tmp/.X11-unix
            chmod 0700 /tmp/runtime-root
            export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
            export HOME=/root
            export DISPLAY=:0
            export TMPDIR=${hostTmp.absolutePath}
            export XDG_RUNTIME_DIR=/tmp/runtime-root
            export XDG_SESSION_TYPE=x11
            export XDG_CURRENT_DESKTOP=$sessionName
            export LANG=C.UTF-8
            export LC_ALL=C.UTF-8
            export LD_PRELOAD=/usr/local/lib/libmikasa-socket-hook.so
            unset XAUTHORITY
            echo "MikasaOS: starting $sessionName on DISPLAY=:0"
            exec dbus-run-session -- ${desktop.command}
        """.trimIndent()
        val command = "chroot ${sh(rootfsDir.absolutePath)} /bin/bash -c ${sh(script)}"
        onLog(command)
        val su = rootShell.findSu()
            ?: throw RootShell.RootUnavailable("No su binary found on this device")
        val process = ProcessBuilder(su, "-c", command)
            .redirectErrorStream(true)
            .start()
        sessionProcess = process
        Thread {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line -> onLog(line.trimEnd()) }
            }
        }.apply { isDaemon = true; start() }
    }

    fun awaitDesktopReady(desktop: ParrotInstaller.Desktop, timeoutMs: Long = 45_000): Boolean {
        val probes = when (desktop) {
            ParrotInstaller.Desktop.XFCE -> listOf("xfce4-session", "xfwm4")
            ParrotInstaller.Desktop.LXQT -> listOf("lxqt-session", "openbox")
            ParrotInstaller.Desktop.MATE -> listOf("mate-session", "marco")
        }
        val probe = probes.joinToString(" || ") { "pgrep -x $it >/dev/null 2>&1" }
        val command = "chroot ${sh(rootfsDir.absolutePath)} /bin/sh -c ${sh(probe)}"
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (sessionProcess?.isAlive == false) return false
            if (rootShell.exec(command, {} ) == 0) return true
            Thread.sleep(400)
        }
        return false
    }

    fun stop() {
        sessionProcess?.let { process ->
            process.destroyForcibly()
            runCatching { process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }
        }
        sessionProcess = null
        runCatching {
            rootShell.exec("chroot ${sh(rootfsDir.absolutePath)} /bin/sh -c " +
                sh("pkill -x xfwm4; pkill -x xfce4-session; pkill -x lxqt-session; pkill -x mate-session; true"))
        }
    }

    private fun sh(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
}
