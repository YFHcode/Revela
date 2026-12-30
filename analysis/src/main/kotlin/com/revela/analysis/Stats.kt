package com.revela.analysis

import kotlin.math.abs
import kotlin.math.sqrt

/** How often something happened against how often chance would have it. */
data class Excess(val observed: Double, val expected: Double, val z: Double) {
    val lift: Double get() = if (expected <= 0) 0.0 else observed / expected
}

object Stats {

    /**
     * Do [cases] hit more often than [others] do in comparable moments? Comparing
     * within strata keeps "both happen in the evening" from looking like a link.
     */
    fun <T> excess(cases: List<T>, others: List<T>, stratum: (T) -> Int, hit: (T) -> Boolean): Excess {
        val baseline = others.groupBy(stratum)
        var observed = 0.0
        var expected = 0.0
        var variance = 0.0
        for ((key, group) in cases.groupBy(stratum)) {
            val base = baseline[key]?.takeIf { it.size >= 5 } ?: continue
            val rate = (base.count(hit) + 0.5) / (base.size + 1.0)
            observed += group.count(hit)
            expected += group.size * rate
            variance += group.size * rate * (1 - rate) * (1 + group.size.toDouble() / base.size)
        }
        return Excess(observed, expected, if (variance < 1e-9) 0.0 else (observed - expected) / sqrt(variance))
    }

    /** How two groups differ in a rate: z-score, and rate of the first over rate of the second. */
    data class Contrast(val z: Double, val ratio: Double)

    /**
     * Mantel-Haenszel comparison of [a] and [b] within strata. Unlike [excess] it treats
     * both groups as measured, so strata where either is rare count for little.
     */
    fun <T> compare(a: List<T>, b: List<T>, stratum: (T) -> Int, hit: (T) -> Boolean): Contrast {
        val other = b.groupBy(stratum)
        var difference = 0.0
        var variance = 0.0
        var above = 0.0
        var below = 0.0
        for ((key, group) in a.groupBy(stratum)) {
            val base = other[key] ?: continue
            val n1 = group.size.toDouble()
            val n0 = base.size.toDouble()
            val n = n1 + n0
            val hits1 = group.count(hit)
            val hits0 = base.count(hit)
            val hits = (hits1 + hits0).toDouble()
            difference += hits1 - n1 * hits / n
            variance += n1 * n0 * hits * (n - hits) / (n * n * (n - 1))
            above += hits1 * n0 / n
            below += hits0 * n1 / n
        }
        return Contrast(if (variance < 1e-9) 0.0 else difference / sqrt(variance), (above + 0.5) / (below + 0.5))
    }

    /**
     * Mann-Whitney z-score for "[a] tends to be larger than [b]". Rank-based, so
     * a few extreme days cannot create a pattern by themselves.
     */
    fun mannWhitneyZ(a: List<Double>, b: List<Double>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val n = a.size + b.size
        val ranks = ranks((a + b).toDoubleArray())
        val u = a.indices.sumOf { ranks[it] } - a.size * (a.size + 1) / 2.0
        val ties = (a + b).groupingBy { it }.eachCount().values.sumOf { it.toDouble() * it * it - it }
        val variance = a.size.toDouble() * b.size / 12.0 * (n + 1 - ties / (n.toDouble() * (n - 1)))
        return if (variance < 1e-9) 0.0 else (u - a.size * b.size / 2.0) / sqrt(variance)
    }

    /** Spearman rank correlation as a z-score, r·√(n−1). */
    fun spearmanZ(a: List<Double>, b: List<Double>): Double =
        if (a.size < 3) 0.0 else pearson(ranks(a.toDoubleArray()), ranks(b.toDoubleArray())) * sqrt(a.size - 1.0)

    /** 1-based ranks; ties share their average rank. */
    fun ranks(values: DoubleArray): DoubleArray {
        val indexed = values.withIndex().sortedBy { it.value }
        val out = DoubleArray(values.size)
        var i = 0
        while (i < indexed.size) {
            var j = i
            while (j + 1 < indexed.size && indexed[j + 1].value == indexed[i].value) j++
            for (k in i..j) out[indexed[k].index] = (i + j) / 2.0 + 1.0
            i = j + 1
        }
        return out
    }

    private fun pearson(a: DoubleArray, b: DoubleArray): Double {
        val meanA = a.average()
        val meanB = b.average()
        val cov = a.indices.sumOf { (a[it] - meanA) * (b[it] - meanB) }
        val denom = sqrt(a.sumOf { (it - meanA) * (it - meanA) } * b.sumOf { (it - meanB) * (it - meanB) })
        return if (abs(denom) < 1e-12) 0.0 else cov / denom
    }
}
