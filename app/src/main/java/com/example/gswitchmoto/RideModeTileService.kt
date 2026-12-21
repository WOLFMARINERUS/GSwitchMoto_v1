package com.example.gswitchmoto

import android.app.PendingIntent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build

class RideModeTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val active = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)
        val intent = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_TILE_MODE)
            .putExtra(MainActivity.EXTRA_TILE_ENABLE, !active)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        if (Build.VERSION.SDK_INT >= 34) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                TILE_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile() {
        val active = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)
        qsTile?.apply {
            state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = if (active) "Остановить поездку" else "Поехали"
            if (Build.VERSION.SDK_INT >= 29) subtitle = if (active) "Нажми, чтобы выключить режим" else "Запуск режима поездки"
            contentDescription = if (active) "Остановить режим поездки" else "Запустить режим поездки"
            icon = Icon.createWithResource(this@RideModeTileService, R.drawable.ic_notification_status)
            updateTile()
        }
    }

    companion object {
        const val PREFS = "automation"
        const val KEY_ACTIVE = "ride_mode_active"
        private const val TILE_REQUEST_CODE = 24

        fun refresh(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    requestListeningState(context, ComponentName(context, RideModeTileService::class.java))
                }
            }
        }
    }
}
