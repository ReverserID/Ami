package io.github.reverserid.ami.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import io.github.reverserid.ami.app.bridge.BridgeController

/**
 * Engine -> app ingress shell (PROTOCOL.md v1.1 §2.2). Exported without a permission by design:
 * the hook engine runs under arbitrary target-app UIDs, so calls authenticate with the
 * `cmd_secret` extra (validated in [BridgeController.handleProviderCall]).
 *
 * Thin shell only — all state, auth and routing logic lives in [BridgeController]; this class
 * just forwards `call(method, arg, extras)` and stays exception-safe.
 */
class DxStateProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        return try {
            BridgeController.handleProviderCall(method, extras ?: Bundle())
        } catch (t: Throwable) {
            Bundle().apply {
                putBoolean("ok", false)
                putString("error", t.message ?: "provider failure")
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
