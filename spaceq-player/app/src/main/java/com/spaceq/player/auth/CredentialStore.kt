package com.spaceq.player.auth

import android.content.Context
import com.spaceq.player.core.AppLog
import com.spaceq.player.core.AtomicFiles
import org.json.JSONObject
import java.io.File

data class Credential(val deviceId: String, val token: String, val pairingCode: String)

/**
 * The TV's identity in the CMS. Stored twice, both written synchronously before
 * they're used: SharedPreferences via commit() and an fsync'd file. Either copy
 * restores the other, so a power cut at any moment can't lose the pairing.
 * It's only cleared when the CMS definitively says this device was deleted.
 */
class CredentialStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("player_credential", Context.MODE_PRIVATE)
    private val file = File(context.filesDir, "credential.json")

    @Synchronized
    fun load(): Credential? {
        fromPrefs()?.let { cred ->
            if (!file.exists()) writeFile(cred)
            return cred
        }
        val fromFile = fromFile() ?: return null
        prefs.edit()
            .putString("device_id", fromFile.deviceId)
            .putString("token", fromFile.token)
            .putString("code", fromFile.pairingCode)
            .commit()
        AppLog.w("Credential restored from backup file")
        return fromFile
    }

    @Synchronized
    fun save(c: Credential) {
        writeFile(c)
        val ok = prefs.edit()
            .putString("device_id", c.deviceId)
            .putString("token", c.token)
            .putString("code", c.pairingCode)
            .commit()
        if (!ok) AppLog.e("Credential prefs commit failed (file copy is kept)")
    }

    @Synchronized
    fun clear() {
        prefs.edit().clear().commit()
        file.delete()
    }

    private fun valid(c: Credential) = c.deviceId.matches(Regex("\\d{6}")) && c.token.matches(Regex("[a-f0-9]{64}"))

    private fun fromPrefs(): Credential? {
        val c = Credential(
            prefs.getString("device_id", "") ?: "",
            prefs.getString("token", "") ?: "",
            prefs.getString("code", "") ?: "",
        )
        return c.takeIf(::valid)
    }

    private fun fromFile(): Credential? = try {
        AtomicFiles.readText(file)?.let { JSONObject(it) }?.let {
            Credential(it.optString("deviceId"), it.optString("token"), it.optString("pairingCode"))
        }?.takeIf(::valid)
    } catch (_: Throwable) { null }

    private fun writeFile(c: Credential) {
        try {
            AtomicFiles.writeText(file, JSONObject()
                .put("deviceId", c.deviceId).put("token", c.token).put("pairingCode", c.pairingCode).toString())
        } catch (t: Throwable) {
            AppLog.e("Credential file write failed", t)
        }
    }
}
