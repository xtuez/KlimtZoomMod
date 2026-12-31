package com.xtuez.klimt

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.io.File
import java.io.FileOutputStream

class KsuBridgeProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.xtuez.klimt.ksu_bridge"
        const val KSU_ASSET_NAME = "KlimtCameraFix-Combined-KSU.zip"
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val res = Bundle()
        when (method) {
            "check" -> {
                val (code, idOut) = runSu("id")
                val granted = (code == 0 && idOut.contains("uid=0"))
                res.putBoolean("root", granted)
                if (!granted) {
                    res.putString("status", "NO_ROOT")
                    res.putString("detail", idOut)
                    return res
                }
                val (_, modOut) = runSu(
                    "for d in /data/adb/modules/*; do " +
                    "if [ -f \"\$d/satsettings.json\" ] && [ -f \"\$d/HIS_LensConf.json\" ] && [ ! -f \"\$d/disable\" ] && [ ! -f \"\$d/remove\" ]; then " +
                    "echo COMBINED; exit 0; fi; " +
                    "if [ -f \"\$d/HIS_LensConf.json\" ] && [ ! -f \"\$d/disable\" ] && [ ! -f \"\$d/remove\" ]; then " +
                    "echo OLD; fi; done"
                )
                val status = when {
                    modOut.contains("COMBINED") -> "COMBINED"
                    modOut.contains("OLD") -> "OLD"
                    else -> "NOT_INSTALLED"
                }
                res.putString("status", status)
            }
            "flash" -> {
                val ctx = context ?: run {
                    res.putBoolean("ok", false)
                    res.putString("output", "No context")
                    return res
                }
                val outFile = File(ctx.cacheDir, KSU_ASSET_NAME)
                try {
                    ctx.assets.open(KSU_ASSET_NAME).use { input ->
                        FileOutputStream(outFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                } catch (t: Throwable) {
                    res.putBoolean("ok", false)
                    res.putString("output", "Asset extract failed: ${t.message}")
                    return res
                }
                val tmpDst = "/data/local/tmp/$KSU_ASSET_NAME"
                val cmd = "cp '${outFile.absolutePath}' '$tmpDst' && chmod 644 '$tmpDst' && " +
                    "(if command -v ksud >/dev/null 2>&1; then ksud module install '$tmpDst'; " +
                    "elif [ -x /data/adb/ksud ]; then /data/adb/ksud module install '$tmpDst'; " +
                    "elif command -v apd >/dev/null 2>&1; then apd module install '$tmpDst'; " +
                    "elif [ -x /data/adb/apd ]; then /data/adb/apd module install '$tmpDst'; " +
                    "elif command -v magisk >/dev/null 2>&1; then magisk --install-module '$tmpDst'; " +
                    "else echo NO_INSTALLER; exit 127; fi)"
                val (code, out) = runSu(cmd)
                res.putBoolean("ok", code == 0)
                res.putInt("code", code)
                res.putString("output", out)
            }
            "reboot" -> {
                runSu("svc power reboot || reboot")
                res.putBoolean("ok", true)
            }
        }
        return res
    }

    private fun findSuBinary(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su"
        )
        return candidates.firstOrNull { File(it).exists() } ?: "su"
    }

    private fun runSu(cmd: String): Pair<Int, String> {
        return try {
            val proc = ProcessBuilder(findSuBinary(), "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText().trim()
            val code = proc.waitFor()
            code to out
        } catch (t: Throwable) {
            -1 to (t.message ?: "su failed")
        }
    }

    override fun query(u: Uri, p: Array<out String>?, s: String?, sa: Array<out String>?, so: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
