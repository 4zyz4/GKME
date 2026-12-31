package com.zyz4.gkme.service

/** Output report 3: enable mask, LT, RT, large, small, duration, delay, repeat. */
internal object XboxRumble {
    fun payload(data: ByteArray): ByteArray? = when {
        data.size == 8 -> data
        data.size == 9 && data[0].toInt() == 3 -> data.copyOfRange(1, 9)
        else -> null
    }

    fun amplitude(value: Byte): Int = (value.toInt() and 0xff).coerceAtMost(100) * 255 / 100
}
