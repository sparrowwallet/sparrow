package com.sparrowwallet.sparrow.wallet;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.Interface;
import com.sparrowwallet.sparrow.WalletTabData;
import com.sparrowwallet.sparrow.control.WalletIcon;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.ImageUtils;
import com.sparrowwallet.sparrow.io.StorageException;
import com.sparrowwallet.sparrow.net.AllHistoryChangedException;
import com.sparrowwallet.sparrow.net.ElectrumServer;
import com.sparrowwallet.sparrow.io.Storage;
import io.reactivex.disposables.Disposable;
import io.reactivex.rxjavafx.schedulers.JavaFxScheduler;
import io.reactivex.subjects.PublishSubject;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.sparrowwallet.drongo.wallet.WalletNode.nodeRangesToString;

public class WalletForm {
    private static final Logger log = LoggerFactory.getLogger(WalletForm.class);

    private final Storage storage;
    protected Wallet wallet;

    private final PublishSubject<WalletNode> refreshNodesSubject;

    private WalletForm settingsWalletForm;
    private final List<WalletForm> nestedWalletForms = new ArrayList<>();

    private WalletTransactionsEntry walletTransactionsEntry;
    private WalletUtxosEntry walletUtxosEntry;
    private final List<NodeEntry> accountEntries = new ArrayList<>();
    private final List<Set<WalletNode>> walletTransactionNodes = new ArrayList<>();
    private final ObjectProperty<WalletTransaction> createdWalletTransactionProperty = new SimpleObjectProperty<>(null);

    private ElectrumServer.TransactionMempoolService transactionMempoolService;

    private boolean spScanInProgress;
    private boolean spSubscriptionHeld;
    private boolean spPendingRefresh;
    private boolean blockHeightHeldBack;

    private boolean closed;
    private boolean historyLoaded;

    private final BooleanProperty lockedProperty = new SimpleBooleanProperty(false);

    private final Disposable refreshNodesDisposable;

    public WalletForm(Storage storage, Wallet currentWallet) {
        this.storage = storage;
        this.wallet = currentWallet;

        refreshNodesSubject = PublishSubject.create();
        refreshNodesDisposable = refreshNodesSubject.buffer(1, TimeUnit.SECONDS)
                .filter(walletNodes -> !walletNodes.isEmpty())
                .observeOn(JavaFxScheduler.platform())
                .subscribe(walletNodes -> {
                    refreshHistory(AppServices.getCurrentBlockHeight(), new HashSet<>(walletNodes));
                }, exception -> {
                    log.error("Error refreshing nodes", exception);
                });
    }

    public Wallet getWallet() {
        return wallet;
    }

    public Wallet getMasterWallet() {
        return wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
    }

    public String getMasterWalletId() {
        return storage.getWalletId(getMasterWallet());
    }

    public Storage getStorage() {
        return storage;
    }

    public String getWalletId() {
        return storage.getWalletId(wallet);
    }

    public File getWalletFile() {
        return storage.getWalletFile();
    }

    public void setWallet(Wallet wallet) {
        throw new UnsupportedOperationException("Only SettingsWalletForm supports setWallet");
    }

    /**
     * Whether this is an incomplete multisig wallet that contains one of the keys of the imported wallet
     */
    public boolean isCompletedBy(Wallet importedWallet) {
        return isIncompleteMultisig() && getWallet().getScriptType() == importedWallet.getScriptType() && getWallet().getKeystores().stream().map(Keystore::getExtendedPublicKey)
                .filter(Objects::nonNull).anyMatch(xpub -> importedWallet.getKeystores().stream().anyMatch(keystore -> xpub.hasSameKey(keystore.getExtendedPublicKey())));
    }

    /**
     * Returns the keystore of the imported wallet, if any, with the key origin of one of the user's own keystores in this incomplete multisig wallet, but with a different key
     */
    public Optional<Keystore> getContradictingKeystore(Wallet importedWallet) {
        if(!isIncompleteMultisig()) {
            return Optional.empty();
        }

        return importedWallet.getKeystores().stream().filter(imported -> getWallet().getKeystores().stream()
                .anyMatch(keystore -> keystore.getSource() != KeystoreSource.SW_WATCH && keystore.getExtendedPublicKey() != null && keystore.getKeyDerivation() != null
                        && hasSameOrigin(keystore, imported) && !keystore.getExtendedPublicKey().hasSameKey(imported.getExtendedPublicKey()))).findFirst();
    }

    private boolean isIncompleteMultisig() {
        return getWallet().getPolicyType() == PolicyType.MULTI_HD && !getWallet().isValid();
    }

    private static boolean hasSameOrigin(Keystore keystore, Keystore imported) {
        String masterFingerprint = keystore.getKeyDerivation().getMasterFingerprint();
        return masterFingerprint != null && !KeyDerivation.DEFAULT_WATCH_ONLY_FINGERPRINT.equals(masterFingerprint) && imported.getKeyDerivation() != null
                && masterFingerprint.equals(imported.getKeyDerivation().getMasterFingerprint())
                && keystore.getKeyDerivation().getDerivation().equals(imported.getKeyDerivation().getDerivation());
    }

    public WalletForm getSettingsWalletForm() {
        return settingsWalletForm;
    }

    void setSettingsWalletForm(WalletForm settingsWalletForm) {
        this.settingsWalletForm = settingsWalletForm;
    }

    public List<WalletForm> getNestedWalletForms() {
        return nestedWalletForms;
    }

    public void revert() {
        throw new UnsupportedOperationException("Only SettingsWalletForm supports revert");
    }

    public void save() throws IOException, StorageException {
        storage.saveWallet(wallet);
    }

    public void saveAndRefresh() throws IOException, StorageException {
        wallet.clearHistory();
        save();
        refreshHistory(AppServices.getCurrentBlockHeight());
    }

    public void saveBackup() throws IOException {
        storage.backupWallet();
    }

    protected void backgroundUpdate() {
        try {
            storage.updateWallet(wallet);
        } catch (IOException | StorageException e) {
            //Background save failed
            log.error("Background wallet save failed", e);
        }
    }

    public void refreshHistory(Integer blockHeight) {
        refreshHistory(blockHeight, null, null);
    }

    public void refreshHistory(Integer blockHeight, Set<WalletNode> nodes) {
        refreshHistory(blockHeight, null, nodes);
    }

    public void refreshHistory(Integer blockHeight, List<Wallet> filterToWallets, Set<WalletNode> nodes) {
        //A refresh queued before the wallet was closed would otherwise subscribe it again
        if(closed) {
            return;
        }

        Wallet previousWallet = wallet.copy();
        if(wallet.isValid() && AppServices.isConnected()) {
            if(log.isDebugEnabled()) {
                log.debug(nodes == null ? wallet.getFullName() + " refreshing full wallet history" : wallet.getFullName() + " requesting node wallet history for " + nodeRangesToString(nodes));
            }

            if(wallet.getPolicyType() == PolicyType.SINGLE_SP && nodes == null) {
                refreshHistorySP(previousWallet, blockHeight);
            } else {
                refreshHistoryHD(previousWallet, blockHeight, filterToWallets, nodes);
            }
        }
    }

    private void refreshHistoryHD(Wallet previousWallet, Integer blockHeight, List<Wallet> filterToWallets, Set<WalletNode> nodes) {
        Set<WalletNode> walletTransactionNodes = getWalletTransactionNodes(nodes);
        if(!wallet.isNested() && (walletTransactionNodes == null || !walletTransactionNodes.isEmpty())) {
            ElectrumServer.TransactionHistoryService historyService = new ElectrumServer.TransactionHistoryService(wallet, filterToWallets, walletTransactionNodes);
            historyService.setOnSucceeded(workerStateEvent -> {
                if(historyService.getValue()) {
                    EventManager.get().post(new WalletHistoryFinishedEvent(wallet));
                    updateWallets(blockHeight, previousWallet);
                    if(walletTransactionNodes == null) {
                        warnIfIncompleteTransactions();
                    }
                }
            });
            historyService.setOnFailed(workerStateEvent -> {
                handleHistoryFailed(previousWallet, workerStateEvent.getSource().getException());
            });

            EventManager.get().post(new WalletHistoryStartedEvent(wallet, nodes));
            historyService.start();
        }

        if(wallet.isMasterWallet() && wallet.hasPaymentCode() && refreshNotificationNode(nodes)) {
            ElectrumServer.PaymentCodesService paymentCodesService = new ElectrumServer.PaymentCodesService(getWalletId(), wallet);
            paymentCodesService.setOnSucceeded(successEvent -> {
                List<Wallet> addedWallets = paymentCodesService.getValue();
                for(Wallet addedWallet : addedWallets) {
                    if(!storage.isPersisted(addedWallet)) {
                        try {
                            storage.saveWallet(addedWallet);
                        } catch(Exception e) {
                            log.error("Error saving wallet", e);
                            AppServices.showErrorDialog("Error saving wallet " + addedWallet.getName(), e.getMessage());
                        }
                    }
                }
                if(!addedWallets.isEmpty()) {
                    EventManager.get().post(new ChildWalletsAddedEvent(storage, wallet, addedWallets));
                }
            });
            paymentCodesService.setOnFailed(failedEvent -> {
                log.error("Could not determine payment codes for wallet " + wallet.getFullName(), failedEvent.getSource().getException());
            });
            paymentCodesService.start();
        }
    }

    private void refreshHistorySP(Wallet previousWallet, Integer blockHeight) {
        SilentPaymentScanAddress scanAddress = wallet.getSilentPaymentScanAddress();
        //Self-heal: connection-change wipes spScanCaches without resetting per-form flags; reconcile here.
        if(spSubscriptionHeld && !ElectrumServer.hasSilentPaymentsCache(scanAddress)) {
            spSubscriptionHeld = false;
        }

        if(spScanInProgress) {
            //Single-flight: defer until the in-flight scan settles; firePendingRefreshIfRequested re-triggers.
            spPendingRefresh = true;
            return;
        }

        boolean shouldHold = !spSubscriptionHeld;

        ElectrumServer.SilentPaymentScanService scanService = new ElectrumServer.SilentPaymentScanService(wallet, shouldHold, wallet.getNeededScanStart());
        scanService.setOnSucceeded(workerStateEvent -> {
            spScanInProgress = false;
            if(closed) {
                return;
            }

            spSubscriptionHeld = true;
            if(scanService.getValue()) {
                EventManager.get().post(new WalletHistoryFinishedEvent(wallet));
                updateWallets(blockHeight, previousWallet);
                warnIfIncompleteTransactions();
            } else {
                //The payments a scan finds are added to the wallet before their history is fetched, and must be saved even where that fetch is not made
                updateWallets(null, previousWallet);
            }
            firePendingRefreshIfRequested();
        });
        scanService.setOnFailed(workerStateEvent -> {
            spScanInProgress = false;
            //Closing releases the subscription, which cancels the scan: that is not a history failure to report
            if(closed) {
                return;
            }

            if(scanService.isReleasedHold()) {
                spSubscriptionHeld = false;
            }
            handleHistoryFailed(previousWallet, workerStateEvent.getSource().getException());
            firePendingRefreshIfRequested();
        });

        EventManager.get().post(new WalletHistoryStartedEvent(wallet, null));
        spScanInProgress = true;
        scanService.start();
    }

    /**
     * Warns that a transaction is still left out of the transactions once the full history has loaded. Until then the rest of its history may
     * be yet to arrive, but afterwards it is added again only if a later change to the history completes it, and until then the balance shown in
     * the transactions differs from that of the UTXOs.
     * The check is queued after the history change events posted in updating the wallet, so that the transactions include the history just loaded.
     */
    private void warnIfIncompleteTransactions() {
        Platform.runLater(this::fullHistoryLoaded);
    }

    void fullHistoryLoaded() {
        historyLoaded = true;
        if(!closed && walletTransactionsEntry != null && walletTransactionsEntry.hasIncompleteTransactions()) {
            warnOfIncompleteTransactions();
        }
    }

    private void warnOfIncompleteTransactions() {
        log.warn("Transaction history for " + wallet.getFullName() + " is incomplete after loading");
        String refresh = Interface.get() == Interface.TERMINAL ? "Refresh in Transactions" : "View > Refresh Wallet";
        String status = "Transaction history for " + wallet.getFullDisplayName() + " is incomplete, reload it with " + refresh;
        Platform.runLater(() -> EventManager.get().post(new StatusEvent(status, 120)));
    }

    private void firePendingRefreshIfRequested() {
        if(spPendingRefresh) {
            spPendingRefresh = false;
            Platform.runLater(() -> refreshHistory(AppServices.getCurrentBlockHeight()));
        }
    }

    void handleHistoryFailed(Wallet previousWallet, Throwable exception) {
        if(exception instanceof AllHistoryChangedException) {
            if(getWallet().isMasterWallet() && getWallet().getKeystores().stream().anyMatch(Keystore::needsPassphrase)) {
                Optional<ButtonType> optType = AppServices.showWarningDialog("Reopen " + getWallet().getMasterName() + "?",
                    "It appears that the history of this wallet has changed, which may be caused by an incorrect passphrase. " +
                            "Note that any typos when entering the passphrase will create an entirely different wallet, with a correspondingly different history.\n\n" +
                            "You can proceed with a full refresh of this wallet, or you can reopen it to enter the passphrase again.",
                        new ButtonType("Refresh Wallet", ButtonBar.ButtonData.CANCEL_CLOSE),
                        new ButtonType("Reopen Wallet", ButtonBar.ButtonData.OK_DONE));

                if(optType.isPresent() && optType.get().getButtonData() == ButtonBar.ButtonData.OK_DONE) {
                    EventManager.get().post(new RequestWalletOpenEvent(AppServices.get().getWindowForWallet(getWalletId()), getStorage().getWalletFile()));
                    return;
                }
            }

            try {
                storage.backupWallet();
            } catch(IOException e) {
                log.error("Error backing up wallet", e);
            }

            wallet.clearHistory();
            AppServices.clearTransactionHistoryCache(wallet);
            spSubscriptionHeld = false;
            EventManager.get().post(new WalletHistoryClearedEvent(wallet, previousWallet, getWalletId()));
        } else {
            if(AppServices.isConnected()) {
                log.error("Error retrieving wallet history", exception);
            } else {
                log.debug("Disconnected while retrieving wallet history", exception);
            }

            EventManager.get().post(new WalletHistoryFailedEvent(wallet, exception));

            //A refresh can change the wallet before failing, as a silent payments scan does in adding the payments it finds before fetching their history.
            //The next refresh copies a wallet already holding those changes and would not report them, so they are saved here, without advancing the block height
            updateWallets(null, previousWallet);
        }
    }

    private void updateWallets(Integer blockHeight, Wallet previousWallet) {
        List<WalletNode> nestedHistoryChangedNodes = new ArrayList<>();
        for(Wallet childWallet : new ArrayList<>(wallet.getChildWallets())) {
            if(childWallet.isNested()) {
                Wallet previousChildWallet = previousWallet.getChildWallet(childWallet.getName());
                if(previousChildWallet != null) {
                    nestedHistoryChangedNodes.addAll(updateWallet(blockHeight, childWallet, previousChildWallet, Collections.emptyList()));
                }
            }
        }

        updateWallet(blockHeight, wallet, previousWallet, nestedHistoryChangedNodes);
    }

    private List<WalletNode> updateWallet(Integer blockHeight, Wallet currentWallet, Wallet previousWallet, List<WalletNode> nestedHistoryChangedNodes) {
        OptionalInt min = currentWallet.getTransactions().values().stream().filter(blockTx -> blockTx.getHeight() > 0).mapToInt(BlockTransaction::getHeight).min();
        if(min.isPresent() && (currentWallet.getBirthHeight() == null || min.getAsInt() < currentWallet.getBirthHeight())) {
            currentWallet.setBirthHeight(min.getAsInt());
        }

        //The stored block height is where a silent payments wallet begins its next scan, so it can only follow the chain once a scan has covered it.
        //The subscription goes with the connection it was made on, and the blocks since are covered only once the next connection has scanned them
        boolean silentPayments = wallet.getPolicyType() == PolicyType.SINGLE_SP;
        boolean scanned = !silentPayments || (spSubscriptionHeld && !spScanInProgress && ElectrumServer.hasSilentPaymentsCache(wallet.getSilentPaymentScanAddress()));
        Integer changedBlockHeight = null;
        if(scanned && blockHeight != null) {
            int storableBlockHeight = silentPayments ? ElectrumServer.getStorableBlockHeight(blockHeight, currentWallet.getStoredBlockHeight()) : blockHeight;
            //Confirmations are counted to the current block height, so a change in it is notified even where the stored height does not follow
            if(blockHeightHeldBack || !blockHeight.equals(previousWallet.getStoredBlockHeight())) {
                changedBlockHeight = storableBlockHeight;
            }
            blockHeightHeldBack = storableBlockHeight != blockHeight;
            currentWallet.setStoredBlockHeight(storableBlockHeight);
        }

        //The fiat rate at the time a transaction was made is the current rate when it is first seen, which the exchange source is not asked for later
        CurrencyRate currentRate = AppServices.getFiatCurrencyExchangeRate();
        Map<FiatRate.Key, FiatRate> changedRates = new HashMap<>(FiatValues.recordRates(currentWallet, previousWallet, currentRate, FiatValues.getCurrency(), Instant.now()));

        //An unconfirmed transaction the wallet held, and no longer does once none of its outputs refer to it, is not kept in storage either
        Set<Sha256Hash> removedTxids = previousWallet.getTransactions().entrySet().stream()
                .filter(entry -> entry.getValue().getHeight() <= 0 && !currentWallet.getTransactions().containsKey(entry.getKey()))
                .map(Map.Entry::getKey).collect(Collectors.toSet());
        if(!removedTxids.isEmpty()) {
            changedRates.putAll(FiatValues.removeRecordedRates(currentWallet, removedTxids));
            Platform.runLater(() -> EventManager.get().post(new WalletTransactionsRemovedEvent(currentWallet, removedTxids)));
        }

        if(!changedRates.isEmpty()) {
            Platform.runLater(() -> EventManager.get().post(new WalletFiatRatesChangedEvent(currentWallet, changedRates)));
        }

        return notifyIfChanged(changedBlockHeight, currentWallet, previousWallet, nestedHistoryChangedNodes);
    }

    private List<WalletNode> notifyIfChanged(Integer changedBlockHeight, Wallet currentWallet, Wallet previousWallet, List<WalletNode> nestedHistoryChangedNodes) {
        List<WalletNode> historyChangedNodes = new ArrayList<>();
        historyChangedNodes.addAll(getHistoryChangedNodes(previousWallet.getNode(KeyPurpose.RECEIVE).getChildren(), currentWallet.getNode(KeyPurpose.RECEIVE).getChildren()));
        historyChangedNodes.addAll(getHistoryChangedNodes(previousWallet.getNode(KeyPurpose.CHANGE).getChildren(), currentWallet.getNode(KeyPurpose.CHANGE).getChildren()));
        addReprovenNodes(currentWallet, previousWallet, historyChangedNodes);

        boolean changed = false;
        if(!historyChangedNodes.isEmpty() || !nestedHistoryChangedNodes.isEmpty()) {
            Platform.runLater(() -> EventManager.get().post(new WalletHistoryChangedEvent(currentWallet, storage, historyChangedNodes, nestedHistoryChangedNodes)));
            if(!historyChangedNodes.isEmpty()) {
                changed = true;
            }
        }

        if(changedBlockHeight != null) {
            Platform.runLater(() -> EventManager.get().post(new WalletBlockHeightChangedEvent(currentWallet, changedBlockHeight)));
            changed = true;
        }

        if(changed) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(currentWallet)));
        }

        return historyChangedNodes;
    }

    /**
     * Adds the nodes holding a transaction proven against a different block at the height it was already held at. A block replaced by another
     * containing the same transaction changes neither its height nor any output, so the comparison above cannot see it, yet its block hash and its
     * date - that block's timestamp - are both stale until the nodes holding it are written again.
     * <p>
     * The height being unchanged is required, not merely typical: a block hash follows the height, so it changes on every ordinary confirmation,
     * demotion and unfetchable transaction too, and in each of those the node already has an output at a new height and has been reported.
     */
    static void addReprovenNodes(Wallet currentWallet, Wallet previousWallet, List<WalletNode> historyChangedNodes) {
        Set<Sha256Hash> reproven = new HashSet<>();
        for(Map.Entry<Sha256Hash, BlockTransaction> entry : currentWallet.getTransactions().entrySet()) {
            BlockTransaction previousTransaction = previousWallet.getTransactions().get(entry.getKey());
            if(previousTransaction != null && previousTransaction.getHeight() == entry.getValue().getHeight()
                    && !Objects.equals(previousTransaction.getBlockHash(), entry.getValue().getBlockHash())) {
                reproven.add(entry.getKey());
            }
        }

        if(!reproven.isEmpty()) {
            Set<WalletNode> reportedNodes = new HashSet<>(historyChangedNodes);
            for(Map.Entry<WalletNode, Set<BlockTransactionHashIndex>> entry : currentWallet.getWalletNodes().entrySet()) {
                if(!reportedNodes.contains(entry.getKey()) && entry.getValue().stream()
                        .anyMatch(txo -> reproven.contains(txo.getHash()) || (txo.isSpent() && reproven.contains(txo.getSpentBy().getHash())))) {
                    historyChangedNodes.add(entry.getKey());
                }
            }
        }
    }

    private List<WalletNode> getHistoryChangedNodes(Set<WalletNode> previousNodes, Set<WalletNode> currentNodes) {
        Map<String, WalletNode> previousNodeMap = new HashMap<>(previousNodes.size());
        previousNodes.forEach(walletNode -> previousNodeMap.put(walletNode.getDerivationPath(), walletNode));

        List<WalletNode> changedNodes = new ArrayList<>();
        for(WalletNode currentNode : currentNodes) {
            WalletNode previousNode = previousNodeMap.get(currentNode.getDerivationPath());
            if(previousNode != null) {
                if(!currentNode.getTransactionOutputs().equals(previousNode.getTransactionOutputs())) {
                    changedNodes.add(currentNode);
                }
            } else {
                changedNodes.add(currentNode);
            }
        }

        return changedNodes;
    }

    public void addWalletTransactionNodes(Set<WalletNode> transactionNodes) {
        walletTransactionNodes.add(transactionNodes);
    }

    private Set<WalletNode> getWalletTransactionNodes(Set<WalletNode> walletNodes) {
        if(walletNodes == null) {
            return null;
        }

        Set<WalletNode> allNodes = new LinkedHashSet<>(walletNodes);
        for(WalletNode walletNode : walletNodes) {
            for(Set<WalletNode> nodes : walletTransactionNodes) {
                if(nodes.contains(walletNode)) {
                    allNodes.addAll(nodes);
                }
            }
        }

        Set<WalletNode> nodes = allNodes.isEmpty() ? walletNodes : allNodes;
        if(nodes.stream().anyMatch(node -> node.getDerivation().size() == 1)) {
            return nodes.stream().filter(node -> node.getDerivation().size() > 1).collect(Collectors.toSet());
        }

        return nodes;
    }

    public boolean refreshNotificationNode(Set<WalletNode> walletNodes) {
        if(walletNodes == null) {
            return true;
        }

        return walletNodes.stream().anyMatch(node -> node.getDerivation().size() == 1);
    }

    public WalletTransaction getCreatedWalletTransaction() {
        return createdWalletTransactionProperty.get();
    }

    public void setCreatedWalletTransaction(WalletTransaction createdWalletTransaction) {
        this.createdWalletTransactionProperty.set(createdWalletTransaction);
    }

    public NodeEntry getNodeEntry(KeyPurpose keyPurpose) {
        NodeEntry purposeEntry;
        Optional<NodeEntry> optionalPurposeEntry = accountEntries.stream().filter(entry -> entry.getNode().getKeyPurpose().equals(keyPurpose)).findFirst();
        if(optionalPurposeEntry.isPresent()) {
            purposeEntry = optionalPurposeEntry.get();
        } else {
            WalletNode purposeNode = getWallet().getNode(keyPurpose);
            purposeEntry = new NodeEntry(getWallet(), purposeNode);
            accountEntries.add(purposeEntry);
        }

        return purposeEntry;
    }

    public NodeEntry getFreshNodeEntry(KeyPurpose keyPurpose, NodeEntry currentEntry) {
        NodeEntry freshEntry = getUnusedNodeEntry(keyPurpose, currentEntry);
        //A label marks an address already given out to a payer, even though nothing has been received to it yet
        while(freshEntry.getLabel() != null && !freshEntry.getLabel().isEmpty()) {
            freshEntry = getUnusedNodeEntry(keyPurpose, freshEntry);
        }

        return freshEntry;
    }

    private NodeEntry getUnusedNodeEntry(KeyPurpose keyPurpose, NodeEntry currentEntry) {
        NodeEntry rootEntry = getNodeEntry(keyPurpose);
        WalletNode freshNode = getWallet().getFreshNode(keyPurpose, currentEntry == null ? null : currentEntry.getNode());

        for(Entry childEntry : rootEntry.getChildren()) {
            NodeEntry nodeEntry = (NodeEntry)childEntry;
            if(nodeEntry.getNode().equals(freshNode)) {
                return nodeEntry;
            }
        }

        NodeEntry freshEntry = new NodeEntry(getWallet(), freshNode);
        rootEntry.getChildren().add(freshEntry);
        return freshEntry;
    }

    public void ensureSufficientGapLimit(NodeEntry nodeEntry) {
        WalletNode node = nodeEntry.getNode();
        Integer highestIndex = wallet.getNode(node.getKeyPurpose()).getHighestUsedIndex();
        int highestUsedIndex = highestIndex == null ? -1 : highestIndex;
        int existingGapLimit = wallet.getGapLimit();
        if(node.getIndex() > highestUsedIndex + existingGapLimit) {
            wallet.setGapLimit(Math.max(wallet.getGapLimit(), node.getIndex() - highestUsedIndex));
            EventManager.get().post(new WalletGapLimitChangedEvent(getWalletId(), wallet, existingGapLimit));
        }
    }

    public WalletTransactionsEntry getWalletTransactionsEntry() {
        if(walletTransactionsEntry == null) {
            walletTransactionsEntry = new WalletTransactionsEntry(wallet);
            walletTransactionsEntry.registerForConfirmations();
            //The terminal builds the transactions when they are first viewed, which can follow the full history having loaded and been checked without them
            if(historyLoaded && walletTransactionsEntry.hasIncompleteTransactions()) {
                warnOfIncompleteTransactions();
            }
        }

        return walletTransactionsEntry;
    }

    public WalletUtxosEntry getWalletUtxosEntry() {
        if(walletUtxosEntry == null) {
            walletUtxosEntry = new WalletUtxosEntry(wallet);
        }

        return walletUtxosEntry;
    }

    public boolean isLocked() {
        return lockedProperty.get();
    }

    public BooleanProperty lockedProperty() {
        return lockedProperty;
    }

    public void setLocked(boolean locked) {
        this.lockedProperty.set(locked);
    }

    public List<NodeEntry> getAccountEntries() {
        return accountEntries;
    }

    void disposeRefreshNodes() {
        refreshNodesDisposable.dispose();
    }

    @Subscribe
    public void silentPaymentsScanProgress(SilentPaymentsScanProgressEvent event) {
        if(wallet.getPolicyType() != PolicyType.SINGLE_SP || !wallet.isValid() || !event.getSpAddress().equals(wallet.getSilentPaymentScanAddress().getAddress())) {
            return;
        }

        if(spScanInProgress && event.getProgress() < 1.0) {
            EventManager.get().post(new WalletHistoryStatusEvent(wallet, true, "Scanning silent payments... (" + Math.round(event.getProgress() * 100) + "%)"));
        }
    }

    @Subscribe
    public void silentPaymentsHistoryUpdated(SilentPaymentsHistoryUpdatedEvent event) {
        if(wallet.getPolicyType() != PolicyType.SINGLE_SP || !wallet.isValid() || !event.getSpAddress().equals(wallet.getSilentPaymentScanAddress().getAddress())) {
            return;
        }

        if(spScanInProgress) {
            spPendingRefresh = true;
        } else {
            refreshHistory(AppServices.getCurrentBlockHeight());
        }
    }

    @Subscribe
    public void walletDataChanged(WalletDataChangedEvent event) {
        if(event.getWallet().equals(wallet)) {
            backgroundUpdate();
        }
    }

    @Subscribe
    public void walletHistoryCleared(WalletHistoryClearedEvent event) {
        if(event.getWalletId().equals(getWalletId())) {
            //Replacing the WalletForm's wallet here is only possible because we immediately clear all derived structures and do a full wallet refresh
            wallet = event.getWallet();

            //Entries bound to the replaced wallet would otherwise match neither a block height event nor a tab close for the new one
            if(walletTransactionsEntry != null) {
                walletTransactionsEntry.unregisterForConfirmations();
            }
            walletTransactionsEntry = null;
            walletUtxosEntry = null;
            accountEntries.clear();
            historyLoaded = false;
            EventManager.get().post(new WalletNodesChangedEvent(wallet));

            //Clear the cache - we will need to fetch everything again
            AppServices.clearTransactionHistoryCache(wallet);
            spSubscriptionHeld = false;
            refreshHistory(AppServices.getCurrentBlockHeight());
        }
    }

    @Subscribe
    public void keystoreLabelsChanged(KeystoreLabelsChangedEvent event) {
        if(event.getWalletId().equals(getWalletId())) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletWatchLastChanged(WalletWatchLastChangedEvent event) {
        if(event.getWalletId().equals(getWalletId())) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void keystoreEncryptionChanged(KeystoreEncryptionChangedEvent event) {
        if(event.getWalletId().equals(getWalletId())) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletPasswordChanged(WalletPasswordChangedEvent event) {
        if(event.getWalletId().equals(getWalletId())) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void newBlock(NewBlockEvent event) {
        //Check if wallet is valid to avoid saving wallets in initial setup
        if(wallet.isValid()) {
            updateWallet(event.getHeight(), wallet, wallet.copy(), Collections.emptyList());
        }
    }

    @Subscribe
    public void blockHeadersSynced(BlockHeadersSyncedEvent event) {
        //A scan can finish, or a block arrive, before the headers have been verified to the height reached
        if(blockHeightHeldBack && wallet.isValid()) {
            updateWallet(AppServices.getCurrentBlockHeight(), wallet, wallet.copy(), Collections.emptyList());
        }
    }

    @Subscribe
    public void connected(ConnectionEvent event) {
        refreshHistory(event.getBlockHeight());
    }

    @Subscribe
    public void chainReorg(ChainReorgEvent event) {
        if(wallet.isValid() && !wallet.isNested()) {
            //Posted on the syncing thread, and invalidating must precede the refresh: a transaction re-included at the same height leaves the server
            //reporting an unchanged status, and the node would not otherwise be revisited. A wallet holding nothing above the fork is left alone,
            //since anything new to it still arrives on its script hash subscriptions
            Platform.runLater(() -> {
                if(ElectrumServer.invalidateScriptHashesForReorg(wallet, event.getForkHeight())) {
                    refreshHistory(AppServices.getCurrentBlockHeight());
                }
            });
        }
    }

    @Subscribe
    public void requestWalletRefresh(RequestWalletRefreshEvent event) {
        if(wallet.isValid() && !wallet.isNested() && wallet.equals(event.getWallet().resolveMasterWallet())) {
            Platform.runLater(() -> refreshHistory(AppServices.getCurrentBlockHeight()));
        }
    }

    @Subscribe
    public void walletNodeHistoryChanged(WalletNodeHistoryChangedEvent event) {
        if(wallet.isValid() && !wallet.isNested()) {
            if(transactionMempoolService != null) {
                transactionMempoolService.cancel();
            }

            WalletNode walletNode = event.getWalletNode(wallet);
            if(walletNode != null) {
                log.debug(wallet.getFullName() + " history event for node " + walletNode + " (" + event.getScriptHash() + ")");
                refreshNodesSubject.onNext(walletNode);
            }
        }
    }

    @Subscribe
    public void walletHistoryChanged(WalletHistoryChangedEvent event) {
        if(event.getWalletId().equals(getWalletId())) {
            for(WalletNode changedNode : event.getHistoryChangedNodes()) {
                if(changedNode.getLabel() != null && !changedNode.getLabel().isEmpty()) {
                    List<Entry> changedLabelEntries = new ArrayList<>();
                    for(BlockTransactionHashIndex receivedRef : changedNode.getTransactionOutputs()) {
                        BlockTransaction blockTransaction = wallet.getTransactions().get(receivedRef.getHash());
                        if(blockTransaction != null && (blockTransaction.getLabel() == null || blockTransaction.getLabel().isEmpty())) {
                            blockTransaction.setLabel(changedNode.getLabel());
                            changedLabelEntries.add(new TransactionEntry(event.getWallet(), blockTransaction, Collections.emptyMap(), Collections.emptyMap()));
                        }

                        if((receivedRef.getLabel() == null || receivedRef.getLabel().isEmpty()) && wallet.getStandardAccountType() != StandardAccount.WHIRLPOOL_PREMIX) {
                            receivedRef.setLabel(changedNode.getLabel() + (changedNode.getKeyPurpose() == KeyPurpose.CHANGE ? (changedNode.getWallet().isBip47() ? " (sent)" : " (change)") : " (received)"));
                            changedLabelEntries.add(new HashIndexEntry(event.getWallet(), receivedRef, HashIndexEntry.Type.OUTPUT, changedNode.getKeyPurpose()));
                        }
                    }

                    if(!changedLabelEntries.isEmpty()) {
                        Platform.runLater(() -> EventManager.get().post(new WalletEntryLabelsChangedEvent(event.getWallet(), changedLabelEntries)));
                    }
                }
            }
        }
    }

    @Subscribe
    public void walletLabelsChanged(WalletEntryLabelsChangedEvent event) {
        if(event.toThisOrNested(wallet)) {
            Map<Entry, Entry> labelChangedEntries = new LinkedHashMap<>();
            Map<Sha256Hash, Entry> transactionEntries = new LinkedHashMap<>();
            Collection<Entry> entries = event.propagate() ? event.getEntries() : Collections.emptyList();
            for(Entry entry : entries) {
                if(entry.getLabel() != null && !entry.getLabel().isEmpty()) {
                    if(entry instanceof TransactionEntry transactionEntry) {
                        transactionEntries.put(transactionEntry.getBlockTransaction().getHash(), entry);
                    }
                    if(entry instanceof NodeEntry nodeEntry) {
                        for(BlockTransactionHashIndex receivedRef : nodeEntry.getNode().getTransactionOutputs()) {
                            BlockTransaction blockTransaction = event.getWallet().getTransactions().get(receivedRef.getHash());
                            if(blockTransaction != null && (blockTransaction.getLabel() == null || blockTransaction.getLabel().isEmpty())) {
                                blockTransaction.setLabel(entry.getLabel());
                                labelChangedEntries.put(new TransactionEntry(event.getWallet(), blockTransaction, Collections.emptyMap(), Collections.emptyMap()), entry);
                            }
                        }
                    }
                    if(entry instanceof HashIndexEntry hashIndexEntry) {
                        BlockTransaction blockTransaction = hashIndexEntry.getBlockTransaction();
                        //Avoid recursive changes from hashIndexEntries
                        if(blockTransaction != null && (blockTransaction.getLabel() == null || blockTransaction.getLabel().isEmpty()) && event.getSource(entry) == null) {
                            blockTransaction.setLabel(entry.getLabel());
                            labelChangedEntries.put(new TransactionEntry(event.getWallet(), blockTransaction, Collections.emptyMap(), Collections.emptyMap()), entry);
                        }
                    }
                } else if(entry instanceof TransactionEntry transactionEntry && event.getPreviousLabel(entry) != null) {
                    transactionEntries.put(transactionEntry.getBlockTransaction().getHash(), entry);
                }
            }

            if(!transactionEntries.isEmpty()) {
                passOnTransactionLabels(wallet, event, transactionEntries, labelChangedEntries);
            }

            if(!labelChangedEntries.isEmpty()) {
                Platform.runLater(() -> EventManager.get().post(new WalletEntryLabelsChangedEvent(wallet, labelChangedEntries)));
            } else {
                Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
            }
        }
    }

    /**
     * Passes the label of each changed transaction on to the wallet's inputs and outputs in it and to their addresses. A label is only replaced where it
     * is empty or was passed on from the label the transaction held before, so the label each output took from its own address is kept, as is a label
     * set by the user. Clearing the transaction label clears the input and output labels passed on from it, so that they take the next label it is given,
     * and keeps the labels of addresses, which may have been entered for them.
     */
    static void passOnTransactionLabels(Wallet wallet, WalletEntryLabelsChangedEvent event, Map<Sha256Hash, Entry> transactionEntries, Map<Entry, Entry> labelChangedEntries) {
        for(KeyPurpose keyPurpose : KeyPurpose.DEFAULT_PURPOSES) {
            for(WalletNode childNode : wallet.getNode(keyPurpose).getChildren()) {
                for(BlockTransactionHashIndex receivedRef : childNode.getTransactionOutputs()) {
                    Entry entry = transactionEntries.get(receivedRef.getHash());
                    if(entry != null) {
                        boolean cleared = entry.getLabel() == null || entry.getLabel().isEmpty();
                        String prevRefLabel = "";
                        if(isReplaced(receivedRef.getLabel(), event.getPreviousLabel(entry), cleared, " (sent)", " (change)", " (received)")
                                && wallet.getStandardAccountType() != StandardAccount.WHIRLPOOL_PREMIX) {
                            prevRefLabel = receivedRef.getLabel() == null ? "" : receivedRef.getLabel();
                            receivedRef.setLabel(cleared ? null : entry.getLabel() + (keyPurpose == KeyPurpose.CHANGE ? (event.getWallet().isBip47() ? " (sent)" : " (change)") : " (received)"));
                            labelChangedEntries.put(new HashIndexEntry(event.getWallet(), receivedRef, HashIndexEntry.Type.OUTPUT, keyPurpose), entry);
                        }
                        if(!cleared && (childNode.getLabel() == null || childNode.getLabel().isEmpty()
                                || prevRefLabel.equals(childNode.getLabel() + " (sent)") || prevRefLabel.equals(childNode.getLabel() + " (change)") || prevRefLabel.equals(childNode.getLabel() + " (received)"))) {
                            childNode.setLabel(entry.getLabel());
                            labelChangedEntries.put(new NodeEntry(event.getWallet(), childNode, false), entry);
                        }
                    }
                    Entry spendingEntry = receivedRef.isSpent() ? transactionEntries.get(receivedRef.getSpentBy().getHash()) : null;
                    boolean spendingCleared = spendingEntry != null && (spendingEntry.getLabel() == null || spendingEntry.getLabel().isEmpty());
                    if(spendingEntry != null && isReplaced(receivedRef.getSpentBy().getLabel(), event.getPreviousLabel(spendingEntry), spendingCleared, " (input)")) {
                        receivedRef.getSpentBy().setLabel(spendingCleared ? null : spendingEntry.getLabel() + " (input)");
                        labelChangedEntries.put(new HashIndexEntry(event.getWallet(), receivedRef.getSpentBy(), HashIndexEntry.Type.INPUT, keyPurpose), spendingEntry);
                    }
                }
            }
        }
    }

    private static boolean isReplaced(String label, String previousTransactionLabel, boolean cleared, String... suffixes) {
        if(label == null || label.isEmpty()) {
            return !cleared;
        }

        return previousTransactionLabel != null && Arrays.stream(suffixes).anyMatch(suffix -> label.equals(previousTransactionLabel + suffix));
    }

    @Subscribe
    public void walletDeleted(WalletDeletedEvent event) {
        if(event.getWallet() == wallet && !wallet.isMasterWallet()) {
            wallet.getMasterWallet().getChildWallets().remove(wallet);
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletUtxoStatusChanged(WalletUtxoStatusChangedEvent event) {
        if(event.fromThisOrNested(wallet)) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletConfigChanged(WalletConfigChangedEvent event) {
        if(event.getWallet() == wallet) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletTableChanged(WalletTableChangedEvent event) {
        if(event.getWallet() == wallet && event.getTableType() != null) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletLabelChanged(WalletLabelChangedEvent event) {
        if(event.getWallet() == wallet) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));

            if(walletTransactionsEntry != null) {
                walletTransactionsEntry.labelProperty().set(event.getWallet().getDisplayName());
            }
        }
    }

    @Subscribe
    public void walletGapLimitChanged(WalletGapLimitChangedEvent event) {
        if(event.getWallet() == wallet) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));

            Set<WalletNode> newNodes = new LinkedHashSet<>();
            for(KeyPurpose keyPurpose : KeyPurpose.DEFAULT_PURPOSES) {
                Optional<WalletNode> optPurposeNode = wallet.getPurposeNodes().stream().filter(node -> node.getKeyPurpose() == keyPurpose).findFirst();
                if(optPurposeNode.isPresent()) {
                    WalletNode purposeNode = optPurposeNode.get();
                    purposeNode.fillToIndex(wallet, wallet.getLookAheadIndex(purposeNode));
                    int previousLookAheadIndex = event.getPreviousLookAheadIndex(purposeNode);
                    newNodes.addAll(purposeNode.getChildren().stream().filter(node -> node.getIndex() > previousLookAheadIndex).collect(Collectors.toList()));
                }
            }

            if(!newNodes.isEmpty()) {
                Platform.runLater(() -> refreshHistory(AppServices.getCurrentBlockHeight(), newNodes));
            }
        }
    }

    @Subscribe
    public void keystoreDeviceRegistrationsChanged(KeystoreDeviceRegistrationsChangedEvent event) {
        if(event.getWallet() == wallet) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletSilentPaymentAddressesChanged(WalletSilentPaymentAddressesChangedEvent event) {
        if(event.getWallet() == wallet) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletExternalOutputLabelsChanged(WalletExternalOutputLabelsChangedEvent event) {
        if(event.getWallet() == wallet) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletFiatRatesChanged(WalletFiatRatesChangedEvent event) {
        if(event.getWallet() == wallet) {
            Platform.runLater(() -> EventManager.get().post(new WalletDataChangedEvent(wallet)));
        }
    }

    @Subscribe
    public void walletTabsClosed(WalletTabsClosedEvent event) {
        for(WalletTabData tabData : event.getClosedWalletTabData()) {
            if(tabData.getWalletForm() == this) {
                closed = true;
                EventManager.get().unregister(this);
                disposeRefreshNodes();
                if(walletTransactionsEntry != null) {
                    walletTransactionsEntry.unregisterForConfirmations();
                }
                for(WalletForm nestedWalletForm : nestedWalletForms) {
                    nestedWalletForm.closed = true;
                    EventManager.get().unregister(nestedWalletForm);
                    nestedWalletForm.disposeRefreshNodes();
                    if(nestedWalletForm.walletTransactionsEntry != null) {
                        nestedWalletForm.walletTransactionsEntry.unregisterForConfirmations();
                    }
                }
                if(wallet.isValid()) {
                    AppServices.clearTransactionHistoryCache(wallet);
                    spSubscriptionHeld = false;
                }
                if(wallet.isMasterWallet()) {
                    storage.close();
                }
            }
        }
    }

    @Subscribe
    public void hideEmptyUsedAddressesStatusChanged(HideEmptyUsedAddressesStatusEvent event) {
        accountEntries.clear();
        EventManager.get().post(new WalletAddressesStatusEvent(wallet));
    }

    @Subscribe
    public void childWalletsAdded(ChildWalletsAddedEvent event) {
        if(event.getWallet() == wallet) {
            List<Wallet> nestedWallets = event.getChildWallets().stream().filter(Wallet::isNested).collect(Collectors.toList());
            if(!nestedWallets.isEmpty()) {
                Platform.runLater(() -> refreshHistory(AppServices.getCurrentBlockHeight(), nestedWallets, null));
            }
        }
    }

    @Subscribe
    public void payNymImageLoaded(PayNymImageLoadedEvent event) {
        if(wallet.isMasterWallet() && wallet.hasPaymentCode() && event.getPaymentCode().equals(wallet.getPaymentCode())) {
            WalletConfig walletConfig = wallet.getMasterWalletConfig();
            if(!walletConfig.isUserIcon()) {
                byte[] iconData = ImageUtils.resize(event.getImage(), WalletIcon.SAVE_WIDTH, WalletIcon.SAVE_HEIGHT);
                if(walletConfig.getIconData() == null || !Arrays.equals(walletConfig.getIconData(), iconData)) {
                    walletConfig.setIconData(iconData, false);
                    EventManager.get().post(new WalletConfigChangedEvent(wallet));
                }
            }
        }
    }
}
