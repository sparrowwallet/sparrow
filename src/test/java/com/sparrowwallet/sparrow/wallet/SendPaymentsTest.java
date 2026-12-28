package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.BitcoinUnit;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.control.ComboBoxTextField;
import com.sparrowwallet.sparrow.event.SpendUtxoEvent;
import javafx.application.Application;
import javafx.beans.property.ObjectProperty;
import javafx.event.ActionEvent;
import javafx.scene.control.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The payments of the send tab as other UTXOs are chosen to fund them, or another payment is added to them.
 */
public class SendPaymentsTest {
    private static final Sha256Hash FUNDING_TXID = Sha256Hash.wrap("6b8e3f2a1d4c5b7a9e0f1a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f");
    private static final String ADDRESS = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx";

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private final Wallet wallet = new Wallet("send");
    private final BlockTransactionHashIndex first = new BlockTransactionHashIndex(FUNDING_TXID, 900, null, null, 0, 100_000);
    private final BlockTransactionHashIndex second = new BlockTransactionHashIndex(FUNDING_TXID, 900, null, null, 1, 200_000);
    private final BlockTransactionHashIndex third = new BlockTransactionHashIndex(FUNDING_TXID, 900, null, null, 2, 300_000);

    private final TabPane paymentTabs = new TabPane();
    private final List<Boolean> rebuilds = new ArrayList<>();
    private int paymentRebuilds;
    private int sendToManyRequests;
    private SendController sendController;

    @BeforeAll
    public static void setUpAll() {
        testHome = TestHome.use(tempHome);
        try {
            //Allows controls to be created without starting JavaFX
            Application.setUserAgentStylesheet("none");
        } catch(IllegalStateException e) {
            //already set
        }
    }

    @AfterAll
    public static void tearDownAll() {
        testHome.restore();
    }

    @BeforeEach
    public void setUp() {
        Network.set(Network.TESTNET);
        //The controllers without their FXML. The transaction is not rebuilt, only how it would be: with max switched on (true) or off (false)
        sendController = new SendController() {
            @Override
            public void updateTransaction() {
                paymentRebuilds++;
            }

            @Override
            public void updateTransaction(List<Payment> transactionPayments) {
            }

            @Override
            public void updateTransaction(boolean sendAll) {
                rebuilds.add(sendAll);
                super.updateTransaction(sendAll);
            }

            @Override
            public void clear(ActionEvent event) {
                paymentTabs.getTabs().clear();
                addEmptyPayment();
            }

            @Override
            void setInputFieldsDisabled(boolean disablePayments, boolean disableFeeSelection) {
            }

            @Override
            boolean openSendToMany() {
                sendToManyRequests++;
                return true;
            }

            @Override
            public Tab getPaymentTab() {
                return new Tab();
            }
        };
        sendController.walletForm = new WalletForm(null, wallet);
        setField(SendController.class, sendController, "paymentTabs", paymentTabs);
        setField(SendController.class, sendController, "createButton", new Button());
        setField(SendController.class, sendController, "notificationButton", new Button());
    }

    @AfterEach
    public void tearDown() {
        Network.set(null);
    }

    @Test
    public void enteredAmountIsKept() {
        PaymentController payment = addPayment();
        text(payment, "amount").setText("50000");
        spend(first, second);
        assertAmount(payment, "50000", false);
        spend(third);
        assertAmount(payment, "50000", false);
        assertEquals(List.of(third), new ArrayList<>(((PresetUtxoSelector)sendController.getUtxoSelector()).getPresetUtxos()));
    }

    @Test
    public void maxIsTheDefault() {
        PaymentController payment = addPayment();
        spend(first, second);
        assertAmount(payment, "300000", true);
        spend(first, second, third);
        assertAmount(payment, "600000", true);
    }

    @Test
    public void maxIsKeptWhenTheUnitIsChanged() {
        PaymentController payment = addPayment();
        spend(first, second);
        unit(payment).setValue(BitcoinUnit.BTC);
        assertAmount(payment, "0.003", true);
        spend(first, second, third);
        assertAmount(payment, "0.006", true);
    }

    @Test
    public void pastedBtcAmountEqualToMaxIsKept() {
        PaymentController payment = addPayment();
        spend(first, second);
        paymentRebuilds = 0;
        payment.setPastedBtcAmount("0.003");
        assertEquals("0.003", text(payment, "amount").getText());
        assertFalse(payment.isSendMax());
        assertTrue(paymentRebuilds > 0);
        spend(first, second, third);
        assertAmount(payment, "0.003", false);
    }

    @Test
    public void enteredAmountIsKeptWhenTheUnitIsChanged() {
        PaymentController payment = addPayment();
        text(payment, "amount").setText("50000");
        unit(payment).setValue(BitcoinUnit.BTC);
        assertAmount(payment, "0.0005", false);
        spend(first, second);
        assertAmount(payment, "0.0005", false);
    }

    @Test
    public void maxIsKeptWhenClickedAgainWithoutARecipient() {
        PaymentController payment = addPayment();
        spend(first, second);
        text(payment, "address").setText("");
        //As a click on the button does before its action
        payment.setSendMax(!payment.isSendMax());
        payment.setMaxInput(null);
        assertAmount(payment, "300000", true);
        spend(third);
        assertAmount(payment, "300000", true);
        spend(first);
        assertAmount(payment, "100000", true);
    }

    @Test
    public void severalPaymentsAreKept() {
        PaymentController payment = addPayment();
        PaymentController maxPayment = addPayment();
        text(payment, "amount").setText("50000");
        text(maxPayment, "amount").setText("60000");
        maxPayment.setSendMax(true);
        spend(first, second);
        assertAmount(payment, "50000", false);
        assertAmount(maxPayment, "60000", true);
    }

    @Test
    public void paymentsOfAReplacementAreNotKept() {
        PaymentController payment = addPayment();
        text(payment, "amount").setText("50000");
        setReplacedTransaction();
        spend(third);
        PaymentController newPayment = (PaymentController)paymentTabs.getTabs().getFirst().getUserData();
        assertNotSame(payment, newPayment);
        assertEquals("", text(newPayment, "address").getText());
        assertAmount(newPayment, "300000", true);
    }

    @Test
    public void addingAPaymentToAReplacementDoesNotSuggestSendToMany() {
        setReplacedTransaction();
        sendController.addPaymentTab();
        assertEquals(0, sendToManyRequests);
        assertEquals(1, paymentTabs.getTabs().size());
    }

    @Test
    public void addingAPaymentSuggestsSendToMany() {
        sendController.addPaymentTab();
        assertEquals(1, sendToManyRequests);
        assertEquals(0, paymentTabs.getTabs().size());
    }

    private void spend(BlockTransactionHashIndex... utxos) {
        sendController.spendUtxos(new SpendUtxoEvent(wallet, List.of(utxos)));
    }

    private void assertAmount(PaymentController payment, String amount, boolean max) {
        assertEquals(amount, text(payment, "amount").getText().replace(",", ""));
        assertEquals(max, payment.isSendMax());
        if(paymentTabs.getTabs().size() == 1 && !rebuilds.isEmpty()) {
            assertEquals(max, rebuilds.getLast());
        }
    }

    private PaymentController addPayment() {
        PaymentController payment = addEmptyPayment();
        text(payment, "address").setText(ADDRESS);
        text(payment, "label").setText("Payment");

        return payment;
    }

    private PaymentController addEmptyPayment() {
        PaymentController payment = new PaymentController();
        payment.setSendController(sendController);
        ComboBoxTextField address = new ComboBoxTextField();
        ComboBox<BitcoinUnit> amountUnit = new ComboBox<>();
        amountUnit.getItems().addAll(BitcoinUnit.BTC, BitcoinUnit.SATOSHIS);
        setField(PaymentController.class, payment, "address", address);
        setField(PaymentController.class, payment, "label", new TextField());
        setField(PaymentController.class, payment, "amount", new TextField());
        setField(PaymentController.class, payment, "amountUnit", amountUnit);
        setField(PaymentController.class, payment, "maxButton", new ToggleButton());
        setField(PaymentController.class, payment, "scanQrButton", new Button());
        setField(PaymentController.class, payment, "addPaymentButton", new Button());
        payment.initializeAmount();
        amountUnit.setValue(BitcoinUnit.SATOSHIS);

        Tab tab = new Tab();
        tab.setUserData(payment);
        paymentTabs.getTabs().add(tab);

        return payment;
    }

    private void setReplacedTransaction() {
        Transaction transaction = new Transaction();
        transaction.addInput(first.getHash(), first.getIndex(), new Script(new byte[0])).setSequenceNumber(TransactionInput.SEQUENCE_RBF_ENABLED);
        transaction.addOutput(90_000, new Script(new byte[0]));
        SendPaymentsTest.<ObjectProperty<BlockTransaction>>getField(SendController.class, sendController, "replacedTransactionProperty")
                .set(new BlockTransaction(transaction.getTxId(), 0, null, 10_000L, transaction));
    }

    private TextField text(PaymentController payment, String name) {
        return getField(PaymentController.class, payment, name);
    }

    private ComboBox<BitcoinUnit> unit(PaymentController payment) {
        return getField(PaymentController.class, payment, "amountUnit");
    }

    @SuppressWarnings("unchecked")
    private static <T> T getField(Class<?> type, Object controller, String name) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return (T)field.get(controller);
        } catch(ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void setField(Class<?> type, Object controller, String name, Object value) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            field.set(controller, value);
        } catch(ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
