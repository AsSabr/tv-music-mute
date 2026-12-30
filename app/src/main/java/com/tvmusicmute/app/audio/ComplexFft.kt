package com.tvmusicmute.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Zero-dependency iterative radix-2 Cooley-Tukey FFT / IFFT for real-time audio DSP.
 * Array size [n] must be a power of 2.
 */
class ComplexFft(val n: Int) {
    private val bitRev = IntArray(n)
    private val cosTable: FloatArray
    private val sinTable: FloatArray

    init {
        require(n > 0 && (n and (n - 1)) == 0) { "FFT size must be a power of 2, got $n" }
        val logN = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) {
            var x = i
            var r = 0
            for (b in 0 until logN) {
                r = (r shl 1) or (x and 1)
                x = x ushr 1
            }
            bitRev[i] = r
        }

        val half = n / 2
        cosTable = FloatArray(half)
        sinTable = FloatArray(half)
        for (i in 0 until half) {
            val angle = -2.0 * PI * i / n
            cosTable[i] = cos(angle).toFloat()
            sinTable[i] = sin(angle).toFloat()
        }
    }

    fun fft(real: FloatArray, imag: FloatArray, inverse: Boolean = false) {
        // Bit-reversal permutation
        for (i in 0 until n) {
            val j = bitRev[i]
            if (i < j) {
                val tr = real[i]
                real[i] = real[j]
                real[j] = tr

                val ti = imag[i]
                imag[i] = imag[j]
                imag[j] = ti
            }
        }

        val sign = if (inverse) -1f else 1f
        var size = 2
        while (size <= n) {
            val halfSize = size ushr 1
            val tableStep = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in 0 until halfSize) {
                    val idx1 = i + j
                    val idx2 = idx1 + halfSize
                    val c = cosTable[k]
                    val s = sign * sinTable[k]

                    val tre = real[idx2] * c - imag[idx2] * s
                    val tim = real[idx2] * s + imag[idx2] * c

                    real[idx2] = real[idx1] - tre
                    imag[idx2] = imag[idx1] - tim
                    real[idx1] += tre
                    imag[idx1] += tim

                    k += tableStep
                }
                i += size
            }
            size = size shl 1
        }

        if (inverse) {
            val invN = 1f / n
            for (i in 0 until n) {
                real[i] *= invN
                imag[i] *= invN
            }
        }
    }
}
