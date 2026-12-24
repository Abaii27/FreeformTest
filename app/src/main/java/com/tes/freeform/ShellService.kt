package com.tes.freeform

import kotlin.system.exitProcess

/** Berjalan di proses Shizuku (hak akses shell), bukan di proses aplikasi. */
class ShellService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String): String = try {
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText().trim()
        val code = process.waitFor()
        "$ $command\n$output\n[exit $code]"
    } catch (e: Exception) {
        "$ $command\nGAGAL: ${e.message}"
    }
}

