package tv.matchday.camera.falcon

import android.app.AlertDialog

/**
 * "Format SD card" for the Live and Setup tabs: the Falcon records only on a card with its own
 * file system (exFAT) and shows any other card as unusable (red card symbol on its display).
 * Formatting erases the card, so it is asked for first.
 */
object FalconSdFormat {
    /** [status] gets progress and result texts on the UI thread. */
    fun ask(host: FalconHost, status: (String) -> Unit) {
        val c = host.control
        if (c == null || !host.connected) { status("Connect to the Falcon first"); return }
        if (c.state.sd?.present == false) { status("There is no SD card in the Falcon"); return }
        if (c.state.record?.active == true) { status("Stop the recording on the Falcon first"); return }
        AlertDialog.Builder(host.activity)
            .setTitle("Format the SD card in the Falcon?")
            .setMessage("Everything on the card is erased: recordings, photos and any other files. " +
                "The Falcon then prepares the card for itself. This takes up to a minute and a half.")
            .setPositiveButton("Erase and format") { _, _ ->
                status("Formatting the SD card … do not switch the Falcon off")
                host.bg({ status("The SD card was not formatted: $it") }) {
                    val card = c.formatSdCard()
                    host.post {
                        status(if (card?.ready == true) "SD card formatted: ${card.text()}" else "The Falcon could not format this card (${card?.text() ?: "no answer"})")
                        host.render()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
