package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.OsType;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.silentpayments.SilentPayment;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentAddress;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.wallet.*;
import javafx.application.Platform;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.geometry.Pos;
import javafx.scene.AccessibleAttribute;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.util.Duration;
import org.controlsfx.glyphfont.FontAwesome;
import org.controlsfx.glyphfont.Glyph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.SecureRandom;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class EntryCell extends TreeTableCell<Entry, Entry> implements ConfirmationsListener {
    private static final Logger log = LoggerFactory.getLogger(EntryCell.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public static final DateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm");
    public static final Pattern REPLACED_BY_FEE_SUFFIX = Pattern.compile("(.*?)( \\(Replaced By Fee( #)?(\\d+)?\\)).*?");

    private static EntryCell lastCell;

    private IntegerProperty confirmationsProperty;

    public EntryCell() {
        super();
        setAlignment(Pos.CENTER_LEFT);
        setContentDisplay(ContentDisplay.RIGHT);
        getStyleClass().add("entry-cell");
    }

    @Override
    protected void updateItem(Entry entry, boolean empty) {
        super.updateItem(entry, empty);

        //Return immediately to avoid CPU usage when updating the same invisible cell to determine tableview size (see https://bugs.openjdk.org/browse/JDK-8280442)
        if(this == lastCell && !getTableRow().isVisible() && isTableSizeRecalculation()) {
            return;
        }
        lastCell = this;

        applyRowStyles(this, entry);

        if(empty) {
            setText(null);
            setGraphic(null);
        } else {
            if(entry instanceof TransactionEntry transactionEntry) {
                //Determining whether all inputs are from the wallet requires all of the wallet's outputs, so do it once for both the context menu and the action button
                boolean canIncreaseFee = transactionEntry.getBlockTransaction().getHeight() <= 0 && canIncreaseFee(transactionEntry);
                if(transactionEntry.getBlockTransaction().getHeight() == -1) {
                    setText("Unconfirmed Parent");
                    setContextMenu(new UnconfirmedTransactionContextMenu(transactionEntry, canIncreaseFee));
                } else if(transactionEntry.getBlockTransaction().getHeight() == 0) {
                    setText("Unconfirmed");
                    setContextMenu(new UnconfirmedTransactionContextMenu(transactionEntry, canIncreaseFee));
                } else {
                    String date = DATE_FORMAT.format(transactionEntry.getBlockTransaction().getDate());
                    setText(date);
                    setContextMenu(new TransactionContextMenu(date, transactionEntry.getBlockTransaction()));
                }

                Tooltip tooltip = new Tooltip();
                tooltip.setShowDelay(Duration.millis(250));
                tooltip.setText(getTooltip(transactionEntry));
                setTooltip(tooltip);

                if(transactionEntry.getBlockTransaction().getHeight() <= 0) {
                    tooltip.setOnShowing(event -> {
                        tooltip.setText(getTooltip(transactionEntry));
                    });
                }

                HBox actionBox = new HBox();
                actionBox.getStyleClass().add("cell-actions");
                Button viewTransactionButton = new Button("");
                viewTransactionButton.setGraphic(getViewTransactionGlyph());
                viewTransactionButton.setAccessibleText("View Transaction");
                viewTransactionButton.setOnAction(event -> {
                    EventManager.get().post(new ViewTransactionEvent(this.getScene().getWindow(), transactionEntry.getBlockTransaction()));
                });
                actionBox.getChildren().add(viewTransactionButton);

                BlockTransaction blockTransaction = transactionEntry.getBlockTransaction();
                if(canIncreaseFee) {
                    Button increaseFeeButton = new Button("");
                    increaseFeeButton.setGraphic(getIncreaseFeeRBFGlyph());
                    increaseFeeButton.setAccessibleText("Increase Fee (RBF)");
                    increaseFeeButton.setOnAction(event -> {
                        increaseFee(transactionEntry, false);
                    });
                    actionBox.getChildren().add(increaseFeeButton);
                }

                if(blockTransaction.getHeight() <= 0 && containsWalletOutputs(transactionEntry)) {
                    Button cpfpButton = new Button("");
                    cpfpButton.setGraphic(getIncreaseFeeCPFPGlyph());
                    cpfpButton.setAccessibleText("Increase Effective Fee (CPFP)");
                    cpfpButton.setOnAction(event -> {
                        createCpfp(transactionEntry);
                    });
                    actionBox.getChildren().add(cpfpButton);
                }

                setGraphic(actionBox);
            } else if(entry instanceof NodeEntry nodeEntry) {
                Address address = nodeEntry.getAddress();
                getStyleClass().add("address-cell");
                setText(address.toString());
                setContextMenu(new AddressContextMenu(address, nodeEntry.getOutputDescriptor(), nodeEntry, true, getTreeTableView()));
                Tooltip tooltip = new Tooltip();
                tooltip.setShowDelay(Duration.millis(250));
                tooltip.setText(nodeEntry.getNode().toString());
                setTooltip(tooltip);

                HBox actionBox = new HBox();
                actionBox.getStyleClass().add("cell-actions");

                if(!nodeEntry.getNode().getWallet().isBip47() && nodeEntry.getNode().getWallet().getPolicyType() != PolicyType.SINGLE_SP) {
                    Button receiveButton = new Button("");
                    receiveButton.setGraphic(getReceiveGlyph());
                    receiveButton.setAccessibleText("Receive To");
                    receiveButton.setOnAction(event -> {
                        EventManager.get().post(new ReceiveActionEvent(nodeEntry));
                        Platform.runLater(() -> EventManager.get().post(new ReceiveToEvent(nodeEntry)));
                    });
                    actionBox.getChildren().add(receiveButton);
                }

                if(canSignMessage(nodeEntry.getNode())) {
                    Button signMessageButton = new Button("");
                    signMessageButton.setGraphic(getSignMessageGlyph());
                    signMessageButton.setAccessibleText("Sign/Verify Message");
                    signMessageButton.setOnAction(event -> {
                        MessageSignDialog messageSignDialog = new MessageSignDialog(nodeEntry.getWallet(), nodeEntry.getNode());
                        messageSignDialog.initOwner(getTreeTableView().getScene().getWindow());
                        messageSignDialog.showAndWait();
                    });
                    actionBox.getChildren().add(signMessageButton);
                }

                setGraphic(actionBox);

                if(nodeEntry.getWallet().isWhirlpoolChildWallet()) {
                    setText(address.toString().substring(0, 20) + "...");
                    setContextMenu(null);
                    setGraphic(new HBox());
                }
            } else if(entry instanceof HashIndexEntry hashIndexEntry) {
                setText(hashIndexEntry.getDescription());
                setContextMenu(getTreeTableView().getStyleClass().contains("bip47") ? null : new HashIndexEntryContextMenu(getTreeTableView(), hashIndexEntry));
                Tooltip tooltip = new Tooltip();
                tooltip.setShowDelay(Duration.millis(250));
                tooltip.setText(hashIndexEntry.getHashIndex().toString());
                setTooltip(tooltip);

                HBox actionBox = new HBox();
                actionBox.getStyleClass().add("cell-actions");
                Button viewTransactionButton = new Button("");
                viewTransactionButton.setGraphic(getViewTransactionGlyph());
                viewTransactionButton.setAccessibleText("View Transaction");
                viewTransactionButton.setOnAction(event -> {
                    EventManager.get().post(new ViewTransactionEvent(this.getScene().getWindow(), hashIndexEntry.getBlockTransaction(), hashIndexEntry));
                });
                actionBox.getChildren().add(viewTransactionButton);

                if(hashIndexEntry.getType().equals(HashIndexEntry.Type.OUTPUT) && hashIndexEntry.isSpendable() && !hashIndexEntry.getHashIndex().isSpent()) {
                    Button spendUtxoButton = new Button("");
                    spendUtxoButton.setGraphic(getSendGlyph());
                    spendUtxoButton.setAccessibleText("Send Selected");
                    spendUtxoButton.setOnAction(event -> {
                        sendSelectedUtxos(getTreeTableView(), hashIndexEntry);
                    });
                    actionBox.getChildren().add(spendUtxoButton);
                }

                setGraphic(getTreeTableView().getStyleClass().contains("bip47") ? null : actionBox);
            }
        }
    }

    @Override
    public Object queryAccessibleAttribute(AccessibleAttribute attribute, Object... parameters) {
        if(attribute == AccessibleAttribute.HELP && getContextMenu() != null && getTreeTableView() instanceof CoinTreeTable) {
            return CoinTreeTable.withRowActionsHelp(super.queryAccessibleAttribute(attribute, parameters));
        }

        return super.queryAccessibleAttribute(attribute, parameters);
    }

    @Override
    public IntegerProperty getConfirmationsProperty() {
        if(confirmationsProperty == null) {
            confirmationsProperty = new SimpleIntegerProperty();
            confirmationsProperty.addListener((observable, oldValue, newValue) -> {
                if(newValue.intValue() >= BlockTransactionHash.BLOCKS_TO_CONFIRM) {
                    getStyleClass().remove("confirming");
                    confirmationsProperty.unbind();
                }
            });
        }

        return confirmationsProperty;
    }

    private static void increaseFee(TransactionEntry transactionEntry, boolean cancelTransaction) {
        BlockTransaction blockTransaction = transactionEntry.getBlockTransaction();
        boolean silentPaymentTransaction = transactionEntry.getWallet().isSilentPaymentsTransaction(blockTransaction);
        Map<BlockTransactionHashIndex, WalletNode> walletTxos = transactionEntry.getWallet().getWalletTxos();
        List<BlockTransactionHashIndex> utxos = transactionEntry.getChildren().stream()
                .filter(e -> e instanceof HashIndexEntry)
                .map(e -> (HashIndexEntry)e)
                .filter(e -> e.getType().equals(HashIndexEntry.Type.INPUT) && e.isSpendable())
                .map(e -> blockTransaction.getTransaction().getInputs().get((int)e.getHashIndex().getIndex()))
                .filter(i -> Config.get().isMempoolFullRbf() || i.isReplaceByFeeEnabled() || silentPaymentTransaction)
                .map(txInput -> walletTxos.keySet().stream().filter(txo -> txo.getHash().equals(txInput.getOutpoint().getHash()) && txo.getIndex() == txInput.getOutpoint().getIndex()).findFirst().get())
                .collect(Collectors.toList());

        if(utxos.isEmpty()) {
            log.error("No UTXOs to replace");
            AppServices.showErrorDialog("Replace By Fee Error", "Error creating RBF transaction - no replaceable UTXOs were found.");
            return;
        }

        List<TransactionOutput> ourOutputs = transactionEntry.getChildren().stream()
                .filter(e -> e instanceof HashIndexEntry)
                .map(e -> (HashIndexEntry)e)
                .filter(e -> e.getType().equals(HashIndexEntry.Type.OUTPUT))
                .map(e -> blockTransaction.getTransaction().getOutputs().get((int)e.getHashIndex().getIndex()))
                .collect(Collectors.toList());

        List<TransactionOutput> consolidationOutputs = transactionEntry.getChildren().stream()
                .filter(e -> e instanceof HashIndexEntry)
                .map(e -> (HashIndexEntry)e)
                //A single output back to the wallet is a consolidation on either chain, a CPFP child sweeping to a change address included
                .filter(e -> e.getType().equals(HashIndexEntry.Type.OUTPUT) && (e.getKeyPurpose() == KeyPurpose.RECEIVE || blockTransaction.getTransaction().getOutputs().size() == 1))
                .map(e -> blockTransaction.getTransaction().getOutputs().get((int)e.getHashIndex().getIndex()))
                .collect(Collectors.toList());

        boolean consolidationTransaction = consolidationOutputs.size() == blockTransaction.getTransaction().getOutputs().size() && consolidationOutputs.size() == 1;
        boolean safeToAddInputsOrOutputs = transactionEntry.getWallet().isSafeToAddInputsOrOutputs(blockTransaction);
        long changeTotal = ourOutputs.stream().mapToLong(TransactionOutput::getValue).sum() - consolidationOutputs.stream().mapToLong(TransactionOutput::getValue).sum();
        Transaction tx = blockTransaction.getTransaction();
        double vSize = tx.getVirtualSize();
        if(changeTotal == 0) {
            //Add change output length to vSize if change was not present on the original transaction
            TransactionOutput changeOutput = new TransactionOutput(new Transaction(), 1L, transactionEntry.getWallet().getNode(KeyPurpose.CHANGE).getOutputScript());
            vSize += changeOutput.getLength();
        }
        double inputSize = tx.getInputs().get(0).getLength() + (tx.getInputs().get(0).hasWitness() ? (double)tx.getInputs().get(0).getWitness().getLength() / Transaction.WITNESS_SCALE_FACTOR : 0);
        List<TxoFilter> txoFilters = List.of(new ExcludeTxoFilter(utxos), new SpentTxoFilter(blockTransaction.getHash()), new FrozenTxoFilter(), new CoinbaseTxoFilter(transactionEntry.getWallet()));
        double feeRate = blockTransaction.getFeeRate() == null ? AppServices.getMinimumRelayFeeRate() : blockTransaction.getFeeRate();
        List<OutputGroup> outputGroups = transactionEntry.getWallet().getGroupedUtxos(txoFilters, feeRate, AppServices.getMinimumRelayFeeRate(), Config.get().isGroupByAddress())
                .stream().filter(outputGroup -> outputGroup.getEffectiveValue() >= 0).collect(Collectors.toList());
        Collections.shuffle(outputGroups, SECURE_RANDOM);

        //Replacement tx fees must also cover the fees of the unconfirmed wallet transactions spending its outputs, which are replaced along with it
        long descendantFees = getUnconfirmedDescendantFees(transactionEntry.getWallet(), walletTxos.keySet(), blockTransaction.getHash(), new HashSet<>());
        while((double)(changeTotal - descendantFees) / vSize < getMaxFeeRate() && !outputGroups.isEmpty() && !cancelTransaction && !consolidationTransaction && safeToAddInputsOrOutputs) {
            //If there is insufficient change output, include another random output group so the fee can be increased
            OutputGroup outputGroup = outputGroups.remove(0);
            for(BlockTransactionHashIndex utxo : outputGroup.getUtxos()) {
                utxos.add(utxo);
                changeTotal += utxo.getValue();
                vSize += inputSize;
            }
        }

        Long fee = blockTransaction.getFee();
        if(fee != null) {
            fee += descendantFees;

            //Replacement tx fees must be greater than the original tx fees by its minimum relay cost
            fee += (long)Math.ceil(vSize * AppServices.getMinimumRelayFeeRate());
        }
        Long rbfFee = fee;

        List<TransactionOutput> externalOutputs = new ArrayList<>(blockTransaction.getTransaction().getOutputs());
        externalOutputs.removeAll(ourOutputs);
        externalOutputs.addAll(consolidationOutputs);
        final long rbfChange = changeTotal;
        List<Payment> payments = externalOutputs.stream().map(txOutput -> {
            try {
                String label = transactionEntry.getLabel() == null ? "" : transactionEntry.getLabel();
                label = REPLACED_BY_FEE_SUFFIX.matcher(label).replaceAll("$1");
                String[] paymentLabels = label.split(", ");
                if(externalOutputs.size() > 1 && externalOutputs.size() == paymentLabels.length) {
                    label = paymentLabels[externalOutputs.indexOf(txOutput)];
                }
                Matcher matcher = REPLACED_BY_FEE_SUFFIX.matcher(transactionEntry.getLabel() == null ? "" : transactionEntry.getLabel());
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

                Address address = txOutput.getScript().getToAddress();
                if(address != null) {
                    long value = txOutput.getValue();
                    //Disable change creation by enabling max payment when there is only one output and no additional UTXOs included
                    boolean sendMax = blockTransaction.getTransaction().getOutputs().size() == 1 && rbfChange == 0;
                    SilentPaymentAddress silentPaymentAddress = transactionEntry.getWallet().getSilentPaymentAddress(address);
                    return silentPaymentAddress == null ? new Payment(address, label, value, sendMax) : new SilentPayment(silentPaymentAddress, label, value, sendMax);
                }

                return null;
            } catch(Exception e) {
                log.error("Error creating RBF payment", e);
                return null;
            }
        }).filter(Objects::nonNull).collect(Collectors.toList());

        List<byte[]> opReturns = externalOutputs.stream().map(txOutput -> {
            List<ScriptChunk> scriptChunks = txOutput.getScript().getChunks();
            if(scriptChunks.size() != 2 || scriptChunks.get(0).getOpcode() != ScriptOpCodes.OP_RETURN) {
                return null;
            }
            if(scriptChunks.get(1).getData() != null) {
                return scriptChunks.get(1).getData();
            }

            return null;
        }).filter(Objects::nonNull).collect(Collectors.toList());

        if(payments.isEmpty()) {
            AppServices.showErrorDialog("Replace By Fee Error", "Error creating RBF transaction, check log for details");
            return;
        }

        if(cancelTransaction) {
            Payment existing = payments.get(0);
            Payment payment = transactionEntry.getWallet().getPolicyType() == PolicyType.SINGLE_SP ?
                    new SilentPayment(transactionEntry.getWallet().getSilentPaymentScanAddress().getChangeAddress().getSilentPaymentAddress(),
                            existing.getLabel(), existing.getAmount(), true) :
                    new Payment(transactionEntry.getWallet().getFreshNode(KeyPurpose.CHANGE).getAddress(), existing.getLabel(), existing.getAmount(), true);
            payments.clear();
            payments.add(payment);
            opReturns.clear();
        }

        EventManager.get().post(new SendActionEvent(transactionEntry.getWallet(), utxos));
        Platform.runLater(() -> EventManager.get().post(new SpendUtxoEvent(transactionEntry.getWallet(), utxos, payments, opReturns.isEmpty() ? null : opReturns, rbfFee, true, blockTransaction, safeToAddInputsOrOutputs)));
    }

    private static Double getMaxFeeRate() {
        if(AppServices.getTargetBlockFeeRates() == null || AppServices.getTargetBlockFeeRates().isEmpty()) {
            return 100.0;
        }

        return AppServices.getTargetBlockFeeRates().values().iterator().next();
    }

    private static long getUnconfirmedDescendantFees(Wallet wallet, Collection<BlockTransactionHashIndex> walletTxos, Sha256Hash txid, Set<Sha256Hash> visited) {
        long fees = 0;
        for(BlockTransactionHashIndex txo : walletTxos) {
            if(txo.getHash().equals(txid) && txo.getSpentBy() != null && visited.add(txo.getSpentBy().getHash())) {
                BlockTransaction child = wallet.getWalletTransaction(txo.getSpentBy().getHash());
                if(child == null || child.getHeight() <= 0) {
                    //A descendant whose fee is unknown adds nothing, so the total is a lower bound, but the descendants spending it are replaced all the same
                    if(child != null && child.getFee() != null) {
                        fees += child.getFee();
                    }

                    fees += getUnconfirmedDescendantFees(wallet, walletTxos, txo.getSpentBy().getHash(), visited);
                }
            }
        }

        return fees;
    }

    private static void createCpfp(TransactionEntry transactionEntry) {
        BlockTransaction blockTransaction = transactionEntry.getBlockTransaction();
        List<BlockTransactionHashIndex> ourOutputs = transactionEntry.getChildren().stream()
                .filter(e -> e instanceof HashIndexEntry)
                .map(e -> (HashIndexEntry)e)
                .filter(e -> e.getType().equals(HashIndexEntry.Type.OUTPUT) && e.isSpendable())
                .map(HashIndexEntry::getHashIndex)
                .collect(Collectors.toList());

        if(ourOutputs.isEmpty()) {
            AppServices.showErrorDialog("No spendable outputs", "None of the outputs on this transaction are spendable.\n\nEnsure that the outputs are not frozen" +
                    (transactionEntry.getConfirmations() <= 0 ? ", and spending unconfirmed UTXOs is allowed." : "."));
            return;
        }

        BlockTransactionHashIndex cpfpUtxo = ourOutputs.get(0);
        Address receiveAddress = transactionEntry.getWallet().getNode(KeyPurpose.RECEIVE).getAddress();
        TransactionOutput txOutput = new TransactionOutput(new Transaction(), cpfpUtxo.getValue(), receiveAddress.getOutputScript());
        long dustThreshold = receiveAddress.getScriptType().getDustThreshold(txOutput, Transaction.DUST_RELAY_TX_FEE);
        double inputSize = receiveAddress.getScriptType().getInputVbytes();
        double vSize = inputSize + txOutput.getLength();

        List<TxoFilter> txoFilters = List.of(new ExcludeTxoFilter(List.of(cpfpUtxo)), new SpentTxoFilter(), new FrozenTxoFilter(), new CoinbaseTxoFilter(transactionEntry.getWallet()));
        double feeRate = blockTransaction.getFeeRate() == null ? AppServices.getMinimumRelayFeeRate() : blockTransaction.getFeeRate();
        List<OutputGroup> outputGroups = transactionEntry.getWallet().getGroupedUtxos(txoFilters, feeRate, AppServices.getMinimumRelayFeeRate(), Config.get().isGroupByAddress())
                .stream().filter(outputGroup -> outputGroup.getEffectiveValue() >= 0).collect(Collectors.toList());
        Collections.shuffle(outputGroups, SECURE_RANDOM);

        List<BlockTransactionHashIndex> utxos = new ArrayList<>();
        utxos.add(cpfpUtxo);
        long inputTotal = cpfpUtxo.getValue();
        while((inputTotal - (long)(getMaxFeeRate() * vSize)) < dustThreshold && !outputGroups.isEmpty()) {
            //If there is insufficient input value, include another random output group so the fee can be increased
            OutputGroup outputGroup = outputGroups.remove(0);
            for(BlockTransactionHashIndex utxo : outputGroup.getUtxos()) {
                utxos.add(utxo);
                inputTotal += utxo.getValue();
                vSize += inputSize;
            }
        }

        String label = transactionEntry.getLabel() == null ? "" : transactionEntry.getLabel();
        label += (label.isEmpty() ? "" : " ") + "(CPFP)";
        Payment payment = transactionEntry.getWallet().getPolicyType() == PolicyType.SINGLE_SP ?
                new SilentPayment(transactionEntry.getWallet().getSilentPaymentScanAddress().getChangeAddress().getSilentPaymentAddress(),
                        label, inputTotal, true) :
                new Payment(transactionEntry.getWallet().getFreshNode(KeyPurpose.CHANGE).getAddress(), label, inputTotal, true);

        EventManager.get().post(new SendActionEvent(transactionEntry.getWallet(), utxos));
        Platform.runLater(() -> EventManager.get().post(new SpendUtxoEvent(transactionEntry.getWallet(), utxos, List.of(payment), null, blockTransaction.getFee(), true, null, true)));
    }

    private static boolean canIncreaseFee(TransactionEntry transactionEntry) {
        BlockTransaction blockTransaction = transactionEntry.getBlockTransaction();
        return canRBF(blockTransaction, transactionEntry.getWallet()) && Config.get().isIncludeMempoolOutputs() && transactionEntry.getWallet().allInputsFromWallet(blockTransaction.getHash());
    }

    private static boolean canRBF(BlockTransaction blockTransaction, Wallet wallet) {
        return Config.get().isMempoolFullRbf() || blockTransaction.getTransaction().isReplaceByFee() || wallet.isSilentPaymentsTransaction(blockTransaction);
    }

    private static boolean canSignMessage(WalletNode walletNode) {
        Wallet wallet = walletNode.getWallet();
        PolicyType policyType = wallet.getPolicyType();
        return (policyType == PolicyType.SINGLE_HD || policyType == PolicyType.SINGLE_SP) && (!wallet.isBip47() || walletNode.getKeyPurpose() == KeyPurpose.RECEIVE);
    }

    private static boolean containsWalletOutputs(TransactionEntry transactionEntry) {
        return transactionEntry.getChildren().stream()
                .filter(e -> e instanceof HashIndexEntry)
                .map(e -> (HashIndexEntry)e)
                .anyMatch(e -> e.getType().equals(HashIndexEntry.Type.OUTPUT));
    }

    /**
     * The outputs a row's menu action applies to: the selected outputs where the selection includes that row, and otherwise the row alone, since a
     * menu opened from the keyboard is for the focused row whether or not it is selected.
     */
    private static List<HashIndexEntry> getMenuUtxoEntries(TreeTableView<Entry> treeTableView, HashIndexEntry hashIndexEntry, Predicate<HashIndexEntry> filter) {
        List<HashIndexEntry> utxoEntries = treeTableView.getSelectionModel().getSelectedCells().stream()
                .map(tp -> tp.getTreeItem().getValue())
                .filter(e -> e instanceof HashIndexEntry)
                .map(e -> (HashIndexEntry)e)
                .filter(e -> e.getType().equals(HashIndexEntry.Type.OUTPUT) && filter.test(e))
                .collect(Collectors.toList());

        return utxoEntries.contains(hashIndexEntry) ? utxoEntries : List.of(hashIndexEntry);
    }

    private static void sendSelectedUtxos(TreeTableView<Entry> treeTableView, HashIndexEntry hashIndexEntry) {
        List<HashIndexEntry> utxoEntries = getMenuUtxoEntries(treeTableView, hashIndexEntry, HashIndexEntry::isSpendable);
        final List<BlockTransactionHashIndex> spendingUtxos = utxoEntries.stream().map(HashIndexEntry::getHashIndex).collect(Collectors.toList());
        EventManager.get().post(new SendActionEvent(hashIndexEntry.getWallet(), spendingUtxos));
        Platform.runLater(() -> EventManager.get().post(new SpendUtxoEvent(hashIndexEntry.getWallet(), spendingUtxos)));
    }

    private static void freezeUtxo(TreeTableView<Entry> treeTableView, HashIndexEntry hashIndexEntry) {
        setUtxoStatus(getMenuUtxoEntries(treeTableView, hashIndexEntry, e -> !e.getHashIndex().isSpent() && e.getHashIndex().getStatus() != Status.FROZEN), Status.FROZEN);
    }

    private static void unfreezeUtxo(TreeTableView<Entry> treeTableView, HashIndexEntry hashIndexEntry) {
        setUtxoStatus(getMenuUtxoEntries(treeTableView, hashIndexEntry, e -> !e.getHashIndex().isSpent() && e.getHashIndex().getStatus() == Status.FROZEN), null);
    }

    //A selection can span a wallet and its nested wallets, and each change is saved by the wallet that stores the output
    private static void setUtxoStatus(List<HashIndexEntry> utxoEntries, Status status) {
        Map<Wallet, List<BlockTransactionHashIndex>> walletUtxos = new LinkedHashMap<>();
        for(HashIndexEntry utxoEntry : utxoEntries) {
            utxoEntry.getHashIndex().setStatus(status);
            walletUtxos.computeIfAbsent(utxoEntry.getOwningWallet(), wallet -> new ArrayList<>()).add(utxoEntry.getHashIndex());
        }

        walletUtxos.forEach((wallet, utxos) -> EventManager.get().post(new WalletUtxoStatusChangedEvent(wallet, utxos)));
    }

    private String getTooltip(TransactionEntry transactionEntry) {
        String tooltip = transactionEntry.getBlockTransaction().getHash().toString();
        if(transactionEntry.getBlockTransaction().getHeight() <= 0) {
            UnitFormat format = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();
            Double feeRate = transactionEntry.getBlockTransaction().getFeeRate();
            Long vSizefromTip = transactionEntry.getVSizeFromTip();
            if(feeRate != null && vSizefromTip != null) {
                long blocksFromTip = (long)Math.ceil((double)vSizefromTip / Transaction.MAX_BLOCK_SIZE_VBYTES);

                String amount = format.formatSatsValue(vSizefromTip) + " vB";
                if(vSizefromTip > 1000 * 1000) {
                    amount = format.formatDecimalValue((double)vSizefromTip / (1000 * 1000), 2) + " MvB";
                } else if(vSizefromTip > 1000) {
                    amount = format.formatDecimalValue((double)vSizefromTip / 1000, 2) + " kvB";
                }

                tooltip += "\nConfirms in: " + (blocksFromTip > 1 ? blocksFromTip + "+ blocks" : "1 block") + " (" + amount + " from tip)";
            }

            if(feeRate != null) {
                tooltip += "\nFee rate: " + format.formatDecimalValue(feeRate, 2) + " sats/vB";
            }

            tooltip += "\nRBF: " + (canRBF(transactionEntry.getBlockTransaction(), transactionEntry.getWallet()) ? "Enabled" : "Disabled");
        }

        return tooltip;
    }

    private static Glyph getViewTransactionGlyph() {
        Glyph searchGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.SEARCH);
        searchGlyph.setFontSize(12);
        return searchGlyph;
    }

    private static Glyph getIncreaseFeeRBFGlyph() {
        Glyph increaseFeeGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.HAND_HOLDING_MEDICAL);
        increaseFeeGlyph.setFontSize(12);
        return increaseFeeGlyph;
    }

    private static Glyph getCancelTransactionRBFGlyph() {
        Glyph cancelTxGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.BAN);
        cancelTxGlyph.setFontSize(12);
        return cancelTxGlyph;
    }

    private static Glyph getIncreaseFeeCPFPGlyph() {
        Glyph cpfpGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.SIGN_OUT_ALT);
        cpfpGlyph.setFontSize(12);
        return cpfpGlyph;
    }

    private static Glyph getReceiveGlyph() {
        Glyph receiveGlyph = new Glyph("FontAwesome", FontAwesome.Glyph.ARROW_DOWN);
        receiveGlyph.setFontSize(12);
        return receiveGlyph;
    }

    private static Glyph getSignMessageGlyph() {
        Glyph signMessageGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.PEN_FANCY);
        signMessageGlyph.setFontSize(12);
        return signMessageGlyph;
    }

    private static Glyph getSendGlyph() {
        Glyph sendGlyph = new Glyph("FontAwesome", FontAwesome.Glyph.SEND);
        sendGlyph.setFontSize(12);
        return sendGlyph;
    }

    private static Glyph getCopyGlyph() {
        Glyph copyGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.COPY);
        copyGlyph.setFontSize(12);
        return copyGlyph;
    }

    private static Glyph getFreezeGlyph() {
        Glyph copyGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.SNOWFLAKE);
        copyGlyph.setFontSize(12);
        return copyGlyph;
    }

    private static Glyph getUnfreezeGlyph() {
        Glyph copyGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.SUN);
        copyGlyph.setFontSize(12);
        return copyGlyph;
    }

    private static class UnconfirmedTransactionContextMenu extends ContextMenu {
        public UnconfirmedTransactionContextMenu(TransactionEntry transactionEntry, boolean canIncreaseFee) {
            BlockTransaction blockTransaction = transactionEntry.getBlockTransaction();
            MenuItem viewTransaction = new MenuItem("View Transaction");
            viewTransaction.setGraphic(getViewTransactionGlyph());
            viewTransaction.setOnAction(AE -> {
                hide();
                EventManager.get().post(new ViewTransactionEvent(this.getOwnerWindow(), blockTransaction));
            });
            getItems().add(viewTransaction);

            if(canIncreaseFee) {
                MenuItem increaseFee = new MenuItem("Increase Fee (RBF)");
                increaseFee.setGraphic(getIncreaseFeeRBFGlyph());
                increaseFee.setOnAction(AE -> {
                    hide();
                    increaseFee(transactionEntry, false);
                });

                getItems().add(increaseFee);
            }

            if(canIncreaseFee) {
                MenuItem cancelTx = new MenuItem("Cancel Transaction (RBF)");
                cancelTx.setGraphic(getCancelTransactionRBFGlyph());
                cancelTx.setOnAction(AE -> {
                    hide();
                    increaseFee(transactionEntry, true);
                });

                getItems().add(cancelTx);
            }

            if(containsWalletOutputs(transactionEntry)) {
                MenuItem createCpfp = new MenuItem("Increase Effective Fee (CPFP)");
                createCpfp.setGraphic(getIncreaseFeeCPFPGlyph());
                createCpfp.setOnAction(AE -> {
                    hide();
                    createCpfp(transactionEntry);
                });

                getItems().add(createCpfp);
            }

            if(!Config.get().isBlockExplorerDisabled()) {
                MenuItem openBlockExplorer = new MenuItem("Open in Block Explorer");
                openBlockExplorer.setOnAction(AE -> {
                    hide();
                    AppServices.openBlockExplorer(blockTransaction.getHashAsString());
                });
                getItems().add(openBlockExplorer);
            }

            MenuItem copyTxid = new MenuItem("Copy Transaction ID");
            copyTxid.setOnAction(AE -> {
                hide();
                ClipboardContent content = new ClipboardContent();
                content.putString(blockTransaction.getHashAsString());
                Clipboard.getSystemClipboard().setContent(content);
            });

            getItems().add(copyTxid);
        }
    }

    protected static class TransactionContextMenu extends ContextMenu {
        public TransactionContextMenu(String date, BlockTransaction blockTransaction) {
            MenuItem viewTransaction = new MenuItem("View Transaction");
            viewTransaction.setGraphic(getViewTransactionGlyph());
            viewTransaction.setOnAction(AE -> {
                hide();
                EventManager.get().post(new ViewTransactionEvent(this.getOwnerWindow(), blockTransaction));
            });
            getItems().add(viewTransaction);

            if(!Config.get().isBlockExplorerDisabled()) {
                MenuItem openBlockExplorer = new MenuItem("Open in Block Explorer");
                openBlockExplorer.setOnAction(AE -> {
                    hide();
                    AppServices.openBlockExplorer(blockTransaction.getHashAsString());
                });
                getItems().add(openBlockExplorer);
            }

            MenuItem copyDate = new MenuItem("Copy Date");
            copyDate.setOnAction(AE -> {
                hide();
                ClipboardContent content = new ClipboardContent();
                content.putString(date);
                Clipboard.getSystemClipboard().setContent(content);
            });
            getItems().add(copyDate);

            MenuItem copyTxid = new MenuItem("Copy Transaction ID");
            copyTxid.setOnAction(AE -> {
                hide();
                ClipboardContent content = new ClipboardContent();
                content.putString(blockTransaction.getHashAsString());
                Clipboard.getSystemClipboard().setContent(content);
            });
            getItems().add(copyTxid);

            MenuItem copyHeight = new MenuItem("Copy Block Height");
            copyHeight.setOnAction(AE -> {
                hide();
                ClipboardContent content = new ClipboardContent();
                content.putString(blockTransaction.getHeight() > 0 ? Integer.toString(blockTransaction.getHeight()) : "Mempool");
                Clipboard.getSystemClipboard().setContent(content);
            });
            getItems().add(copyHeight);
        }
    }

    public static class AddressContextMenu extends ContextMenu {
        public AddressContextMenu(Address address, String outputDescriptor, NodeEntry nodeEntry, boolean addUtxoItems, TreeTableView<Entry> treetable) {
            this(address, outputDescriptor, nodeEntry == null ? null : nodeEntry.getWallet(), nodeEntry == null ? null : nodeEntry.getNode(), () -> nodeEntry, addUtxoItems, treetable);
        }

        public AddressContextMenu(Address address, String outputDescriptor, Wallet wallet, WalletNode node, Supplier<NodeEntry> nodeEntrySupplier, boolean addUtxoItems, TreeTableView<Entry> treetable) {
            if(node == null || (!wallet.isBip47() && wallet.getPolicyType() != PolicyType.SINGLE_SP)) {
                MenuItem receiveToAddress = new MenuItem("Receive To");
                receiveToAddress.setGraphic(getReceiveGlyph());
                receiveToAddress.setOnAction(event -> {
                    hide();
                    NodeEntry nodeEntry = nodeEntrySupplier.get();
                    EventManager.get().post(new ReceiveActionEvent(nodeEntry));
                    Platform.runLater(() -> EventManager.get().post(new ReceiveToEvent(nodeEntry)));
                });
                getItems().add(receiveToAddress);
            }

            if(node != null && canSignMessage(node)) {
                MenuItem signVerifyMessage = new MenuItem("Sign/Verify Message");
                signVerifyMessage.setGraphic(getSignMessageGlyph());
                signVerifyMessage.setOnAction(AE -> {
                    hide();
                    MessageSignDialog messageSignDialog = new MessageSignDialog(wallet, node);
                    messageSignDialog.initOwner(treetable.getScene().getWindow());
                    messageSignDialog.showAndWait();
                });
                getItems().add(signVerifyMessage);
            }

            if(addUtxoItems && node != null && !node.getUnspentTransactionOutputs().isEmpty()) {
                List<BlockTransactionHashIndex> utxos = node.getUnspentTransactionOutputs().stream().collect(Collectors.toList());
                MenuItem spendUtxos = new MenuItem("Spend UTXOs");
                spendUtxos.setGraphic(getSendGlyph());
                spendUtxos.setOnAction(AE -> {
                    hide();
                    EventManager.get().post(new SendActionEvent(wallet, utxos));
                    Platform.runLater(() -> EventManager.get().post(new SpendUtxoEvent(wallet, utxos)));
                });
                getItems().add(spendUtxos);

                List<BlockTransactionHashIndex> unfrozenUtxos = node.getUnspentTransactionOutputs().stream().filter(utxo -> utxo.getStatus() != Status.FROZEN).collect(Collectors.toList());
                if(!unfrozenUtxos.isEmpty()) {
                    MenuItem freezeUtxos = new MenuItem("Freeze UTXOs");
                    freezeUtxos.setGraphic(getFreezeGlyph());
                    freezeUtxos.setOnAction(AE -> {
                        hide();
                        unfrozenUtxos.forEach(utxo -> utxo.setStatus(Status.FROZEN));
                        EventManager.get().post(new WalletUtxoStatusChangedEvent(node.getWallet(), unfrozenUtxos));
                    });
                    getItems().add(freezeUtxos);
                }

                List<BlockTransactionHashIndex> frozenUtxos = node.getUnspentTransactionOutputs().stream().filter(utxo -> utxo.getStatus() == Status.FROZEN).collect(Collectors.toList());
                if(!frozenUtxos.isEmpty()) {
                    MenuItem unfreezeUtxos = new MenuItem("Unfreeze UTXOs");
                    unfreezeUtxos.setGraphic(getUnfreezeGlyph());
                    unfreezeUtxos.setOnAction(AE -> {
                        hide();
                        frozenUtxos.forEach(utxo -> utxo.setStatus(null));
                        EventManager.get().post(new WalletUtxoStatusChangedEvent(node.getWallet(), frozenUtxos));
                    });
                    getItems().add(unfreezeUtxos);
                }
            }

            MenuItem copyAddress = new MenuItem("Copy Address");
            copyAddress.setOnAction(AE -> {
                hide();
                ClipboardContent content = new ClipboardContent();
                content.putString(address.toString());
                Clipboard.getSystemClipboard().setContent(content);
            });

            MenuItem copyOutputDescriptor = new MenuItem("Copy Output Descriptor");
            copyOutputDescriptor.setOnAction(AE -> {
                hide();
                ClipboardContent content = new ClipboardContent();
                content.putString(outputDescriptor);
                Clipboard.getSystemClipboard().setContent(content);
            });

            getItems().addAll(copyAddress, copyOutputDescriptor);

            if(node != null) {
                MenuItem copyHex = new MenuItem("Copy Script Output Bytes");
                copyHex.setOnAction(AE -> {
                    hide();
                    Script outputScript = wallet.getOutputScript(node);
                    ClipboardContent content = new ClipboardContent();
                    content.putString(Utils.bytesToHex(outputScript.getProgram()));
                    Clipboard.getSystemClipboard().setContent(content);
                });
                getItems().add(copyHex);
            }
        }
    }

    static class HashIndexEntryContextMenu extends ContextMenu {
        public HashIndexEntryContextMenu(TreeTableView<Entry> treeTableView, HashIndexEntry hashIndexEntry) {
            MenuItem viewTransaction = new MenuItem("View Transaction");
            viewTransaction.setGraphic(getViewTransactionGlyph());
            viewTransaction.setOnAction(AE -> {
                hide();
                EventManager.get().post(new ViewTransactionEvent(this.getOwnerWindow(), hashIndexEntry.getBlockTransaction()));
            });
            getItems().add(viewTransaction);

            if(hashIndexEntry.getType().equals(HashIndexEntry.Type.OUTPUT) && hashIndexEntry.isSpendable() && !hashIndexEntry.getHashIndex().isSpent()) {
                MenuItem sendSelected = new MenuItem("Send Selected");
                sendSelected.setGraphic(getSendGlyph());
                sendSelected.setOnAction(AE -> {
                    hide();
                    sendSelectedUtxos(treeTableView, hashIndexEntry);
                });
                getItems().add(sendSelected);
            }

            if(hashIndexEntry.getType().equals(HashIndexEntry.Type.OUTPUT) && !hashIndexEntry.getHashIndex().isSpent()) {
                if(hashIndexEntry.getHashIndex().getStatus() == null || hashIndexEntry.getHashIndex().getStatus() != Status.FROZEN) {
                    MenuItem freezeUtxo = new MenuItem("Freeze UTXO");
                    freezeUtxo.setGraphic(getFreezeGlyph());
                    freezeUtxo.setOnAction(AE -> {
                        hide();
                        freezeUtxo(treeTableView, hashIndexEntry);
                    });
                    getItems().add(freezeUtxo);
                } else {
                    MenuItem unfreezeUtxo = new MenuItem("Unfreeze UTXO");
                    unfreezeUtxo.setGraphic(getUnfreezeGlyph());
                    unfreezeUtxo.setOnAction(AE -> {
                        hide();
                        unfreezeUtxo(treeTableView, hashIndexEntry);
                    });
                    getItems().add(unfreezeUtxo);
                }
            }

            String label = "Copy " + (hashIndexEntry.getType().equals(HashIndexEntry.Type.OUTPUT) ? "Transaction Output" : "Transaction Input");
            MenuItem copyHashIndex = new MenuItem(label);
            copyHashIndex.setOnAction(AE -> {
                hide();
                ClipboardContent content = new ClipboardContent();
                content.putString(hashIndexEntry.getHashIndex().toString());
                Clipboard.getSystemClipboard().setContent(content);
            });
            getItems().add(copyHashIndex);
        }
    }

    public static void applyRowStyles(TreeTableCell<?, ?> cell, Entry entry) {
        cell.getStyleClass().remove("transaction-row");
        cell.getStyleClass().remove("node-row");
        cell.getStyleClass().remove("utxo-row");
        cell.getStyleClass().remove("unconfirmed-row");
        cell.getStyleClass().remove("summary-row");
        boolean addressCell = cell.getStyleClass().remove("address-cell");
        cell.getStyleClass().remove("hashindex-row");
        cell.getStyleClass().remove("confirming");
        cell.getStyleClass().remove("negative-amount");
        cell.getStyleClass().remove("spent");
        cell.getStyleClass().remove("unspendable");
        cell.getStyleClass().remove("number-field");

        if(entry != null) {
            if(entry instanceof TransactionEntry transactionEntry) {
                cell.getStyleClass().add("transaction-row");
                if(cell instanceof ConfirmationsListener confirmationsListener) {
                    if(transactionEntry.isConfirming()) {
                        cell.getStyleClass().add("confirming");
                        confirmationsListener.getConfirmationsProperty().bind(transactionEntry.confirmationsProperty());
                    } else {
                        confirmationsListener.getConfirmationsProperty().unbind();
                    }
                }
                if(OsType.getCurrent() == OsType.MACOS && transactionEntry.getBlockTransaction().getHeight() > 0 && !cell.getStyleClass().contains("label-cell")) {
                    cell.getStyleClass().add("number-field");
                }
            } else if(entry instanceof NodeEntry) {
                cell.getStyleClass().add("node-row");
            } else if(entry instanceof UtxoEntry utxoEntry) {
                cell.getStyleClass().add("utxo-row");
                if(!utxoEntry.isSpendable()) {
                    cell.getStyleClass().add("unspendable");
                }
                if(OsType.getCurrent() == OsType.MACOS && utxoEntry.getHashIndex().getHeight() > 0 && !addressCell && !cell.getStyleClass().contains("label-cell")) {
                    cell.getStyleClass().add("number-field");
                }
            } else if(entry instanceof HashIndexEntry hashIndexEntry) {
                cell.getStyleClass().add("hashindex-row");
                if(hashIndexEntry.isSpent()) {
                    cell.getStyleClass().add("spent");
                }
            } else if(entry instanceof WalletSummaryDialog.UnconfirmedEntry) {
                cell.getStyleClass().add("unconfirmed-row");
            } else if(entry instanceof WalletSummaryDialog.SummaryEntry || entry instanceof WalletSummaryDialog.AllSummaryEntry) {
                cell.getStyleClass().add("summary-row");
            }
        }
    }

    private boolean isTableSizeRecalculation() {
        //As per https://bugs.openjdk.org/browse/JDK-8265669 we check for cell visibility to avoid unnecessary recalculation, but this can result in false positives
        //The method releaseCell in VirtualFlow is responsible for setting accumCell visibility to false after use, so check this method is calling updateItem
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame -> frame.getClassName().equals("javafx.scene.control.skin.VirtualFlow")
                && frame.getMethodName().equals("releaseCell")));
    }
}
