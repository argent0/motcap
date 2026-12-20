package com.motcap.analysis

import com.motcap.analysis.Fixtures.arr
import com.motcap.analysis.Fixtures.assertClose
import com.motcap.analysis.Fixtures.d
import com.motcap.analysis.Fixtures.i
import com.motcap.analysis.Fixtures.invoke
import com.motcap.analysis.Fixtures.obj
import com.motcap.analysis.Fixtures.s
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.math.min

/** Filters, derivatives and peak finding against scipy/numpy reference output. */
class FiltersParityTest {
    private val fx = Fixtures.load("filters.json")
    private val signals = fx("signals").obj()
    private fun signal(name: String) = Fixtures.doubles(signals(name))
    private val noisy = signal("noisy")

    @Test fun butterworthCoefficientsMatchScipy() {
        for (c in fx("butter").arr().map { it.obj() }) {
            val fs = c("fs").d()!!; val cutoff = c("cutoff").d()!!
            val f = Butterworth.lowPass(4, min(0.99, cutoff / (0.5 * fs)))
            assertClose("b@$cutoff/$fs", Fixtures.doubles(c("b")), f.b, rel = 1e-9)
            assertClose("a@$cutoff/$fs", Fixtures.doubles(c("a")), f.a, rel = 1e-9)
        }
    }

    @Test fun filtfiltMatchesScipy() {
        for (c in fx("butter").arr().map { it.obj() }) {
            val fs = c("fs").d()!!; val cutoff = c("cutoff").d()!!
            val f = Butterworth.lowPass(4, min(0.99, cutoff / (0.5 * fs)))
            assertClose("filtfilt@$cutoff/$fs", Fixtures.doubles(c("filtfilt")), Butterworth.filtfilt(f, noisy), rel = 1e-9)
            assertClose("filtfilt16@$cutoff/$fs", Fixtures.doubles(c("filtfilt16")), Butterworth.filtfilt(f, signal("edge16")), rel = 1e-9)
        }
    }

    @Test fun desktopLpfMatchesIncludingNanFillAndShortFallback() {
        for (c in fx("lpf").arr().map { it.obj() }) {
            val got = Butterworth.lpf(Fixtures.doubles(c("x")), c("cutoff").d()!!, c("fs").d()!!)
            assertClose("lpf ${c("name").s()}", Fixtures.doubles(c("y")), got, rel = 1e-9)
        }
    }

    @Test fun savitzkyGolayMatchesScipyInterpMode() {
        for (c in fx("savgol").arr().map { it.obj() }) {
            val w = c("window").i(); val p = c("polyorder").i(); val d = c("deriv").i(); val delta = c("delta").d()!!
            val got = SavitzkyGolay.filter(noisy, w, p, d, delta)
            assertClose("savgol w=$w p=$p d=$d", Fixtures.doubles(c("y")), got, rel = 1e-8)
        }
    }

    @Test fun findPeaksMatchesScipy() {
        for (c in fx("find_peaks").arr().map { it.obj() }) {
            val x = signal(c("signal").s())
            val dist = c("distance").d()!!
            val prom = c("prominence").let { if (it is JsonNull) null else it.d() }
            val got = FindPeaks.find(x, distance = dist, prominence = prom)
            assertArrayEquals("peaks ${c("signal").s()} d=$dist p=$prom", Fixtures.ints(c("peaks")), got)
        }
    }

    @Test fun gradientMatchesNumpy() {
        val g = fx("gradient").obj()
        assertClose("gradient", Fixtures.doubles(g("y")), Num.gradient(Fixtures.doubles(g("x"))), rel = 1e-12)
    }
}
