package com.motcap.analysis

import kotlin.math.ceil

/**
 * `scipy.signal.find_peaks(x, distance=…, prominence=…)`: local maxima (flat tops report
 * their middle sample), then the distance filter (higher peaks win), then the minimum
 * prominence filter. Comparisons follow IEEE rules, so NaN samples never form peaks.
 */
object FindPeaks {
    fun find(x: DoubleArray, distance: Double? = null, prominence: Double? = null): IntArray {
        var peaks = localMaxima(x)
        if (distance != null) {
            require(distance >= 1) { "distance must be >= 1" }
            peaks = selectByDistance(peaks, x, ceil(distance).toInt())
        }
        if (prominence != null) {
            val prom = prominences(x, peaks)
            peaks = peaks.filterIndexed { i, _ -> prominence <= prom[i] }.toIntArray()
        }
        return peaks
    }

    fun localMaxima(x: DoubleArray): IntArray {
        val out = ArrayList<Int>()
        var i = 1
        val iMax = x.size - 1
        while (i < iMax) {
            if (x[i - 1] < x[i]) {
                var ahead = i + 1
                while (ahead < iMax && x[ahead] == x[i]) ahead++
                if (x[ahead] < x[i]) {
                    out += (i + ahead - 1) / 2
                    i = ahead
                }
            }
            i++
        }
        return out.toIntArray()
    }

    private fun selectByDistance(peaks: IntArray, x: DoubleArray, distance: Int): IntArray {
        val keep = BooleanArray(peaks.size) { true }
        // Highest first; ties keep their order (scipy's sort is stable for the sizes seen here).
        val order = peaks.indices.sortedBy { x[peaks[it]] }
        for (idx in order.indices.reversed()) {
            val j = order[idx]
            if (!keep[j]) continue
            var k = j - 1
            while (k >= 0 && peaks[j] - peaks[k] < distance) { keep[k] = false; k-- }
            k = j + 1
            while (k < peaks.size && peaks[k] - peaks[j] < distance) { keep[k] = false; k++ }
        }
        return peaks.filterIndexed { i, _ -> keep[i] }.toIntArray()
    }

    /** `scipy.signal.peak_prominences` with no window limit. */
    fun prominences(x: DoubleArray, peaks: IntArray): DoubleArray = DoubleArray(peaks.size) { n ->
        val peak = peaks[n]
        var leftMin = x[peak]
        var i = peak
        while (i >= 0 && x[i] <= x[peak]) { if (x[i] < leftMin) leftMin = x[i]; i-- }
        var rightMin = x[peak]
        i = peak
        while (i <= x.size - 1 && x[i] <= x[peak]) { if (x[i] < rightMin) rightMin = x[i]; i++ }
        x[peak] - maxOf(leftMin, rightMin)
    }
}
