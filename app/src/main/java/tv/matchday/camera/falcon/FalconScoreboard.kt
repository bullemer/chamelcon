package tv.matchday.camera.falcon

import org.json.JSONObject

/**
 * The scoreboard the Falcon draws into its own picture (firmware 6.x "clock scoreboard"), so it
 * is in the SD recording and in the live stream the phone forwards. JSON over MQTT:
 *   ScoreboardSetReq  {"Style":5,"SectionLength":s,"Content":{Hide,GameName,HomeInfo,AwayInfo,Section}}
 *   ScoreboardGetReq  {"Style":5} -> {"ErrCode":0,"Style","SectionLength","Content":{… ,"Clock":{"State"},"Rect"}}
 *   ScoreboardClockCtrlReq {"Action":"START"|"STOP"} -> {"ErrCode":0,"State":"RUNNING"|"STOP"}
 *   ScoreboardClockTimeSetReq {"Value":s}, ScoreboardClockTimeGetReq {} -> {"Value":s}
 * Team: {"Name","Score","TeamColor","TextColor"}, colours 0xRRGGBB. Section: {"Value":n,"Txt":"1st half"}.
 * Style 5 is the one with a clock (ScoreboardStyleListReq lists 0-5). Checked on a Falcon 6.2.1.
 */
object FalconScoreboard {
    const val STYLE_CLOCK = 5

    data class Team(val name: String, val score: Int, val color: Int) {
        /** White text on dark colours, black on light ones. */
        val textColor get() = if (luma(color) > 150) 0x000000 else 0xFFFFFF
        fun json() = JSONObject().put("Name", name.take(32)).put("Score", score.coerceIn(0, 999))
            .put("TeamColor", color and 0xFFFFFF).put("TextColor", textColor)
    }

    data class Board(
        val home: Team = Team("HOME", 0, 0xD32F2F),
        val away: Team = Team("AWAY", 0, 0x1565C0),
        val title: String = "",
        val period: Int = 0,          // index into [periods]
        val periodMinutes: Int = 45,
        val shown: Boolean = true,
    ) {
        fun setRequest(): String {
            val p = periods.getOrElse(period) { periods[0] }
            val content = JSONObject().put("Hide", if (shown) 0 else 1).put("GameName", title.take(48))
                .put("HomeInfo", home.json()).put("AwayInfo", away.json())
                .put("Section", JSONObject().put("Value", p.value).put("Txt", p.label))
            return JSONObject().put("Style", STYLE_CLOCK).put("SectionLength", periodMinutes.coerceIn(1, 180) * 60)
                .put("Content", content).toString()
        }
    }

    /** What the period field offers; [value] is the section number the Falcon gets. */
    data class Period(val label: String, val value: Int)
    val periods = listOf(
        Period("1st half", 1), Period("2nd half", 2), Period("Extra time 1", 3), Period("Extra time 2", 4),
        Period("Penalties", 5), Period("1st quarter", 1), Period("2nd quarter", 2), Period("3rd quarter", 3),
        Period("4th quarter", 4), Period("1st period", 1), Period("2nd period", 2), Period("3rd period", 3),
    )

    /** Team colours to pick from (name, 0xRRGGBB). */
    val colors = listOf(
        "Red" to 0xD32F2F, "Blue" to 0x1565C0, "Light blue" to 0x4FC3F7, "Green" to 0x2E7D32,
        "Yellow" to 0xFBC02D, "Orange" to 0xEF6C00, "Purple" to 0x6A1B9A, "Black" to 0x111111,
        "White" to 0xFFFFFF, "Grey" to 0x757575, "Claret" to 0x7B1E3C, "Navy" to 0x0D1B4C,
    )

    /** The board as the Falcon has it (ScoreboardGetRsp); null when none is set. */
    fun parseGet(json: String): Board? = runCatching {
        val o = JSONObject(json)
        if (o.optInt("ErrCode", -1) != 0) return null
        val c = o.optJSONObject("Content") ?: return null
        fun team(t: JSONObject?, fallback: Team) = t?.let { Team(it.optString("Name", fallback.name), it.optInt("Score"), it.optInt("TeamColor", fallback.color)) } ?: fallback
        val section = c.optJSONObject("Section")
        val label = section?.optString("Txt").orEmpty()
        val value = section?.optInt("Value", 1) ?: 1
        val idx = periods.indexOfFirst { it.label == label }.takeIf { it >= 0 } ?: periods.indexOfFirst { it.value == value }.coerceAtLeast(0)
        Board(team(c.optJSONObject("HomeInfo"), Board().home), team(c.optJSONObject("AwayInfo"), Board().away),
            c.optString("GameName"), idx, (o.optInt("SectionLength", 2700) / 60).coerceAtLeast(1), c.optInt("Hide") == 0)
    }.getOrNull()

    /** "RUNNING" / "STOP" from a get or clock answer. */
    fun clockState(json: String): String? = runCatching {
        val o = JSONObject(json)
        o.optJSONObject("Content")?.optJSONObject("Clock")?.optString("State")?.takeIf { it.isNotEmpty() }
            ?: o.optString("State").takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun errCode(json: String): Int = runCatching { JSONObject(json).optInt("ErrCode", -1) }.getOrDefault(-1)
    fun seconds(json: String): Int? = runCatching { JSONObject(json).takeIf { it.optInt("ErrCode", -1) == 0 }?.optInt("Value") }.getOrNull()

    fun clockText(seconds: Int) = "%02d:%02d".format(seconds / 60, seconds % 60)

    private fun luma(c: Int) = (0.299 * (c shr 16 and 0xFF) + 0.587 * (c shr 8 and 0xFF) + 0.114 * (c and 0xFF))
}
