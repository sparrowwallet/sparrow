package com.sparrowwallet.sparrow.io;

import com.csvreader.CsvWriter;
import com.sparrowwallet.drongo.BitcoinUnit;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.TransactionInput;
import com.sparrowwallet.drongo.protocol.TransactionOutput;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletModel;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.net.ExchangeSource;
import com.sparrowwallet.sparrow.net.HistoricalRateCache;
import com.sparrowwallet.sparrow.wallet.Entry;
import com.sparrowwallet.sparrow.wallet.FiatValues;
import com.sparrowwallet.sparrow.wallet.TransactionEntry;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import com.sparrowwallet.sparrow.wallet.WalletTransactionsEntry;

import java.io.IOException;
import java.math.BigDecimal;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Supplier;

public class WalletTransactions implements WalletExport {
    public static final DateFormat DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");

    private final WalletForm walletForm;
    private final HistoricalRateCache historicalRateCache;
    private final FiatValues fiatValues;

    static {
        DATE_FORMAT.setTimeZone(TimeZone.getTimeZone("UTC"));
    }

    public WalletTransactions(WalletForm walletForm) {
        this(walletForm, HistoricalRateCache.get(), AppServices::getFiatCurrencyExchangeRate);
    }

    WalletTransactions(WalletForm walletForm, HistoricalRateCache historicalRateCache, Supplier<CurrencyRate> currentRate) {
        this.walletForm = walletForm;
        this.historicalRateCache = historicalRateCache;
        this.fiatValues = new FiatValues(historicalRateCache, currentRate);
    }

    @Override
    public String getName() {
        return "Transactions";
    }

    @Override
    public WalletModel getWalletModel() {
        return WalletModel.TRANSACTIONS;
    }

    @Override
    public void exportWallet(Wallet wallet, OutputStream outputStream, String password) throws ExportException {
        WalletTransactionsEntry walletTransactionsEntry = walletForm.getWalletTransactionsEntry();

        ExchangeSource exchangeSource = Config.get().getExchangeSource();
        if(Config.get().getExchangeSource() == null) {
            exchangeSource = ExchangeSource.COINGECKO;
        }

        Currency fiatCurrency = (exchangeSource == ExchangeSource.NONE || !AppServices.onlineProperty().get() ? null : Config.get().getFiatCurrency());
        if(fiatCurrency != null && !walletTransactionsEntry.getChildren().isEmpty()) {
            historicalRateCache.update(exchangeSource, fiatCurrency);
        }

        BitcoinUnit bitcoinUnit = Config.get().getBitcoinUnit();
        if(bitcoinUnit == null || bitcoinUnit.equals(BitcoinUnit.AUTO)) {
            bitcoinUnit = walletForm.getWallet().getAutoUnit();
        }

        try {
            CsvWriter writer = new CsvWriter(outputStream, ',', StandardCharsets.UTF_8);

            writer.write("Date (UTC)");
            writer.write("Label");
            writer.write("Value (" + bitcoinUnit.getLabel() + ")");
            writer.write("Balance (" + bitcoinUnit.getLabel() + ")");
            writer.write("Fee (" + bitcoinUnit.getLabel() + ")");
            if(fiatCurrency != null) {
                writer.write("Value (" + fiatCurrency.getCurrencyCode() + ")");
                writer.write("Cost Basis (" + fiatCurrency.getCurrencyCode() + ")");
                writer.write("Gain (" + fiatCurrency.getCurrencyCode() + ")");
            }
            writer.write("Txid");
            writer.endRecord();

            Map<Sha256Hash, FiatValues.Disposal> disposals = Map.of();
            if(fiatCurrency != null) {
                disposals = fiatValues.getDisposals(walletTransactionsEntry.getWallet(), exchangeSource, fiatCurrency);
            }

            for(Entry entry : walletTransactionsEntry.getChildren()) {
                TransactionEntry txEntry = (TransactionEntry)entry;
                writer.write(txEntry.getBlockTransaction().getDate() == null ? "Unconfirmed" : DATE_FORMAT.format(txEntry.getBlockTransaction().getDate()));
                writer.write(txEntry.getLabel());
                writer.write(getCoinValue(bitcoinUnit, txEntry.getValue()));
                writer.write(getCoinValue(bitcoinUnit, txEntry.getBalance()));
                Long fee = getFee(wallet, txEntry.getBlockTransaction());
                writer.write(fee == null ? "" : getCoinValue(bitcoinUnit, fee));
                if(fiatCurrency != null) {
                    //The value is that of the rate stored for the transaction where there is one, as it is in the transactions table
                    FiatValues.Rate rate = fiatValues.getRate(txEntry.getWallet(), txEntry.getBlockTransaction(), exchangeSource, fiatCurrency);
                    writer.write(rate == null ? "" : getFiatValue(FiatValues.getValue(rate.rate(), txEntry.getValue(), fiatCurrency)));
                    //A transaction that spent coins of the wallet has the cost of what left the wallet in it, and the gain made on that
                    FiatValues.Disposal disposal = disposals.get(txEntry.getBlockTransaction().getHash());
                    writer.write(disposal == null ? "" : getFiatValue(disposal.costBasis()));
                    writer.write(disposal == null || disposal.gain() == null ? "" : getFiatValue(disposal.gain()));
                }
                writer.write(txEntry.getBlockTransaction().getHash().toString());
                writer.endRecord();
            }

            if(fiatCurrency != null) {
                writer.endRecord();
                writer.writeComment(" Historical " + fiatCurrency.getCurrencyCode() + " values are taken from daily rates and should only be considered as approximate.");
                writer.writeComment(" The cost basis and gain of a transaction are those of the amount that left the wallet in it" +
                        " at the average rate the coins it spent were acquired at.");
            }

            writer.close();
        } catch(IOException e) {
            throw new ExportException("Error writing transactions CSV", e);
        } catch(ConcurrentModificationException e) {
            //The cost basis follows from the coins of every account of the wallet, one of which is taking a change to its coins
            throw new ExportException("The wallet is being updated. Try exporting the transactions again.", e);
        }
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

    private String getCoinValue(BitcoinUnit bitcoinUnit, Long value) {
        UnitFormat format = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();
        return BitcoinUnit.BTC.equals(bitcoinUnit) ? format.tableFormatBtcValue(value) : String.format(Locale.ENGLISH, "%d", value);
    }

    private String getFiatValue(BigDecimal value) {
        UnitFormat format = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();
        return format.tableFormatCurrencyValue(value);
    }

    @Override
    public String getWalletExportDescription() {
        return "Exports a CSV file containing dates and values of the transactions in this wallet. Additionally, if a fiat currency has been configured, " +
                "the fiat value on the day they were first included in the blockchain, and the cost basis and gain of the amounts spent.";
    }

    @Override
    public String getExportFileExtension(Wallet wallet) {
        return "csv";
    }

    @Override
    public boolean isWalletExportScannable() {
        return false;
    }

    @Override
    public boolean walletExportRequiresDecryption() {
        return false;
    }
}
