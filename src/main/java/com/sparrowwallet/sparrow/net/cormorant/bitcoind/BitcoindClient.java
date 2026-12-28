package com.sparrowwallet.sparrow.net.cormorant.bitcoind;

import com.github.arteam.simplejsonrpc.client.JsonRpcClient;
import com.github.arteam.simplejsonrpc.client.builder.BatchRequestBuilder;
import com.github.arteam.simplejsonrpc.client.exception.JsonRpcBatchException;
import com.github.arteam.simplejsonrpc.client.exception.JsonRpcException;
import com.google.common.base.Suppliers;
import com.google.common.collect.Lists;
import com.google.common.collect.Sets;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.OutputDescriptor;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.wallet.BlockTransactionHash;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.CormorantImportStatusEvent;
import com.sparrowwallet.sparrow.event.CormorantPruneStatusEvent;
import com.sparrowwallet.sparrow.event.CormorantScanStatusEvent;
import com.sparrowwallet.sparrow.event.CormorantSyncStatusEvent;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.net.Bwt;
import com.sparrowwallet.sparrow.net.ConfigurationException;
import com.sparrowwallet.sparrow.net.CoreAuthType;
import com.sparrowwallet.sparrow.net.ElectrumServerRpc;
import com.sparrowwallet.sparrow.net.cormorant.Cormorant;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.address.InvalidAddressException;
import com.sparrowwallet.sparrow.net.cormorant.electrum.ElectrumBlockHeader;
import com.sparrowwallet.sparrow.net.cormorant.electrum.ScriptHashStatus;
import com.sparrowwallet.sparrow.net.cormorant.index.Store;
import com.sparrowwallet.drongo.protocol.*;
import javafx.application.Platform;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public class BitcoindClient {
    private static final Logger log = LoggerFactory.getLogger(BitcoindClient.class);

    public static final String CORE_WALLET_NAME = "cormorant";
    private static final int DEFAULT_GAP_LIMIT = 1000;
    private static final int TRANSACTION_BATCH_SIZE = 100;
    private static final int JSON_RPC_2_BATCH_VERSION = 280000;
    private static final int POSTMIX_GAP_LIMIT = 4000;

    private static final long PRUNED_RESCAN_TIMEGAP_MILLIS = 7200*1000;

    //Error codes from https://github.com/bitcoin/bitcoin/blob/master/src/rpc/protocol.h
    public static final int RPC_INVALID_PARAMETER = -8;
    public static final int RPC_WALLET_NOT_FOUND = -18;

    public static final String WALLET_ALREADY_LOADING_MESSAGE = "Wallet already loading.";

    private final JsonRpcClient jsonRpcClient;
    private final Timer timer = new Timer(true);
    private final BitcoindTransport bitcoindTransport;
    private final Store store = new Store();

    //Package visible so tests can set the node version
    NetworkInfo networkInfo;
    private String lastBlock;
    private ElectrumBlockHeader tip;

    private final Map<String, Lock> descriptorLocks = Collections.synchronizedMap(new HashMap<>());
    private final Map<String, ScanDate> importedDescriptors = Collections.synchronizedMap(new HashMap<>());

    private final Map<String, Date> descriptorBirthDates = Collections.synchronizedMap(new HashMap<>());
    private final Map<String, Integer> descriptorUsedIndexes = new ConcurrentHashMap<>();

    private boolean initialized;
    private volatile boolean storeLoaded;
    private boolean stopped;

    private Exception lastPollException;

    private final boolean useWallets;
    //Package visible so tests can set it
    boolean pruned;
    private Integer pruneHeight;
    private volatile Date cachedPrunedDate;
    private boolean legacyWalletExists;

    private final Lock syncingLock = new ReentrantLock();
    private final Condition syncingCondition = syncingLock.newCondition();
    private boolean syncing;

    private final Lock scanningLock = new ReentrantLock();
    private final Set<String> scanningDescriptors = Collections.synchronizedSet(new HashSet<>());

    private final Lock initialImportLock = new ReentrantLock();
    private final Condition initialImportCondition = initialImportLock.newCondition();
    private boolean initialImportStarted;

    private final List<String> pruneWarnedDescriptors = new ArrayList<>();
    private final Set<String> importFailedDescriptors = Collections.synchronizedSet(new HashSet<>());

    private final Map<Sha256Hash, VsizeFeerate> mempoolEntries = new ConcurrentHashMap<>();
    private MempoolEntriesState mempoolEntriesState = MempoolEntriesState.UNINITIALIZED;
    private long timerTaskCount;

    public BitcoindClient(boolean useWallets) {
        Config config = Config.get();
        if((config.getCoreAuthType() == CoreAuthType.COOKIE || config.getCoreAuth() == null || config.getCoreAuth().length() < 2) && config.getCoreDataDir() != null) {
            bitcoindTransport = new BitcoindTransport(config.getCoreServer(), CORE_WALLET_NAME, config.getCoreDataDir());
        } else if(config.getCoreAuth() != null) {
            bitcoindTransport = new BitcoindTransport(config.getCoreServer(), CORE_WALLET_NAME, config.getCoreAuth());
        } else {
            throw new ConfigurationException("Bitcoin Core data folder or user and password is required");
        }

        this.jsonRpcClient = new JsonRpcClient(bitcoindTransport);
        this.useWallets = useWallets;
    }

    public void initialize() throws CormorantBitcoindException {
        networkInfo = getBitcoindService().getNetworkInfo();
        if(networkInfo.version() < 240000) {
            throw new CormorantBitcoindException("Bitcoin Core versions older than v24 are not supported");
        }

        BlockchainInfo blockchainInfo = getBitcoindService().getBlockchainInfo();
        pruned = blockchainInfo.pruned();
        pruneHeight = blockchainInfo.pruneheight();
        VerboseBlockHeader blockHeader = getBitcoindService().getBlockHeader(blockchainInfo.bestblockhash());
        tip = blockHeader.getBlockHeader();
        timer.schedule(new PollTask(), 5000, 5000);

        if(blockchainInfo.initialblockdownload() && networkInfo.networkactive()) {
            syncingLock.lock();
            try {
                syncing = true;
                syncingCondition.await();

                if(syncing) {
                    if(lastPollException instanceof RuntimeException runtimeException) {
                        throw runtimeException;
                    }
                    throw new RuntimeException("Error while waiting for sync to complete", lastPollException);
                }
            } catch(InterruptedException e) {
                throw new RuntimeException("Interrupted while waiting for sync to complete");
            } finally {
                syncingLock.unlock();
            }

            blockchainInfo = getBitcoindService().getBlockchainInfo();
            blockHeader = getBitcoindService().getBlockHeader(blockchainInfo.bestblockhash());
            tip = blockHeader.getBlockHeader();
        }

        List<String> loadedWallets;
        try {
            loadedWallets = getBitcoindService().listWallets();
            if(loadedWallets == null) {
                throw new BitcoinRPCException("Wallet support must be enabled in Bitcoin Core");
            }
            legacyWalletExists = loadedWallets.contains(Bwt.DEFAULT_CORE_WALLET);
        } catch(JsonRpcException e) {
            if(ElectrumServerRpc.isMethodNotFound(e)) {
                throw new BitcoinRPCException("Wallet support must be enabled in Bitcoin Core");
            } else {
                throw e;
            }
        }

        if(!loadedWallets.contains(CORE_WALLET_NAME)) {
            try {
                getBitcoindService().loadWallet(CORE_WALLET_NAME, true);
            } catch(JsonRpcException e) {
                if(e.getErrorMessage().getCode() == RPC_WALLET_NOT_FOUND) {
                    getBitcoindService().createWallet(CORE_WALLET_NAME, true, true, "", true, true, true, false);
                } else if(!WALLET_ALREADY_LOADING_MESSAGE.equals(e.getErrorMessage().getMessage())) {
                    throw e;
                }
            }
        }

        ListSinceBlock listSinceBlock = getListSinceBlock(null);
        updateStore(listSinceBlock);
        storeLoaded = true;
    }

    private ListSinceBlock getListSinceBlock(String blockHash) {
        try {
            return getBitcoindService().listSinceBlock(blockHash, 1, true, true, true);
        } catch(JsonRpcException e) {
            if(e.getErrorMessage() != null && e.getErrorMessage().getMessage() != null && e.getErrorMessage().getMessage().contains("is not loaded")) {
                getBitcoindService().loadWallet(CORE_WALLET_NAME, true);
                return getBitcoindService().listSinceBlock(blockHash, 1, true, true, true);
            }

            throw e;
        }
    }

    public void importWallets(Collection<Wallet> wallets) throws ImportFailedException {
        Set<String> seenDescriptors = Set.copyOf(descriptorBirthDates.keySet());
        Map<String, ScanDate> descriptors = getWalletDescriptors(wallets);
        try {
            importDescriptors(descriptors);
        } catch(ScanDateBeforePruneException e) {
            postPruneWarning(wallets, List.of(e.getDescriptor()), e.getPrunedDate());
            throw new ImportFailedException("Wallet birthday earlier than prune date");
        }

        Date prunedDate = getCachedPrunedDate();
        if(prunedDate != null) {
            postPruneWarning(wallets, getPartlyScannedDescriptors(descriptors, seenDescriptors), prunedDate);
        }
    }

    private synchronized void postPruneWarning(Collection<Wallet> wallets, List<String> descriptors, Date prunedDate) {
        List<String> warningDescriptors = descriptors.stream().filter(descriptor -> !pruneWarnedDescriptors.contains(descriptor)).toList();
        if(warningDescriptors.isEmpty()) {
            return;
        }

        Optional<Wallet> optPrePruneWallet = wallets.stream()
                .filter(wallet -> wallet.getBirthDate() != null && wallet.getBirthDate().before(prunedDate) && wallet.isValid()
                        && warningDescriptors.contains(OutputDescriptor.getOutputDescriptor(wallet, KeyPurpose.RECEIVE).toString(false, true)))
                .min(Comparator.comparingLong(wallet -> wallet.getBirthDate().getTime()));
        if(optPrePruneWallet.isPresent()) {
            pruneWarnedDescriptors.addAll(warningDescriptors);
            if(!legacyWalletExists) {
                legacyWalletExists = checkLegacyWalletExists();
            }
            Wallet wallet = optPrePruneWallet.get();
            Platform.runLater(() -> EventManager.get().post(new CormorantPruneStatusEvent("Error: Wallet birthday earlier than Bitcoin Core prune date", wallet, wallet.getBirthDate(), prunedDate, legacyWalletExists)));
        }
    }

    /**
     * The descriptors of wallets to be retrieved for the first time on this connection, that Bitcoin Core has only scanned from a date later than the wallet birthday.
     * A wallet already seen may have all of its history, as extending the range of a descriptor on a pruned node gives it a later date. Package visible for tests.
     */
    List<String> getPartlyScannedDescriptors(Map<String, ScanDate> descriptors, Set<String> seenDescriptors) {
        return descriptors.entrySet().stream().filter(entry -> {
            ScanDate scanDate = entry.getValue();
            ScanDate importedScanDate = importedDescriptors.get(entry.getKey());
            return scanDate.historyCleared && scanDate.rescanSince != null && !seenDescriptors.contains(entry.getKey())
                    && importedScanDate != null && importedScanDate.rescanSince != null && importedScanDate.rescanSince.after(scanDate.rescanSince);
        }).map(Map.Entry::getKey).toList();
    }

    private boolean checkLegacyWalletExists() {
        try {
            getBitcoindService().loadWallet(Bwt.DEFAULT_CORE_WALLET);
            return true;
        } catch(Exception e) {
            return false;
        }
    }

    public void importWallet(Wallet wallet) throws ImportFailedException {
        //To avoid unnecessary rescans, get all related wallets
        importWallets(wallet.isMasterWallet() ? wallet.getAllWallets() : wallet.getMasterWallet().getAllWallets());
    }

    public void importAddress(Address address, Date since) throws ImportFailedException {
        Map<String, ScanDate> outputDescriptors = new HashMap<>();
        String addressOutputDescriptor = OutputDescriptor.toDescriptorString(address);
        outputDescriptors.put(OutputDescriptor.normalize(addressOutputDescriptor), new ScanDate(since, null, true, false));
        try {
            importDescriptors(outputDescriptors);
        } catch(ScanDateBeforePruneException e) {
            throw new ImportFailedException("Address birth date earlier than prune date.");
        }
    }

    //Package visible for tests
    Map<String, ScanDate> getWalletDescriptors(Collection<Wallet> wallets) throws ImportFailedException {
        List<Wallet> validWallets = wallets.stream().filter(Wallet::isValid).collect(Collectors.toList());

        Map<String, ScanDate> outputDescriptors = new LinkedHashMap<>();
        for(Wallet wallet : validWallets) {
            String receiveOutputDescriptor = OutputDescriptor.getOutputDescriptor(wallet, KeyPurpose.RECEIVE).toString(false, false);
            addOutputDescriptor(outputDescriptors, receiveOutputDescriptor, wallet, KeyPurpose.RECEIVE, wallet.getBirthDate());
            String changeOutputDescriptor = OutputDescriptor.getOutputDescriptor(wallet, KeyPurpose.CHANGE).toString(false, false);
            addOutputDescriptor(outputDescriptors, changeOutputDescriptor, wallet, KeyPurpose.CHANGE, wallet.getBirthDate());

            if(wallet.isMasterWallet() && wallet.hasPaymentCode()) {
                Wallet notificationWallet = wallet.getNotificationWallet();
                WalletNode notificationNode = notificationWallet.getNode(KeyPurpose.NOTIFICATION);
                String notificationOutputDescriptor = OutputDescriptor.toDescriptorString(notificationNode.getAddress());
                addOutputDescriptor(outputDescriptors, notificationOutputDescriptor, wallet, null, wallet.getBirthDate());

                for(Wallet childWallet : wallet.getChildWallets()) {
                    if(childWallet.isNested()) {
                        Wallet copyChildWallet = childWallet.copy();
                        for(KeyPurpose keyPurpose : KeyPurpose.DEFAULT_PURPOSES) {
                            WalletNode purposeNode = copyChildWallet.getNode(keyPurpose);
                            int addressCount = purposeNode.getChildren().size();
                            int gapLimit = ((int)Math.floor(addressCount / 10.0) * 10) + 10;
                            purposeNode.fillToIndex(gapLimit - 1);
                            for(WalletNode addressNode : purposeNode.getChildren()) {
                                String addressOutputDescriptor = OutputDescriptor.toDescriptorString(addressNode.getAddress());
                                addOutputDescriptor(outputDescriptors, addressOutputDescriptor, copyChildWallet, null, wallet.getBirthDate());
                            }
                        }
                    }
                }
            }
        }

        return outputDescriptors;
    }

    private void addOutputDescriptor(Map<String, ScanDate> outputDescriptors, String outputDescriptor, Wallet wallet, KeyPurpose keyPurpose, Date earliestBirthDate) {
        String normalizedDescriptor = OutputDescriptor.normalize(outputDescriptor);
        ScanDate scanDate = getScanDate(normalizedDescriptor, wallet, keyPurpose, earliestBirthDate);
        outputDescriptors.put(normalizedDescriptor, scanDate);
    }

    private Optional<Date> getPrunedDate() {
        BlockchainInfo blockchainInfo = getBitcoindService().getBlockchainInfo();
        if(blockchainInfo.pruned()) {
            String pruneBlockHash = getBitcoindService().getBlockHash(blockchainInfo.pruneheight());
            VerboseBlockHeader pruneBlockHeader = getBitcoindService().getBlockHeader(pruneBlockHash);
            Date prunedDate = new Date(pruneBlockHeader.time() * 1000);
            cachedPrunedDate = prunedDate;
            return Optional.of(prunedDate);
        }

        return Optional.empty();
    }

    public Date getCachedPrunedDate() {
        return cachedPrunedDate;
    }

    private ScanDate getScanDate(String normalizedDescriptor, Wallet wallet, KeyPurpose keyPurpose, Date earliestBirthDate) {
        Integer range = (keyPurpose == null ? null : Math.max(getWalletRange(normalizedDescriptor, wallet, keyPurpose), getDefaultRange(wallet, keyPurpose)));

        //Force a rescan if loading a wallet with a birthday later than existing transactions, or if the wallet birthdate has been set or changed to an earlier date from the last check
        boolean forceRescan = false;
        Date txBirthDate = wallet.getTransactions().values().stream().map(BlockTransactionHash::getDate).filter(Objects::nonNull).min(Date::compareTo).orElse(null);
        Date lastBirthDate = descriptorBirthDates.get(normalizedDescriptor);
        if((wallet.getBirthDate() != null && txBirthDate != null && wallet.getBirthDate().before(txBirthDate))
                || (descriptorBirthDates.containsKey(normalizedDescriptor) && earliestBirthDate != null && (lastBirthDate == null || earliestBirthDate.before(lastBirthDate)))) {
            forceRescan = true;
        }

        //A wallet with its history cleared may have an earlier birthday than Bitcoin Core has scanned from
        boolean historyCleared = txBirthDate == null && wallet.getStoredBlockHeight() != null && wallet.getStoredBlockHeight() == 0;

        return new ScanDate(earliestBirthDate, range, forceRescan, historyCleared);
    }

    private int getWalletRange(String normalizedDescriptor, Wallet wallet, KeyPurpose keyPurpose) {
        int maxIndex = getHighestUsedIndex(normalizedDescriptor, wallet, keyPurpose) + wallet.getGapLimit();
        //Default keypool size of 1000 will mean no rescans with a normal (<1000) gap limit as range is automatically extended by keypool size on address use
        //Rounding up to the nearest 500 will ensure reduced rescans where gap limit is over 1000
        return maxIndex % 500 == 0 ? maxIndex : ((maxIndex / 500) + 1) * 500;
    }

    private int getHighestUsedIndex(String descriptor, Wallet wallet, KeyPurpose keyPurpose) {
        int highestUsedIndex = wallet.getFreshNode(keyPurpose).getIndex() - 1;
        return descriptorUsedIndexes.compute(descriptor, (d, lastHighestUsedIndex) -> lastHighestUsedIndex == null ? highestUsedIndex : Math.max(highestUsedIndex, lastHighestUsedIndex));
    }

    private int getDefaultRange(Wallet wallet, KeyPurpose keyPurpose) {
        return wallet.getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX && keyPurpose == KeyPurpose.RECEIVE ? POSTMIX_GAP_LIMIT : DEFAULT_GAP_LIMIT;
    }

    private void importDescriptors(Map<String, ScanDate> descriptors) throws ScanDateBeforePruneException, ImportFailedException {
        //Sort descriptors in alphanumeric order to avoid deadlocks, particularly with BIP47 wallets
        Set<String> sortedDescriptors = new TreeSet<>(descriptors.keySet());
        for(String descriptor : sortedDescriptors) {
            Lock lock = descriptorLocks.computeIfAbsent(descriptor, desc -> new ReentrantLock());
            lock.lock();
            descriptorBirthDates.put(descriptor, descriptors.get(descriptor).rescanSince);
        }

        signalInitialImportStarted();

        try {
            Set<String> addedDescriptors = addDescriptors(descriptors);
            if(!addedDescriptors.isEmpty()) {
                ListSinceBlock listSinceBlock = getListSinceBlock(null);
                updateStore(listSinceBlock, addedDescriptors);
            }
        } finally {
            for(String descriptor : descriptors.keySet()) {
                Lock lock = descriptorLocks.get(descriptor);
                lock.unlock();
            }
        }
    }

    //Package visible for tests
    Set<String> addDescriptors(Map<String, ScanDate> descriptors) throws ScanDateBeforePruneException, ImportFailedException {
        boolean forceRescan = descriptors.values().stream().anyMatch(scanDate -> scanDate.forceRescan || scanDate.historyCleared);
        //Bitcoin Core extends the range of a descriptor as its addresses are used, so a wanted range beyond the one last seen is compared against its current range
        boolean extending = initialized && descriptors.entrySet().stream().anyMatch(entry -> entry.getValue().range != null && importedDescriptors.containsKey(entry.getKey())
                && importedDescriptors.get(entry.getKey()).range != null && entry.getValue().range > importedDescriptors.get(entry.getKey()).range);
        if(!initialized || forceRescan || extending) {
            ListDescriptorsResult listDescriptorsResult = getBitcoindService().listDescriptors(false);
            for(ListDescriptorResult result : listDescriptorsResult.descriptors()) {
                String descriptor = OutputDescriptor.normalize(result.desc());
                ScanDate previousScanDate = importedDescriptors.get(descriptor);
                Date scanDate = result.getScanDate();
                Date rescanSince = scanDate != null ? scanDate : (previousScanDate != null ? previousScanDate.rescanSince : null);
                Integer range = result.range() == null ? null : result.range().get(result.range().size() - 1);
                importedDescriptors.put(descriptor, new ScanDate(rescanSince, range, false, false));
            }
        }

        Optional<Date> optPrunedDate = pruned ? getPrunedDate() : Optional.empty();
        Optional<Date> optPrunedStart = optPrunedDate.map(date -> new Date(date.getTime() + PRUNED_RESCAN_TIMEGAP_MILLIS));
        Map<String, ScanDate> importingDescriptors = new LinkedHashMap<>(descriptors);
        importingDescriptors.keySet().removeAll(importedDescriptors.keySet());
        for(Map.Entry<String, ScanDate> entry : descriptors.entrySet()) {
            if(importingDescriptors.containsKey(entry.getKey())) {
                continue;
            }

            ScanDate scanDate = entry.getValue();
            ScanDate importedScanDate = importedDescriptors.get(entry.getKey());
            if(scanDate.range != null && importedScanDate != null && importedScanDate.range != null && scanDate.range > importedScanDate.range) {
                Date rescanSince = scanDate.rescanSince != null && (importedScanDate.rescanSince == null || scanDate.rescanSince.before(importedScanDate.rescanSince)) ? scanDate.rescanSince : importedScanDate.rescanSince;
                rescanSince = optPrunedStart.isPresent() && (rescanSince == null || optPrunedStart.get().after(rescanSince)) ? optPrunedStart.get() : rescanSince;
                importingDescriptors.put(entry.getKey(), new ScanDate(rescanSince, scanDate.range, false, false));
            } else if(scanDate.forceRescan || (scanDate.historyCleared && !isScannedFromPrunedStart(importedScanDate, optPrunedStart))) {
                if(scanDate.rescanSince != null && (importedScanDate == null || importedScanDate.rescanSince == null || scanDate.rescanSince.before(importedScanDate.rescanSince))) {
                    importingDescriptors.put(entry.getKey(), new ScanDate(scanDate.rescanSince, importedScanDate != null ? importedScanDate.range : scanDate.range, false, false));
                }
            }
        }

        if(optPrunedDate.isPresent()) {
            Date prunedDate = optPrunedDate.get();
            Optional<Map.Entry<String, ScanDate>> optPrePruneImport = importingDescriptors.entrySet().stream().filter(entry -> entry.getValue().rescanSince != null && entry.getValue().rescanSince.before(prunedDate)).findFirst();
            if(optPrePruneImport.isPresent()) {
                Map.Entry<String, ScanDate> prePruneImport = optPrePruneImport.get();
                throw new ScanDateBeforePruneException(prePruneImport.getKey(), prePruneImport.getValue().rescanSince, prunedDate);
            }
        }

        if(!importingDescriptors.isEmpty()) {
            log.debug("Importing descriptors " + importingDescriptors);

            List<ImportDescriptor> importDescriptors = importingDescriptors.entrySet().stream()
                    .map(entry -> {
                        ScanDate scanDate = entry.getValue();
                        if(entry.getKey().contains("/0/*")) {
                            return new ImportRangedDescriptor(entry.getKey(), true, scanDate.range(), scanDate.getTimestamp(), false);
                        } else if(entry.getKey().contains("/1/*")) {
                            return new ImportRangedDescriptor(entry.getKey(), false, scanDate.range(), scanDate.getTimestamp(), true);
                        }
                        return new ImportDescriptor(entry.getKey(), false, entry.getValue().getTimestamp(), true);
                    }).toList();

            List<ImportDescriptorResult> results;
            scanningLock.lock();
            try {
                scanningDescriptors.addAll(importingDescriptors.keySet());
                Platform.runLater(() -> EventManager.get().post(new CormorantScanStatusEvent("Scanning (0%)", getScanningWallets(), 0, null)));
                results = getBitcoindService().importDescriptors(importDescriptors);
            } finally {
                scanningLock.unlock();
                Set<Wallet> scanningWallets = getScanningWallets();
                Platform.runLater(() -> EventManager.get().post(new CormorantScanStatusEvent("Scanning completed", scanningWallets, 100, Duration.ZERO)));
                scanningDescriptors.clear();
            }

            if(results.size() != importDescriptors.size()) {
                String error = "Bitcoin Core returned " + results.size() + " results for " + importDescriptors.size() + " imported descriptors";
                log.error(error);
                postImportFailure(importingDescriptors.keySet().stream().collect(Collectors.toMap(descriptor -> descriptor, descriptor -> error, (a, b) -> a, LinkedHashMap::new)));
                throw new ImportFailedException(error);
            }

            Map<String, String> failedDescriptors = new LinkedHashMap<>();
            for(int i = 0; i < importDescriptors.size(); i++) {
                ImportDescriptor importDescriptor = importDescriptors.get(i);
                ImportDescriptorResult importDescriptorResult = results.get(i);
                if(importDescriptorResult.success()) {
                    importedDescriptors.put(importDescriptor.getDesc(), importingDescriptors.get(importDescriptor.getDesc()));
                    importFailedDescriptors.remove(importDescriptor.getDesc());
                } else {
                    log.error("Error importing descriptor " + importDescriptor.getDesc() + ": " + importDescriptorResult);
                    String error = importDescriptorResult.error() == null ? null : importDescriptorResult.error().getMessage();
                    failedDescriptors.put(importDescriptor.getDesc(), error == null ? "Unknown error" : error);
                }
            }

            postImportFailure(failedDescriptors);
        }

        initialized = true;
        return importingDescriptors.keySet();
    }

    //Nothing further can be scanned on a pruned node
    private static boolean isScannedFromPrunedStart(ScanDate importedScanDate, Optional<Date> optPrunedStart) {
        return optPrunedStart.isPresent() && importedScanDate != null && importedScanDate.rescanSince != null && !importedScanDate.rescanSince.after(optPrunedStart.get());
    }

    public void stop() {
        timer.cancel();
        bitcoindTransport.close();
        pruneWarnedDescriptors.clear();
        importFailedDescriptors.clear();
        stopped = true;
    }

    private void updateStore(ListSinceBlock listSinceBlock, Set<String> descriptors) {
        listSinceBlock.removed().removeIf(lt -> lt.parent_descs() != null && lt.parent_descs().stream().map(OutputDescriptor::normalize).noneMatch(descriptors::contains));
        listSinceBlock.transactions().removeIf(lt -> lt.parent_descs() != null && lt.parent_descs().stream().map(OutputDescriptor::normalize).noneMatch(descriptors::contains));
        updateStore(listSinceBlock);
    }

    private synchronized void updateStore(ListSinceBlock listSinceBlock) {
        Set<String> updatedScriptHashes = new HashSet<>();

        for(ListTransaction removedTransaction : listSinceBlock.removed()) {
            if(removedTransaction.confirmations() < 0) {
                updatedScriptHashes.addAll(store.purgeTransaction(removedTransaction.txid()));
            }
        }

        List<ListTransaction> sentTransactions = new ArrayList<>();
        Map<String, Boolean> conflictCache = new HashMap<>();
        Supplier<Boolean> mempoolLoaded = Suppliers.memoize(() -> getBitcoindService().getMempoolInfo().loaded());

        for(ListTransaction listTransaction : listSinceBlock.transactions()) {
            if(isConflicted(listTransaction, conflictCache, mempoolLoaded)) {
                updatedScriptHashes.addAll(store.purgeTransaction(listTransaction.txid()));
                continue;
            }

            try {
                if(listTransaction.category() == Category.receive || listTransaction.category() == Category.immature || listTransaction.category() == Category.generate) {
                    //Transactions received to an address can be added directly
                    Address address = Address.fromString(listTransaction.address());
                    String updatedScriptHash = store.addAddressTransaction(address, listTransaction);
                    if(updatedScriptHash != null) {
                        updatedScriptHashes.add(updatedScriptHash);
                    }
                } else if(listTransaction.category() == Category.send) {
                    //Need to determine the address the transaction was sent from
                    //Cache until all receive txes are processed
                    sentTransactions.add(listTransaction);
                }
            } catch(InvalidAddressException e) {
                //ignore
            }
        }

        Map<String, Set<HashIndex>> storedSpentOutputs = store.getSpentOutputs();
        List<String> uncachedTxids = sentTransactions.stream().map(ListTransaction::txid).distinct().filter(txid -> !storedSpentOutputs.containsKey(txid)).toList();
        fetchSpentOutputs(uncachedTxids, storedSpentOutputs);

        for(ListTransaction sentTransaction : sentTransactions) {
            Set<HashIndex> spentOutputs = storedSpentOutputs.get(sentTransaction.txid());

            boolean foundFundingAddress = false;
            for(HashIndex spentOutput : spentOutputs) {
                Address fundingAddress = store.getFundingAddress(spentOutput);
                if(fundingAddress != null) {
                    String updatedScriptHash = store.addAddressTransaction(fundingAddress, sentTransaction);
                    if(updatedScriptHash != null) {
                        updatedScriptHashes.add(updatedScriptHash);
                    }
                    foundFundingAddress = true;
                }
            }

            if(!foundFundingAddress) {
                log.error("Could not find a funding address for wallet spend tx " + sentTransaction.txid());
            }
        }

        syncMempool(!listSinceBlock.lastblock().equals(lastBlock));
        updatedScriptHashes.addAll(store.updateMempoolTransactions());

        lastBlock = listSinceBlock.lastblock();

        for(String updatedScriptHash : updatedScriptHashes) {
            Cormorant.getEventBus().post(new ScriptHashStatus(updatedScriptHash, store.getStatus(updatedScriptHash)));
        }
    }

    //Requested in batches from Bitcoin Core v28 and later, as a wallet may hold hundreds of spends.
    //Earlier versions answer a batch in the JSON-RPC 1.0 form, which the client rejects, so each transaction is requested on its own.
    //Each transaction is added to spentOutputs as it is received, so that after a failure the next poll requests only those that remain.
    void fetchSpentOutputs(List<String> txids, Map<String, Set<HashIndex>> spentOutputs) {
        if(networkInfo.version() >= JSON_RPC_2_BATCH_VERSION) {
            for(List<String> batch : Lists.partition(txids, TRANSACTION_BATCH_SIZE)) {
                fetchTransactions(batch, (txid, txhex) -> spentOutputs.put(txid, getInputOutpoints(txhex)));
            }
        } else {
            for(String txid : txids) {
                spentOutputs.put(txid, getInputOutpoints(getTransaction(txid)));
            }
        }
    }

    private static Set<HashIndex> getInputOutpoints(String txhex) {
        Transaction tx = new Transaction(Utils.hexToBytes(txhex));
        return tx.getInputs().stream().map(txInput -> new HashIndex(txInput.getOutpoint().getHash(), txInput.getOutpoint().getIndex())).collect(Collectors.toSet());
    }

    @SuppressWarnings("rawtypes")
    private void fetchTransactions(List<String> txids, BiConsumer<String, String> transactionReceived) {
        BatchRequestBuilder<String, Map> batchRequest = jsonRpcClient.createBatchRequest().keysType(String.class).returnType(Map.class);
        for(String txid : txids) {
            batchRequest.add(txid, "gettransaction", txid, true, false);
        }

        try {
            batchRequest.execute().forEach((txid, result) -> transactionReceived.accept(txid, result.get("hex").toString()));
        } catch(JsonRpcBatchException e) {
            e.getSuccesses().forEach((txid, result) -> transactionReceived.accept((String)txid, ((Map<?, ?>)result).get("hex").toString()));
            //A transaction the wallet no longer holds is requested from the node's transaction index, as getTransaction() does once gettransaction fails
            for(Object txid : e.getErrors().keySet()) {
                transactionReceived.accept((String)txid, getBitcoindService().getRawTransaction((String)txid, false).toString());
            }
        }
    }

    private String getTransaction(String txid) {
        try {
            return getBitcoindService().getTransaction(txid, true, false).get("hex").toString();
        } catch(JsonRpcException e) {
            return getBitcoindService().getRawTransaction(txid, false).toString();
        }
    }

    private void syncMempool(boolean forceRefresh) {
        Map<String, MempoolEntry> mempoolEntries = store.getMempoolEntries();

        for(String txid : new HashSet<>(mempoolEntries.keySet())) {
            if(forceRefresh || mempoolEntries.get(txid) == null) {
                try {
                    MempoolEntry mempoolEntry = getBitcoindService().getMempoolEntry(txid);
                    mempoolEntries.put(txid, mempoolEntry);
                } catch(JsonRpcException e) {
                    mempoolEntries.remove(txid);
                }
            }
        }
    }

    private boolean isConflicted(ListTransaction listTransaction, Map<String, Boolean> conflictCache, Supplier<Boolean> mempoolLoaded) {
        //A transaction replaced by one outside the wallet, or depending on a replaced parent, has mempool conflicts and no wallet conflicts (Bitcoin Core v28+)
        if(listTransaction.confirmations() == 0 && (!listTransaction.walletconflicts().isEmpty() || (listTransaction.mempoolconflicts() != null && !listTransaction.mempoolconflicts().isEmpty()))) {
            Boolean active = conflictCache.computeIfAbsent(listTransaction.txid(), txid -> {
                try {
                    getBitcoindService().getMempoolEntry(txid);
                    return true;
                } catch(JsonRpcException e) {
                    //A block can confirm the transaction after it was listed, which leaves it for the next poll to record as confirmed
                    return getBitcoindService().getTransaction(txid, true, false).get("confirmations") instanceof Number confirmations && confirmations.intValue() > 0;
                }
            });

            if(active) {
                for(String conflictedTxid : listTransaction.walletconflicts()) {
                    conflictCache.put(conflictedTxid, false);
                }

                return false;
            }

            //A restarted node lists its unconfirmed transactions before it has loaded its mempool, so none can be judged absent until it has
            return mempoolLoaded.get();
        } else {
            return listTransaction.confirmations() < 0;
        }
    }

    public void waitUntilInitialImportStarted() {
        initialImportLock.lock();
        try {
            if(!initialImportStarted) {
                initialImportCondition.await();
            }
        } catch(InterruptedException e) {
            //ignore
        } finally {
            initialImportLock.unlock();
        }
    }

    public void signalInitialImportStarted() {
        if(!initialImportStarted) {
            initialImportLock.lock();
            try {
                initialImportStarted = true;
                initialImportCondition.signal();
            } finally {
                initialImportLock.unlock();
            }
        }
    }

    public void initializeMempoolEntries() {
        mempoolEntriesState = MempoolEntriesState.INITIALIZING;

        long start = System.currentTimeMillis();
        Set<Sha256Hash> txids = getBitcoindService().getRawMempool();
        long end = System.currentTimeMillis();

        if(end - start < 1000) {
            //Fast system, fetch all mempool data at once
            Map<Sha256Hash, VsizeFeerate> entries = getBitcoindService().getRawMempool(true).entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().getVsizeFeerate(), (u, v) -> u, HashMap::new));
            mempoolEntries.putAll(entries);
        } else {
            //Slow system, fetch mempool entries one-by-one to avoid risking a node crash
            for(Sha256Hash txid : txids) {
                try {
                    MempoolEntry mempoolEntry = getBitcoindService().getMempoolEntry(txid.toString());
                    mempoolEntries.put(txid, mempoolEntry.getVsizeFeerate());
                } catch(JsonRpcException e) {
                    //ignore, probably tx has been removed from mempool
                }
            }
        }

        mempoolEntriesState = MempoolEntriesState.INITIALIZED;
    }

    public void updateMempoolEntries() {
        Set<Sha256Hash> txids = getBitcoindService().getRawMempool();

        Set<Sha256Hash> removed = new HashSet<>(Sets.difference(mempoolEntries.keySet(), txids));
        mempoolEntries.keySet().removeAll(removed);

        Set<Sha256Hash> added = Sets.difference(txids, mempoolEntries.keySet());
        for(Sha256Hash txid : added) {
            try {
                MempoolEntry mempoolEntry = getBitcoindService().getMempoolEntry(txid.toString());
                mempoolEntries.put(txid, mempoolEntry.getVsizeFeerate());
            } catch(JsonRpcException e) {
                //ignore, probably tx has been removed from mempool
            }
        }
    }

    public Map<Sha256Hash, VsizeFeerate> getMempoolEntries() {
        return mempoolEntries;
    }

    public MempoolEntriesState getMempoolEntriesState() {
        return mempoolEntriesState;
    }

    public InitializeMempoolEntriesService getInitializeMempoolEntriesService() {
        return new InitializeMempoolEntriesService();
    }

    public boolean isUseWallets() {
        return useWallets;
    }

    public boolean isPruned() {
        return pruned;
    }

    public Integer getPruneHeight() {
        return pruneHeight;
    }

    public Store getStore() {
        return store;
    }

    public BitcoindClientService getBitcoindService() {
        return jsonRpcClient.onDemand(BitcoindClientService.class);
    }

    public NetworkInfo getNetworkInfo() {
        return networkInfo;
    }

    public ElectrumBlockHeader getTip() {
        return tip;
    }

    private class PollTask extends TimerTask {
        @Override
        public void run() {
            if(stopped) {
                timer.cancel();
            }

            try {
                if(syncing) {
                    BlockchainInfo blockchainInfo = getBitcoindService().getBlockchainInfo();
                    if(blockchainInfo.initialblockdownload() && !isEmptyBlockchain(blockchainInfo)) {
                        int percent = blockchainInfo.getProgressPercent();
                        Date tipDate = blockchainInfo.getTip();
                        Platform.runLater(() -> EventManager.get().post(new CormorantSyncStatusEvent("Syncing" + (percent < 100 ? " (" + percent + "%)" : ""), percent, tipDate)));
                        return;
                    } else {
                        syncing = false;
                        syncingLock.lock();
                        try {
                            syncingCondition.signal();
                        } finally {
                            syncingLock.unlock();
                        }
                    }
                }

                //The store is first loaded with the wallet's full history by initialize(), which this would otherwise request again in full alongside it
                if(!storeLoaded) {
                    return;
                }

                if(lastBlock != null && tip != null) {
                    try {
                        String blockhash = getBitcoindService().getBlockHash(tip.height());
                        if(!lastBlock.equals(blockhash)) {
                            log.warn("Reorg detected, block height " + tip.height() + " was " + lastBlock + " and now is " + blockhash);
                            lastBlock = null;
                        }
                    } catch(JsonRpcException e) {
                        //The active chain no longer reaches the last seen tip height, so the block has been disconnected
                        if(e.getErrorMessage() != null && e.getErrorMessage().getCode() == RPC_INVALID_PARAMETER) {
                            log.warn("Reorg detected, block height " + tip.height() + " was " + lastBlock + " and is now above the chain tip");
                            lastBlock = null;
                        } else {
                            throw e;
                        }
                    }
                }

                if(mempoolEntriesState == MempoolEntriesState.INITIALIZED && (++timerTaskCount+1) % 12 == 0) {
                    updateMempoolEntries();
                }

                ListSinceBlock listSinceBlock = getListSinceBlock(lastBlock);
                String currentBlock = lastBlock;
                updateStore(listSinceBlock);

                if(currentBlock == null || !currentBlock.equals(listSinceBlock.lastblock())) {
                    VerboseBlockHeader blockHeader = getBitcoindService().getBlockHeader(listSinceBlock.lastblock());
                    tip = blockHeader.getBlockHeader();
                    Cormorant.getEventBus().post(tip);
                }

                if(scanningLock.tryLock()) {
                    scanningLock.unlock();
                } else {
                    WalletInfo walletInfo = getBitcoindService().getWalletInfo();
                    if(walletInfo.scanning().isScanning()) {
                        Set<Wallet> scanningWallets = getScanningWallets();
                        int percent = walletInfo.scanning().getPercent();
                        Duration remainingDuration = walletInfo.scanning().getRemaining();
                        if(percent > 0) {
                            Platform.runLater(() -> EventManager.get().post(new CormorantScanStatusEvent("Scanning" + (percent < 100 ? " (" + percent + "%)" : ""), scanningWallets, percent, remainingDuration)));
                        }
                    }
                }
            } catch(Exception e) {
                lastPollException = e;
                log.warn("Error polling Bitcoin Core", e);

                if(syncing) {
                    syncingLock.lock();
                    try {
                        syncingCondition.signal();
                    } finally {
                        syncingLock.unlock();
                    }
                }
            }
        }
    }

    private Set<Wallet> getScanningWallets() {
        Set<Wallet> scanningWallets = new HashSet<>();
        Set<Wallet> openWallets = AppServices.get().getOpenWallets().keySet();
        for(Wallet openWallet : openWallets) {
            String normalizedDescriptor = OutputDescriptor.normalize(OutputDescriptor.getOutputDescriptor(openWallet, KeyPurpose.RECEIVE).toString(false, false));
            if(scanningDescriptors.contains(normalizedDescriptor)) {
                scanningWallets.add(openWallet);
            }
        }

        return scanningWallets;
    }

    private void postImportFailure(Map<String, String> failedDescriptors) {
        //Only warn once for each descriptor, until it is successfully imported again
        failedDescriptors.keySet().removeIf(descriptor -> !importFailedDescriptors.add(descriptor));
        if(!failedDescriptors.isEmpty()) {
            Set<Wallet> failedWallets = getDescriptorWallets(failedDescriptors.keySet());
            String errorMessage = failedDescriptors.values().stream().distinct().collect(Collectors.joining("\n"));
            Platform.runLater(() -> EventManager.get().post(new CormorantImportStatusEvent("Error importing descriptors", failedWallets, errorMessage)));
        }
    }

    private Set<Wallet> getDescriptorWallets(Collection<String> descriptors) {
        Set<Wallet> descriptorWallets = new LinkedHashSet<>();
        for(Wallet openWallet : AppServices.get().getOpenWallets().keySet()) {
            if(openWallet.isValid()) {
                for(KeyPurpose keyPurpose : KeyPurpose.DEFAULT_PURPOSES) {
                    if(descriptors.contains(OutputDescriptor.normalize(OutputDescriptor.getOutputDescriptor(openWallet, keyPurpose).toString(false, false)))) {
                        descriptorWallets.add(openWallet);
                        break;
                    }
                }
            }
        }

        return descriptorWallets;
    }

    private boolean isEmptyBlockchain(BlockchainInfo blockchainInfo) {
        return blockchainInfo.blocks() == 0 && blockchainInfo.getProgressPercent() == 100;
    }

    record ScanDate(Date rescanSince, Integer range, boolean forceRescan, boolean historyCleared) {
        public Object getTimestamp() {
            return rescanSince == null ? "now" : rescanSince.getTime() / 1000;
        }
    }

    public class InitializeMempoolEntriesService extends Service<Void> {
        @Override
        protected Task<Void> createTask() {
            return new Task<>() {
                @Override
                protected Void call() {
                    initializeMempoolEntries();
                    return null;
                }
            };
        }
    }

    public enum MempoolEntriesState {
        UNINITIALIZED, INITIALIZING, INITIALIZED
    }
}
