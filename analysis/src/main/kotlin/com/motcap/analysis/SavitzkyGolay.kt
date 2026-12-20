package com.motcap.analysis

/**
 * `scipy.signal.savgol_filter(x, window, polyorder, deriv, delta)` with the default
 * `mode='interp'`: least-squares polynomial convolution inside, and a polynomial fit to
 * the first/last window for the edge samples.
 */
object SavitzkyGolay {
    fun filter(x: DoubleArray, window: Int, polyorder: Int, deriv: Int = 0, delta: Double = 1.0): DoubleArray {
        require(window % 2 == 1 && window > polyorder) { "window must be odd and > polyorder" }
        require(window <= x.size) { "window ($window) longer than the series (${x.size})" }
        val half = window / 2
        val c = coefficients(window, polyorder, deriv, delta)
        val n = x.size
        val y = DoubleArray(n)
        for (i in half until n - half) {
            var s = 0.0
            for (j in 0 until window) s += c[j] * x[i - half + j]
            y[i] = s
        }
        fitEdge(x, 0, window, 0, half, polyorder, deriv, delta, y)
        fitEdge(x, n - window, n, n - half, n, polyorder, deriv, delta, y)
        return y
    }

    /** Coefficients in "dot" order: y[i] = Σ c[j]·x[i − half + j]. */
    fun coefficients(window: Int, polyorder: Int, deriv: Int, delta: Double): DoubleArray {
        val half = window / 2
        val p = polyorder + 1
        // A is p × window with A[k][j] = t_j^k, t = −half..half. Minimum-norm solution of
        // A·c = e·deriv!/delta^deriv is c = Aᵀ (A Aᵀ)⁻¹ rhs.
        val t = DoubleArray(window) { (it - half).toDouble() }
        val aat = Array(p) { r -> DoubleArray(p) { s -> t.sumOf { Math.pow(it, (r + s).toDouble()) } } }
        val rhs = DoubleArray(p).also { it[deriv] = factorial(deriv) / Math.pow(delta, deriv.toDouble()) }
        val w = Num.solve(aat, rhs)
        return DoubleArray(window) { j -> (0 until p).sumOf { k -> w[k] * Math.pow(t[j], k.toDouble()) } }
    }

    private fun fitEdge(
        x: DoubleArray, winStart: Int, winStop: Int, interpStart: Int, interpStop: Int,
        polyorder: Int, deriv: Int, delta: Double, y: DoubleArray,
    ) {
        val m = winStop - winStart
        val p = polyorder + 1
        // Least-squares fit of x[winStart until winStop] against u = 0..m-1 (normal equations).
        val vtv = Array(p) { r -> DoubleArray(p) { s -> (0 until m).sumOf { Math.pow(it.toDouble(), (r + s).toDouble()) } } }
        val vty = DoubleArray(p) { r -> (0 until m).sumOf { Math.pow(it.toDouble(), r.toDouble()) * x[winStart + it] } }
        val coef = Num.solve(vtv, vty) // ascending powers
        val scale = Math.pow(delta, deriv.toDouble())
        for (i in interpStart until interpStop) {
            val u = (i - winStart).toDouble()
            var v = 0.0
            for (k in deriv until p) v += coef[k] * fallingFactorial(k, deriv) * Math.pow(u, (k - deriv).toDouble())
            y[i] = v / scale
        }
    }

    private fun factorial(n: Int): Double = (1..n).fold(1.0) { acc, k -> acc * k }
    private fun fallingFactorial(k: Int, d: Int): Double = (0 until d).fold(1.0) { acc, j -> acc * (k - j) }
}
