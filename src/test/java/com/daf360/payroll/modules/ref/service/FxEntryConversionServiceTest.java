package com.daf360.payroll.modules.ref.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verifyNoInteractions;

/** Conversion d'un montant saisi, aux taux mensuels de la finance (2026-12-08). */
class FxEntryConversionServiceTest {

    private MonthlyFxStub fx;
    private FxEntryConversionService service;

    @BeforeEach
    void setUp() {
        fx = new MonthlyFxStub();
        service = new FxEntryConversionService(fx.service);
    }

    @Test
    void convert_sameCurrency_returnsAmountUnchanged() {
        assertEquals(new BigDecimal("198.00"), service.convert(new BigDecimal("198.00"), "EUR", "EUR"));
    }

    @Test
    void convert_tndToEur_appliesCurrentMonthRate() {
        fx.put("TND", "0.300000");
        // 198 TND x 0.30 EUR/TND = 59.4000 EUR
        assertEquals(0, new BigDecimal("59.4000").compareTo(service.convert(new BigDecimal("198"), "TND", "EUR")));
    }

    @Test
    void convert_tndToUsd_pivotsThroughEur() {
        fx.put("TND", "0.300000").put("USD", "0.920000");
        // 100 TND -> 30 EUR -> 30 / 0.92 = 32.6087 USD
        assertEquals(0, new BigDecimal("32.6087").compareTo(service.convert(new BigDecimal("100"), "TND", "USD")));
    }

    @Test
    void convert_eurToTnd_dividesByRate() {
        fx.put("TND", "0.300000");
        // 30 EUR / 0.30 = 100 TND
        assertEquals(0, new BigDecimal("100.0000").compareTo(service.convert(new BigDecimal("30"), "EUR", "TND")));
    }

    @Test
    void convert_usesTheRequestedMonth_notTheCurrentOne() {
        YearMonth march = YearMonth.of(2026, 3);
        fx.put("TND", "0.300000").put("TND", march, "0.290000", false);
        // 100 TND au taux de mars = 29 EUR (et non 30 au taux de décembre)
        assertEquals(0, new BigDecimal("29.0000").compareTo(
                service.convert(new BigDecimal("100"), "TND", "EUR", march)));
    }

    @Test
    void convert_noRateAtAll_throws() {
        FxEntryConversionException ex = assertThrows(FxEntryConversionException.class,
                () -> service.convert(new BigDecimal("100"), "XYZ", "EUR"));
        assertTrue(ex.getMessage().contains("XYZ"));
    }

    @Test
    void isNativeCurrency_tndForTunisia_returnsTrue() {
        assertTrue(service.isNativeCurrency(179L, "TND"));
        assertTrue(service.isNativeCurrency(179L, "tnd"));
    }

    @Test
    void isNativeCurrency_egpForEgypt_returnsTrue() {
        assertTrue(service.isNativeCurrency(53L, "EGP"));
    }

    @Test
    void isNativeCurrency_foreignOrUnknown_returnsFalse() {
        assertFalse(service.isNativeCurrency(179L, "EUR"));
        assertFalse(service.isNativeCurrency(999L, "TND"));
        assertFalse(service.isNativeCurrency(179L, null));
    }

    @Test
    void convert_fourArg_nativeCurrencyForTunisia_returnsAmountUnchangedWithoutRateLookup() {
        assertEquals(new BigDecimal("2070.28"), service.convert(new BigDecimal("2070.28"), "TND", "EUR", 179L));
        verifyNoInteractions(fx.repo);
    }

    @Test
    void convert_fourArg_nonNativeCurrency_appliesRealConversion() {
        fx.put("USD", "0.920000");
        // 100 USD entered for Tunisia -> 92.0000 EUR
        assertEquals(0, new BigDecimal("92.0000").compareTo(service.convert(new BigDecimal("100"), "USD", "EUR", 179L)));
    }
}
