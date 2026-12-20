package com.motcap.analysis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** Digital IIR filter coefficients, `a[0] == 1`. */
class Iir(val b: DoubleArray, val a: DoubleArray)

/**
 * Butterworth low-pass design and zero-phase filtering, matching
 * `scipy.signal.butter(order, wn, 'low')` and `scipy.signal.filtfilt(b, a, x)`
 * (odd padding of 3·max(len(a), len(b)) samples, steady-state initial conditions).
 */
object Butterworth {
    private data class C(val re: Double, val im: Double) {
        operator fun plus(o: C) = C(re + o.re, im + o.im)
        operator fun minus(o: C) = C(re - o.re, im - o.im)
        operator fun times(o: C) = C(re * o.re - im * o.im, re * o.im + im * o.re)
        operator fun times(k: Double) = C(re * k, im * k)
        operator fun div(o: C): C {
            val d = o.re * o.re + o.im * o.im
            return C((re * o.re + im * o.im) / d, (im * o.re - re * o.im) / d)
        }
    }

    /** Low-pass design; [wn] is the cutoff as a fraction of Nyquist (0 < wn < 1). */
    fun lowPass(order: Int, wn: Double): Iir {
        require(order >= 1 && wn > 0 && wn < 1) { "bad Butterworth spec: order=$order wn=$wn" }
        // Analog prototype poles: -exp(iπm/(2N)), m = -N+1, -N+3, …, N-1.
        val fs = 2.0
        val warped = 2 * fs * tan(PI * wn / fs)
        val fs2 = 2 * fs
        val poles = (0 until order).map { k ->
            val m = -order + 1 + 2 * k
            val theta = PI * m / (2.0 * order)
            C(-cos(theta), -sin(theta)) * warped
        }
        // Bilinear transform; all zeros land at z = -1.
        val zPoles = poles.map { (C(fs2, 0.0) + it) / (C(fs2, 0.0) - it) }
        var den = C(1.0, 0.0)
        for (p in poles) den *= C(fs2, 0.0) - p
        val gain = (C(Math.pow(warped, order.toDouble()), 0.0) / den).re
        val b = poly(List(order) { C(-1.0, 0.0) }).map { it * gain }
        val a = poly(zPoles)
        return Iir(b.toDoubleArray(), a.toDoubleArray())
    }

    /** Coefficients of ∏(x − r), highest power first (real parts; roots come in conjugate pairs). */
    private fun poly(roots: List<C>): List<Double> {
        var c = listOf(C(1.0, 0.0))
        for (r in roots) {
            val next = MutableList(c.size + 1) { C(0.0, 0.0) }
            for (i in c.indices) {
                next[i] = next[i] + c[i]
                next[i + 1] = next[i + 1] - c[i] * r
            }
            c = next
        }
        return c.map { it.re }
    }

    /** `scipy.signal.lfilter` (direct form II transposed) with initial state [zi]. */
    fun lfilter(f: Iir, x: DoubleArray, zi: DoubleArray): DoubleArray {
        val b = f.b; val a = f.a
        val n = max(a.size, b.size)
        val z = zi.copyOf(n - 1)
        val y = DoubleArray(x.size)
        for (i in x.indices) {
            val xi = x[i]
            val yi = b[0] * xi + (if (n > 1) z[0] else 0.0)
            for (k in 0 until n - 2) z[k] = b.getOr(k + 1) * xi + z[k + 1] - a.getOr(k + 1) * yi
            if (n > 1) z[n - 2] = b.getOr(n - 1) * xi - a.getOr(n - 1) * yi
            y[i] = yi
        }
        return y
    }

    /** `scipy.signal.lfilter_zi`: state for a unit-step steady state. */
    fun lfilterZi(f: Iir): DoubleArray {
        val n = max(f.a.size, f.b.size)
        val a = DoubleArray(n) { f.a.getOr(it) / f.a[0] }
        val b = DoubleArray(n) { f.b.getOr(it) / f.a[0] }
        val m = n - 1
        // (I − companion(a)ᵀ) zi = b[1:] − a[1:]·b[0]
        val mat = Array(m) { r ->
            DoubleArray(m) { c ->
                val companionT = when {
                    c == 0 -> -a[r + 1]          // first row of companion, transposed → first column
                    r == c - 1 -> 1.0            // sub-diagonal ones, transposed → super-diagonal
                    else -> 0.0
                }
                (if (r == c) 1.0 else 0.0) - companionT
            }
        }
        val rhs = DoubleArray(m) { b[it + 1] - a[it + 1] * b[0] }
        return Num.solve(mat, rhs)
    }

    /** `scipy.signal.filtfilt(b, a, x)` with the default odd padding. */
    fun filtfilt(f: Iir, x: DoubleArray): DoubleArray {
        val edge = 3 * max(f.a.size, f.b.size)
        require(x.size > edge) { "filtfilt needs more than $edge samples, got ${x.size}" }
        val n = x.size
        val ext = DoubleArray(n + 2 * edge)
        for (i in 0 until edge) ext[i] = 2 * x[0] - x[edge - i]
        x.copyInto(ext, edge)
        for (i in 0 until edge) ext[edge + n + i] = 2 * x[n - 1] - x[n - 2 - i]
        val zi = lfilterZi(f)
        val fwd = lfilter(f, ext, DoubleArray(zi.size) { zi[it] * ext[0] })
        fwd.reverse()
        val back = lfilter(f, fwd, DoubleArray(zi.size) { zi[it] * fwd[0] })
        back.reverse()
        return back.copyOfRange(edge, edge + n)
    }

    /**
     * The desktop `motion.hip_fe.lpf`: order-4 zero-phase low-pass at [cutoffHz] for a
     * series sampled at [fs]. NaNs are interpolated first; fewer than order·3 finite
     * samples returns the input unchanged; series too short to pad fall back to a
     * Savitzky–Golay smooth (window ≤ 9, order 2).
     */
    fun lpf(x: DoubleArray, cutoffHz: Double, fs: Double, order: Int = 4): DoubleArray {
        val finite = x.count { it.isFinite() }
        if (finite < order * 3) return x.copyOf()
        val y = Num.fillNan(x)
        val wn = min(0.99, cutoffHz / (0.5 * fs))
        val f = lowPass(order, wn)
        val padlen = 3 * max(f.a.size, f.b.size)
        if (y.size <= padlen) {
            val w = min(9, y.size / 2 * 2 + 1)
            return if (w >= 5) SavitzkyGolay.filter(y, w, 2) else y
        }
        return filtfilt(f, y)
    }

    private fun DoubleArray.getOr(i: Int) = if (i < size) this[i] else 0.0
}
