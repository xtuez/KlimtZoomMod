package com.xtuez.klimt

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle

class MainActivity : Activity() {

    @Suppress("DEPRECATION")
    private fun getModulePrefs(): SharedPreferences {
        return try {
            getSharedPreferences("klimt_zoom_prefs", Context.MODE_WORLD_READABLE)
        } catch (_: SecurityException) {
            getSharedPreferences("klimt_zoom_prefs", Context.MODE_PRIVATE)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val prefs = getModulePrefs()
        val rawPresets = prefs.getString("enabled_presets", "0.6,1,2,5,10,15") ?: "0.6,1,2,5,10,15"
        val initialPresets = rawPresets.split(",")
            .mapNotNull { it.trim().removeSuffix("x").toFloatOrNull() }
            .filter { it > 0f }
            .ifEmpty { listOf(0.6f, 1f, 2f, 5f, 10f, 15f) }

        val initialSmoothness = prefs.getLong("smoothness_ms", 450L).coerceIn(150L, 1500L)
        val initialBezier = floatArrayOf(
            prefs.getFloat("bezier_x1", 0.22f),
            prefs.getFloat("bezier_y1", 1.00f),
            prefs.getFloat("bezier_x2", 0.36f),
            prefs.getFloat("bezier_y2", 1.00f)
        )

        val view = ModSettingsTab.buildView(
            context = this,
            initialPresets = initialPresets,
            initialSmoothnessMs = initialSmoothness,
            initialBezier = initialBezier,
            onPresetsChanged = { list ->
                prefs.edit()
                    .putString("enabled_presets", list.joinToString(","))
                    .putLong("last_updated", System.currentTimeMillis())
                    .apply()
            },
            onSmoothnessChanged = { ms ->
                prefs.edit()
                    .putLong("smoothness_ms", ms)
                    .putLong("last_updated", System.currentTimeMillis())
                    .apply()
            },
            onBezierChanged = { x1, y1, x2, y2 ->
                prefs.edit()
                    .putFloat("bezier_x1", x1)
                    .putFloat("bezier_y1", y1)
                    .putFloat("bezier_x2", x2)
                    .putFloat("bezier_y2", y2)
                    .putLong("last_updated", System.currentTimeMillis())
                    .apply()
            }
        )
        setContentView(view)
    }
}