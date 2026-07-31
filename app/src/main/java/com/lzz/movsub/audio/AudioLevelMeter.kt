package com.lzz.movsub.audio

import kotlin.math.log10
import kotlin.math.sqrt

object AudioLevelMeter {
    fun rms(samples: ShortArray, length: Int = samples.size): Float {
        if (length <= 0) return 0f

        var sum = 0.0
        for (index in 0 until length.coerceAtMost(samples.size)) {
            val normalized = samples[index] / Short.MAX_VALUE.toDouble()
            sum += normalized * normalized
        }
        return sqrt(sum / length).toFloat()
    }

    fun dbfs(samples: ShortArray, length: Int = samples.size): Float {
        val value = rms(samples, length)
        if (value <= 0f) return -120f
        return (20f * log10(value)).coerceAtLeast(-120f)
    }

    fun hasSignal(samples: ShortArray, length: Int = samples.size, thresholdDbfs: Float = -55f): Boolean {
        return dbfs(samples, length) > thresholdDbfs
    }
}
