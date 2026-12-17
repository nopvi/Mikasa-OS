package com.mikasaos.app.runtime

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ParrotInstaller(private val context: Context) {

    enum class Desktop(val id: String, val label: String, val command: String) {
        XFCE("xfce", "XFCE", "startxfce4"),
        LXQT("lxqt", "LXQt", "startlxqt"),
        MATE("mate", "MATE", "mate-session"),
    }

    data class Step(val percent: Int, val title: String)

    private val rootShell = RootShell()
    private val baseDir: File = context.filesDir
    val rootfsDir: File = File(baseDir, "rootfs")
    private val downloadDir = File(baseDir, "downloads")
    private val marker = File(baseDir, "SETUP_COMPLETE")
    private val archive = File(downloadDir, ARCHIVE_NAME)

    companion object {
        private const val ROOTFS_URL =
            "https://deb.parrot.sh/parrot/iso/latest/parrot-arm64.tar.xz"
        private const val ARCHIVE_NAME = "parrot-arm64.tar.xz"
        private const val CHECKSUM_ASSET = "rootfs/parrot-arm64.sha256"
        private const val BUFFER = 64 * 1024
    }

    fun executeRootCheck(): Boolean = rootShell.hasRoot()

    fun isReady(): Boolean = marker.exists() &&
        File(rootfsDir, "usr/bin/bash").exists() &&
        File(rootfsDir, "etc/os-release").exists()

    fun installedDesktop(): Desktop {
        val id = marker.readText().trim().ifEmpty { Desktop.XFCE.id }
        return Desktop.entries.firstOrNull { it.id == id } ?: Desktop.XFCE
    }

    fun install(
        desktop: Desktop,
        onLog: (String, TerminalKind) -> Unit,
        onStep: (Step) -> Unit,
    ) {
        desktopId = desktop.id
        if (!rootShell.hasRoot()) {
            onLog("Root access was denied. Grant su access to MikasaOS and retry.", TerminalKind.ERROR)
            throw RootShell.RootUnavailable("Root access is required to install ParrotOS")
        }

        onStep(Step(2, "Verifying download source"))
        if (downloadArchive(onLog)) {
            onStep(Step(35, "Extracting ParrotOS root filesystem"))
            extractRootfs(onLog)
            onStep(Step(56, "Configuring Linux environment"))
            configureRootfs(onLog)
            onStep(Step(66, "Updating Parrot package lists"))
            updatePackages(onLog)
            onStep(Step(74, "Installing ${desktop.label} desktop"))
            installDesktop(desktop, onLog)
            onStep(Step(96, "Preparing display hook"))
            prepareDisplayHook(onLog)
        }
        onStep(Step(100, "ParrotOS ready"))
        onLog("ParrotOS ${desktop.label} installation completed.", TerminalKind.SUCCESS)
    }

    private fun downloadArchive(onLog: (String, TerminalKind) -> Unit): Boolean {
        val expectedHash = expectedHash()
        if (archive.exists() && sha256(archive).equals(expectedHash, ignoreCase = true)) {
            onLog("Verified existing rootfs archive: ${archive.name}", TerminalKind.SUCCESS)
            return true
        }

        downloadDir.mkdirs()
        val part = File(downloadDir, "$ARCHIVE_NAME.part")
        if (part.exists() && sha256(part).equals(expectedHash, ignoreCase = true)) {
            replaceArchive(part)
            onLog("Verified resumed rootfs archive: ${archive.name}", TerminalKind.SUCCESS)
            return true
        }

        onLog("GET $ROOTFS_URL", TerminalKind.COMMAND)
        val connection = URL(ROOTFS_URL).openConnection() as HttpURLConnection
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        connection.requestMethod = "GET"
        try {
            val code = connection.responseCode
            onLog("HTTP $code", TerminalKind.INFO)
            if (code !in 200..299) {
                throw IllegalStateException("Download failed with HTTP $code")
            }
            val total = connection.contentLengthLong
            onLog(
                if (total > 0) "Archive size: ${mib(total)} MiB" else "Archive size: unknown",
                TerminalKind.DETAIL,
            )

            var copied = 0L
            var lastPercent = -1
            FileOutputStream(part, false).use { output ->
                val buffer = ByteArray(BUFFER)
                connection.inputStream.use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        if (total > 0) {
                            val percent = ((copied * 100) / total).toInt().coerceIn(0, 100)
                            if (percent / 5 != lastPercent / 5) {
                                lastPercent = percent
                                onLog(
                                    "download: ${mib(copied)} / ${mib(total)} MiB ($percent%)",
                                    TerminalKind.DETAIL,
                                )
                            }
                        } else if (copied % (16L * 1024 * 1024) < BUFFER) {
                            onLog("download: ${mib(copied)} MiB", TerminalKind.DETAIL)
                        }
                    }
                }
                output.fd.sync()
            }

            val actual = sha256(part)
            onLog("sha256: $actual", TerminalKind.DETAIL)
            if (!actual.equals(expectedHash, ignoreCase = true)) {
                part.delete()
                throw IllegalStateException(
                    "Rootfs checksum mismatch. Expected $expectedHash. " +
                        "Update assets/rootfs/parrot-arm64.sha256 for a newer upstream image.",
                )
            }
            onLog("Rootfs archive verified.", TerminalKind.SUCCESS)
            replaceArchive(part)
            return true
        } catch (error: Exception) {
            onLog("Download error: ${error.message ?: error::class.simpleName}", TerminalKind.ERROR)
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun replaceArchive(part: File) {
        archive.delete()
        if (!part.renameTo(archive)) throw IllegalStateException("Could not finalize rootfs archive")
    }

    private fun extractRootfs(onLog: (String, TerminalKind) -> Unit) {
        val stage = File(baseDir, "rootfs-stage")
        onLog("rm -rf ${stage.absolutePath} ${rootfsDir.absolutePath}", TerminalKind.COMMAND)
        rootShell.exec("rm -rf ${sh(stage.absolutePath)} ${sh(rootfsDir.absolutePath)} && mkdir -p ${sh(stage.absolutePath)}")
        onLog(
            "tar -xJvf ${archive.absolutePath} -C ${stage.absolutePath}",
            TerminalKind.COMMAND,
        )
        val exit = rootShell.exec("tar -xJvf ${sh(archive.absolutePath)} -C ${sh(stage.absolutePath)}") { chunk ->
            stream(chunk) { line -> onLog(line, TerminalKind.DETAIL) }
        }
        if (exit != 0) {
            onLog("tar exited with status $exit", TerminalKind.ERROR)
            throw IllegalStateException("Rootfs extraction failed (tar exit $exit)")
        }

        val extracted = File(stage, "parrot-arm64")
        if (!File(extracted, "usr/bin/bash").exists()) {
            onLog("Archive did not contain a Parrot ARM64 root filesystem.", TerminalKind.ERROR)
            throw IllegalStateException("Invalid ParrotOS rootfs layout")
        }
        onLog("mv ${extracted.absolutePath} ${rootfsDir.absolutePath}", TerminalKind.COMMAND)
        rootShell.exec("mv ${sh(extracted.absolutePath)} ${sh(rootfsDir.absolutePath)}")
        rootShell.exec("rm -rf ${sh(stage.absolutePath)}")
        onLog("Extracted ${countFiles(rootfsDir)} files.", TerminalKind.SUCCESS)
    }

    private fun configureRootfs(onLog: (String, TerminalKind) -> Unit) {
        val commands = listOf(
            "mkdir -p ${sh(File(rootfsDir, "etc/apt/apt.conf.d").absolutePath)} " +
                "${sh(File(rootfsDir, "etc/profile.d").absolutePath)} " +
                "${sh(File(rootfsDir, "mnt/android").absolutePath)} " +
                "${sh(File(rootfsDir, "run").absolutePath)} " +
                "${sh(File(rootfsDir, "tmp/runtime-root").absolutePath)}",
            writeRootFile(
                File(rootfsDir, "etc/resolv.conf"),
                "nameserver 1.1.1.1\nnameserver 8.8.8.8\nnameserver 8.8.4.4\n",
            ),
            writeRootFile(File(rootfsDir, "etc/hostname"), "mikasaos\n"),
            writeRootFile(
                File(rootfsDir, "etc/hosts"),
                "127.0.0.1 localhost\n127.0.0.1 mikasaos\n::1 localhost\n",
            ),
            writeRootFile(
                File(rootfsDir, "etc/apt/apt.conf.d/99-mikasa-sandbox"),
                "APT::Sandbox::User \"root\";\n",
            ),
            writeRootFile(
                File(rootfsDir, "etc/profile.d/mikasa.sh"),
                "export DISPLAY=:0\nexport XDG_SESSION_TYPE=x11\nexport XDG_RUNTIME_DIR=/tmp/runtime-root\n",
            ),
            "chmod 1777 ${sh(File(rootfsDir, "tmp").absolutePath)} && " +
                "chmod 0700 ${sh(File(rootfsDir, "tmp/runtime-root").absolutePath)} && " +
                "rm -rf ${sh(File(rootfsDir, "root/Shared").absolutePath)} && " +
                "ln -s /mnt/android ${sh(File(rootfsDir, "root/Shared").absolutePath)}",
        )
        commands.forEach { command ->
            onLog(command, TerminalKind.COMMAND)
            val result = rootShell.exec(command)
            if (result.isNotBlank()) stream(result) { line -> onLog(line, TerminalKind.DETAIL) }
        }
        onLog("Root filesystem configured for chroot.", TerminalKind.SUCCESS)
    }

    private fun updatePackages(onLog: (String, TerminalKind) -> Unit) {
        runChroot("apt-get update -y", onLog)
    }

    private fun installDesktop(desktop: Desktop, onLog: (String, TerminalKind) -> Unit) {
        val packages = listOf(
            "parrot-desktop-${desktop.id}",
            "x11-xkb-utils",
            "dbus-x11",
            "xauth",
            "build-essential",
        ).joinToString(" ")
        val command =
            "DEBIAN_FRONTEND=noninteractive TZ=Etc/UTC apt-get install -y --no-install-recommends $packages"
        runChroot(command, onLog)
        val probe = "command -v ${desktop.command}"
        if (runChroot(probe, onLog) != 0) {
            onLog("${desktop.command} was not installed by the desktop meta package.", TerminalKind.ERROR)
            throw IllegalStateException("Desktop session binary missing: ${desktop.command}")
        }
    }

    private fun prepareDisplayHook(onLog: (String, TerminalKind) -> Unit) {
        val source = File(rootfsDir, "usr/local/src/mikasa_socket_hook.c")
        val library = File(rootfsDir, "usr/local/lib/libmikasa-socket-hook.so")
        val content = context.assets.open("desktop/mikasa_socket_hook.c")
            .bufferedReader()
            .use { it.readText() }
        onLog("install -D mikasa_socket_hook.c ${source.absolutePath}", TerminalKind.COMMAND)
        rootShell.exec(writeRootFile(source, content))
        val compile =
            "gcc -O2 -shared -fPIC -ldl -o ${sh(library.absolutePath)} ${sh(source.absolutePath)}"
        onLog(compile, TerminalKind.COMMAND)
        if (runChroot(compile, onLog) != 0 || !library.exists()) {
            onLog("Could not build the X11 socket redirection hook.", TerminalKind.ERROR)
            throw IllegalStateException("Failed to compile X11 socket hook")
        }
        marker.writeText(desktopId)
        onLog("Setup marker written: ${marker.absolutePath}", TerminalKind.SUCCESS)
    }

    private var desktopId = Desktop.XFCE.id

    private fun runChroot(script: String, onLog: (String, TerminalKind) -> Unit): Int {
        val wrapped = "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; " +
            "export TMPDIR=/tmp HOME=/root; $script"
        val command = "chroot ${sh(rootfsDir.absolutePath)} /bin/bash -c ${sh(wrapped)}"
        onLog(command, TerminalKind.COMMAND)
        val su = rootShell.findSu()
            ?: throw RootShell.RootUnavailable("No su binary found on this device")
        val exit = rootShell.exec(command) { chunk -> stream(chunk) { line -> onLog(line, TerminalKind.DETAIL) } }
        if (exit != 0) {
            onLog("Command exited with status $exit", TerminalKind.WARNING)
        }
        return exit
    }

    private fun writeRootFile(target: File, content: String): String {
        val escaped = content.replace("'", "'\"'\"'")
        return "mkdir -p ${sh(target.parentFile?.absolutePath ?: rootfsDir.absolutePath)} && " +
            "printf '%s' ${sh(escaped)} > ${sh(target.absolutePath)}"
    }

    private fun expectedHash(): String =
        context.assets.open(CHECKSUM_ASSET).bufferedReader().useLines { lines ->
            lines.first().substringBefore(' ').trim()
        }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun countFiles(dir: File): Int =
        dir.walkTopDown().count { it.isFile }

    private fun mib(bytes: Long): String = "%.1f".format(bytes / (1024.0 * 1024.0))

    private fun stream(chunk: String, onLine: (String) -> Unit) {
        chunk.lines().forEach { line ->
            val value = line.trimEnd()
            if (value.isNotBlank()) onLine(value)
        }
    }

    private fun sh(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
}

enum class TerminalKind { COMMAND, INFO, DETAIL, SUCCESS, WARNING, ERROR }
