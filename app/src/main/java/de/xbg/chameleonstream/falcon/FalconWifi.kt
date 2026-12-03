package de.xbg.chameleonstream.falcon

/** JSON of the Falcon's client-Wi-Fi commands (flat objects; parsed without org.json so it is unit-testable). */
object FalconWifi {
    data class Net(val ssid: String, val rssi: Int, val secured: Boolean) {
        /** 0..4 bars from RSSI. */
        val bars get() = when { rssi >= -55 -> 4; rssi >= -65 -> 3; rssi >= -75 -> 2; rssi >= -85 -> 1; else -> 0 }
    }
    data class SavedNet(val id: String, val ssid: String)
    data class Saved(val current: SavedNet?, val list: List<SavedNet>)

    private fun str(o: String, k: String) = Regex("\"$k\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(o)?.groupValues?.get(1)?.let(::unescape)
    private fun unescape(s: String) = s.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\/", "/")
    private val obj = Regex("\\{[^{}]*\\}")

    fun parseScan(json: String): List<Net> = obj.findAll(json).mapNotNull { m ->
        val o = m.value
        val ssid = str(o, "ssid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Net(ssid, Regex("\"rssi\":(-?\\d+)").find(o)?.groupValues?.get(1)?.toInt() ?: -100, !o.contains("\"password\":false"))
    }.groupBy { it.ssid }.map { (_, v) -> v.maxBy { it.rssi } }.sortedByDescending { it.rssi }

    fun parseSaved(json: String): Saved {
        val current = Regex("\"current_using_wifi\":(\\{[^{}]*\\})").find(json)?.groupValues?.get(1)?.let { o ->
            val ssid = str(o, "ssid"); val id = str(o, "id")
            if (ssid != null && id != null) SavedNet(id, ssid) else null
        }
        val listJson = json.substringAfter("\"wifi_info\":", "")
        val list = obj.findAll(listJson).mapNotNull { m -> val o = m.value; SavedNet(str(o, "id") ?: return@mapNotNull null, str(o, "ssid") ?: return@mapNotNull null) }.toList()
        return Saved(current, list)
    }

    fun forgetJson(ids: List<String>) =
        "{\"clean_all\":false,\"list\":[" + ids.joinToString(",") { "{\"id\":${FalconProtocol.jsonString(it)}}" } + "]}"

    /** Human text for a ULWCA answer. */
    fun connectResult(answer: String?, ssid: String): Pair<Boolean, String> = when {
        answer == null -> false to "No answer from the Falcon."
        answer.contains("\"success\":true") -> true to "The Falcon is connected to \"$ssid\"."
        answer.contains("UC01") -> false to "The Falcon could not log in to \"$ssid\": wrong password, or the network is out of range."
        answer.contains("UC02") -> true to "The Falcon joined \"$ssid\", but that network has no internet (fine for streaming on it)."
        answer.contains("UC12") -> false to "The Falcon is not ready yet (device info). Try again in a moment."
        else -> false to "The Falcon answered: $answer"
    }
}
