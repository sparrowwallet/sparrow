package com.sparrowwallet.sparrow;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.util.Locale;

public class UnitFormatTest {
    @Test
    public void testFormatOutput() {
        Assertions.assertEquals("1,234,567", UnitFormat.DOT.formatSatsValue(1234567L));
        Assertions.assertEquals("1,234,567.89", UnitFormat.DOT.formatCurrencyValue(1234567.89));
        Assertions.assertEquals("1.234.567", UnitFormat.COMMA.formatSatsValue(1234567L));
        Assertions.assertEquals("1.234.567,89", UnitFormat.COMMA.formatCurrencyValue(1234567.89));
        Assertions.assertEquals("1 234 567", UnitFormat.SPACE.formatSatsValue(1234567L));
        Assertions.assertEquals("1 234 567,89", UnitFormat.SPACE.formatCurrencyValue(1234567.89));
        Assertions.assertEquals("0,12345678", UnitFormat.SPACE.formatBtcValue(12345678L));
    }

    @Test
    public void testFormatIgnoresDefaultLocale() {
        Locale defaultLocale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("fa-IR"));
            Assertions.assertEquals("1 234 567,89", UnitFormat.SPACE.getCurrencyFormat().format(1234567.89));
            Assertions.assertEquals("1,234.5", new DecimalFormat("#,##0.##", UnitFormat.DOT.getDecimalFormatSymbols()).format(1234.5));
            Assertions.assertEquals("-1.234,50", UnitFormat.COMMA.formatDecimalValue(-1234.5, 2));
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    public void roundedCurrencyValueIsFormattedWithItsOwnDecimalPlaces() {
        Assertions.assertEquals("1,234,567.89", UnitFormat.DOT.formatCurrencyValue(new BigDecimal("1234567.89")));
        Assertions.assertEquals("-1.234.567,80", UnitFormat.COMMA.formatCurrencyValue(new BigDecimal("-1234567.80")));
        Assertions.assertEquals("1 234 567", UnitFormat.SPACE.formatCurrencyValue(new BigDecimal("1234567")));
        Assertions.assertEquals("29,235", UnitFormat.SPACE.formatCurrencyValue(new BigDecimal("29.235")));
        Assertions.assertEquals("0.00", UnitFormat.DOT.formatCurrencyValue(new BigDecimal("0.00")));
        Assertions.assertEquals("-0.01", UnitFormat.DOT.formatCurrencyValue(new BigDecimal("-0.01")));
        Assertions.assertEquals("12,000", UnitFormat.DOT.formatCurrencyValue(new BigDecimal("1.2E4")));

        //A value too large for a double to hold exactly is written in full
        Assertions.assertEquals("20,999,999,999,999,999,999,999,979,000,000.01", UnitFormat.DOT.formatCurrencyValue(new BigDecimal("20999999999999999999999979000000.01")));
        Assertions.assertEquals("90071992547409.93", UnitFormat.DOT.tableFormatCurrencyValue(new BigDecimal("90071992547409.93")));

        Assertions.assertEquals("1234567.89", UnitFormat.DOT.tableFormatCurrencyValue(new BigDecimal("1234567.89")));
        Assertions.assertEquals("-1234567,89", UnitFormat.COMMA.tableFormatCurrencyValue(new BigDecimal("-1234567.89")));
        Assertions.assertEquals("5400", UnitFormat.SPACE.tableFormatCurrencyValue(new BigDecimal("5400")));

        Locale defaultLocale = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("fa-IR"));
            Assertions.assertEquals("1,234,567.89", UnitFormat.DOT.formatCurrencyValue(new BigDecimal("1234567.89")));
        } finally {
            Locale.setDefault(defaultLocale);
        }
    }

    @Test
    public void enteredCurrencyValueIsReadWithTheSeparatorsOfTheFormat() {
        Assertions.assertEquals(new BigDecimal("1234.5"), UnitFormat.DOT.parseCurrencyValue("1234.5", 2));
        Assertions.assertEquals(new BigDecimal("1234567.89"), UnitFormat.DOT.parseCurrencyValue(" 1,234,567.89 ", 2));
        Assertions.assertEquals(new BigDecimal("1234567.89"), UnitFormat.COMMA.parseCurrencyValue("1.234.567,89", 2));
        Assertions.assertEquals(new BigDecimal("1234567.89"), UnitFormat.SPACE.parseCurrencyValue("1 234 567,89", 2));
        Assertions.assertEquals(new BigDecimal("1234567.89"), UnitFormat.SPACE.parseCurrencyValue("1\u00A0234\u202F567,89", 2));
        Assertions.assertEquals(new BigDecimal("-7739.90"), UnitFormat.DOT.parseCurrencyValue("-7,739.90", 2));
        Assertions.assertEquals(new BigDecimal("0"), UnitFormat.DOT.parseCurrencyValue("0", 2));
        Assertions.assertEquals(new BigDecimal("0.5"), UnitFormat.DOT.parseCurrencyValue(".5", 2));
        Assertions.assertEquals(new BigDecimal("12"), UnitFormat.DOT.parseCurrencyValue("12.", 2));
        Assertions.assertEquals(new BigDecimal("16201"), UnitFormat.DOT.parseCurrencyValue("16,201", 0));
        Assertions.assertEquals(new BigDecimal("1.234"), UnitFormat.DOT.parseCurrencyValue("1.234", 3));
        Assertions.assertEquals(new BigDecimal("9".repeat(60)), UnitFormat.DOT.parseCurrencyValue("9".repeat(60), 2));
    }

    @Test
    public void enteredCurrencyValueIsNotReadWithTheSeparatorsOfAnotherFormat() {
        //The decimal comma of another format is not a grouping separator, which would read the amount a hundred times too large
        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.DOT.parseCurrencyValue("1,23", 2));
        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.DOT.parseCurrencyValue("1.234,56", 2));
        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.COMMA.parseCurrencyValue("1.23", 2));
        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.COMMA.parseCurrencyValue("1,234.56", 2));
        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.SPACE.parseCurrencyValue("1 23,45", 2));
        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.DOT.parseCurrencyValue("12,34,567", 2));
        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.DOT.parseCurrencyValue(",123", 2));
        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.DOT.parseCurrencyValue("1234,567", 2));
    }

    @Test
    public void enteredCurrencyValueMustBeAPlainAmountOfTheCurrency() {
        for(String text : new String[] {null, "", " ", "-", ".", "-.", "abc", "1.234", "1.2.3", "1e3", "1E-5", "+5", "5-", "--5", "0x10", "1,234.567", "\u0661\u0662", "NaN", "Infinity", "$5", "5 USD"}) {
            Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.DOT.parseCurrencyValue(text, 2), String.valueOf(text));
        }

        Assertions.assertThrows(NumberFormatException.class, () -> UnitFormat.DOT.parseCurrencyValue("16201.5", 0));
    }

    @Test
    public void currencyValueEntryIsLimitedToTheCharactersAndDecimalPlacesOfAnAmount() {
        for(String text : new String[] {"", "-", "1", "-1", "1.", "1.2", "1.23", ".5", "1,234", "1,234.56", "1,2"}) {
            Assertions.assertTrue(UnitFormat.DOT.isCurrencyValueEntry(text, 2), text);
        }
        for(String text : new String[] {"1.234", "1.2.3", "1.2,3", "a", "1e3", "+1", "1-", "--1", " 1", "1 234"}) {
            Assertions.assertFalse(UnitFormat.DOT.isCurrencyValueEntry(text, 2), text);
        }

        Assertions.assertTrue(UnitFormat.SPACE.isCurrencyValueEntry("1\u00A0234,5", 2));
        Assertions.assertTrue(UnitFormat.COMMA.isCurrencyValueEntry("1.234,5", 2));
        Assertions.assertFalse(UnitFormat.COMMA.isCurrencyValueEntry("1,234", 2));
        Assertions.assertTrue(UnitFormat.DOT.isCurrencyValueEntry("16201", 0));
        Assertions.assertTrue(UnitFormat.DOT.isCurrencyValueEntry("16201.", 0));
        Assertions.assertFalse(UnitFormat.DOT.isCurrencyValueEntry("16201.5", 0));
    }

    @Test
    public void testFormatDecimalValue() {
        Assertions.assertEquals("0.13", UnitFormat.DOT.formatDecimalValue(0.125, 2));
        Assertions.assertEquals("1 234,6", UnitFormat.SPACE.formatDecimalValue(1234.56, 1));
        Assertions.assertEquals("0,125", UnitFormat.COMMA.formatDecimalValue(0.125, 0, 3));
        Assertions.assertEquals("8", UnitFormat.COMMA.formatDecimalValue(8.0, 0, 3));
    }

    @Test
    public void testNormaliseGroupingSeparators() {
        Assertions.assertEquals("1 234 567,89", UnitFormat.SPACE.normaliseGroupingSeparators("1 234 567,89"));
        Assertions.assertEquals("1 234,5", UnitFormat.SPACE.normaliseGroupingSeparators("1 234,5"));
        Assertions.assertEquals("1 234.5", UnitFormat.DOT.normaliseGroupingSeparators("1 234.5"));
        Assertions.assertEquals("1 234,5", UnitFormat.COMMA.normaliseGroupingSeparators("1 234,5"));
    }
}
