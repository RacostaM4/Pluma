package com.noctuasilens.notas.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.noctuasilens.notas.MainActivity

/**
 * Quick Settings tile that launches Pluma directly into a new encrypted note.
 * Protected by `android.permission.BIND_QUICK_SETTINGS_TILE` in AndroidManifest.xml.
 */
class PlumaQuickNoteTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            tile.state = Tile.STATE_INACTIVE
            tile.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_QUICK_NOTE
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_QUICK_NOTE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            @SuppressLint("StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        const val ACTION_QUICK_NOTE = "com.noctuasilens.notas.action.QUICK_NOTE"
        const val ACTION_QUICK_VOICE_NOTE = "com.noctuasilens.notas.action.QUICK_VOICE_NOTE"
        private const val REQUEST_CODE_QUICK_NOTE = 2001
    }
}
