package app.tailguard.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import app.tailguard.MainActivity
import app.tailguard.R
import java.util.concurrent.Executor

/**
 * Quick Settings tile "Scan copied": copy a token address or link anywhere, pull down the shade, tap the tile,
 * and Tailguard opens on its risk card. Android lets an app read the clipboard only while it is in front, so
 * the tile opens Tailguard and the app reads the clipboard once its window has focus.
 */
class ScanTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.tile_label)
            if (Build.VERSION.SDK_INT >= 29) subtitle = getString(R.string.tile_subtitle)
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = MainActivity.scanClipboardIntent(this)
        val open = {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
        if (isLocked) unlockAndRun { open() } else open()
    }

    companion object {
        /** Android 13+: asks the system to show "Add tile to Quick Settings?" (one tap instead of editing the panel). */
        @RequiresApi(33)
        fun requestAdd(context: Context, executor: Executor, onResult: (Int) -> Unit) {
            val manager = context.getSystemService(StatusBarManager::class.java) ?: return
            manager.requestAddTileService(
                ComponentName(context, ScanTileService::class.java),
                context.getString(R.string.tile_label),
                Icon.createWithResource(context, R.drawable.ic_tile_scan),
                executor,
            ) { result -> onResult(result) }
        }
    }
}
