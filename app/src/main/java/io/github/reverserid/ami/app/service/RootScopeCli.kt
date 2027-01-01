package io.github.reverserid.ami.app.service

import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * Runs the Vector (JingMatrix) root CLI to edit the module scope directly on a rooted device,
 * bypassing the LSPosed/Vector user-approval dialog that `requestScope` triggers. This is what
 * makes scope management in the app instant. Requires the app to be granted root (KernelSU /
 * Magisk superuser list); silently unavailable otherwise — callers fall back to requestScope.
 *
 * Every su invocation is hard-capped so a pending superuser prompt can never hang the caller.
 */
internal object RootScopeCli {
    private val CLI_PATHS = listOf(
        "/data/adb/modules/zygisk_vector/cli",
        "/data/adb/modules/lspd/cli",
    )
    private const val MODULE_PKG = "io.github.reverserid.ami"
    private const val SU_TIMEOUT_S = 5L

    data class Result(val ok: Boolean, val output: String)

    fun add(packages: List<String>): Result = run("add", packages)

    fun remove(packages: List<String>): Result = run("rm", packages)

    private fun run(verb: String, packages: List<String>): Result {
        val cli = findCli()
            ?: return Result(
                false,
                "root unavailable — grant root to Ami in KernelSU/Magisk Manager (Superuser), then try again",
            )
        val args = packages.joinToString(" ") { "${it.trim()}/0" }
        val r = exec("$cli scope $verb $MODULE_PKG $args")
        return Result(r.ok && r.output.contains("Successfully"), r.output.ifEmpty { "exit ok=${r.ok}" })
    }

    private fun findCli(): String? {
        for (p in CLI_PATHS) {
            val r = exec("ls $p")
            if (r.ok) return p
        }
        return null
    }

    private fun exec(cmd: String): Result = try {
        val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        val out = StringBuilder()
        val err = StringBuilder()
        val tOut = Thread {
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { out.append(it.readText()) }
            } catch (_: Throwable) {
            }
        }
        val tErr = Thread {
            try {
                BufferedReader(InputStreamReader(proc.errorStream)).use { err.append(it.readText()) }
            } catch (_: Throwable) {
            }
        }
        tOut.start()
        tErr.start()
        val finished = proc.waitFor(SU_TIMEOUT_S, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            Result(false, "su timed out — approve the root prompt for Ami in KernelSU/Magisk Manager")
        } else {
            tOut.join(500)
            tErr.join(500)
            Result(proc.exitValue() == 0, (out.toString() + "\n" + err.toString()).trim())
        }
    } catch (t: Throwable) {
        Result(false, t.message ?: "su execution failed")
    }
}
