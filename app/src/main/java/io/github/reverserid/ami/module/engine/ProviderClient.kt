package io.github.reverserid.ami.module.engine

import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.util.Log
import io.github.reverserid.ami.proto.DxProto
import org.json.JSONArray

/**
 * Engine -> app transport (PROTOCOL.md v1.1 §2.2): `ContentResolver.call` against the exported
 * [io.github.reverserid.ami.provider.DxStateProvider] in the module app process. Remote preferences
 * are read-only in hooked apps, so every engine->app flow (registration, results, events,
 * command poll) goes through this client.
 *
 * Auth: `cmd_secret` is read from the `dx_cmd` remote prefs at call time (readable
 * hooked-side; the module app mirrors it there) and attached to every call. `register` is
 * also sent without a secret when the app has not generated one yet (bootstrap, §2.2).
 */
class ProviderClient(private val engine: HookEngine) {

    private val uri: Uri = Uri.parse("content://${DxProto.PROVIDER_AUTHORITY}")

    fun register(registrationJson: String, secret: String?): Bundle? {
        val extras = commonExtras()
        extras.putString("json", registrationJson)
        extras.putLong("lastSeq", engine.lastSeq())
        if (secret != null) extras.putString("secret", secret)
        return call(DxProto.PROVIDER_METHOD_REGISTER, extras)
    }

    fun result(resultJson: String): Bundle? {
        val extras = authedExtras() ?: return null
        extras.putString("json", resultJson)
        return call(DxProto.PROVIDER_METHOD_RESULT, extras)
    }

    fun events(eventsJson: String): Bundle? {
        val extras = authedExtras() ?: return null
        extras.putString("json", eventsJson)
        return call(DxProto.PROVIDER_METHOD_EVENTS, extras)
    }

    fun poll(): Bundle? {
        val extras = authedExtras() ?: return null
        extras.putLong("lastSeq", engine.lastSeq())
        return call(DxProto.PROVIDER_METHOD_POLL, extras)
    }

    private fun commonExtras(): Bundle = Bundle().apply {
        putInt("pid", Process.myPid())
        putString("process", engine.currentProcessName())
        putString("package", engine.currentPackageName())
    }

    /** Extras plus the auth secret; null while the secret is not available. */
    private fun authedExtras(): Bundle? {
        val secret = engine.cmdSecret() ?: return null
        return commonExtras().apply { putString("secret", secret) }
    }

    private fun call(method: String, extras: Bundle): Bundle? {
        val context = engine.providerContext() ?: return null
        return try {
            context.contentResolver.call(uri, method, null, extras)
        } catch (t: Throwable) {
            engine.rawLog(Log.ERROR, "provider call '$method' failed: ${t.message}")
            null
        }
    }

    companion object {
        fun ok(response: Bundle?): Boolean = response?.getBoolean("ok", false) == true

        fun errorOf(response: Bundle?): String? = response?.getString("error")

        /** Pending command JSON strings from a register/poll response (§2.2). */
        fun cmdsOf(response: Bundle?): List<String> {
            val raw = response?.getString("cmds") ?: return emptyList()
            return try {
                val arr = JSONArray(raw)
                val out = ArrayList<String>(arr.length())
                for (i in 0 until arr.length()) out.add(arr.optString(i))
                out
            } catch (t: Throwable) {
                emptyList()
            }
        }
    }
}
