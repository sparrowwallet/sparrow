package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.event.ExcludeUtxoEvent;
import com.sparrowwallet.sparrow.event.WalletUtxoStatusChangedEvent;
import javafx.beans.property.ObjectProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The UTXO selection of the send tab as UTXOs are excluded from it, or frozen and unfrozen in the wallet. A selection that requires all of its UTXOs, as those
 * made by Increase Fee and CPFP do, goes on requiring all of those that remain, and a replacement keeps an input of the transaction it replaces.
 */
public class SendControllerTest {
    private static final Sha256Hash FUNDING_TXID = Sha256Hash.wrap("6b8e3f2a1d4c5b7a9e0f1a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f");

    private final Wallet wallet = new Wallet("send");
    private final BlockTransactionHashIndex firstInput = new BlockTransactionHashIndex(FUNDING_TXID, 900, null, null, 0, 100_000);
    private final BlockTransactionHashIndex secondInput = new BlockTransactionHashIndex(FUNDING_TXID, 900, null, null, 1, 200_000);
    private final BlockTransactionHashIndex added = new BlockTransactionHashIndex(FUNDING_TXID, 900, null, null, 2, 300_000);
    private final BlockTransactionHashIndex other = new BlockTransactionHashIndex(FUNDING_TXID, 900, null, null, 3, 400_000);

    private SendController sendController;
    private final List<Boolean> rebuilds = new ArrayList<>();

    @BeforeEach
    public void setUp() {
        //The controller without send.fxml. Rebuilding the transaction reads the fields of the form, so only the selection it would be rebuilt from is checked,
        //and how the payment is rebuilt: as set (null), or with max switched on (true) or off (false)
        sendController = new SendController() {
            @Override
            public void updateTransaction() {
                rebuilds.add(null);
            }

            @Override
            public void updateTransaction(boolean sendAll) {
                rebuilds.add(sendAll);
            }
        };
        sendController.walletForm = new WalletForm(null, wallet);
    }

    @Test
    public void excludingAnAddedUtxoKeepsTheOthersRequired() throws Exception {
        setReplacedTransaction();
        sendController.utxoSelectorProperty().set(new PresetUtxoSelector(new ArrayList<>(List.of(firstInput, secondInput, added)), false, true));
        sendController.excludeUtxo(new ExcludeUtxoEvent(null, added));

        PresetUtxoSelector selector = (PresetUtxoSelector)sendController.getUtxoSelector();
        assertEquals(List.of(firstInput, secondInput), new ArrayList<>(selector.getPresetUtxos()));
        assertEquals(List.of(added), new ArrayList<>(selector.getExcludedUtxos()));
        assertTrue(selector.select(1000, groups(secondInput, added, other)).isEmpty());
        assertEquals(List.of(firstInput, secondInput), new ArrayList<>(selector.select(1000, groups(other, secondInput, firstInput))));
    }

    @Test
    public void excludingOneOfTwoReplacedInputsKeepsTheOther() throws Exception {
        setReplacedTransaction();
        sendController.utxoSelectorProperty().set(new PresetUtxoSelector(new ArrayList<>(List.of(firstInput, secondInput, added)), false, true));
        sendController.excludeUtxo(new ExcludeUtxoEvent(null, firstInput));

        PresetUtxoSelector selector = (PresetUtxoSelector)sendController.getUtxoSelector();
        assertEquals(List.of(secondInput, added), new ArrayList<>(selector.getPresetUtxos()));
        assertTrue(selector.select(1000, groups(added, other)).isEmpty());
        assertEquals(List.of(secondInput, added), new ArrayList<>(selector.select(1000, groups(added, other, secondInput))));
    }

    @Test
    public void excludingAReplacedInputThatHasSinceConfirmedRemovesIt() throws Exception {
        setReplacedTransaction();
        BlockTransactionHashIndex unconfirmedInput = new BlockTransactionHashIndex(FUNDING_TXID, 0, null, null, 0, 100_000);
        sendController.utxoSelectorProperty().set(new PresetUtxoSelector(new ArrayList<>(List.of(unconfirmedInput, secondInput, added)), false, true));
        sendController.excludeUtxo(new ExcludeUtxoEvent(null, firstInput));

        PresetUtxoSelector selector = (PresetUtxoSelector)sendController.getUtxoSelector();
        assertEquals(List.of(secondInput, added), new ArrayList<>(selector.getPresetUtxos()));
    }

    @Test
    public void utxoStatusChangeKeepsRequiredUtxos() throws Exception {
        setReplacedTransaction();
        sendController.utxoSelectorProperty().set(new PresetUtxoSelector(new ArrayList<>(List.of(firstInput, secondInput, added)), false, true));

        //A UTXO that is not in the selection is unfrozen
        sendController.walletUtxoStatusChanged(new WalletUtxoStatusChangedEvent(wallet, List.of(other)));
        PresetUtxoSelector selector = (PresetUtxoSelector)sendController.getUtxoSelector();
        assertEquals(List.of(firstInput, secondInput, added), new ArrayList<>(selector.getPresetUtxos()));
        assertTrue(selector.select(1000, groups(added, other)).isEmpty());

        //One of the inputs of the replaced transaction is frozen
        BlockTransactionHashIndex frozenInput = firstInput.copy();
        frozenInput.setStatus(Status.FROZEN);
        sendController.walletUtxoStatusChanged(new WalletUtxoStatusChangedEvent(wallet, List.of(frozenInput)));
        selector = (PresetUtxoSelector)sendController.getUtxoSelector();
        assertEquals(List.of(secondInput, added), new ArrayList<>(selector.getPresetUtxos()));
        assertTrue(selector.select(1000, groups(added, other)).isEmpty());
        assertEquals(List.of(secondInput, added), new ArrayList<>(selector.select(1000, groups(added, secondInput))));
    }

    @Test
    public void coinControlExclusionDoesNotRequireTheRest() {
        sendController.utxoSelectorProperty().set(new PresetUtxoSelector(new ArrayList<>(List.of(firstInput, secondInput, added))));
        sendController.excludeUtxo(new ExcludeUtxoEvent(null, added));

        PresetUtxoSelector selector = (PresetUtxoSelector)sendController.getUtxoSelector();
        assertEquals(List.of(firstInput, secondInput), new ArrayList<>(selector.getPresetUtxos()));
        assertEquals(List.of(secondInput), new ArrayList<>(selector.select(1000, groups(secondInput, added, other))));
    }

    @Test
    public void coinControlKeepsThePaymentAsSet() {
        sendController.utxoSelectorProperty().set(new PresetUtxoSelector(new ArrayList<>(List.of(firstInput, secondInput, added))));
        sendController.excludeUtxo(new ExcludeUtxoEvent(null, added));
        sendController.walletUtxoStatusChanged(new WalletUtxoStatusChangedEvent(wallet, List.of(other)));
        assertEquals(Arrays.asList(null, null), rebuilds);
    }

    @Test
    public void replacementDoesNotSendMax() throws Exception {
        setReplacedTransaction();
        sendController.utxoSelectorProperty().set(new PresetUtxoSelector(new ArrayList<>(List.of(firstInput, secondInput, added)), false, true));
        sendController.excludeUtxo(new ExcludeUtxoEvent(null, added));
        sendController.walletUtxoStatusChanged(new WalletUtxoStatusChangedEvent(wallet, List.of(other)));
        assertEquals(List.of(false, false), rebuilds);
    }

    @Test
    public void replacementSpendsInputOfReplacedTransaction() {
        BlockTransaction replacedTransaction = replacedTransaction();
        assertTrue(SendController.spendsInputOf(replacedTransaction, List.of(secondInput, added)));
        assertTrue(SendController.spendsInputOf(replacedTransaction, List.of(firstInput)));
        assertFalse(SendController.spendsInputOf(replacedTransaction, List.of(added, other)));
        assertFalse(SendController.spendsInputOf(replacedTransaction, List.of()));
    }

    private BlockTransaction replacedTransaction() {
        Transaction transaction = new Transaction();
        transaction.addInput(firstInput.getHash(), firstInput.getIndex(), new Script(new byte[0])).setSequenceNumber(TransactionInput.SEQUENCE_RBF_ENABLED);
        transaction.addInput(secondInput.getHash(), secondInput.getIndex(), new Script(new byte[0])).setSequenceNumber(TransactionInput.SEQUENCE_RBF_ENABLED);
        transaction.addOutput(290_000, new Script(new byte[0]));
        return new BlockTransaction(transaction.getTxId(), 0, null, 10_000L, transaction);
    }

    @SuppressWarnings("unchecked")
    private void setReplacedTransaction() throws Exception {
        Field field = SendController.class.getDeclaredField("replacedTransactionProperty");
        field.setAccessible(true);
        ((ObjectProperty<BlockTransaction>)field.get(sendController)).set(replacedTransaction());
    }

    private static List<OutputGroup> groups(BlockTransactionHashIndex... utxos) {
        return Arrays.stream(utxos).map(utxo -> {
            OutputGroup outputGroup = new OutputGroup(ScriptType.P2WPKH, 1000, 272, 10.0, 10.0);
            outputGroup.add(utxo, true, false);
            return outputGroup;
        }).toList();
    }
}
