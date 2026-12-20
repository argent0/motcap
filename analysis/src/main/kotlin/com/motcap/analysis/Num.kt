package com.motcap.analysis

import kotlin.math.abs

/**
 * Small numpy-equivalent helpers. Each one matches the numpy behaviour the desktop
 * pipeline relies on, including how NaN propagates, so results agree sample for sample.
 */
object Num {
    /**
     * Fill NaNs by linear interpolation over the sample index, like the desktop `_fill_xy`
     * column step: no finite values → unchanged; one → constant; otherwise `np.interp`,
     * which holds the first/last finite value beyond the ends.
     */
    fun fillNan(x: DoubleArray): DoubleArray {
        val out = x.copyOf()
        val good = x.indices.filter { x[it].isFinite() }
        if (good.isEmpty() || good.size == x.size) return out
        if (good.size == 1) {
            val v = x[good[0]]
            for (i in out.indices) if (!out[i].isFinite()) out[i] = v
            return out
        }
        var g = 0
        for (i in out.indices) {
            if (x[i].isFinite()) continue
            while (g + 1 < good.size && good[g + 1] < i) g++
            out[i] = when {
                i < good.first() -> x[good.first()]
                i > good.last() -> x[good.last()]
                else -> {
                    val i0 = good[g]; val i1 = good[g + 1]
                    x[i0] + (x[i1] - x[i0]) * (i - i0).toDouble() / (i1 - i0).toDouble()
                }
            }
        }
        return out
    }

    /** `np.gradient(f)` with unit spacing: central differences inside, one-sided at the ends. */
    fun gradient(f: DoubleArray): DoubleArray {
        val n = f.size
        require(n >= 2) { "gradient needs at least 2 samples" }
        val g = DoubleArray(n)
        g[0] = f[1] - f[0]
        g[n - 1] = f[n - 1] - f[n - 2]
        for (i in 1 until n - 1) g[i] = (f[i + 1] - f[i - 1]) / 2.0
        return g
    }

    /** `np.argmin` over `x[lo..hi]` (inclusive): the first NaN wins, as in numpy. */
    fun argmin(x: DoubleArray, lo: Int, hi: Int): Int {
        var best = lo
        for (i in lo..hi) {
            if (x[i].isNaN()) return i
            if (x[i] < x[best]) best = i
        }
        return best
    }

    /** `np.max` over `x[lo..hi]` (inclusive): NaN if any element is NaN. */
    fun max(x: DoubleArray, lo: Int, hi: Int): Double {
        var m = Double.NEGATIVE_INFINITY
        for (i in lo..hi) {
            if (x[i].isNaN()) return Double.NaN
            if (x[i] > m) m = x[i]
        }
        return m
    }

    /** Python's built-in `max(a, b)`: returns `a` unless `b > a` (so NaN in `a` sticks). */
    fun pyMax(a: Double, b: Double): Double = if (b > a) b else a

    /** Python `round(v)` to an int: halves go to the even neighbour. */
    fun pyRoundInt(v: Double): Int = Math.rint(v).toInt()

    /**
     * Python `round(v, places)`: rounds the exact binary value of [v] half-even, so
     * 62.9675 (stored as 62.96750000000000…3) becomes 62.968 as in Python. The desktop
     * gates working reps on these rounded values, so this must match exactly.
     */
    fun pyRound(v: Double, places: Int): Double {
        if (!v.isFinite()) return v
        return java.math.BigDecimal(v).setScale(places, java.math.RoundingMode.HALF_EVEN).toDouble()
    }

    /** `np.median` of the finite values passed in (mean of the middle two for even counts). */
    fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val s = values.sortedArray()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2.0
    }

    /** Solve a small dense system A·x = b by Gaussian elimination with partial pivoting. */
    fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        val m = Array(n) { r -> DoubleArray(n + 1).also { row -> a[r].copyInto(row); row[n] = b[r] } }
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[p][c])) p = r
            require(abs(m[p][c]) > 1e-300) { "singular system" }
            val tmp = m[c]; m[c] = m[p]; m[p] = tmp
            for (r in 0 until n) {
                if (r == c) continue
                val k = m[r][c] / m[c][c]
                if (k == 0.0) continue
                for (j in c..n) m[r][j] -= k * m[c][j]
            }
        }
        return DoubleArray(n) { m[it][n] / m[it][it] }
    }

}
