package com.xtuez.klimt

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

class KsuBridgeActivity : Activity() {

    companion object {
        const val ACTION_FLASH = "com.xtuez.klimt.ACTION_KSU_FLASH"
        const val ACTION_REBOOT = "com.xtuez.klimt.ACTION_KSU_REBOOT"
        const val KSU_ASSET_NAME = "KlimtCameraFix-Combined-KSU.zip"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            ACTION_REBOOT -> {
                Thread {
                    runSu("svc power reboot || reboot")
                    runOnUiThread { finish() }
                }.start()
            }
            ACTION_FLASH -> {
                Toast.makeText(this, "Flashing KSU module...", Toast.LENGTH_SHORT).show()
                Thread {
                    val (idCode, idOut) = runSu("id")
                    if (idCode != 0 || !idOut.contains("uid=0")) {
                        runOnUiThread {
                            Toast.makeText(this, "Root denied for KlimtZoomMod", Toast.LENGTH_LONG).show()
                            finish()
                        }
                        return@Thread
                    }
                    val outFile = File(cacheDir, KSU_ASSET_NAME)
                    try {
                        assets.open(KSU_ASSET_NAME).use { input ->
                            FileOutputStream(outFile).use { output ->
                                input.copyTo(output)
                            }
                        }
                    } catch (t: Throwable) {
                        runOnUiThread {
                            Toast.makeText(this, "Asset error: ${t.message}", Toast.LENGTH_LONG).show()
                            finish()
                        }
                        return@Thread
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
                    runOnUiThread {
                        if (code == 0) {
                            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle("KSU Module Flashed")
                                .setMessage("Camera HAL Fix installed successfully. Reboot now to apply?")
                                .setPositiveButton("Reboot") { _, _ ->
                                    Thread { runSu("svc power reboot || reboot") }.start()
                                    finish()
                                }
                                .setNegativeButton("Later") { _, _ -> finish() }
                                .setOnCancelListener { finish() }
                                .show()
                        } else {
                            Toast.makeText(this, "Flash failed ($code): ${out.take(120)}", Toast.LENGTH_LONG).show()
                            finish()
                        }
                    }
                }.start()
            }
            else -> finish()
        }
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
}
