package com.apex.androidisland

import android.content.Context

data class IslandConfig(
    var xDp: Int = 0,
    var yDp: Int = 8,
    var compactWidthDp: Int = 156,
    var compactHeightDp: Int = 34,
    // Unified Corner Radius controlling ALL boxes (compact, volume, expanded notif, clipboard)
    var cornerRadiusDp: Int = 24,
    var speedIdx: Int = 2,
    var bounceIdx: Int = 2,
    var displaySecs: Int = 4
) {
    val stiffness: Float
        get() = STIFFNESS[speedIdx.coerceIn(0, STIFFNESS.lastIndex)]

    val dampingRatio: Float
        get() = DAMPING[bounceIdx.coerceIn(0, DAMPING.lastIndex)]

    val sequenceDurationScale: Float
        get() = SEQ_SCALES[speedIdx.coerceIn(0, SEQ_SCALES.lastIndex)]

    fun save(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("x", xDp)
            .putInt("y", yDp)
            .putInt("cw", compactWidthDp)
            .putInt("ch", compactHeightDp)
            .putInt("cr", cornerRadiusDp)
            .putInt("speed", speedIdx)
            .putInt("bounce", bounceIdx)
            .putInt("secs", displaySecs)
            .apply()
    }

    companion object {
        private const val PREFS = "android_island_cfg"
        val STIFFNESS = floatArrayOf(150f, 250f, 400f, 650f, 1000f)
        val DAMPING = floatArrayOf(1.0f, 0.80f, 0.65f, 0.50f, 0.38f)
        val SEQ_SCALES = floatArrayOf(1.28f, 1.12f, 1.0f, 0.84f, 0.70f)

        fun load(ctx: Context): IslandConfig {
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return IslandConfig(
                xDp = sp.getInt("x", 0),
                yDp = sp.getInt("y", 8),
                compactWidthDp = sp.getInt("cw", 156),
                compactHeightDp = sp.getInt("ch", 34),
                cornerRadiusDp = sp.getInt("cr", 24),
                speedIdx = sp.getInt("speed", 2),
                bounceIdx = sp.getInt("bounce", 2),
                displaySecs = sp.getInt("secs", 4)
            )
        }
    }
}
