package com.gaeul.allin

/** Select one runtime type, never the union declared for backward compatibility. */
internal object ForegroundServicePolicy {
    @JvmField val DATA_SYNC = 0x00000001
    @JvmField val MEDIA_PLAYBACK = 0x00000002
    @JvmField val SPECIAL_USE = 0x40000000

    interface Promoter {
        @Throws(Exception::class)
        fun legacy()

        @Throws(Exception::class)
        fun typed(type: Int)
    }

    @JvmStatic
    fun typeForSdk(sdk: Int): Int = typeForSdk(sdk, false)

    @JvmStatic
    fun typeForSdk(sdk: Int, audio: Boolean): Int {
        val base = if (sdk >= 34) SPECIAL_USE else if (sdk >= 29) DATA_SYNC else 0
        return if (sdk >= 29 && audio) base or MEDIA_PLAYBACK else base
    }

    @JvmStatic
    fun name(type: Int): String = when (type) {
        SPECIAL_USE or MEDIA_PLAYBACK -> "specialUse|mediaPlayback"
        DATA_SYNC or MEDIA_PLAYBACK -> "dataSync|mediaPlayback"
        SPECIAL_USE -> "specialUse"
        DATA_SYNC -> "dataSync"
        0 -> "legacy"
        else -> "unknown"
    }

    @JvmStatic
    @Throws(Exception::class)
    fun promote(sdk: Int, promoter: Promoter): Int = promote(sdk, false, promoter)

    @JvmStatic
    @Throws(Exception::class)
    fun promote(sdk: Int, audio: Boolean, promoter: Promoter): Int {
        val type = typeForSdk(sdk, audio)
        if (sdk >= 29) promoter.typed(type) else promoter.legacy()
        // A typed failure propagates; no manifest-default or dataSync fallback.
        return type
    }
}