package com.mikasaos.app.runtime

import android.content.Context
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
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
        private const val ARCHIVE_NAME = "parrot-arm64.tar.xz"
        private const val ARCHIVE_ASSET = "rootfs/parrot-arm64.tar.xz"
        private const val CHECKSUM_ASSET = "rootfs/parrot-arm64.sha256"
        private const val BUFFER = 256 * 1024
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

        onStep(Step(2, "Importing bundled ParrotOS rootfs"))
        if (prepareArchive(onLog, onStep)) {
            onStep(Step(35, "Extracting ParrotOS root filesystem"))
            extractRootfs(onLog, onStep)
            onStep(Step(78, "Configuring Linux environment"))
            configureRootfs(onLog)
            if (hasDesktop(desktop)) {
                onStep(Step(84, "Verifying bundled ${desktop.label} desktop"))
                verifyDesktop(desktop, onLog)
            } else {
                onStep(Step(84, "Updating Parrot package lists"))
                updatePackages(onLog)
                onStep(Step(90, "Installing ${desktop.label} desktop"))
                installDesktop(desktop, onLog)
            }
            onStep(Step(96, "Preparing display hook"))
            prepareDisplayHook(onLog)
        }
        onStep(Step(100, "ParrotOS ready"))
        onLog("ParrotOS ${desktop.label} installation completed.", TerminalKind.SUCCESS)
    }

    private fun prepareArchive(
        onLog: (String, TerminalKind) -> Unit,
        onStep: (Step) -> Unit,
    ): Boolean {
        val expectedHash = expectedHash()
        if (archive.exists() && sha256(archive).equals(expectedHash, ignoreCase = true)) {
            onLog("Verified existing rootfs archive: ${archive.name}", TerminalKind.SUCCESS)
            return true
        }

        downloadDir.mkdirs()
        val part = File(downloadDir, "$ARCHIVE_NAME.part")
        onLog("cp assets/$ARCHIVE_ASSET ${archive.absolutePath}", TerminalKind.COMMAND)
        try {
            val actual = copyBundledArchive(part, onLog, onStep)
            onLog("sha256: $actual", TerminalKind.DETAIL)
            if (!actual.equals(expectedHash, ignoreCase = true)) {
                part.delete()
                throw IllegalStateException(
                    "Bundled rootfs checksum mismatch. Expected $expectedHash. " +
                        "Rebuild the APK from the same rootfs parts.",
                )
            }
            onLog("Bundled rootfs archive verified.", TerminalKind.SUCCESS)
            replaceArchive(part)
            return true
        } catch (error: Exception) {
            onLog("Rootfs import error: ${error.message ?: error::class.simpleName}", TerminalKind.ERROR)
            throw error
        }
    }

    private fun copyBundledArchive(
        target: File,
        onLog: (String, TerminalKind) -> Unit,
        onStep: (Step) -> Unit,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val total = runCatching { context.assets.openFd(ARCHIVE_ASSET).length }.getOrNull() ?: -1L
        var copied = 0L
        var lastPercent = -1
        var lastLogAt = System.currentTimeMillis()
        FileOutputStream(target, false).use { output ->
            context.assets.open(ARCHIVE_ASSET).use { input ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    copied += count
                    val now = System.currentTimeMillis()
                    if (total > 0) {
                        val percent = ((copied * 100) / total).toInt().coerceIn(0, 100)
                        if (percent / 10 != lastPercent / 10 && now - lastLogAt >= 700) {
                            lastPercent = percent
                            lastLogAt = now
                            onStep(Step(2 + (percent * 28 / 100), "Importing bundled ParrotOS rootfs ($percent%)"))
                            onLog(
                                "copy asset: ${mib(copied)} / ${mib(total)} MiB ($percent%)",
                                TerminalKind.DETAIL,
                            )
                        }
                    } else if (now - lastLogAt >= 1500) {
                        lastLogAt = now
                        onLog("copy asset: ${mib(copied)} MiB", TerminalKind.DETAIL)
                    }
                }
            }
            output.fd.sync()
        }
        onLog("copy asset: ${mib(copied)} / ${mib(total.coerceAtLeast(copied))} MiB (100%)", TerminalKind.DETAIL)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun replaceArchive(part: File) {
        archive.delete()
        if (!part.renameTo(archive)) throw IllegalStateException("Could not finalize rootfs archive")
    }

    private fun extractRootfs(
        onLog: (String, TerminalKind) -> Unit,
        onStep: (Step) -> Unit,
    ) {
        val stage = File(baseDir, "rootfs-stage")
        onLog("rm -rf ${stage.absolutePath} ${rootfsDir.absolutePath}", TerminalKind.COMMAND)
        rootShell.exec("rm -rf ${sh(stage.absolutePath)} ${sh(rootfsDir.absolutePath)} && mkdir -p ${sh(stage.absolutePath)}")
        onLog(
            "xz (in-process): ${archive.absolutePath} | tar -xvf /proc/self/fd/0 -C ${stage.absolutePath}",
            TerminalKind.COMMAND,
        )
        var decoded = 0L
        var lastReport = 0L
        var lastLogAt = System.currentTimeMillis()
        val exit = archive.inputStream().use { raw ->
            val xz = XZInputStream(raw)
            val progress = object : FilterInputStream(xz) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val count = super.read(buffer, offset, length)
                    if (count > 0) {
                        decoded += count
                        val now = System.currentTimeMillis()
                        if (decoded - lastReport >= 64L * 1024 * 1024 && now - lastLogAt >= 1500) {
                            lastReport = decoded
                            lastLogAt = now
                            val pct = (35 + ((decoded / (1024L * 1024L * 1024L)).coerceAtMost(3) * 12)).toInt()
                            onStep(Step(pct.coerceIn(35, 72), "Extracting ParrotOS root filesystem"))
                            onLog("decompress: ${mib(decoded)} MiB", TerminalKind.DETAIL)
                        }
                    }
                    return count
                }
            }
            progress.use { tarInput ->
                rootShell.execWithInput(
                    "tar -xf /proc/self/fd/0 -C ${sh(stage.absolutePath)}",
                    tarInput,
                ) { }
            }
        }
        if (exit != 0) {
            onLog("tar exited with status $exit", TerminalKind.ERROR)
            throw IllegalStateException("Rootfs extraction failed (tar exit $exit)")
        }
        onLog("Decompressed ${mib(decoded)} MiB of tar data.", TerminalKind.SUCCESS)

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
        val setup = "mkdir -p ${sh(File(rootfsDir, "etc/apt/apt.conf.d").absolutePath)} " +
            "${sh(File(rootfsDir, "etc/profile.d").absolutePath)} " +
            "${sh(File(rootfsDir, "mnt/android").absolutePath)} " +
            "${sh(File(rootfsDir, "run").absolutePath)} " +
            "${sh(File(rootfsDir, "tmp/runtime-root").absolutePath)}"
        onLog(setup, TerminalKind.COMMAND)
        rootShell.exec(setup).also { if (it.isNotBlank()) stream(it) { line -> onLog(line, TerminalKind.DETAIL) } }

        installTextFile(
            File(rootfsDir, "etc/resolv.conf"),
            "nameserver 1.1.1.1\nnameserver 8.8.8.8\nnameserver 8.8.4.4\n",
            onLog,
        )
        installTextFile(File(rootfsDir, "etc/hostname"), "mikasaos\n", onLog)
        installTextFile(
            File(rootfsDir, "etc/hosts"),
            "127.0.0.1 localhost\n127.0.0.1 mikasaos\n::1 localhost\n",
            onLog,
        )
        installTextFile(
            File(rootfsDir, "etc/apt/apt.conf.d/99-mikasa-sandbox"),
            "APT::Sandbox::User \"root\";\n",
            onLog,
        )
        installTextFile(
            File(rootfsDir, "etc/profile.d/mikasa.sh"),
            "export DISPLAY=:0\nexport XDG_SESSION_TYPE=x11\nexport XDG_RUNTIME_DIR=/tmp/runtime-root\n",
            onLog,
        )

        val finalize = "chmod 1777 ${sh(File(rootfsDir, "tmp").absolutePath)} && " +
            "chmod 0700 ${sh(File(rootfsDir, "tmp/runtime-root").absolutePath)} && " +
            "rm -rf ${sh(File(rootfsDir, "root/Shared").absolutePath)} && " +
            "ln -s /mnt/android ${sh(File(rootfsDir, "root/Shared").absolutePath)}"
        onLog(finalize, TerminalKind.COMMAND)
        rootShell.exec(finalize).also { if (it.isNotBlank()) stream(it) { line -> onLog(line, TerminalKind.DETAIL) } }
        onLog("Root filesystem configured for chroot.", TerminalKind.SUCCESS)
    }

    private fun desktopBinaries(desktop: Desktop): List<String> = when (desktop) {
        Desktop.XFCE -> listOf("startxfce4", "xfce4-session")
        Desktop.LXQT -> listOf("startlxqt", "lxqt-session")
        Desktop.MATE -> listOf("mate-session", "marco")
    }

    private fun hasDesktop(desktop: Desktop): Boolean =
        desktopBinaries(desktop).any { File(rootfsDir, "usr/bin/$it").exists() }

    private fun verifyDesktop(
        desktop: Desktop,
        onLog: (String, TerminalKind) -> Unit,
    ) {
        val binary = desktopBinaries(desktop).firstOrNull {
            File(rootfsDir, "usr/bin/$it").exists()
        }
        if (binary == null) {
            onLog("${desktop.label} is missing from the bundled rootfs.", TerminalKind.ERROR)
            throw IllegalStateException("Bundled ${desktop.label} session is missing")
        }
        onLog("Found $binary in the bundled rootfs.", TerminalKind.SUCCESS)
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
        onLog("install -D mikasa_socket_hook.c ${source.absolutePath}", TerminalKind.COMMAND)
        val copied = runCatching {
            context.assets.open("desktop/mikasa_socket_hook.c").use { input ->
                installFile(source, input)
            }
            true
        }.onFailure {
            onLog("Could not copy socket hook source: ${it.message ?: it::class.simpleName}", TerminalKind.ERROR)
        }.getOrDefault(false)
        if (!copied || !source.exists()) {
            throw IllegalStateException("Failed to install X11 socket hook source")
        }
        val compile =
            "gcc -O2 -shared -fPIC -ldl -o ${sh(library.absolutePath)} ${sh(source.absolutePath)}"
        onLog(compile, TerminalKind.COMMAND)
        if (runChroot(compile, onLog) != 0 || !library.exists()) {
            onLog("Could not build the X11 socket redirection hook.", TerminalKind.ERROR)
            throw IllegalStateException("Failed to compile X11 socket hook")
        }
        marker.writeText(desktopId)
        archive.delete()
        onLog("Removed temporary rootfs archive.", TerminalKind.DETAIL)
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

    private fun installTextFile(
        target: File,
        content: String,
        onLog: (String, TerminalKind) -> Unit,
    ) {
        onLog("install ${target.absolutePath}", TerminalKind.COMMAND)
        content.byteInputStream().use { input -> installFile(target, input) }
    }

    private fun installFile(target: File, input: java.io.InputStream) {
        target.parentFile?.let { parent ->
            rootShell.exec("mkdir -p ${sh(parent.absolutePath)}")
        }
        val command = "cat > ${sh(target.absolutePath)}"
        val exit = rootShell.execWithInput(command, input) { }
        if (exit != 0) {
            throw IllegalStateException("Failed to write ${target.absolutePath} (exit $exit)")
        }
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
