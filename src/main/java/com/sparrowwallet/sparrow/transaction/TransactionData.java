package com.sparrowwallet.sparrow.transaction;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.psbt.PSBT;
import com.sparrowwallet.drongo.psbt.PSBTOutput;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentAddress;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.net.ElectrumServer;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableMap;

import java.util.*;

public class TransactionData {
    private Transaction transaction;
    private String name;
    private PSBT psbt;
    private BlockTransaction blockTransaction;
    private Map<Sha256Hash, BlockTransaction> inputTransactions;
    private List<BlockTransaction> outputTransactions;

    private int minInputFetched;
    private int maxInputFetched;
    private int minOutputFetched;
    private int maxOutputFetched;

    private final ObservableMap<Wallet, Storage> availableWallets = FXCollections.observableHashMap();
    private final SimpleObjectProperty<Wallet> signingWallet = new SimpleObjectProperty<>(this, "signingWallet", null);
    private final ObservableMap<TransactionSignature, Keystore> signatureKeystoreMap = FXCollections.observableMap(new LinkedHashMap<>());
    private final SimpleObjectProperty<WalletTransaction> walletTransaction = new SimpleObjectProperty<>(this, "walletTransaction", null);

    public TransactionData(String name, PSBT psbt) {
        this(name, psbt.getTransaction());
        this.psbt = psbt;
    }

    public TransactionData(String name, BlockTransaction blockTransaction) {
        //Viewing a transaction must not be able to change the copy the wallet stores
        this(name, blockTransaction.getTransaction() == null ? null : new Transaction(blockTransaction.getTransaction().bitcoinSerialize()));
        this.blockTransaction = blockTransaction;
    }

    public TransactionData(String name, Transaction transaction) {
        this.name = name;
        this.transaction = transaction;
    }

    public Transaction getTransaction() {
        return transaction;
    }

    public void setTransaction(Transaction transaction) {
        this.transaction = transaction;
    }

    /**
     * Updates the input sequences of the transaction to those of the PSBT it was created from, which a combine can change since BIP370 does not include
     * them in the identity of a PSBT. The transaction is updated in place, as the views of it hold references to its inputs.
     *
     * @return true if any sequence was changed
     */
    boolean updateInputSequences() {
        boolean changed = false;
        List<TransactionInput> psbtTxInputs = psbt.getTransaction().getInputs();
        for(int i = 0; i < psbtTxInputs.size(); i++) {
            TransactionInput txInput = transaction.getInputs().get(i);
            long sequence = psbtTxInputs.get(i).getSequenceNumber();
            if(txInput.getSequenceNumber() != sequence) {
                txInput.setSequenceNumber(sequence);
                changed = true;
            }
        }

        return changed;
    }

    /**
     * Updates the output scripts of the transaction to those of the PSBT it was created from, where the scripts of silent payment outputs are set once computed.
     * The transaction is updated in place, as the views of it hold references to its outputs.
     *
     * @return true if any script was changed
     */
    boolean updateOutputScripts() {
        boolean changed = false;
        List<TransactionOutput> psbtTxOutputs = psbt.getTransaction().getOutputs();
        for(int i = 0; i < psbtTxOutputs.size(); i++) {
            TransactionOutput txOutput = transaction.getOutputs().get(i);
            byte[] scriptBytes = psbtTxOutputs.get(i).getScriptBytes();
            if(!Arrays.equals(txOutput.getScriptBytes(), scriptBytes)) {
                txOutput.setScriptBytes(scriptBytes);
                changed = true;
            }
        }

        return changed;
    }

    public String getName() {
        return name;
    }

    public PSBT getPsbt() {
        return psbt;
    }

    public BlockTransaction getBlockTransaction() {
        return blockTransaction;
    }

    public void setBlockTransaction(BlockTransaction blockTransaction) {
        this.blockTransaction = blockTransaction;
    }

    /**
     * Whether the status held for this transaction rests only on the word of the server that reported it: not proven to be in a block, not held by an
     * open wallet, which keeps its own copy current, and not that of a PSBT, which is never asked of a server.
     */
    public boolean isServerReported(Collection<Wallet> openWallets) {
        if(blockTransaction == null || psbt != null || ElectrumServer.isProven(blockTransaction)) {
            return false;
        }

        return openWallets.stream().noneMatch(wallet -> blockTransaction.equals(wallet.getWalletTransaction(blockTransaction.getHash())));
    }

    public Map<Sha256Hash, BlockTransaction> getInputTransactions() {
        return inputTransactions;
    }

    public void setInputTransactions(Map<Sha256Hash, BlockTransaction> inputTransactions) {
        this.inputTransactions = inputTransactions;
    }

    public void updateInputsFetchedRange(int pageStart, int pageEnd) {
        if(pageStart < 0 || pageEnd > transaction.getInputs().size()) {
            throw new IllegalStateException("Paging outside transaction inputs range");
        }

        if(pageStart != maxInputFetched) {
            //non contiguous range, ignore
            return;
        }

        this.minInputFetched = Math.min(minInputFetched, pageStart);
        this.maxInputFetched = Math.max(maxInputFetched, pageEnd);
    }

    public int getMaxInputFetched() {
        return maxInputFetched;
    }

    public boolean allInputsFetched() {
        return minInputFetched == 0 && maxInputFetched == transaction.getInputs().size();
    }

    public List<BlockTransaction> getOutputTransactions() {
        return outputTransactions;
    }

    public void setOutputTransactions(List<BlockTransaction> outputTransactions) {
        this.outputTransactions = outputTransactions;
    }

    public void updateOutputsFetchedRange(int pageStart, int pageEnd) {
        if(pageStart < 0 || pageEnd > transaction.getOutputs().size()) {
            throw new IllegalStateException("Paging outside transaction outputs range");
        }

        if(pageStart != maxOutputFetched) {
            //non contiguous range, ignore
            return;
        }

        this.minOutputFetched = Math.min(minOutputFetched, pageStart);
        this.maxOutputFetched = Math.max(maxOutputFetched, pageEnd);
    }

    public int getMaxOutputFetched() {
        return maxOutputFetched;
    }

    public boolean allOutputsFetched() {
        return minOutputFetched == 0 && maxOutputFetched == transaction.getOutputs().size();
    }

    public ObservableMap<Wallet, Storage> getAvailableWallets() {
        return availableWallets;
    }

    public Wallet getSigningWallet() {
        return signingWallet.get();
    }

    public SimpleObjectProperty<Wallet> signingWalletProperty() {
        return signingWallet;
    }

    public void setSigningWallet(Wallet wallet) {
        this.signingWallet.set(wallet);
    }

    public ObservableMap<TransactionSignature, Keystore> getSignatureKeystoreMap() {
        return signatureKeystoreMap;
    }

    public Collection<Keystore> getSignedKeystores() {
        return signatureKeystoreMap.values();
    }

    public Set<WalletNode> getSigningWalletNodes() {
        if(getSigningWallet() == null) {
            throw new IllegalStateException("Signing wallet cannot be null");
        }

        //The wallet txos and output scripts are retrieved once, as each retrieval visits every output or address of the wallet
        Map<HashIndex, WalletNode> walletTxoNodes = new HashMap<>();
        for(Map.Entry<BlockTransactionHashIndex, WalletNode> entry : getSigningWallet().getWalletTxos().entrySet()) {
            walletTxoNodes.putIfAbsent(new HashIndex(entry.getKey().getHash(), entry.getKey().getIndex()), entry.getValue());
        }

        Set<WalletNode> signingWalletNodes = new LinkedHashSet<>();
        for(TransactionInput txInput : transaction.getInputs()) {
            WalletNode walletNode = walletTxoNodes.get(new HashIndex(txInput.getOutpoint().getHash(), txInput.getOutpoint().getIndex()));
            if(walletNode != null) {
                signingWalletNodes.add(walletNode);
            }
        }

        Map<Script, WalletNode> changeOutputScripts = null;
        Map<Script, WalletNode> receiveOutputScripts = null;
        for(TransactionOutput txOutput : transaction.getOutputs()) {
            if(changeOutputScripts == null) {
                changeOutputScripts = getSigningWallet().getWalletOutputScripts(KeyPurpose.CHANGE);
            }

            WalletNode changeNode = changeOutputScripts.get(txOutput.getScript());
            if(changeNode != null) {
                signingWalletNodes.add(changeNode);
            } else {
                if(receiveOutputScripts == null) {
                    receiveOutputScripts = getSigningWallet().getWalletOutputScripts(KeyPurpose.RECEIVE);
                }

                WalletNode receiveNode = receiveOutputScripts.get(txOutput.getScript());
                if(receiveNode != null) {
                    signingWalletNodes.add(receiveNode);
                }
            }
        }

        return signingWalletNodes;
    }

    public WalletTransaction getWalletTransaction() {
        return walletTransaction.get();
    }

    public SimpleObjectProperty<WalletTransaction> walletTransactionProperty() {
        return walletTransaction;
    }

    public void setWalletTransaction(WalletTransaction walletTransaction) {
        this.walletTransaction.set(walletTransaction);
    }

    public Wallet getWallet() {
        return getSigningWallet() != null ? getSigningWallet() : (getWalletTransaction() != null ? getWalletTransaction().getWallet() : null);
    }

    protected SilentPaymentAddress getSilentPaymentAddress(TransactionOutput txOutput) {
        if(getPsbt() != null && txOutput.getParent() == transaction) {
            for(PSBTOutput psbtOutput : getPsbt().getPsbtOutputs()) {
                if(psbtOutput.getOutput().getIndex() == txOutput.getIndex() && psbtOutput.getSilentPaymentAddress() != null) {
                    return psbtOutput.getSilentPaymentAddress();
                }
            }
        }

        return null;
    }
}
