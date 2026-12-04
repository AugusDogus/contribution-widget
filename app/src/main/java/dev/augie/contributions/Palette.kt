package dev.augie.contributions

/** augie.gg's tokens (src/styles/globals.css, src/lib/activity.ts), as ARGB ints. */
object Palette {
    const val ACCENT = 0xFF8FE3F0.toInt()
    const val FG_3 = 0x82EEF4F6.toInt()
    const val PROGRESS = 0xFFF2C94C.toInt()

    /** The accent at 24%, 46%, 72% and 100%, over a faint blank. */
    fun cell(shade: Shade): Int = when (shade) {
        Shade.None -> 0x14FFFFFF
        Shade.First -> 0x3D8FE3F0
        Shade.Second -> 0x758FE3F0
        Shade.Third -> 0xB88FE3F0.toInt()
        Shade.Fourth -> ACCENT
    }
}
