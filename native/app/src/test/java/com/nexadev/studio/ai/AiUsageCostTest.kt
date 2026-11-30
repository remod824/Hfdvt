package com.nexadev.studio.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiUsageCostTest {
    @Test fun estimatesUsdFromSeparateInputAndOutputRates() {
        val estimate = AiUsageCost.estimateUsd(2_000, 1_000, 0.50, 1.50)
        assertEquals(0.0025, estimate!!, 0.000000001)
    }

    @Test fun parsesDecimalCommaAndRejectsInvalidOrUnsafeRates() {
        assertEquals(1.25, AiUsageCost.parsePricePerMillion(" 1,25 ")!!, 0.0)
        listOf("", "free", "-1", "NaN", "Infinity", "100001", "1.2.3").forEach {
            assertNull("accepted invalid price: $it", AiUsageCost.parsePricePerMillion(it))
        }
    }

    @Test fun estimateRequiresBothRatesAndValidTokenCounts() {
        assertNull(AiUsageCost.estimateUsd(10, 5, 1.0, null))
        assertNull(AiUsageCost.estimateUsd(-1, 5, 1.0, 1.0))
        assertNull(AiUsageCost.estimateUsd(10, null, 1.0, 1.0))
        assertEquals(0.0, AiUsageCost.estimateUsd(0, 0, 0.0, 0.0)!!, 0.0)
        assertTrue(AiUsageCost.estimateUsd(Int.MAX_VALUE, Int.MAX_VALUE, 100_000.0, 100_000.0)!!.isFinite())
    }
}
