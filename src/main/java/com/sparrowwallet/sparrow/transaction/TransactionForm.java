package com.sparrowwallet.sparrow.transaction;

import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.protocol.TransactionOutput;
import com.sparrowwallet.drongo.protocol.TransactionSignature;
import com.sparrowwallet.drongo.psbt.PSBT;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentAddress;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.io.Storage;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.ObservableMap;
import javafx.scene.Node;
import javafx.scene.control.Label;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

public abstract class TransactionForm {
    protected final TransactionData txdata;

    public TransactionForm(TransactionData txdata) {
        this.txdata = txdata;
    }

    public TransactionData getTransactionData() {
        return txdata;
    }

    public Transaction getTransaction() {
        return txdata.getTransaction();
    }

    public String getName() {
        return txdata.getName();
    }

    public PSBT getPsbt() {
        return txdata.getPsbt();
    }

    public BlockTransaction getBlockTransaction() {
        return txdata.getBlockTransaction();
    }

    public Map<Sha256Hash, BlockTransaction> getInputTransactions() {
        return txdata.getInputTransactions();
    }

    public int getMaxInputFetched() {
        return txdata.getMaxInputFetched();
    }

    public boolean allInputsFetched() {
        return txdata.allInputsFetched();
    }

    public List<BlockTransaction> getOutputTransactions() {
        return txdata.getOutputTransactions();
    }

    public boolean isOutputFetched(int index) {
        return txdata.isOutputFetched(index);
    }

    public boolean allOutputsFetched() {
        return txdata.allOutputsFetched();
    }

    public ObservableMap<Wallet, Storage> getAvailableWallets() {
        return txdata.getAvailableWallets();
    }

    public Wallet getSigningWallet() {
        return txdata.getSigningWallet();
    }

    public SimpleObjectProperty<Wallet> signingWalletProperty() {
        return txdata.signingWalletProperty();
    }

    public void setSigningWallet(Wallet signingWallet) {
        txdata.setSigningWallet(signingWallet);
    }

    public ObservableMap<TransactionSignature, Keystore> getSignatureKeystoreMap() {
        return txdata.getSignatureKeystoreMap();
    }

    public Collection<Keystore> getSignedKeystores() {
        return txdata.getSignedKeystores();
    }

    public Set<WalletNode> getSigningWalletNodes() {
        return txdata.getSigningWalletNodes();
    }

    public WalletTransaction getWalletTransaction() {
        return txdata.getWalletTransaction();
    }

    public SimpleObjectProperty<WalletTransaction> walletTransactionProperty() {
        return txdata.walletTransactionProperty();
    }

    public void setWalletTransaction(WalletTransaction walletTransaction) {
        txdata.setWalletTransaction(walletTransaction);
    }

    public Wallet getWallet() {
        return txdata.getWallet();
    }

    public SilentPaymentAddress getSilentPaymentAddress(TransactionOutput output) {
        return txdata.getSilentPaymentAddress(output);
    }

    /**
     * Returns the address to show for the given output. A silent payment output is shown by its silent payment address until the transaction is extracted,
     * even where its output script has already been computed, so that the recipient does not change on signing.
     */
    public Address getDisplayAddress(TransactionOutput output) {
        return getSilentPaymentAddress(output) == null || isTransactionFinalized() ? output.getScript().getToAddress() : null;
    }

    public boolean isEditable() {
        if(getBlockTransaction() != null) {
            return false;
        }

        if(getPsbt() != null) {
            if(getPsbt().hasSignatures() || getPsbt().isSigned()) {
                return false;
            }
            return txdata.getSigningWallet() == null;
        }

        return !getTransaction().hasScriptSigs() && !getTransaction().hasWitnesses();
    }

    public boolean isTransactionFinalized() {
        return getPsbt() == null || getTransaction().hasScriptSigs() || getTransaction().hasWitnesses();
    }

    public abstract Node getContents() throws IOException;

    public abstract TransactionView getView();

    public Label getLabel() {
        return new Label(toString());
    }
}
