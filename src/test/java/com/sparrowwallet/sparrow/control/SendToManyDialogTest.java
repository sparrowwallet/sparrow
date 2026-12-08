package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.BitcoinUnit;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.UnitFormat;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;

public class SendToManyDialogTest {
    private static final String ADDRESS_A = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq";
    private static final String ADDRESS_B = "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa";
    private static final String ADDRESS_C = "3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy";

    @BeforeEach
    public void setUp() {
        Network.set(Network.MAINNET);
    }

    private static SendToManyDialog.CsvPayments load(UnitFormat unitFormat, BitcoinUnit bitcoinUnit, String... rows) throws IOException {
        return SendToManyDialog.CsvPayments.read(new StringReader(String.join("\n", rows)), unitFormat, bitcoinUnit);
    }

    private static List<String> recipients(SendToManyDialog.CsvPayments csvPayments) {
        return csvPayments.payments().stream().map(recipient -> recipient.sendToAddress() + " " + recipient.payment().getAmount() + " " + recipient.payment().getLabel()).toList();
    }

    private static Double read(UnitFormat unitFormat, BitcoinUnit bitcoinUnit, String amount) {
        return new SendToManyDialog.UnitFormatDoubleConverter(unitFormat, bitcoinUnit).fromString(amount);
    }

    @Test
    public void testAmountWithoutGrouping() {
        Assertions.assertEquals(0.01, read(UnitFormat.DOT, BitcoinUnit.BTC, "0.01"));
        Assertions.assertEquals(0.01, read(UnitFormat.COMMA, BitcoinUnit.BTC, "0,01"));
        Assertions.assertEquals(0.01, read(UnitFormat.SPACE, BitcoinUnit.BTC, "0,01"));
        Assertions.assertEquals(0.01, read(UnitFormat.SPACE, BitcoinUnit.BTC, "0.01"));
        Assertions.assertEquals(1234.5, read(UnitFormat.DOT, BitcoinUnit.BTC, "1234.5"));
        Assertions.assertEquals(1234.5, read(UnitFormat.COMMA, BitcoinUnit.BTC, " 1234,5 "));
        Assertions.assertEquals(0.5, read(UnitFormat.DOT, BitcoinUnit.BTC, ".5"));
        Assertions.assertEquals(0.00001, read(UnitFormat.DOT, BitcoinUnit.BTC, "1E-5"));
        Assertions.assertEquals(0.00001, read(UnitFormat.COMMA, BitcoinUnit.BTC, "1E-5"));
        Assertions.assertEquals(0.00001234, read(UnitFormat.COMMA, BitcoinUnit.BTC, "1,234e-05"));
        Assertions.assertEquals(0.00001234, read(UnitFormat.DOT, BitcoinUnit.BTC, "1.234e-05"));
        Assertions.assertEquals(1234d, read(UnitFormat.DOT, BitcoinUnit.SATOSHIS, "1234"));
        Assertions.assertEquals(1234d, read(UnitFormat.DOT, BitcoinUnit.SATOSHIS, "1234.9"));
    }

    @Test
    public void testAmountGroupedInThrees() {
        Assertions.assertEquals(1234.5, read(UnitFormat.DOT, BitcoinUnit.BTC, "1,234.5"));
        Assertions.assertEquals(1234.5, read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.234,5"));
        Assertions.assertEquals(1234.5, read(UnitFormat.SPACE, BitcoinUnit.BTC, "1 234,5"));
        Assertions.assertEquals(1234.5, read(UnitFormat.SPACE, BitcoinUnit.BTC, "1 234,5"));
        Assertions.assertEquals(1234.5, read(UnitFormat.SPACE, BitcoinUnit.BTC, "1 234.5"));
        Assertions.assertEquals(1234567.89, read(UnitFormat.DOT, BitcoinUnit.BTC, "1,234,567.89"));
        Assertions.assertEquals(1234567.89, read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.234.567,89"));
        Assertions.assertEquals(12345d, read(UnitFormat.DOT, BitcoinUnit.BTC, "12,345"));
        Assertions.assertEquals(123456d, read(UnitFormat.COMMA, BitcoinUnit.BTC, "123.456"));
        Assertions.assertEquals(1234d, read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.234"));
        Assertions.assertEquals(1234d, read(UnitFormat.DOT, BitcoinUnit.BTC, "+1,234"));
        Assertions.assertEquals(1234d, read(UnitFormat.DOT, BitcoinUnit.SATOSHIS, "1,234"));
        Assertions.assertEquals(1234d, read(UnitFormat.COMMA, BitcoinUnit.SATOSHIS, "1.234"));
        Assertions.assertEquals(21000000d, read(UnitFormat.DOT, BitcoinUnit.SATOSHIS, "21,000,000"));
        Assertions.assertEquals(21000000d, read(UnitFormat.SPACE, BitcoinUnit.SATOSHIS, "21 000 000"));
    }

    @Test
    public void testAmountWithOtherGrouping() {
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "0.01"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "0.5"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "0.001"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "0.00050000"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.5"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "12.34"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.2345"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "1234.567"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.234.5"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "1,234.567"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, ".5"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.234e-05"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.234E-4"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.BTC, "1.234.567E-4"));
        Assertions.assertNull(read(UnitFormat.COMMA, BitcoinUnit.SATOSHIS, "1.5"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, "0,01"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, "0,5"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, "0,001"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, "1,00,000"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, "1,234,"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, ",234"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, "0.123,456"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, "-1,234"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.BTC, "1,234E-3"));
        Assertions.assertNull(read(UnitFormat.SPACE, BitcoinUnit.BTC, "1 234e-05"));
        Assertions.assertNull(read(UnitFormat.DOT, BitcoinUnit.SATOSHIS, "1,23"));
        Assertions.assertNull(read(UnitFormat.SPACE, BitcoinUnit.BTC, "0 01"));
        Assertions.assertNull(read(UnitFormat.SPACE, BitcoinUnit.BTC, "1 23"));
        Assertions.assertNull(read(UnitFormat.SPACE, BitcoinUnit.BTC, "1  234"));
    }

    @Test
    public void testCsvPayments() throws IOException {
        String[] rows = {"Address,Amount,Label", ADDRESS_A + ",0.01,pay A", "", ADDRESS_B + ",\"1,234.5\",pay B", "name@example.com,2,pay C"};
        SendToManyDialog.CsvPayments csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, rows);
        Assertions.assertEquals(List.of(ADDRESS_A + " 1000000 pay A", ADDRESS_B + " 123450000000 pay B", "name@example.com 200000000 pay C"), recipients(csvPayments));
        Assertions.assertEquals(List.of(), csvPayments.invalidAddresses());
        Assertions.assertEquals(List.of(), csvPayments.unreadAmounts());

        csvPayments = load(UnitFormat.COMMA, BitcoinUnit.BTC, ADDRESS_A + ",\"0,01\",pay A", ADDRESS_B + ",2");
        Assertions.assertEquals(List.of(ADDRESS_A + " 1000000 pay A", ADDRESS_B + " 200000000 "), recipients(csvPayments));
        Assertions.assertEquals(List.of(), csvPayments.unreadAmounts());

        csvPayments = load(UnitFormat.DOT, BitcoinUnit.SATOSHIS, ADDRESS_A + ",\"21,000\",pay A");
        Assertions.assertEquals(List.of(ADDRESS_A + " 21000 pay A"), recipients(csvPayments));
    }

    @Test
    public void testCsvPaymentsInvalidAddress() throws IOException {
        SendToManyDialog.CsvPayments csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, ADDRESS_A + ",1,pay A", "Total,3,", ADDRESS_C + ",2,pay C");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 pay A", ADDRESS_C + " 200000000 pay C"), recipients(csvPayments));
        Assertions.assertEquals(1, csvPayments.invalidAddresses().size());
        Assertions.assertEquals(List.of(), csvPayments.unreadAmounts());
    }

    @Test
    public void testCsvPaymentsUnreadAmount() throws IOException {
        SendToManyDialog.CsvPayments csvPayments = load(UnitFormat.COMMA, BitcoinUnit.BTC, ADDRESS_A + ",1,a", ADDRESS_B + ",0.5,b", ADDRESS_C + ",2,c");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a", ADDRESS_C + " 200000000 c"), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 2 (0.5)"), csvPayments.unreadAmounts());
        Assertions.assertEquals(List.of(), csvPayments.invalidAddresses());

        csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, ADDRESS_A + ",\"0,5\",a", "name@example.com,1.234e,b", ADDRESS_C + ",2,c", ADDRESS_B + ",,d");
        Assertions.assertEquals(List.of(ADDRESS_C + " 200000000 c"), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 1 (0,5)", "row 2 (1.234e)", "row 4"), csvPayments.unreadAmounts());

        csvPayments = load(UnitFormat.COMMA, BitcoinUnit.BTC, "Address,Amount,Label", ADDRESS_A + ",0.01,a", ADDRESS_B + ",0.02,b");
        Assertions.assertEquals(List.of(), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 2 (0.01)", "row 3 (0.02)"), csvPayments.unreadAmounts());
        Assertions.assertEquals(List.of(), csvPayments.invalidAddresses());
    }

    @Test
    public void testCsvPaymentsUnreadRecipientAndAmount() throws IOException {
        SendToManyDialog.CsvPayments csvPayments = load(UnitFormat.COMMA, BitcoinUnit.BTC, ADDRESS_A + ",1,a", "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNb,0.5,b", ADDRESS_C + ",2,c");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a", ADDRESS_C + " 200000000 c"), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 2 (0.5)"), csvPayments.unreadAmounts());
        Assertions.assertEquals(List.of(), csvPayments.invalidAddresses());

        csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, ADDRESS_A + ",1,a", "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx,\"0,5\",b", "Address,Amount,Label", "Total");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a"), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 2 (0,5)", "row 3 (Amount)", "row 4"), csvPayments.unreadAmounts());
        Assertions.assertEquals(List.of(), csvPayments.invalidAddresses());
    }

    @Test
    public void testCsvPaymentsHeader() throws IOException {
        SendToManyDialog.CsvPayments csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, "", " ", ",,", "Address,Amount,Label", ADDRESS_A + ",1,a");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a"), recipients(csvPayments));
        Assertions.assertEquals(List.of(), csvPayments.unreadAmounts());
        Assertions.assertEquals(List.of(), csvPayments.invalidAddresses());

        csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, "Address", ADDRESS_A + ",1,a");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a"), recipients(csvPayments));
        Assertions.assertEquals(List.of(), csvPayments.unreadAmounts());
    }

    @Test
    public void testCsvPaymentsByteOrderMark() throws IOException {
        SendToManyDialog.CsvPayments csvPayments = load(UnitFormat.COMMA, BitcoinUnit.BTC, "\uFEFF" + ADDRESS_A + ",0.5,a", ADDRESS_C + ",2,c");
        Assertions.assertEquals(List.of(ADDRESS_C + " 200000000 c"), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 1 (0.5)"), csvPayments.unreadAmounts());

        csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, "\uFEFF" + ADDRESS_A + ",1,a", ADDRESS_C + ",2,c");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a", ADDRESS_C + " 200000000 c"), recipients(csvPayments));
        Assertions.assertEquals(List.of(), csvPayments.invalidAddresses());

        csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, "\uFEFF\"" + ADDRESS_A + "\",1,a");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a"), recipients(csvPayments));
    }

    @Test
    public void testCsvPaymentsRowNumber() throws IOException {
        SendToManyDialog.CsvPayments csvPayments = load(UnitFormat.COMMA, BitcoinUnit.BTC, ADDRESS_A + ",1,a", "", ADDRESS_B + ",0.5,b");
        Assertions.assertEquals(List.of("row 3 (0.5)"), csvPayments.unreadAmounts());

        csvPayments = load(UnitFormat.COMMA, BitcoinUnit.BTC, "Address,Amount,Label", "", ADDRESS_A + ",1,a", "", ",,", ADDRESS_B + ",0.5,b", "", ADDRESS_C + ",,c");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a"), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 6 (0.5)", "row 8"), csvPayments.unreadAmounts());

        csvPayments = SendToManyDialog.CsvPayments.read(new StringReader(ADDRESS_A + ",1,a\r\n\r\n" + ADDRESS_B + ",0.5,b\r\n"), UnitFormat.COMMA, BitcoinUnit.BTC);
        Assertions.assertEquals(List.of("row 3 (0.5)"), csvPayments.unreadAmounts());
    }

    @Test
    public void testCsvPaymentsRecipientAlone() throws IOException {
        SendToManyDialog.CsvPayments csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, ADDRESS_A + ",1,a", ADDRESS_B, ADDRESS_C + ",2,c");
        Assertions.assertEquals(List.of(ADDRESS_A + " 100000000 a", ADDRESS_C + " 200000000 c"), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 2"), csvPayments.unreadAmounts());

        csvPayments = load(UnitFormat.DOT, BitcoinUnit.BTC, ADDRESS_A + ";1;a", ADDRESS_B + ";2;b", ADDRESS_C + ";3;c");
        Assertions.assertEquals(List.of(), recipients(csvPayments));
        Assertions.assertEquals(List.of("row 2", "row 3"), csvPayments.unreadAmounts());
    }
}
