package com.zeetech.uninstaller

import com.zeetech.uninstaller.bulk.apk.extractor.cleaner.BillingManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class BillingManagerTest {

    private fun invokeParseIsoPeriodToDays(period: String?): Int {
        val method = BillingManager::class.java.getDeclaredMethod(
            "parseIsoPeriodToDays",
            String::class.java
        )
        method.isAccessible = true
        return method.invoke(BillingManager, period) as Int
    }

    private fun calculateYearlySavingsPercent(
        monthlyOffer: BillingManager.PlanOfferInfo?,
        yearlyOffer: BillingManager.PlanOfferInfo?
    ): Int {
        val mMicros = monthlyOffer?.priceAmountMicros ?: 0L
        val yMicros = yearlyOffer?.priceAmountMicros ?: 0L
        return if (
            mMicros > 0L &&
            yMicros > 0L &&
            monthlyOffer?.priceCurrencyCode == yearlyOffer?.priceCurrencyCode
        ) {
            val monthlyEquivalent = yMicros.toDouble() / 12.0
            ((1.0 - monthlyEquivalent / mMicros.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 99)
        } else {
            0
        }
    }

    @Test
    fun productIds_matchExpectedPlayConsoleIds() {
        assertEquals("com.zeetech.uninstaller.monthly", BillingManager.PRODUCT_MONTHLY)
        assertEquals("com.zeetech.uninstaller.yearly", BillingManager.PRODUCT_YEARLY)
        assertEquals("com.zeetech.uninstaller.lifetime", BillingManager.PRODUCT_LIFETIME)
    }

    @Test
    fun initialState_hasSafeDefaults() {
        assertFalse(BillingManager.isBillingReady)
        assertFalse(BillingManager.isBillingReadyFlow.value)
        assertFalse(BillingManager.isPremium.value)
        assertFalse(BillingManager.hasCompletedInitialQuery.value)
        assertNull(BillingManager.activeSubscriptionProductId.value)
        assertTrue(BillingManager.productPrices.value.isEmpty())
        assertTrue(BillingManager.planOffers.value.isEmpty())
        assertFalse(BillingManager.pricesLoaded.value)
        assertFalse(BillingManager.priceLoadError.value)
        assertFalse(BillingManager.isRestoring.value)
        assertFalse(BillingManager.isPurchasePending.value)
        assertNull(BillingManager.restoreResult.value)
        assertNull(BillingManager.purchaseStatusMessage.value)
        assertFalse(BillingManager.DEBUG_FORCE_PREMIUM)
    }

    @Test
    fun clearMessages_keepsMessageFlowsNull() {
        BillingManager.clearRestoreResult()
        BillingManager.clearPurchaseStatusMessage()
        assertNull(BillingManager.restoreResult.value)
        assertNull(BillingManager.purchaseStatusMessage.value)
    }

    @Test
    fun planOfferInfo_holdsExpectedFieldsAndSupportsEquality() {
        val offer = BillingManager.PlanOfferInfo(
            productId = BillingManager.PRODUCT_YEARLY,
            formattedPrice = "$29.99",
            priceAmountMicros = 29_990_000L,
            priceCurrencyCode = "USD",
            hasFreeTrial = true,
            freeTrialDays = 7,
            offerToken = "offer-token-123"
        )

        assertEquals(BillingManager.PRODUCT_YEARLY, offer.productId)
        assertEquals("$29.99", offer.formattedPrice)
        assertEquals(29_990_000L, offer.priceAmountMicros)
        assertEquals("USD", offer.priceCurrencyCode)
        assertTrue(offer.hasFreeTrial)
        assertEquals(7, offer.freeTrialDays)
        assertEquals("offer-token-123", offer.offerToken)
        assertEquals(offer, offer.copy())
    }

    @Test
    fun parseIsoPeriodToDays_handlesValidAndInvalidPeriods() {
        assertEquals(0, invokeParseIsoPeriodToDays(null))
        assertEquals(0, invokeParseIsoPeriodToDays(""))
        assertEquals(0, invokeParseIsoPeriodToDays("   "))
        assertEquals(0, invokeParseIsoPeriodToDays("invalid"))
        assertEquals(0, invokeParseIsoPeriodToDays("P0D"))
        assertEquals(3, invokeParseIsoPeriodToDays("P3D"))
        assertEquals(7, invokeParseIsoPeriodToDays("P7D"))
        assertEquals(7, invokeParseIsoPeriodToDays("P1W"))
        assertEquals(14, invokeParseIsoPeriodToDays("P2W"))

        val oneMonthDays = invokeParseIsoPeriodToDays("P1M")
        assertTrue("Expected 28..31 days for P1M, got $oneMonthDays", oneMonthDays in 28..31)

        val oneYearDays = invokeParseIsoPeriodToDays("P1Y")
        assertTrue("Expected 365..366 days for P1Y, got $oneYearDays", oneYearDays in 365..366)
    }

    @Test
    fun savingsPercent_computesExpectedDiscountAndHandlesEdgeCases() {
        val monthly = BillingManager.PlanOfferInfo(
            productId = BillingManager.PRODUCT_MONTHLY,
            formattedPrice = "$4.99",
            priceAmountMicros = 5_000_000L,
            priceCurrencyCode = "USD",
            hasFreeTrial = false,
            freeTrialDays = 0,
            offerToken = "m-token"
        )
        val yearlyHalfOff = BillingManager.PlanOfferInfo(
            productId = BillingManager.PRODUCT_YEARLY,
            formattedPrice = "$30.00",
            priceAmountMicros = 30_000_000L,
            priceCurrencyCode = "USD",
            hasFreeTrial = true,
            freeTrialDays = 7,
            offerToken = "y-token"
        )

        assertEquals(50, calculateYearlySavingsPercent(monthly, yearlyHalfOff))
        assertEquals(0, calculateYearlySavingsPercent(null, yearlyHalfOff))
        assertEquals(0, calculateYearlySavingsPercent(monthly, null))

        // Mismatched currency returns 0
        val yearlyEur = yearlyHalfOff.copy(priceCurrencyCode = "EUR")
        assertEquals(0, calculateYearlySavingsPercent(monthly, yearlyEur))

        // Zero price returns 0
        val zeroMonthly = monthly.copy(priceAmountMicros = 0L)
        assertEquals(0, calculateYearlySavingsPercent(zeroMonthly, yearlyHalfOff))

        // More expensive yearly than 12x monthly clamps to 0
        val expensiveYearly = yearlyHalfOff.copy(priceAmountMicros = 70_000_000L)
        assertEquals(0, calculateYearlySavingsPercent(monthly, expensiveYearly))

        // Extreme discount clamps to 99
        val ultraCheapYearly = yearlyHalfOff.copy(priceAmountMicros = 1_000L)
        assertEquals(99, calculateYearlySavingsPercent(monthly, ultraCheapYearly))
    }
}
