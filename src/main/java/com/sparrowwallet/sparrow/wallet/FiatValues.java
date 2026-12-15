package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHash;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.net.ExchangeSource;
import com.sparrowwallet.sparrow.net.HistoricalRateCache;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Currency;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The fiat rates and values of wallet transactions.
 *
 * The rate of a transaction is the rate stored for it in the wallet where there is one. Otherwise it is the daily rate of the exchange source for the UTC day
 * the transaction was confirmed on, or the current rate where it is unconfirmed or was confirmed today.
 */
public class FiatValues {
    private static final int DEFAULT_FRACTION_DIGITS = 2;
    //A rate that has not been replaced for two periods of the rates service is not recorded as the rate at the time, as the service has stopped or is failing
    private static final Duration MAX_CURRENT_RATE_AGE = Duration.ofSeconds(2L * AppServices.RATES_PERIOD_SECS);

    private final HistoricalRateCache historicalRateCache;
    private final Supplier<CurrencyRate> currentRate;

    public FiatValues() {
        this(HistoricalRateCache.get(), AppServices::getFiatCurrencyExchangeRate);
    }

    public FiatValues(HistoricalRateCache historicalRateCache, Supplier<CurrencyRate> currentRate) {
        this.historicalRateCache = historicalRateCache;
        this.currentRate = currentRate;
    }

    /**
     * Returns the exchange source rates are taken from, which is the one the current rate is requested from until a source has been selected.
     */
    public static ExchangeSource getExchangeSource() {
        return Config.get().getExchangeSource() == null ? AppServices.DEFAULT_EXCHANGE_SOURCE : Config.get().getExchangeSource();
    }

    /**
     * Returns the currency fiat values are shown in, or null where they are not shown.
     * Until a currency has been selected this is the currency the current rate is requested in, whether or not a rate has arrived yet.
     */
    public static Currency getCurrency() {
        if(getExchangeSource() == ExchangeSource.NONE) {
            return null;
        }

        return Config.get().getFiatCurrency() == null ? AppServices.DEFAULT_FIAT_CURRENCY : Config.get().getFiatCurrency();
    }

    /**
     * Returns the price of one bitcoin in the given currency for a transaction of the given wallet, or null where there is none.
     */
    public Rate getRate(Wallet wallet, BlockTransactionHash blockTransaction, ExchangeSource exchangeSource, Currency currency) {
        FiatRate fiatRate = wallet.getFiatRate(blockTransaction.getHash(), currency);
        return fiatRate != null ? new Rate(fiatRate.rate(), fiatRate.source(), null) : getSourceRate(blockTransaction, exchangeSource, currency);
    }

    /**
     * Returns the price of one bitcoin the exchange source has for a transaction, whatever rate is stored for it, or null where the source has none.
     */
    public Rate getSourceRate(BlockTransactionHash blockTransaction, ExchangeSource exchangeSource, Currency currency) {
        //The day is determined once, so that the rate returned is that of the day it is returned with
        LocalDate day = historicalRateCache.getEndedDay(blockTransaction.getDate());
        Double rate;
        if(day != null) {
            rate = historicalRateCache.getDailyRate(exchangeSource, currency, day);
        } else {
            //The current rate is that of the currency last selected, and is only a rate for the transaction if that is the currency asked for
            CurrencyRate currencyRate = currentRate.get();
            rate = currencyRate != null && currency.equals(currencyRate.getCurrency()) ? currencyRate.getBtcRate() : null;
        }

        return HistoricalRateCache.isValidRate(rate) ? new Rate(BigDecimal.valueOf(rate), null, day) : null;
    }

    /**
     * Stores the current rate for each transaction the wallet has first seen while it is unconfirmed, which is the rate at about the time it was made.
     * A transaction first seen once confirmed has none stored, as the current rate is not that of its time. No rate already stored for a transaction is replaced,
     * and none is stored where there is no current rate in the currency, or it was last retrieved too long ago to be the current rate.
     *
     * @param previousWallet the wallet as it was before the transactions now first seen were added to it
     * @param currency the currency fiat values are shown in, or null where they are not shown
     * @return the rates stored, keyed by transaction and currency, which is empty where none were
     */
    public static Map<FiatRate.Key, FiatRate> recordRates(Wallet wallet, Wallet previousWallet, CurrencyRate currentRate, Currency currency, Instant now) {
        Map<FiatRate.Key, FiatRate> recordedRates = new HashMap<>();
        if(currency != null && currentRate != null && currency.equals(currentRate.getCurrency()) && HistoricalRateCache.isValidRate(currentRate.getBtcRate())
                && !currentRate.getFetched().isBefore(now.minus(MAX_CURRENT_RATE_AGE))) {
            try {
                FiatRate fiatRate = new FiatRate(BigDecimal.valueOf(currentRate.getBtcRate()), FiatRate.Source.RECORDED);
                for(BlockTransaction blockTransaction : wallet.getTransactions().values()) {
                    Sha256Hash txid = blockTransaction.getHash();
                    if(blockTransaction.getHeight() <= 0 && !previousWallet.getTransactions().containsKey(txid) && wallet.getFiatRate(txid, currency) == null) {
                        wallet.setFiatRate(txid, currency, fiatRate);
                        recordedRates.put(new FiatRate.Key(txid, currency), fiatRate);
                    }
                }
            } catch(IllegalArgumentException e) {
                //A current rate too small to be told apart from zero at the scale rates are stored at is not the rate of a transaction
            }
        }

        return Collections.unmodifiableMap(recordedRates);
    }

    /**
     * Removes the rates stored by {@link #recordRates} for transactions the wallet no longer holds, where no other wallet of its master wallet holds them either.
     *
     * @param txids the transactions the wallet held, and no longer does
     * @return the rates removed, keyed by transaction and currency with a null rate for each, which is empty where none were
     */
    public static Map<FiatRate.Key, FiatRate> removeRecordedRates(Wallet wallet, Set<Sha256Hash> txids) {
        Map<FiatRate.Key, FiatRate> removedRates = new HashMap<>();
        if(!txids.isEmpty()) {
            Wallet masterWallet = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
            List<Wallet> wallets = new ArrayList<>(masterWallet.getChildWallets());
            wallets.add(masterWallet);
            List<FiatRate.Key> keys = wallet.getFiatRates().entrySet().stream()
                    .filter(entry -> entry.getValue().source() == FiatRate.Source.RECORDED && txids.contains(entry.getKey().txid())
                            && wallets.stream().noneMatch(held -> held.getTransactions().containsKey(entry.getKey().txid()))).map(Map.Entry::getKey).toList();
            for(FiatRate.Key key : keys) {
                wallet.getFiatRates().remove(key);
                removedRates.put(key, null);
            }
        }

        return Collections.unmodifiableMap(removedRates);
    }

    /**
     * Applies the fiat value entered for a transaction of the given net amount, storing the rate it implies as one set by the user. The sign of the value is ignored.
     * No value (null) removes the rate stored for the transaction, whatever its source, and so does the value at the rate of the exchange source.
     * A value left as it was shown when it was entered changes nothing, whatever the rates have become since, so that no rate is stored or removed where nothing was entered.
     *
     * @param shownValue the fiat value shown for the transaction when the value was entered, or null where none was
     * @return the rates changed, keyed by transaction and currency with a null rate for one removed, which is empty where nothing changed
     * @throws IllegalArgumentException if no rate that can be stored follows from the value and the amount
     */
    public Map<FiatRate.Key, FiatRate> setValue(Wallet wallet, BlockTransaction blockTransaction, long amount, BigDecimal value, BigDecimal shownValue, ExchangeSource exchangeSource, Currency currency) {
        FiatRate.Key key = new FiatRate.Key(blockTransaction.getHash(), currency);
        FiatRate storedRate = wallet.getFiatRate(key.txid(), currency);
        FiatRate fiatRate = null;
        if(value != null) {
            if(shownValue != null && value.abs().compareTo(shownValue.abs()) == 0) {
                return Map.of();
            }

            Rate sourceRate = getSourceRate(blockTransaction, exchangeSource, currency);
            if(sourceRate == null || getValue(sourceRate.rate(), amount, currency).abs().compareTo(value.abs()) != 0) {
                fiatRate = FiatRate.fromValue(value, amount, FiatRate.Source.USER);
            }
        }

        if(Objects.equals(fiatRate, storedRate)) {
            return Map.of();
        }

        wallet.setFiatRate(key.txid(), currency, fiatRate);
        return Collections.singletonMap(key, fiatRate);
    }

    /**
     * Applies a rate read from a labels file for a transaction. A file also has the rates its writer took from an exchange source, so the rate is stored as an imported rate
     * unless it is the daily rate of the exchange source for the transaction, at the decimal places it was written with. Whether it is does not depend on the amounts of the
     * transaction: two rates can give the same fiat value for its net amount in the wallet and different ones for the amounts it moved.
     * The daily rate of the day after the transaction is taken for its daily rate too, as earlier releases wrote the rate of the local day of a transaction,
     * which is the rate of its UTC day or of the day after.
     * A rate set by the user, or recorded when the transaction was first seen, is not replaced. An imported rate is, and is removed by the daily rate of the exchange source.
     *
     * @param rate a rate that can be stored, as {@link FiatRate#normalise} returns
     * @return the rates changed, keyed by transaction and currency with a null rate for one removed, which is empty where nothing changed
     */
    public Map<FiatRate.Key, FiatRate> importRate(Wallet wallet, BlockTransactionHash blockTransaction, BigDecimal rate, ExchangeSource exchangeSource, Currency currency) {
        FiatRate.Key key = new FiatRate.Key(blockTransaction.getHash(), currency);
        FiatRate storedRate = wallet.getFiatRate(key.txid(), currency);
        //The rate of the file may be the daily rate another wallet had for the transaction, which is no better than the rate set or recorded for it here
        if(storedRate == null || storedRate.source() == FiatRate.Source.IMPORTED) {
            FiatRate fiatRate = new FiatRate(rate, FiatRate.Source.IMPORTED);
            //The current rate is the rate of no transaction, so only a transaction with a daily rate has a rate of the exchange source the file could have
            Rate sourceRate = getSourceRate(blockTransaction, exchangeSource, currency);
            boolean dailyRate = false;
            if(sourceRate != null && sourceRate.day() != null) {
                //A rate is written with the decimal places of its currency at least
                int decimalPlaces = Math.max(fiatRate.rate().stripTrailingZeros().scale(), getFractionDigits(currency));
                for(LocalDate day : List.of(sourceRate.day(), sourceRate.day().plusDays(1))) {
                    Double heldRate = historicalRateCache.getDailyRate(exchangeSource, currency, day);
                    BigDecimal writtenRate = HistoricalRateCache.isValidRate(heldRate) ? BigDecimal.valueOf(heldRate).setScale(decimalPlaces, RoundingMode.HALF_UP) : null;
                    dailyRate |= writtenRate != null && writtenRate.compareTo(fiatRate.rate()) == 0;
                }
            }

            if(!dailyRate) {
                if(!fiatRate.equals(storedRate)) {
                    wallet.setFiatRate(key.txid(), currency, fiatRate);
                    return Collections.singletonMap(key, fiatRate);
                }
            } else if(storedRate != null) {
                wallet.removeFiatRate(key.txid(), currency);
                return Collections.singletonMap(key, null);
            }
        }

        return Map.of();
    }

    /**
     * Returns the acquisition rate of the transactions of the wallet file the given wallet is in, keyed by txid: the price of one bitcoin at which the coins a transaction
     * gave the wallet were acquired. The cost basis of a coin is its amount at the acquisition rate of the transaction that created it.
     *
     * A transaction that spends no coin of the wallet gives it coins at the rate of the transaction. One that spends coins of the wallet passes their cost basis on,
     * and the coins it returns to the wallet share it in proportion to their amounts. Change then has the cost of the coins it is the change of, and not the rate of the
     * day they were spent on. Where such a transaction returns more than it spent of the wallet's, as one that another party added inputs to can, the excess is
     * acquired at the rate of the transaction. The wallet is every account of the wallet file, so that a transfer between accounts keeps its cost basis.
     *
     * A transaction has no acquisition rate where a rate it depends on is not known, and nor then does any transaction that spends the coins it gave the wallet.
     */
    public Map<Sha256Hash, AcquisitionRate> getAcquisitionRates(Wallet wallet, ExchangeSource exchangeSource, Currency currency) {
        return getAcquisitionRates(getWalletCoins(wallet), exchangeSource, currency);
    }

    /**
     * Returns what left the wallet file in the transactions that spent coins of the account the given wallet is of, keyed by txid, with its cost basis and the gain made on it.
     *
     * The coins a transaction spends are one pool, of which the part not returned to the wallet left it at the average rate the pool was acquired at. The fee is part
     * of what left. A transaction that returns to the wallet all it spent of the wallet's, or more, has none. Nor has one for which that average rate is not known.
     * A transfer between the accounts of the wallet file then has a gain on its fee alone. Where coins of more than one account are spent in a transaction,
     * what left is shared between the accounts in proportion to the amounts they spent, so that it is counted once across them.
     */
    public Map<Sha256Hash, Disposal> getDisposals(Wallet wallet, ExchangeSource exchangeSource, Currency currency) {
        WalletCoins walletCoins = getWalletCoins(wallet);
        Map<Sha256Hash, AcquisitionRate> acquisitionRates = getAcquisitionRates(walletCoins, exchangeSource, currency);
        Set<HashIndex> accountTxos = new HashSet<>();
        wallet.resolveMasterWallet().getWalletTxos().keySet().forEach(txo -> accountTxos.add(new HashIndex(txo.getHash(), txo.getIndex())));

        Map<Sha256Hash, Disposal> disposals = new HashMap<>();
        for(Map.Entry<Sha256Hash, List<BlockTransactionHashIndex>> spentEntry : walletCoins.spentTxos().entrySet()) {
            Sha256Hash txid = spentEntry.getKey();
            List<BlockTransactionHashIndex> spent = spentEntry.getValue();
            long spentAmount = spent.stream().mapToLong(BlockTransactionHashIndex::getValue).sum();
            long accountAmount = spent.stream().filter(txo -> accountTxos.contains(new HashIndex(txo.getHash(), txo.getIndex())))
                    .mapToLong(BlockTransactionHashIndex::getValue).sum();
            long createdAmount = walletCoins.createdTxos().getOrDefault(txid, List.of()).stream().mapToLong(BlockTransactionHashIndex::getValue).sum();
            //The coins a transaction returns to the wallet are acquired at the average rate of those it spent, where it returns no more than it spent
            AcquisitionRate spentRate = acquisitionRates.get(txid);
            if(accountAmount > 0 && createdAmount < spentAmount && spentRate != null) {
                //The account's share is divided last, so that a share that is a whole number of satoshis is found as one
                BigDecimal accountLeft = BigDecimal.valueOf(spentAmount - createdAmount).multiply(BigDecimal.valueOf(accountAmount));
                BigDecimal amount = accountLeft.divide(BigDecimal.valueOf(spentAmount), MathContext.DECIMAL128);
                BigDecimal costBasis = round(spentRate.rate().multiply(amount).movePointLeft(8), currency);
                Rate rate = getRate(walletCoins.masterWallet(), walletCoins.transactions().get(txid), exchangeSource, currency);
                //The gain is the difference of the two amounts as they are shown, so that it can be had from them
                BigDecimal gain = rate == null ? null : round(rate.rate().multiply(amount).movePointLeft(8), currency).subtract(costBasis);
                disposals.put(txid, new Disposal(amount, costBasis, gain));
            }
        }

        return disposals;
    }

    /**
     * Returns the coins of every account of the wallet file the given wallet is in, by the transactions that created them and those that spent them.
     */
    private static WalletCoins getWalletCoins(Wallet wallet) {
        Wallet accountWallet = wallet.resolveMasterWallet();
        Wallet masterWallet = accountWallet.isMasterWallet() ? accountWallet : accountWallet.getMasterWallet();
        List<Wallet> accountWallets = new ArrayList<>(List.of(masterWallet));
        masterWallet.getChildWallets().stream().filter(childWallet -> !childWallet.isNested()).forEach(accountWallets::add);

        Map<Sha256Hash, BlockTransactionHash> transactions = new LinkedHashMap<>();
        Map<Sha256Hash, List<BlockTransactionHashIndex>> createdTxos = new HashMap<>();
        Map<Sha256Hash, List<BlockTransactionHashIndex>> spentTxos = new HashMap<>();
        Set<HashIndex> walletTxos = new HashSet<>();
        for(Wallet account : accountWallets) {
            for(BlockTransactionHashIndex txo : account.getWalletTxos().keySet()) {
                //A coin counted twice would have twice its share of the cost basis
                if(walletTxos.add(new HashIndex(txo.getHash(), txo.getIndex()))) {
                    transactions.putIfAbsent(txo.getHash(), txo);
                    createdTxos.computeIfAbsent(txo.getHash(), txid -> new ArrayList<>()).add(txo);
                    if(txo.isSpent()) {
                        transactions.putIfAbsent(txo.getSpentBy().getHash(), txo.getSpentBy());
                        spentTxos.computeIfAbsent(txo.getSpentBy().getHash(), txid -> new ArrayList<>()).add(txo);
                    }
                }
            }
        }

        return new WalletCoins(masterWallet, transactions, createdTxos, spentTxos);
    }

    private Map<Sha256Hash, AcquisitionRate> getAcquisitionRates(WalletCoins walletCoins, ExchangeSource exchangeSource, Currency currency) {
        Wallet masterWallet = walletCoins.masterWallet();
        Map<Sha256Hash, BlockTransactionHash> transactions = walletCoins.transactions();
        Map<Sha256Hash, List<BlockTransactionHashIndex>> createdTxos = walletCoins.createdTxos();
        Map<Sha256Hash, List<BlockTransactionHashIndex>> spentTxos = walletCoins.spentTxos();

        //A transaction follows those that created the coins it spends, however long the chain of them, so they are worked through without recursion
        Map<Sha256Hash, AcquisitionRate> acquisitionRates = new HashMap<>();
        Set<Sha256Hash> started = new HashSet<>();
        Set<Sha256Hash> finished = new HashSet<>();
        Deque<Sha256Hash> pending = new ArrayDeque<>();
        for(Sha256Hash walletTxid : transactions.keySet()) {
            pending.push(walletTxid);
            while(!pending.isEmpty()) {
                Sha256Hash txid = pending.peek();
                List<BlockTransactionHashIndex> spent = spentTxos.getOrDefault(txid, List.of());
                List<Sha256Hash> unfinished = spent.stream().map(BlockTransactionHash::getHash).filter(fundingTxid -> !finished.contains(fundingTxid)).distinct().toList();
                if(finished.contains(txid)) {
                    pending.pop();
                } else if(started.add(txid) && !unfinished.isEmpty()) {
                    unfinished.forEach(pending::push);
                } else {
                    //A transaction started before those it follows were finished cannot follow itself, so what is not finished by now has no rate
                    pending.pop();
                    finished.add(txid);
                    Rate rate = getRate(masterWallet, transactions.get(txid), exchangeSource, currency);
                    AcquisitionRate acquisitionRate = getAcquisitionRate(rate, spent, createdTxos.getOrDefault(txid, List.of()), acquisitionRates);
                    if(acquisitionRate != null) {
                        acquisitionRates.put(txid, acquisitionRate);
                    }
                }
            }
        }

        return acquisitionRates;
    }

    private static AcquisitionRate getAcquisitionRate(Rate rate, List<BlockTransactionHashIndex> spent, List<BlockTransactionHashIndex> created,
                                                      Map<Sha256Hash, AcquisitionRate> acquisitionRates) {
        if(spent.isEmpty()) {
            return rate == null ? null : new AcquisitionRate(rate.rate(), rate, false);
        }

        //The cost basis of the coins spent is kept as a price multiplied by satoshis, which is divided once
        BigDecimal spentBasis = BigDecimal.ZERO;
        for(BlockTransactionHashIndex txo : spent) {
            AcquisitionRate fundingRate = acquisitionRates.get(txo.getHash());
            if(fundingRate == null) {
                return null;
            }

            spentBasis = spentBasis.add(fundingRate.rate().multiply(BigDecimal.valueOf(txo.getValue())));
        }

        long spentAmount = spent.stream().mapToLong(BlockTransactionHashIndex::getValue).sum();
        long createdAmount = created.stream().mapToLong(BlockTransactionHashIndex::getValue).sum();
        if(createdAmount <= spentAmount && spentAmount > 0) {
            return new AcquisitionRate(spentBasis.divide(BigDecimal.valueOf(spentAmount), MathContext.DECIMAL128), null, true);
        } else if(createdAmount > spentAmount && rate != null) {
            //The wallet has more than it spent, and the excess was received at the rate of the transaction
            BigDecimal createdBasis = spentBasis.add(rate.rate().multiply(BigDecimal.valueOf(createdAmount - spentAmount)));
            return new AcquisitionRate(createdBasis.divide(BigDecimal.valueOf(createdAmount), MathContext.DECIMAL128), rate, true);
        }

        return null;
    }

    /**
     * Returns the fiat value of an amount in satoshis at the given rate, with the sign of the amount, rounded to the number of decimal places the currency is written with.
     */
    public static BigDecimal getValue(BigDecimal rate, long amount, Currency currency) {
        return round(rate.multiply(BigDecimal.valueOf(amount)).movePointLeft(8), currency);
    }

    public static BigDecimal round(BigDecimal value, Currency currency) {
        return value.setScale(getFractionDigits(currency), RoundingMode.HALF_UP);
    }

    /**
     * Returns the number of decimal places a fiat value in the currency is shown and entered with.
     */
    public static int getFractionDigits(Currency currency) {
        //A currency that is not money, such as a precious metal, has no number of decimal places of its own
        return currency.getDefaultFractionDigits() < 0 ? DEFAULT_FRACTION_DIGITS : currency.getDefaultFractionDigits();
    }

    /**
     * The price of one bitcoin for a transaction. A rate stored in the wallet has its source, which is null for a rate of the exchange source.
     * A daily rate of the exchange source has the UTC day it is the rate of, which is null for a stored rate and for the current rate.
     */
    public record Rate(BigDecimal rate, FiatRate.Source source, LocalDate day) {}

    /**
     * The price of one bitcoin at which the coins a transaction gave the wallet were acquired.
     *
     * @param transactionRate the rate of the transaction where the coins, or some part of them, were received in it, and otherwise null
     * @param carried whether the coins, or some part of them, have the cost basis of the coins of the wallet the transaction spent
     */
    public record AcquisitionRate(BigDecimal rate, Rate transactionRate, boolean carried) {}

    /**
     * What left the wallet in a transaction that spent coins of an account.
     *
     * @param amount the amount in satoshis that left the wallet, which is not a whole number where it is the share of one of several accounts that spent coins in the transaction
     * @param costBasis what that amount was acquired for
     * @param gain its value at the rate of the transaction less its cost basis, or null where the transaction has no rate
     */
    public record Disposal(BigDecimal amount, BigDecimal costBasis, BigDecimal gain) {}

    /**
     * The coins of a wallet file, by the txid of the transaction that created them and of the one that spent them, with a reference to each of those transactions.
     */
    private record WalletCoins(Wallet masterWallet, Map<Sha256Hash, BlockTransactionHash> transactions, Map<Sha256Hash, List<BlockTransactionHashIndex>> createdTxos,
                               Map<Sha256Hash, List<BlockTransactionHashIndex>> spentTxos) {}
}
