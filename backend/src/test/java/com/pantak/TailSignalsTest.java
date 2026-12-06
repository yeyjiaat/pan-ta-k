package com.pantak;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class TailSignalsTest {
    @Test void shapeUsesTheVisiblePriceAndPriorHistogram() {
        var values = new ArrayList<>(Collections.nCopies(30, BigDecimal.TEN));
        assertEquals("ABOVE_FLAT", BuyPatterns.shape(values));
        values.add(BigDecimal.valueOf(12));
        assertEquals("ABOVE_UP", BuyPatterns.shape(values));
        values.add(BigDecimal.valueOf(8));
        assertEquals("BELOW_DOWN", BuyPatterns.shape(values));
        assertThrows(IllegalArgumentException.class, () -> BuyPatterns.shape(values.subList(0, 19)));
    }

    @Test void strictUnroundedThresholdAndMinimumSize() {
        assertFalse(BuyPatterns.qualifies(9, 9));
        assertFalse(BuyPatterns.qualifies(8, 10));
        assertTrue(BuyPatterns.qualifies(9, 10));
        assertTrue(BuyPatterns.qualifies(10, 10));
        assertTrue(BuyPatterns.qualifies(80001, 100000));
        assertFalse(BuyPatterns.qualifies(79999, 100000));
    }

    @Test void schedulesShanghaiWeekdaysInTheTenMinuteWindow() {
        var day = LocalDate.of(2026,12,4);
        assertFalse(TailScanner.inWindow(day.atTime(14,49)));
        assertTrue(TailScanner.inWindow(day.atTime(14,50)));
        assertTrue(TailScanner.inWindow(day.atTime(14,59)));
        assertFalse(TailScanner.inWindow(day.atTime(15,0)));
        assertFalse(TailScanner.inWindow(day.plusDays(1).atTime(14,50)));
    }
}
