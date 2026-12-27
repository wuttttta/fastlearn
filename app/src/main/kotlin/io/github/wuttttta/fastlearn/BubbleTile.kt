package io.github.wuttttta.fastlearn

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile that shows and hides the bubble. */
class BubbleTile : TileService() {

    override fun onStartListening() = refresh()

    override fun onClick() {
        if (!AppState.serviceConnected) {
            // The service was never turned on, so there is no bubble to show: open the app's steps.
            val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            return
        }
        val store = Store(this)
        store.bubbleOn = !store.bubbleOn
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val connected = AppState.serviceConnected
        val on = connected && Store(this).bubbleOn
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (!connected) "Set up" else if (on) "On" else "Off"
        tile.updateTile()
    }
}
