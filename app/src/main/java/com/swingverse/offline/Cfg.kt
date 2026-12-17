package com.swingverse.offline

object Cfg {
    /** The live game. Change this one line if the game ever moves to another address. */
    const val HOST = "25d.earthtojake.com"
    const val ORIGIN = "https://$HOST"

    /**
     * The game never needs more than 60 frames a second, but on a 90 or 120 Hz screen it would draw
     * every one of them. Holding the screen at 60 Hz while the game runs halves that work with no
     * loss of picture quality. Set to 0 to let the screen run at its own rate.
     */
    const val GAME_REFRESH_HZ = 60f
    const val UA =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/130.0.0.0 Mobile Safari/537.36"
}
