package com.mikasaos.app.runtime

import java.io.File
import java.io.InputStream

class RootShell {

    companion object {
        private val SU_PATHS = listOf(
            "/system/xbin/su",
            "/system/bin/su",
            "/sbin/su",
            "/su/bin/su",
            "/magisk/.core/bin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sbin/su",
            "/vendor/bin/su",
            "/vendor/xbin/su"
        )
    }

    @Volatile
    private var cachedSu: String? = null

    @Volatile
    private var granted = false

    fun findSu(): String? {
        cachedSu?.let { return it }
        val fromPath = runCatching {
            val process = ProcessBuilder("sh", "-c", "command -v su")
                .redirectErrorStream(true)
                .start()
            val result = process.inputStream.bufferedReader().readText().trim()
            process.waitFor()
            if (process.exitValue() == 0 && result.isNotEmpty() && File(result).exists()) result else null
        }.getOrNull()
        if (fromPath != null) {
            cachedSu = fromPath
            return fromPath
        }
        return SU_PATHS.firstOrNull { File(it).exists() }?.also { cachedSu = it }
    }

    fun hasRoot(): Boolean {
        if (granted) return true
        val su = findSu() ?: return false
        granted = execSync(su, "id -u").trim() == "0"
        return granted
    }

    fun reset() {
        cachedSu = null
        granted = false
    }

    fun exec(script: String): String {
        val su = findSu() ?: throw RootUnavailable("No su binary found on this device")
        return execSync(su, script)
    }

    fun exec(script: String, onOutput: (String) -> Unit): Int {
        val su = findSu() ?: throw RootUnavailable("No su binary found on this device")
        val process = ProcessBuilder(su, "-c", script)
            .redirectErrorStream(true)
            .start()
        val reader = process.inputStream.bufferedReader()
        val buffer = CharArray(2048)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            onOutput(String(buffer, 0, count))
        }
        process.waitFor()
        return process.exitValue()
    }

    fun execWithInput(script: String, input: InputStream, onOutput: (String) -> Unit): Int {
        val su = findSu() ?: throw RootUnavailable("No su binary found on this device")
        val process = ProcessBuilder(su, "-c", script)
            .redirectErrorStream(true)
            .start()
        val reader = Thread {
            val buffer = CharArray(4096)
            process.inputStream.bufferedReader().use { inputReader ->
                while (true) {
                    val count = inputReader.read(buffer)
                    if (count < 0) break
                    onOutput(String(buffer, 0, count))
                }
            }
        }.apply { isDaemon = true; start() }

        var writeError: Exception? = null
        try {
            process.outputStream.use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        } catch (error: Exception) {
            writeError = error
        } finally {
            reader.join()
            process.waitFor()
        }
        if (writeError != null && process.exitValue() != 0) {
            throw writeError
        }
        return process.exitValue()
    }

    private fun execSync(su: String, script: String): String {
        val process = ProcessBuilder(su, "-c", script)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        return output
    }

    class RootUnavailable(message: String) : IllegalStateException(message)
}
