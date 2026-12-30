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
