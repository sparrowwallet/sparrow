package com.sparrowwallet.sparrow.wallet;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.TransactionInput;
import com.sparrowwallet.drongo.protocol.TransactionOutput;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.WalletBlockHeightChangedEvent;
import com.sparrowwallet.sparrow.event.WalletEntryLabelsChangedEvent;
import com.sparrowwallet.sparrow.net.MempoolRateSize;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.IntegerPropertyBase;
import javafx.beans.property.LongProperty;
import javafx.beans.property.LongPropertyBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class TransactionEntry extends Entry implements Comparable<TransactionEntry> {
    private static final Logger log = LoggerFactory.getLogger(TransactionEntry.class);
    public static final Pattern REPLACED_BY_FEE_SUFFIX = Pattern.compile("(.*?)( \\(Replaced By Fee( #)?(\\d+)?\\)).*?");

    private final Wallet owningWallet;
    private final BlockTransaction blockTransaction;

    public TransactionEntry(Wallet wallet, BlockTransaction blockTransaction, Map<BlockTransactionHashIndex, KeyPurpose> inputs, Map<BlockTransactionHashIndex, KeyPurpose> outputs) {
        this(wallet, blockTransaction, inputs, outputs, Collections.emptyMap());
    }

    /**
     * Creates an entry whose inputs and outputs may belong to other wallets of the same master, as for a transaction between a wallet and its nested
     * wallets, with the wallet storing each given where it is not the transaction's own.
     */
    public TransactionEntry(Wallet wallet, BlockTransaction blockTransaction, Map<BlockTransactionHashIndex, KeyPurpose> inputs, Map<BlockTransactionHashIndex, KeyPurpose> outputs,
                            Map<BlockTransactionHashIndex, Wallet> owningWallets) {
        super(wallet.isNested() ? wallet.getMasterWallet() : wallet, blockTransaction.getLabel(), createChildEntries(wallet, inputs, outputs, owningWallets));
        this.owningWallet = wallet;
        this.blockTransaction = blockTransaction;

        labelProperty().addListener((observable, oldValue, newValue) -> {
            if(!Objects.equals(blockTransaction.getLabel(), newValue)) {
                String previousLabel = blockTransaction.getLabel();
                blockTransaction.setLabel(newValue);
                EventManager.get().post(new WalletEntryLabelsChangedEvent(wallet, this, previousLabel));
            }
        });

        confirmations = new IntegerPropertyBase(calculateConfirmations()) {
            @Override
            public Object getBean() {
                return TransactionEntry.this;
            }

            @Override
            public String getName() {
                return "confirmations";
            }
        };
    }

    @Override
    public Wallet getOwningWallet() {
        return owningWallet;
    }

    public BlockTransaction getBlockTransaction() {
        return blockTransaction;
    }

    /**
     * The label of a payment in a replacement of this transaction, which is that of the payment it replaces followed by the number of the replacement.
     * A transaction making one payment is labelled for it, while the label of one making several is those of its payments joined together.
     *
     * @param replacedOutputs the outputs of this transaction that are replaced, of which those that pay an address are its payments
     * @param paymentOutput the output replaced by the payment
     */
    public String getReplacementLabel(List<TransactionOutput> replacedOutputs, TransactionOutput paymentOutput) {
        String transactionLabel = getLabel() == null ? "" : getLabel();
        String label = REPLACED_BY_FEE_SUFFIX.matcher(transactionLabel).replaceAll("$1");
        String[] paymentLabels = label.split(", ");
        String storedLabel = getWallet().getExternalOutputLabel(new HashIndex(blockTransaction.getHash(), paymentOutput.getIndex()));
        //The label of the transaction has those of its payments in the order of its outputs
        List<TransactionOutput> paymentOutputs = replacedOutputs.stream().filter(output -> output.getScript().getToAddress() != null)
                .sorted(Comparator.comparingInt(TransactionOutput::getIndex)).toList();
        if(paymentOutputs.size() > 1 && storedLabel != null) {
            //The label of the transaction cannot be divided into those of its payments where one contains the separator, or where it has been edited since
            label = REPLACED_BY_FEE_SUFFIX.matcher(storedLabel).replaceAll("$1");
        } else if(paymentOutputs.size() > 1 && paymentOutputs.size() == paymentLabels.length && paymentOutputs.contains(paymentOutput)) {
            label = paymentLabels[paymentOutputs.indexOf(paymentOutput)];
        }
        Matcher matcher = REPLACED_BY_FEE_SUFFIX.matcher(transactionLabel);
        if(matcher.matches()) {
            if(matcher.groupCount() > 3 && matcher.group(4) != null) {
                int count = Integer.parseInt(matcher.group(4)) + 1;
                label += " (Replaced By Fee #" + count + ")";
            } else {
                label += " (Replaced By Fee #2)";
            }
        } else {
            label += " (Replaced By Fee)";
        }

        return label;
    }

    /**
     * The default fee of a replacement of a transaction. It exceeds the fees of the transactions replaced by the relay cost of the replacement and, where the
     * replacement adds inputs, pays at least the fee rate of what it replaces over the larger size, since nodes also require a higher fee rate.
     *
     * @param replacedFees the fees of the transaction replaced and of its unconfirmed descendants, which are replaced along with it
     * @param replacedFeeRate the fee rate to improve on, from {@link #getReplacedFeeRate(Wallet, BlockTransaction, Set)}
     * @param replacementVSize the estimated virtual size of the replacement
     * @param addsInputs whether the replacement adds inputs to those of the transaction replaced
     * @param minRelayFeeRate the minimum relay fee rate
     */
    public static long getReplacementFee(long replacedFees, double replacedFeeRate, double replacementVSize, boolean addsInputs, double minRelayFeeRate) {
        long fee = addsInputs ? Math.max(replacedFees, (long)Math.ceil(replacedFeeRate * replacementVSize)) : replacedFees;
        return fee + (long)Math.ceil(replacementVSize * minRelayFeeRate);
    }

    /**
     * The highest fee rate of a transaction mined together with some of its unconfirmed descendants: alone, with each descendant and the ancestors it needs, or
     * with all of them. A descendant paying a higher rate raises the rate a replacement must pay. Descendants without a known fee are left out.
     *
     * @param wallet the wallet holding the transaction
     * @param blockTransaction the transaction replaced, with a known fee
     * @param descendantTxids the txids of its unconfirmed descendants
     */
    public static double getReplacedFeeRate(Wallet wallet, BlockTransaction blockTransaction, Set<Sha256Hash> descendantTxids) {
        Map<Sha256Hash, BlockTransaction> descendants = descendantTxids.stream().map(wallet::getWalletTransaction)
                .filter(descendant -> descendant != null && descendant.getTransaction() != null && descendant.getFee() != null)
                .collect(Collectors.toMap(BlockTransaction::getHash, descendant -> descendant));

        double feeRate = Math.max(getFeeRate(blockTransaction, Collections.emptyList()), getFeeRate(blockTransaction, descendants.values()));
        for(Sha256Hash txid : descendants.keySet()) {
            Set<Sha256Hash> packageTxids = new HashSet<>();
            Deque<Sha256Hash> pending = new ArrayDeque<>(List.of(txid));
            while(!pending.isEmpty()) {
                Sha256Hash next = pending.pop();
                if(descendants.containsKey(next) && packageTxids.add(next)) {
                    descendants.get(next).getSpending().forEach(spending -> pending.push(spending.getHash()));
                }
            }
            feeRate = Math.max(feeRate, getFeeRate(blockTransaction, packageTxids.stream().map(descendants::get).toList()));
        }

        return feeRate;
    }

    private static double getFeeRate(BlockTransaction blockTransaction, Collection<BlockTransaction> descendants) {
        long fees = blockTransaction.getFee() + descendants.stream().mapToLong(BlockTransaction::getFee).sum();
        double vSize = blockTransaction.getTransaction().getVirtualSize() + descendants.stream().mapToDouble(descendant -> descendant.getTransaction().getVirtualSize()).sum();
        return fees / vSize;
    }

    @Override
    protected String getUpdatedLabel(Entry entry) {
        return entry instanceof TransactionEntry transactionEntry && transactionEntry.blockTransaction == blockTransaction ? blockTransaction.getLabel() : entry.getLabel();
    }

    @Override
    public Long getValue() {
        long value = 0L;
        for(Entry entry : getChildren()) {
            HashIndexEntry hashIndexEntry = (HashIndexEntry)entry;
            if(hashIndexEntry.getType().equals(HashIndexEntry.Type.INPUT)) {
                value -= hashIndexEntry.getValue();
            } else {
                value += hashIndexEntry.getValue();
            }
        }

        return value;
    }

    @Override
    public String getEntryType() {
        return "Transaction";
    }

    @Override
    public Function getWalletFunction() {
        return Function.TRANSACTIONS;
    }

    public boolean isConfirming() {
        return getConfirmations() < BlockTransactionHash.BLOCKS_TO_CONFIRM;
    }

    public boolean isFullyConfirming() {
        return getConfirmations() < BlockTransactionHash.BLOCKS_TO_FULLY_CONFIRM;
    }

    public int calculateConfirmations() {
        return blockTransaction.getConfirmations(AppServices.getCurrentBlockHeight() == null ? getWallet().getStoredBlockHeight() : AppServices.getCurrentBlockHeight());
    }

    public boolean isCoinbase() {
        return blockTransaction.getTransaction() != null && !blockTransaction.getTransaction().getInputs().isEmpty() && blockTransaction.getTransaction().getInputs().get(0).isCoinBase();
    }

    public boolean isComplete(Map<HashIndex, BlockTransactionHashIndex> walletTxos) {
        if(blockTransaction.getTransaction() == null) {
            log.warn("TransactionEntry " + blockTransaction.getHash() + " for wallet " + getWallet().getFullName() + " is held without its transaction");
            return false;
        }

        Set<HashIndex> inputChildren = getChildHashIndexes(HashIndexEntry.Type.INPUT);
        Set<HashIndex> outputChildren = getChildHashIndexes(HashIndexEntry.Type.OUTPUT);
        int validEntries = 0;
        for(TransactionInput txInput : blockTransaction.getTransaction().getInputs()) {
            BlockTransactionHashIndex ref = walletTxos.get(new HashIndex(txInput.getOutpoint().getHash(), txInput.getOutpoint().getIndex()));
            if(ref != null) {
                validEntries++;
                if(!ref.isSpent()) {
                    log.warn("TransactionEntry " + blockTransaction.getHash() + " for wallet " + getWallet().getFullName() + " missing spending reference on output " + ref);
                } else if(!inputChildren.contains(new HashIndex(ref.getSpentBy().getHash(), ref.getSpentBy().getIndex()))) {
                    log.warn("TransactionEntry " + blockTransaction.getHash() + " for wallet " + getWallet().getFullName() + " missing child for input " + ref.getSpentBy() + " on output " + ref);
                    return false;
                }
            }
        }
        for(int i = 0; i < blockTransaction.getTransaction().getOutputs().size(); i++) {
            BlockTransactionHashIndex ref = walletTxos.get(new HashIndex(blockTransaction.getTransaction().getTxId(), i));
            if(ref != null) {
                validEntries++;
                if(!outputChildren.contains(new HashIndex(ref.getHash(), ref.getIndex()))) {
                    log.warn("TransactionEntry " + blockTransaction.getHash() + " for wallet " + getWallet().getFullName() + " missing child for output " + ref);
                    return false;
                }
            }
        }

        if(getChildren().size() != validEntries) {
            log.warn("TransactionEntry " + blockTransaction.getHash() + " for wallet " + getWallet().getFullName() + " has incorrect number of children " + getChildren().size() + " (should be " + validEntries + ")");
            return false;
        }

        return true;
    }

    private Set<HashIndex> getChildHashIndexes(HashIndexEntry.Type type) {
        return getChildren().stream().map(HashIndexEntry.class::cast).filter(entry -> entry.getType() == type)
                .map(entry -> new HashIndex(entry.getHashIndex().getHash(), entry.getHashIndex().getIndex())).collect(Collectors.toSet());
    }

    private static List<Entry> createChildEntries(Wallet wallet, Map<BlockTransactionHashIndex, KeyPurpose> incoming, Map<BlockTransactionHashIndex, KeyPurpose> outgoing,
                                                  Map<BlockTransactionHashIndex, Wallet> owningWallets) {
        List<Entry> incomingOutputEntries = incoming.entrySet().stream().map(input -> new TransactionHashIndexEntry(owningWallets.getOrDefault(input.getKey(), wallet),
                input.getKey(), HashIndexEntry.Type.OUTPUT, input.getValue())).collect(Collectors.toList());
        List<Entry> outgoingInputEntries = outgoing.entrySet().stream().map(output -> new TransactionHashIndexEntry(owningWallets.getOrDefault(output.getKey(), wallet),
                output.getKey(), HashIndexEntry.Type.INPUT, output.getValue())).collect(Collectors.toList());

        List<Entry> childEntries = new ArrayList<>();
        childEntries.addAll(incomingOutputEntries);
        childEntries.addAll(outgoingInputEntries);

        childEntries.sort((o1, o2) -> {
            TransactionHashIndexEntry entry1 = (TransactionHashIndexEntry) o1;
            TransactionHashIndexEntry entry2 = (TransactionHashIndexEntry) o2;

            if(!entry1.getHashIndex().getHash().equals(entry2.getHashIndex().getHash())) {
                return entry1.getHashIndex().getHash().compareTo(entry2.getHashIndex().getHash());
            }

            if(!entry1.getType().equals(entry2.getType())) {
                return entry1.getType().ordinal() - entry2.getType().ordinal();
            }

            return Long.compare(entry1.getHashIndex().getIndex(), entry2.getHashIndex().getIndex());
        });

        return childEntries;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        TransactionEntry that = (TransactionEntry) o;
        //Note we check children count only if both are non-zero because we need to match TransactionEntry objects without children for WalletEntryLabelsChangedEvent
        return super.equals(that) && blockTransaction.equals(that.blockTransaction)
                && (getChildren().isEmpty() || that.getChildren().isEmpty() || getChildren().size() == that.getChildren().size());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getWallet(), blockTransaction, getChildren().size());
    }

    @Override
    public int compareTo(TransactionEntry other) {
        //This comparison must be identical to that of WalletTransactionsEntry.WalletTransaction
        if(blockTransaction.getHeight() != other.blockTransaction.getHeight()) {
            return blockTransaction.compareHeight(other.blockTransaction);
        }

        int valueOrder = Long.compare(other.getValue(), getValue());
        if(valueOrder != 0) {
            return valueOrder;
        }

        return blockTransaction.getHash().compareTo(other.blockTransaction.getHash());
    }

    /**
     * Defines the number of confirmations
     */
    private final IntegerProperty confirmations;

    public final void setConfirmations(int value) {
        confirmations.set(value);
    }

    public final int getConfirmations() {
        return confirmations.get();
    }

    public final IntegerProperty confirmationsProperty() {
        return confirmations;
    }

    /**
     * Defines the wallet balance at the historical point of this transaction, as defined by BlockTransaction's compareTo method.
     */
    private LongProperty balance;

    public final void setBalance(long value) {
        if(balance != null || value != 0) {
            balanceProperty().set(value);
        }
    }

    public final long getBalance() {
        return balance == null ? 0L : balance.get();
    }

    public final LongProperty balanceProperty() {
        if(balance == null) {
            balance = new LongPropertyBase(0L) {

                @Override
                public Object getBean() {
                    return TransactionEntry.this;
                }

                @Override
                public String getName() {
                    return "balance";
                }
            };
        }
        return balance;
    }

    public Long getVSizeFromTip() {
        if(!AppServices.getMempoolHistogram().isEmpty()) {
            Double feeRate = blockTransaction.getFeeRate();
            if(feeRate == null) {
                return null;
            }
            Set<MempoolRateSize> rateSizes = AppServices.getMempoolHistogram().get(AppServices.getMempoolHistogram().lastKey());
            return rateSizes.stream().filter(rateSize -> rateSize.getFee() > feeRate).mapToLong(MempoolRateSize::getVSize).sum();
        }

        return null;
    }

    /**
     * Only an entry held in a wallet's transactions model is shown, so only that entry follows the chain tip. Entries built to carry a label change, or
     * built during a refresh and then found to match one already held, are never registered.
     */
    public void registerForConfirmations() {
        if(isFullyConfirming()) {
            EventManager.get().register(this);
        }
    }

    public void unregisterForConfirmations() {
        try {
            EventManager.get().unregister(this);
        } catch(IllegalArgumentException e) {
            //Already unregistered once fully confirmed, or never registered because it was fully confirmed when adopted
        }
    }

    @Subscribe
    public void blockHeightChanged(WalletBlockHeightChangedEvent event) {
        if(event.getWallet().equals(getWallet())) {
            setConfirmations(calculateConfirmations());

            if(!isFullyConfirming()) {
                EventManager.get().unregister(this);
            }
        }
    }
}
