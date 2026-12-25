package com.hea.cli.mobile.client

/** Logical dimensions are dp/pt. Only a visible recovery consumes a rotation. */
enum class WaitScene(val side: Int) {
    RECOVERY(160), FEEDBACK(112), ORIGINAL(96), UPGRADE(72), REFRESH(60)
}

/** Only the presentation hosts have a clock. No coroutine, network or per-account state here. */
object BrandMotion {
    val delayMillis = 650
    val firstOpen = "push"
    val openingLead = "Small on purpose."
    val openingAccent = "Fast"
    val openingEnd = " by design."
    val signature = "$openingLead $openingAccent$openingEnd"

    /** The push drawing and both text spans share the same normalized playhead. */
    fun leadOpacity(progress: Double) = reveal(progress, 520)
    fun finishOpacity(progress: Double) = reveal(progress, 590)
    private fun reveal(progress: Double, start: Int): Double {
        if (!progress.isFinite()) return 0.0
        val u = ((progress * 1000 - start) / 70).coerceIn(0.0, 1.0)
        return u * u * (3 - 2 * u)
    }

    val original = "pip-glide"
    val feedback = "pip-glide"
    private val recovery = listOf("pip-glide", "dune-listen", "flint-radar")
    fun waiting(index: Int): String = recovery[index.mod(recovery.size)]
    fun next(index: Int): Int = (index.mod(recovery.size) + 1) % recovery.size
    fun clip(scene: WaitScene, index: Int): String = when (scene) {
        WaitScene.RECOVERY -> waiting(index)
        WaitScene.ORIGINAL -> original
        WaitScene.FEEDBACK -> feedback
        WaitScene.UPGRADE, WaitScene.REFRESH -> "pip-glide"
    }

    /** Unknown totals use an indeterminate trail instead of an estimated percentage. */
    fun progress(completed: Long, total: Long): Double? =
        if (total > 0) completed.coerceIn(0L, total).toDouble() / total else null
}

/** Ephemeral gesture for a single About page. Hosts supply monotonic time. */
class OpeningGesture {
    private var last = 0L
    private var count = 0

    fun tap(nowMillis: Long): Boolean {
        count = if (count > 0 && nowMillis >= last && nowMillis - last <= 700L) count + 1 else 1
        last = nowMillis
        if (count < 5) return false
        reset()
        return true
    }

    fun reset() { count = 0; last = 0L }
}

/** Remap the wait illustration when it is decoded. Opening art and source files stay untouched. */
data class FlightPalette(val dark: Boolean, val monochrome: Boolean) {
    val track = if (monochrome) {
        if (dark) "FFFFFF" else "000000"
    } else if (dark) "72BAFF" else "095DCC"

    fun color(hex: String, gradient: Boolean): String {
        // White is also the solid glint in each eye.
        if (hex == "FFFFFF" && !gradient) return hex
        return when (hex) {
            "D2BD99", "D3B178", "FFFDF7", "B9D0DE", "F9EFDE" ->
                choose("073B92", "EFFAFF", "000000", "FFFFFF")
            "FAFBF1", "FDFBF1", "FFFDF5", "FEFEFC" ->
                choose("145BCA", "52AAFF", "222222", "999999")
            "FFFFFF", "FFFBEC" -> choose("8BE2FF", "EFFAFF", "F5F5F5", "FFFFFF")
            "E9DBC2" -> choose("1383DF", "72D4FF", "777777", "BBBBBB")
            else -> if (monochrome) gray(hex) else hex
        }
    }

    private fun choose(light: String, night: String, onWhite: String, onBlack: String) =
        if (monochrome) { if (dark) onBlack else onWhite } else if (dark) night else light

    private fun gray(hex: String): String {
        val value = hex.toInt(16)
        val luma = ((value shr 16) * 2126 + (value shr 8 and 255) * 7152 + (value and 255) * 722 + 5000) / 10000
        return luma.toString(16).uppercase().padStart(2, '0').repeat(3)
    }
}
