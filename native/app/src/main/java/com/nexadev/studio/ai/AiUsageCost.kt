package com.nexadev.studio.ai

/** Optional USD estimate from provider-reported token usage and user-supplied model rates. */
internal object AiUsageCost {
    fun parsePricePerMillion(value: String): Double? {
        val normalized = value.trim().replace(',', '.')
        if (normalized.isEmpty()) return null
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100_000.0 }
    }

    fun estimateUsd(
        promptTokens: Int?,
        completionTokens: Int?,
        inputUsdPerMillion: Double?,
        outputUsdPerMillion: Double?,
    ): Double? {
        if (promptTokens == null || completionTokens == null ||
            promptTokens < 0 || completionTokens < 0 ||
            inputUsdPerMillion == null || outputUsdPerMillion == null ||
            !inputUsdPerMillion.isFinite() || !outputUsdPerMillion.isFinite() ||
            inputUsdPerMillion !in 0.0..100_000.0 || outputUsdPerMillion !in 0.0..100_000.0
        ) return null
        val estimate = (promptTokens.toDouble() * inputUsdPerMillion +
            completionTokens.toDouble() * outputUsdPerMillion) / 1_000_000.0
        return estimate.takeIf { it.isFinite() && it >= 0.0 }
    }
}
