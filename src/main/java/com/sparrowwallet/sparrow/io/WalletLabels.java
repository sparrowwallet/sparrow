package com.sparrowwallet.sparrow.io;

import com.csvreader.CsvReader;
import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.OutputDescriptor;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.KeystoreLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletEntryLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletExternalOutputLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletFiatRatesChangedEvent;
import com.sparrowwallet.sparrow.event.WalletUtxoStatusChangedEvent;
import com.sparrowwallet.sparrow.net.ExchangeSource;
import com.sparrowwallet.sparrow.net.HistoricalRateCache;
import com.sparrowwallet.sparrow.wallet.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class WalletLabels implements WalletImport, WalletExport {
    private static final Logger log = LoggerFactory.getLogger(WalletLabels.class);

    //A number of more characters is not read as a rate
    private static final int MAX_RATE_LENGTH = 40;

    private final List<WalletForm> walletForms;
    private final HistoricalRateCache historicalRateCache;
    private final FiatValues fiatValues;

    public WalletLabels(List<WalletForm> walletForms) {
        this(walletForms, HistoricalRateCache.get(), AppServices::getFiatCurrencyExchangeRate);
    }

    WalletLabels(List<WalletForm> walletForms, HistoricalRateCache historicalRateCache, Supplier<CurrencyRate> currentRate) {
        this.walletForms = walletForms;
        this.historicalRateCache = historicalRateCache;
        this.fiatValues = new FiatValues(historicalRateCache, currentRate);
    }

    @Override
    public boolean isEncrypted(File file) {
        return false;
    }

    @Override
    public String getName() {
        return "Labels";
    }

    @Override
    public WalletModel getWalletModel() {
        return WalletModel.LABELS;
    }

    @Override
    public void exportWallet(Wallet wallet, OutputStream outputStream, String password) throws ExportException {
        List<Label> labels = new ArrayList<>();
        ExchangeSource exchangeSource = FiatValues.getExchangeSource();
        Currency fiatCurrency = exchangeSource == ExchangeSource.NONE || !AppServices.onlineProperty().get() ? null : Config.get().getFiatCurrency();
        if(fiatCurrency != null && walletForms.stream().anyMatch(exportWalletForm -> !exportWalletForm.getWalletTransactionsEntry().getChildren().isEmpty())) {
            historicalRateCache.update(exchangeSource, fiatCurrency);
        }

        for(WalletForm exportWalletForm : walletForms) {
            Wallet exportWallet = exportWalletForm.getWallet();
            OutputDescriptor outputDescriptor = OutputDescriptor.getOutputDescriptor(exportWallet);
            String origin = outputDescriptor.toString(true, false, false);

            for(Keystore keystore : exportWallet.getKeystores()) {
                if(keystore.getLabel() != null && !keystore.getLabel().isBlank()) {
                    if(exportWallet.getPolicyType() == PolicyType.SINGLE_SP && keystore.getSilentPaymentScanAddress() != null) {
                        labels.add(new Label(Type.spscan, keystore.getSilentPaymentScanAddress().toKeyString(), keystore.getLabel(), null, null));
                    } else if(keystore.getExtendedPublicKey() != null) {
                        labels.add(new Label(Type.xpub, keystore.getExtendedPublicKey().toString(), keystore.getLabel(), null, null));
                    }
                }
            }

            //A rate stored for a transaction is its rate whatever exchange source and currency are selected, so every one is written
            Map<Sha256Hash, Map<Currency, FiatValues.Rate>> storedRates = new HashMap<>();
            for(Map.Entry<FiatRate.Key, FiatRate> storedRate : exportWallet.getFiatRates().entrySet()) {
                FiatValues.Rate rate = new FiatValues.Rate(storedRate.getValue().rate(), storedRate.getValue().source(), null);
                storedRates.computeIfAbsent(storedRate.getKey().txid(), _ -> new HashMap<>()).put(storedRate.getKey().currency(), rate);
            }
            Function<BlockTransactionHash, Map<Currency, FiatValues.Rate>> rates = ref -> getRates(storedRates, ref, exchangeSource, fiatCurrency);

            Set<Sha256Hash> confirmingTxs = new HashSet<>();
            WalletTransactionsEntry walletTransactionsEntry = exportWalletForm.getWalletTransactionsEntry();
            for(Entry entry : walletTransactionsEntry.getChildren()) {
                TransactionEntry txEntry = (TransactionEntry)entry;
                BlockTransaction blkTx = txEntry.getBlockTransaction();
                labels.add(new TransactionLabel(blkTx.getHashAsString(), blkTx.getLabel(), origin,
                        txEntry.isConfirming() ? null : blkTx.getHeight(), blkTx.getDate(),
                        getFee(walletTransactionsEntry.getWallet(), blkTx), txEntry.getValue(),
                        getRate(rates.apply(blkTx))));
                if(txEntry.isConfirming()) {
                    confirmingTxs.add(blkTx.getHash());
                }
            }

            for(WalletNode addressNode : exportWallet.getWalletAddresses().values()) {
                labels.add(new AddressLabel(addressNode.getAddress().toString(), addressNode.getLabel(), origin, addressNode.getDerivationPath().substring(1),
                        addressNode.getTransactionOutputs().stream().flatMap(txo -> txo.isSpent() ? Stream.of(txo, txo.getSpentBy()) : Stream.of(txo))
                                .filter(ref -> !confirmingTxs.contains(ref.getHash())).map(BlockTransactionHash::getHeight).toList()));
            }

            Set<HashIndex> walletOutputs = new HashSet<>();
            Set<Sha256Hash> spendingTxids = new HashSet<>();
            for(Map.Entry<BlockTransactionHashIndex, WalletNode> txoEntry : exportWallet.getWalletTxos().entrySet()) {
                BlockTransactionHashIndex txo = txoEntry.getKey();
                WalletNode addressNode = txoEntry.getValue();
                walletOutputs.add(new HashIndex(txo.getHash(), txo.getIndex()));
                Boolean spendable = (txo.isSpent() || txo.getStatus() != Status.FROZEN) ? null : Boolean.FALSE;
                labels.add(new InputOutputLabel(Type.output, txo.toString(), txo.getLabel(), origin, spendable, addressNode.getDerivationPath().substring(1), txo.getValue(),
                        confirmingTxs.contains(txo.getHash()) ? null : txo.getHeight(), txo.getDate(), getFiatValue(rates.apply(txo), txo.getValue())));

                if(txo.isSpent()) {
                    BlockTransactionHashIndex txi = txo.getSpentBy();
                    spendingTxids.add(txi.getHash());
                    labels.add(new InputOutputLabel(Type.input, txi.toString(), txi.getLabel(), origin, null, addressNode.getDerivationPath().substring(1), txi.getValue(),
                            confirmingTxs.contains(txi.getHash()) ? null : txi.getHeight(), txi.getDate(), getFiatValue(rates.apply(txi), txi.getValue())));
                }
            }

            //The outputs paid to others by the transactions spending the coins of the wallet, which leaves out a transaction that was replaced
            //Any that the wallet has since found to be its own are already above
            Map<Sha256Hash, BlockTransaction> walletTransactions = exportWallet.getWalletTransactions();
            List<HashIndex> externalOutputs = new ArrayList<>(exportWallet.getExternalOutputLabels().keySet());
            externalOutputs.sort(Comparator.comparing(HashIndex::getHash).thenComparingLong(HashIndex::getIndex));
            for(HashIndex externalOutput : externalOutputs) {
                BlockTransaction blkTx = walletTransactions.get(externalOutput.getHash());
                if(blkTx != null && blkTx.getTransaction() != null && spendingTxids.contains(externalOutput.getHash())
                        && externalOutput.getIndex() < blkTx.getTransaction().getOutputs().size() && !walletOutputs.contains(externalOutput)) {
                    long value = blkTx.getTransaction().getOutputs().get((int)externalOutput.getIndex()).getValue();
                    labels.add(new InputOutputLabel(Type.output, externalOutput.toString(), exportWallet.getExternalOutputLabel(externalOutput), origin, null, null, value,
                            confirmingTxs.contains(blkTx.getHash()) ? null : blkTx.getHeight(), blkTx.getDate(), getFiatValue(rates.apply(blkTx), value)));
                }
            }
        }

        try {
            //A rate is written in full as a plain number, where a very small one would otherwise be written with an exponent
            TypeAdapter<BigDecimal> plainNumberAdapter = new TypeAdapter<>() {
                @Override
                public void write(JsonWriter writer, BigDecimal value) throws IOException {
                    writer.jsonValue(value.toPlainString());
                }

                @Override
                public BigDecimal read(JsonReader reader) {
                    throw new UnsupportedOperationException();
                }
            };

            Gson gson = new GsonBuilder().registerTypeAdapter(Date.class, new GsonUTCDateAdapter()).registerTypeAdapter(BigDecimal.class, plainNumberAdapter.nullSafe()).create();
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8));

            for(Label label : labels) {
                writer.write(gson.toJson(label) + "\n");
            }

            writer.flush();
        } catch(Exception e) {
            log.error("Error exporting labels", e);
            throw new ExportException("Error exporting labels", e);
        }
    }

    @Override
    public String getWalletExportDescription() {
        return "Exports a file containing labels from this wallet in the BIP329 standard format.";
    }

    @Override
    public String getExportFileExtension(Wallet wallet) {
        return "jsonl";
    }

    @Override
    public boolean isWalletExportScannable() {
        return true;
    }

    @Override
    public boolean walletExportRequiresDecryption() {
        return false;
    }

    @Override
    public String getWalletImportDescription() {
        return "Imports a file containing labels in the BIP329 standard (or Electrum history CSV) format to the currently selected wallet.";
    }

    @Override
    public Wallet importWallet(InputStream inputStream, String password) throws ImportException {
        if(walletForms.isEmpty()) {
            throw new IllegalStateException("No wallets to import labels for");
        }

        Gson gson = new Gson();
        List<ImportLabel> labels = new ArrayList<>();
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
            String line;
            while((line = reader.readLine()) != null) {
                ImportLabel label;
                try {
                    label = gson.fromJson(line, ImportLabel.class);
                } catch(Exception e) {
                    //Try parse Electrum history CSV, or any CSV with txid,label entries
                    try {
                        CsvReader csvReader = new CsvReader(new StringReader(line));
                        if(csvReader.readRecord() && csvReader.getColumnCount() > 1 && csvReader.get(0).length() == 64 && Utils.isHex(csvReader.get(0))) {
                            label = new ImportLabel(csvReader.get(0), csvReader.get(1));
                        } else {
                            continue;
                        }
                    } catch(Exception ex) {
                        continue;
                    }
                }

                if(label == null || label.type == null || label.ref == null) {
                    continue;
                }

                if(label.type == Type.output) {
                    if((label.label == null || label.label.isBlank()) && label.spendable == null) {
                        continue;
                    }
                } else if(label.type == Type.tx) {
                    //A file has a record for every transaction, which has the rate of the transaction whether or not it has a label
                    if((label.label == null || label.label.isBlank()) && (label.rate == null || !label.rate.isJsonObject())) {
                        continue;
                    }
                } else if(label.label == null || label.label.isBlank()) {
                    continue;
                }

                labels.add(label);
            }
        } catch(Exception e) {
            throw new ImportException("Error importing labels file", e);
        }

        Map<Wallet, List<Keystore>> changedWalletKeystores = new LinkedHashMap<>();
        Map<Wallet, List<Entry>> changedWalletEntries = new LinkedHashMap<>();
        Map<Wallet, List<BlockTransactionHashIndex>> changedWalletUtxoStatuses = new LinkedHashMap<>();
        Map<Wallet, Map<HashIndex, String>> changedWalletExternalOutputLabels = new LinkedHashMap<>();
        Map<Wallet, Map<FiatRate.Key, FiatRate>> changedWalletFiatRates = new LinkedHashMap<>();
        ExchangeSource exchangeSource = FiatValues.getExchangeSource();

        for(WalletForm walletForm : walletForms) {
            Wallet wallet = walletForm.getWallet();
            if(!wallet.isValid()) {
                continue;
            }

            OutputDescriptor outputDescriptor = OutputDescriptor.getOutputDescriptor(wallet);
            Origin origin = Origin.fromOutputDescriptor(outputDescriptor);

            List<Entry> transactionEntries = walletForm.getWalletTransactionsEntry().getChildren();
            List<Entry> addressEntries = new ArrayList<>();
            addressEntries.addAll(walletForm.getNodeEntry(KeyPurpose.RECEIVE).getChildren());
            addressEntries.addAll(walletForm.getNodeEntry(KeyPurpose.CHANGE).getChildren());
            List<Entry> utxoEntries = walletForm.getWalletUtxosEntry().getChildren();
            Wallet labelWallet = wallet.resolveMasterWallet();
            Map<Sha256Hash, BlockTransaction> walletTransactions = labelWallet.getWalletTransactions();
            Set<Sha256Hash> spendingTxids = labelWallet.getWalletTxos().keySet().stream().filter(BlockTransactionHashIndex::isSpent)
                    .map(txo -> txo.getSpentBy().getHash()).collect(Collectors.toSet());

            for(ImportLabel label : labels) {
                if(label.origin != null && !Origin.fromString(label.origin).equals(origin)) {
                    continue;
                }

                if(label.type == Type.xpub) {
                    for(Keystore keystore : wallet.getKeystores()) {
                        if(keystore.getExtendedPublicKey() != null && keystore.getExtendedPublicKey().toString().equals(label.ref)) {
                            updateKeystoreLabel(wallet, keystore, label.label, changedWalletKeystores);
                        }
                    }
                }

                if(label.type == Type.spscan) {
                    for(Keystore keystore : wallet.getKeystores()) {
                        if(keystore.getSilentPaymentScanAddress() != null && keystore.getSilentPaymentScanAddress().toKeyString().equals(label.ref)) {
                            updateKeystoreLabel(wallet, keystore, label.label, changedWalletKeystores);
                        }
                    }
                }

                if(label.type == Type.tx) {
                    Map<Currency, BigDecimal> rates = label.getRates();
                    for(Entry entry : transactionEntries) {
                        if(entry instanceof TransactionEntry transactionEntry) {
                            BlockTransaction blkTx = transactionEntry.getBlockTransaction();
                            if(blkTx.getHashAsString().equals(label.ref)) {
                                if(label.label != null && !label.label.isBlank()) {
                                    transactionEntry.getBlockTransaction().setLabel(label.label);
                                    transactionEntry.labelProperty().set(label.label);
                                    addChangedEntry(changedWalletEntries, entry);
                                }

                                Map<FiatRate.Key, FiatRate> changedRates = changedWalletFiatRates.computeIfAbsent(labelWallet, w -> new HashMap<>());
                                for(Map.Entry<Currency, BigDecimal> rate : rates.entrySet()) {
                                    changedRates.putAll(fiatValues.importRate(wallet, blkTx, rate.getValue(), exchangeSource, rate.getKey()));
                                }
                            }
                        }
                    }
                }

                if(label.type == Type.addr) {
                    for(Entry addressEntry : addressEntries) {
                        if(addressEntry instanceof NodeEntry nodeEntry) {
                            WalletNode addressNode = nodeEntry.getNode();
                            if(addressNode.getAddress().toString().equals(label.ref)) {
                                nodeEntry.getNode().setLabel(label.label);
                                nodeEntry.labelProperty().set(label.label);
                                addChangedEntry(changedWalletEntries, addressEntry);
                            }
                        }
                    }
                }

                if(label.type == Type.output || label.type == Type.input) {
                    for(Entry entry : transactionEntries) {
                        for(Entry hashIndexEntry : entry.getChildren()) {
                            if(hashIndexEntry instanceof TransactionHashIndexEntry txioEntry) {
                                BlockTransactionHashIndex reference = txioEntry.getHashIndex();
                                if((label.type == Type.output && txioEntry.getType() == HashIndexEntry.Type.OUTPUT && reference.toString().equals(label.ref))
                                        || (label.type == Type.input && txioEntry.getType() == HashIndexEntry.Type.INPUT && reference.toString().equals(label.ref))) {
                                    if(label.label != null && !label.label.isBlank()) {
                                        reference.setLabel(label.label);
                                        txioEntry.labelProperty().set(label.label);
                                        addChangedEntry(changedWalletEntries, txioEntry);
                                    }

                                    if(label.type == Type.output && !reference.isSpent() && label.spendable != null) {
                                        if(!label.spendable && reference.getStatus() != Status.FROZEN) {
                                            reference.setStatus(Status.FROZEN);
                                            addChangedUtxo(changedWalletUtxoStatuses, txioEntry);
                                        } else if(label.spendable && reference.getStatus() == Status.FROZEN) {
                                            reference.setStatus(null);
                                            addChangedUtxo(changedWalletUtxoStatuses, txioEntry);
                                        }
                                    }
                                }
                            }
                        }
                    }
                    for(Entry addressEntry : addressEntries) {
                        for(Entry entry : addressEntry.getChildren()) {
                            updateHashIndexEntryLabel(label, entry);
                            for(Entry spentEntry : entry.getChildren()) {
                                updateHashIndexEntryLabel(label, spentEntry);
                            }
                        }
                    }
                    for(Entry entry : utxoEntries) {
                        updateHashIndexEntryLabel(label, entry);
                    }

                    //An output that is not the wallet's own takes a label where its transaction spends a coin of the wallet, which then paid it to another
                    HashIndex externalOutput = label.type == Type.output && label.label != null && !label.label.isBlank() ? getOutput(label.ref) : null;
                    BlockTransaction blkTx = externalOutput == null ? null : walletTransactions.get(externalOutput.getHash());
                    if(blkTx != null && blkTx.getTransaction() != null && spendingTxids.contains(externalOutput.getHash())
                            && externalOutput.getIndex() < blkTx.getTransaction().getOutputs().size()
                            && !labelWallet.isWalletTxo(blkTx.getTransaction().getOutputs().get((int)externalOutput.getIndex()))) {
                        String externalLabel = label.label.length() > Persistable.MAX_LABEL_LENGTH ? label.label.substring(0, Persistable.MAX_LABEL_LENGTH) : label.label;
                        labelWallet.setExternalOutputLabel(externalOutput, externalLabel);
                        changedWalletExternalOutputLabels.computeIfAbsent(labelWallet, w -> new LinkedHashMap<>()).put(externalOutput, externalLabel);
                    }
                }
            }
        }

        for(Map.Entry<Wallet, List<Keystore>> walletKeystores : changedWalletKeystores.entrySet()) {
            Wallet wallet = walletKeystores.getKey();
            Storage storage = AppServices.get().getOpenWallets().get(wallet);
            EventManager.get().post(new KeystoreLabelsChangedEvent(wallet, wallet, storage.getWalletId(wallet), walletKeystores.getValue()));
        }

        for(Map.Entry<Wallet, List<Entry>> walletEntries : changedWalletEntries.entrySet()) {
            EventManager.get().post(new WalletEntryLabelsChangedEvent(walletEntries.getKey(), walletEntries.getValue(), false));
        }

        for(Map.Entry<Wallet, List<BlockTransactionHashIndex>> walletUtxos : changedWalletUtxoStatuses.entrySet()) {
            EventManager.get().post(new WalletUtxoStatusChangedEvent(walletUtxos.getKey(), walletUtxos.getValue()));
        }

        for(Map.Entry<Wallet, Map<HashIndex, String>> walletExternalOutputLabels : changedWalletExternalOutputLabels.entrySet()) {
            EventManager.get().post(new WalletExternalOutputLabelsChangedEvent(walletExternalOutputLabels.getKey(), walletExternalOutputLabels.getValue()));
        }

        for(Map.Entry<Wallet, Map<FiatRate.Key, FiatRate>> walletFiatRates : changedWalletFiatRates.entrySet()) {
            if(!walletFiatRates.getValue().isEmpty()) {
                EventManager.get().post(new WalletFiatRatesChangedEvent(walletFiatRates.getKey(), walletFiatRates.getValue()));
            }
        }

        return walletForms.get(0).getWallet();
    }

    private static void updateKeystoreLabel(Wallet wallet, Keystore keystore, String label, Map<Wallet, List<Keystore>> changedWalletKeystores) {
        //Keystore labels are length constrained and must be unique, and an invalid label renders the wallet file unopenable
        String previousLabel = keystore.getLabel();
        keystore.setLabel(label.length() > Keystore.MAX_LABEL_LENGTH ? label.substring(0, Keystore.MAX_LABEL_LENGTH) : label);

        if(wallet.containsDuplicateKeystoreLabels()) {
            log.warn("Not importing keystore label of " + label + " for " + previousLabel + " as it duplicates another keystore label");
            keystore.setLabel(previousLabel);
            return;
        }

        List<Keystore> changedKeystores = changedWalletKeystores.computeIfAbsent(wallet, w -> new ArrayList<>());
        changedKeystores.add(keystore);
    }

    private static HashIndex getOutput(String ref) {
        int separator = ref.indexOf(':');
        if(separator == 64 && Utils.isHex(ref.substring(0, separator))) {
            try {
                long index = Long.parseLong(ref.substring(separator + 1));
                if(index >= 0) {
                    return new HashIndex(Sha256Hash.wrap(ref.substring(0, separator)), index);
                }
            } catch(NumberFormatException e) {
                //not an output reference
            }
        }

        return null;
    }

    private static void updateHashIndexEntryLabel(ImportLabel label, Entry entry) {
        if(entry instanceof HashIndexEntry hashIndexEntry) {
            BlockTransactionHashIndex reference = hashIndexEntry.getHashIndex();
            if((label.type == Type.output && hashIndexEntry.getType() == HashIndexEntry.Type.OUTPUT && reference.toString().equals(label.ref))
                    || (label.type == Type.input && hashIndexEntry.getType() == HashIndexEntry.Type.INPUT && reference.toString().equals(label.ref))) {
                if(label.label != null && !label.label.isBlank()) {
                    hashIndexEntry.labelProperty().set(label.label);
                }
            }
        }
    }

    private static void addChangedEntry(Map<Wallet, List<Entry>> changedEntries, Entry entry) {
        List<Entry> entries = changedEntries.computeIfAbsent(entry.getOwningWallet(), wallet -> new ArrayList<>());
        entries.add(entry);
    }

    private static void addChangedUtxo(Map<Wallet, List<BlockTransactionHashIndex>> changedUtxos, TransactionHashIndexEntry utxoEntry) {
        List<BlockTransactionHashIndex> utxos = changedUtxos.computeIfAbsent(utxoEntry.getOwningWallet(), w -> new ArrayList<>());
        utxos.add(utxoEntry.getHashIndex());
    }

    @Override
    public boolean isWalletImportScannable() {
        return true;
    }

    @Override
    public boolean exportsAllWallets() {
        return true;
    }

    private Long getFee(Wallet wallet, BlockTransaction blockTransaction) {
        long fee = 0L;
        for(TransactionInput txInput : blockTransaction.getTransaction().getInputs()) {
            if(txInput.isCoinBase()) {
                return 0L;
            }

            BlockTransaction inputTx = wallet.getWalletTransaction(txInput.getOutpoint().getHash());
            if(inputTx == null || inputTx.getTransaction().getOutputs().size() <= txInput.getOutpoint().getIndex()) {
                return null;
            }
            TransactionOutput spentOutput = inputTx.getTransaction().getOutputs().get((int)txInput.getOutpoint().getIndex());
            fee += spentOutput.getValue();
        }

        for(TransactionOutput txOutput : blockTransaction.getTransaction().getOutputs()) {
            fee -= txOutput.getValue();
        }

        return fee;
    }

    /**
     * Returns the rates of the transaction of the given reference in the order of their currency codes: each rate stored for it, and otherwise in the fiat currency
     * the rate the exchange source has for it.
     */
    private Map<Currency, FiatValues.Rate> getRates(Map<Sha256Hash, Map<Currency, FiatValues.Rate>> storedRates, BlockTransactionHash ref, ExchangeSource exchangeSource,
                                                    Currency fiatCurrency) {
        Map<Currency, FiatValues.Rate> rates = new TreeMap<>(Comparator.comparing(Currency::getCurrencyCode));
        rates.putAll(storedRates.getOrDefault(ref.getHash(), Map.of()));
        if(fiatCurrency != null && !rates.containsKey(fiatCurrency)) {
            FiatValues.Rate sourceRate = fiatValues.getSourceRate(ref, exchangeSource, fiatCurrency);
            if(sourceRate != null) {
                rates.put(fiatCurrency, sourceRate);
            }
        }

        return rates;
    }

    private static Map<Currency, BigDecimal> getRate(Map<Currency, FiatValues.Rate> rates) {
        Map<Currency, BigDecimal> rate = new LinkedHashMap<>();
        for(Map.Entry<Currency, FiatValues.Rate> entry : rates.entrySet()) {
            //A stored rate is written in full so that it is read back as it is, where the fiat value of a large amount changes with a rate rounded for the currency
            boolean stored = entry.getValue().source() != null;
            rate.put(entry.getKey(), stored ? entry.getValue().rate().stripTrailingZeros() : FiatValues.round(entry.getValue().rate(), entry.getKey()));
        }

        return rate.isEmpty() ? null : rate;
    }

    private static Map<Currency, BigDecimal> getFiatValue(Map<Currency, FiatValues.Rate> rates, long value) {
        Map<Currency, BigDecimal> fiatValue = new LinkedHashMap<>();
        for(Map.Entry<Currency, FiatValues.Rate> entry : rates.entrySet()) {
            fiatValue.put(entry.getKey(), FiatValues.getValue(entry.getValue().rate(), value, entry.getKey()));
        }

        return fiatValue.isEmpty() ? null : fiatValue;
    }

    private enum Type {
        tx, addr, pubkey, input, output, xpub, spscan
    }

    private static class Label {
        public Label() {
            //required for Gson deserialization
        }

        public Label(Type type, String ref, String label, String origin, Boolean spendable) {
            this.type = type;
            this.ref = ref;
            this.label = label;
            this.origin = origin;
            this.spendable = spendable;
        }

        Type type;
        String ref;
        String label;
        String origin;
        Boolean spendable;
    }

    private static class ImportLabel extends Label {
        public ImportLabel() {
            //required for Gson deserialization
        }

        public ImportLabel(String ref, String label) {
            super(Type.tx, ref, label, null, null);
        }

        //Held as it was read: a rate that cannot be used is then ignored on its own, where one that could not be read into a type would lose the label of its record
        JsonElement rate;

        /**
         * Returns the rates of the record that can be stored, each at the scale a rate is stored at.
         */
        Map<Currency, BigDecimal> getRates() {
            Map<Currency, BigDecimal> rates = new LinkedHashMap<>();
            if(rate != null && rate.isJsonObject()) {
                for(Map.Entry<String, JsonElement> entry : rate.getAsJsonObject().entrySet()) {
                    try {
                        String number = entry.getValue().isJsonPrimitive() ? entry.getValue().getAsString() : null;
                        if(number != null && number.length() <= MAX_RATE_LENGTH) {
                            rates.put(Currency.getInstance(entry.getKey()), FiatRate.normalise(new BigDecimal(number)));
                        }
                    } catch(Exception e) {
                        //Not a rate in a currency, which loses neither the other rates of the record nor its label
                    }
                }
            }

            return rates;
        }
    }

    private static class TransactionLabel extends Label {
        public TransactionLabel(String ref, String label, String origin, Integer height, Date time, Long fee, Long value, Map<Currency, BigDecimal> rate) {
            super(Type.tx, ref, label, origin, null);
            this.height = height;
            this.time = time;
            this.fee = fee;
            this.value = value;
            this.rate = rate;
        }

        Integer height;
        Date time;
        Long fee;
        Long value;
        Map<Currency, BigDecimal> rate;
    }

    private static class AddressLabel extends Label {
        public AddressLabel(String ref, String label, String origin, String keypath, List<Integer> heights) {
            super(Type.addr, ref, label, origin, null);
            this.keypath = keypath;
            this.heights = heights;
        }

        String keypath;
        List<Integer> heights;
    }

    private static class InputOutputLabel extends Label {
        public InputOutputLabel(Type type, String ref, String label, String origin, Boolean spendable, String keypath, Long value, Integer height, Date time, Map<Currency, BigDecimal> fmv) {
            super(type, ref, label, origin, spendable);
            this.keypath = keypath;
            this.value = value;
            this.height = height;
            this.time = time;
            this.fmv = fmv;
        }

        String keypath;
        Long value;
        Integer height;
        Date time;
        Map<Currency, BigDecimal> fmv;
    }

    public static class GsonUTCDateAdapter implements JsonSerializer<Date>, JsonDeserializer<Date> {
        private final DateFormat dateFormat;

        public GsonUTCDateAdapter() {
            dateFormat = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'");
            dateFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
        }

        @Override
        public JsonElement serialize(Date src, java.lang.reflect.Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(dateFormat.format(src));
        }

        @Override
        public Date deserialize(JsonElement json, java.lang.reflect.Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            try {
                return dateFormat.parse(json.getAsString());
            } catch (ParseException e) {
                throw new JsonParseException(e);
            }
        }
    }

    private static class Origin {
        private static final Pattern KEY_ORIGIN_PATTERN = Pattern.compile("\\[([A-Fa-f0-9]{8})([/\\d'hH]+)?\\]");

        private ScriptType scriptType;
        private Set<KeyDerivation> keyDerivations;

        @Override
        public final boolean equals(Object o) {
            if(this == o) {
                return true;
            }
            if(!(o instanceof Origin origin)) {
                return false;
            }

            return scriptType == origin.scriptType && keyDerivations.equals(origin.keyDerivations);
        }

        @Override
        public int hashCode() {
            int result = Objects.hashCode(scriptType);
            result = 31 * result + keyDerivations.hashCode();
            return result;
        }

        public static Origin fromOutputDescriptor(OutputDescriptor outputDescriptor) {
            Origin origin = new Origin();
            origin.scriptType = outputDescriptor.getScriptType();
            origin.keyDerivations = Stream.concat(outputDescriptor.getExtendedPublicKeysMap().values().stream(), outputDescriptor.getSilentPaymentScanAddresses().values().stream())
                    .map(keyDerivation -> new KeyDerivation(keyDerivation.getMasterFingerprint(), KeyDerivation.writePath(keyDerivation.getDerivation())))
                    .collect(Collectors.toCollection(HashSet::new));
            return origin;
        }

        public static Origin fromString(String strOrigin) {
            Origin origin = new Origin();
            origin.scriptType = OutputDescriptor.isSilentPaymentDescriptor(strOrigin) ? ScriptType.P2TR : ScriptType.fromDescriptor(strOrigin);
            origin.keyDerivations = new HashSet<>();
            Matcher keyOriginMatcher = KEY_ORIGIN_PATTERN.matcher(strOrigin);
            while(keyOriginMatcher.find()) {
                byte[] masterFingerprintBytes = keyOriginMatcher.group(1) != null ? Utils.hexToBytes(keyOriginMatcher.group(1)) : new byte[4];
                origin.keyDerivations.add(new KeyDerivation(Utils.bytesToHex(masterFingerprintBytes), KeyDerivation.writePath(KeyDerivation.parsePath(keyOriginMatcher.group(2)))));
            }
            return origin;
        }
    }
}
