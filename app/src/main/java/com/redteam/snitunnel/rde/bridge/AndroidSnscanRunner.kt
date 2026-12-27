package com.redteam.snitunnel.rde.bridge

// RDE Phase 1b.2 — Android runtime implementation لـSnscanRunner.
// بتعيش في rde/bridge/ عشان ما تخرقش قاعدة ci_no_socket (اللي بتفحص rde/probe/ فقط).
// النمط ده مطابق لـToolBox.run الموجود (ProcessBuilder + JSON lines parsing).

import android.content.Context
import com.redteam.snitunnel.AppLog
import com.redteam.snitunnel.rde.probe.SnscanResult
import com.redteam.snitunnel.rde.probe.SnscanRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

class AndroidSnscanRunner(
    private val ctx: Context,
    private val libName: String = "snscan",
) : SnscanRunner {

    private val bin: File get() = File(ctx.applicationInfo.nativeLibraryDir, "lib$libName.so")

    override suspend fun run(
        command: String,
        args: List<String>,
        timeoutMs: Int,
    ): SnscanResult = withContext(Dispatchers.IO) {
        if (!bin.canExecute()) {
            return@withContext SnscanResult(exitCode = -2, lines = emptyList(), timedOut = false)
        }
        try {
            val home = File(ctx.filesDir, "snscan-home").apply { mkdirs() }
            val cmd = listOf(bin.absolutePath, command) + args
            val pb = ProcessBuilder(cmd)
                .directory(home)
                .redirectErrorStream(true)
            pb.environment()["HOME"] = home.absolutePath
            pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath

            val proc = pb.start()
            runCatching { proc.outputStream.close() }

            val lines = mutableListOf<String>()
            val reader = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().forEachLine { l ->
                        if (lines.size < 100_000) lines.add(l)
                    }
                }
            }.apply { isDaemon = true; start() }

            val done = proc.waitFor(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (!done) proc.destroyForcibly()
            reader.join(2000)

            SnscanResult(
                exitCode = if (done) proc.exitValue() else -1,
                lines = lines.filter { it.startsWith("{") },
                timedOut = !done,
            )
        } catch (e: Exception) {
            AppLog.w("rde.bridge", "snscan $command فشل", e)
            SnscanResult(exitCode = -3, lines = emptyList(), timedOut = false)
        }
    }
}
