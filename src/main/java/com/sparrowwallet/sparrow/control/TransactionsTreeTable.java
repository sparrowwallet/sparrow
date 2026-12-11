package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.drongo.wallet.TableType;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletTable;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.WalletFiatRatesChangedEvent;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.net.ExchangeSource;
import com.sparrowwallet.sparrow.net.HistoricalRateCache;
import com.sparrowwallet.sparrow.wallet.Entry;
import com.sparrowwallet.sparrow.wallet.FiatValues;
import com.sparrowwallet.sparrow.wallet.TransactionEntry;
import com.sparrowwallet.sparrow.wallet.WalletTransactionsEntry;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.TreeTableColumn;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;

public class TransactionsTreeTable extends CoinTreeTable {
    //The current rate is the one last given to this table, so that the values shown are those of the rate it was last refreshed for
    private CurrencyRate currentRate;
    private final FiatValues fiatValues = new FiatValues(HistoricalRateCache.get(), () -> currentRate);
    private TreeTableColumn<Entry, Entry> fiatCol;
    private Currency fiatCurrency;
    //The cells of the fiat value column follow this, so that a change to the rates updates them alone. Refreshing the table would end the edit of a label
    private final IntegerProperty fiatValuesRevision = new SimpleIntegerProperty();
    //The cost basis of a spend follows from every coin spent to create the coins it spent, so it is worked out once for all the transactions of the wallet
    private Map<Sha256Hash, FiatValues.Disposal> disposals;

    public void initialize(WalletTransactionsEntry rootEntry) {
        getStyleClass().add("transactions-treetable");
        setUnitFormat(rootEntry.getWallet());

        updateAll(rootEntry);
        setShowRoot(false);

        TreeTableColumn<Entry, Entry> dateCol = new TreeTableColumn<>("Date");
        dateCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, Entry> param) -> {
            return new ReadOnlyObjectWrapper<>(param.getValue().getValue());
        });
        dateCol.setCellFactory(p -> new EntryCell());
        dateCol.setSortable(true);
        getColumns().add(dateCol);

        TreeTableColumn<Entry, String> labelCol = new TreeTableColumn<>("Label");
        labelCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, String> param) -> {
            return param.getValue().getValue().labelProperty();
        });
        labelCol.setCellFactory(p -> new LabelCell());
        labelCol.setSortable(true);
        getColumns().add(labelCol);

        TreeTableColumn<Entry, Number> amountCol = new TreeTableColumn<>("Value");
        amountCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, Number> param) -> {
            return new ReadOnlyObjectWrapper<>(param.getValue().getValue().getValue());
        });
        amountCol.setCellFactory(p -> new CoinCell());
        amountCol.setSortable(true);
        getColumns().add(amountCol);

        fiatCol = new TreeTableColumn<>();
        //The value of a cell observes nothing, as it is requested for both entries of every comparison when the table is sorted on the column
        fiatCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, Entry> param) -> {
            return new ReadOnlyObjectWrapper<>(param.getValue().getValue());
        });
        fiatCol.setCellFactory(p -> new FiatValueCell(fiatValuesRevision));
        fiatCol.setComparator(Comparator.comparing(entry -> {
            FiatValue fiatValue = getFiatValue(entry);
            return fiatValue == null ? null : fiatValue.value();
        }, Comparator.nullsFirst(Comparator.naturalOrder())));
        fiatCol.setSortable(true);
        getColumns().add(fiatCol);

        TreeTableColumn<Entry, Number> balanceCol = new TreeTableColumn<>("Balance");
        balanceCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, Number> param) -> {
            return param.getValue().getValue() instanceof TransactionEntry ? ((TransactionEntry)param.getValue().getValue()).balanceProperty() : new ReadOnlyObjectWrapper<>(null);
        });
        balanceCol.setCellFactory(p -> new CoinCell());
        balanceCol.setSortable(true);
        getColumns().add(balanceCol);

        ContextMenu contextMenu = createHistoricalFiatValuesMenu(() -> fiatCurrency);
        getColumns().forEach(col -> col.setContextMenu(contextMenu));

        //A table stored before the fiat value column was added has the widths and the sort column of the other columns
        Wallet wallet = rootEntry.getWallet();
        WalletTable walletTable = wallet.getWalletTable(TableType.TRANSACTIONS);
        if(walletTable != null && walletTable.getWidths() != null && walletTable.getWidths().length == getColumns().size() - 1) {
            wallet.getWalletTables().put(TableType.TRANSACTIONS, walletTable.insertColumn(getColumns().indexOf(fiatCol), STANDARD_WIDTH));
        }

        setPlaceholder(getDefaultPlaceholder(rootEntry.getWallet()));
        setEditable(true);
        //The widths stored are those the columns had, so the fiat value column is shown or hidden first and the other columns do not then make room for it
        fiatCol.setVisible(Config.get().isShowHistoricalFiatValues() && FiatValues.getCurrency() != null);
        setupColumnWidths();
        setupColumnSort(0, TreeTableColumn.SortType.DESCENDING);
        setCurrentRate(AppServices.getFiatCurrencyExchangeRate());
    }

    public void setCurrentRate(CurrencyRate currentRate) {
        this.currentRate = currentRate;
        updateFiatValues();
    }

    /**
     * Returns the currency the fiat values of the table are shown in, or null where they are not shown.
     */
    public Currency getFiatCurrency() {
        return fiatCurrency;
    }

    /**
     * Returns the fiat value of an entry, which is null for an entry that is not a transaction and where there is no rate for it.
     */
    public FiatValue getFiatValue(Entry entry) {
        if(fiatCurrency != null && entry instanceof TransactionEntry transactionEntry) {
            ExchangeSource exchangeSource = FiatValues.getExchangeSource();
            FiatValues.Rate rate = fiatValues.getRate(transactionEntry.getWallet(), transactionEntry.getBlockTransaction(), exchangeSource, fiatCurrency);
            if(rate != null) {
                return new FiatValue(FiatValues.getValue(rate.rate(), entry.getValue(), fiatCurrency), rate, fiatCurrency, exchangeSource);
            }
        }

        return null;
    }

    /**
     * Returns what left the wallet in the transaction of an entry with its cost basis and gain, which is null for a transaction that spent no coin of this account,
     * one that returned all it spent to the wallet, and one for which a rate the coins it spent follow from is not known.
     */
    public FiatValues.Disposal getDisposal(Entry entry) {
        if(fiatCurrency != null && entry instanceof TransactionEntry transactionEntry) {
            if(disposals == null) {
                try {
                    disposals = fiatValues.getDisposals(transactionEntry.getWallet(), FiatValues.getExchangeSource(), fiatCurrency);
                } catch(ConcurrentModificationException e) {
                    //Another account of the wallet is taking a change to its coins, and the table is refreshed once it has
                    disposals = Map.of();
                }
            }

            return disposals.get(transactionEntry.getBlockTransaction().getHash());
        }

        return null;
    }

    /**
     * Applies the fiat value entered for a transaction, which is stored as the rate it implies. No value removes the rate stored for the transaction.
     *
     * @param shownValue the fiat value shown for the transaction when the value was entered, or null where none was
     */
    public void setFiatValue(TransactionEntry entry, String text, BigDecimal shownValue) {
        if(fiatCurrency != null) {
            Wallet wallet = entry.getWallet();
            BlockTransaction blockTransaction = entry.getBlockTransaction();
            ExchangeSource exchangeSource = FiatValues.getExchangeSource();
            Currency currency = fiatCurrency;

            try {
                BigDecimal value = text.isBlank() ? null : getUnitFormat().parseCurrencyValue(text, FiatValues.getFractionDigits(currency));
                FiatRate storedRate = wallet.getFiatRate(blockTransaction.getHash(), currency);
                //A rate that was not entered here cannot be had again where the exchange source has no rate for the transaction
                if(value == null && storedRate != null && storedRate.source() != FiatRate.Source.USER && fiatValues.getSourceRate(blockTransaction, exchangeSource, currency) == null) {
                    Optional<ButtonType> optType = AppServices.showWarningDialog("Remove fiat value?", "The " + currency.getCurrencyCode() + " value of this transaction is from " +
                            (storedRate.source() == FiatRate.Source.IMPORTED ? "imported labels" : "the rate when it was first seen") + ", and " +
                            exchangeSource.getName() + " has no rate for its date. Once removed, the transaction will have no " + currency.getCurrencyCode() + " value.", ButtonType.CANCEL, ButtonType.OK);
                    if(optType.isEmpty() || optType.get() != ButtonType.OK) {
                        return;
                    }
                }

                Map<FiatRate.Key, FiatRate> changedRates = fiatValues.setValue(wallet, blockTransaction, entry.getValue(), value, shownValue, exchangeSource, currency);
                if(!changedRates.isEmpty()) {
                    EventManager.get().post(new WalletFiatRatesChangedEvent(wallet, changedRates));
                }
            } catch(NumberFormatException e) {
                AppServices.showErrorDialog("Invalid fiat value", "\"" + text + "\" is not an amount in " + currency.getCurrencyCode() + ".");
            } catch(IllegalArgumentException e) {
                AppServices.showErrorDialog("Invalid fiat value", "This value is too large or too small for the amount of the transaction to give a rate that can be stored.");
            }
        }
    }

    /**
     * The fiat value shown for a transaction, with the rate, the currency and the exchange source it was calculated for.
     */
    public record FiatValue(BigDecimal value, FiatValues.Rate rate, Currency currency, ExchangeSource exchangeSource) {}

    /**
     * Shows the fiat values for the selected currency, the rates now held and whether the column is to be shown.
     */
    public void updateFiatValues() {
        if(fiatCol != null) {
            fiatCurrency = FiatValues.getCurrency();
            fiatCol.setText(fiatCurrency == null ? "Fiat Value" : "Value (" + fiatCurrency.getCurrencyCode() + ")");

            setFiatColumnVisible(fiatCol, Config.get().isShowHistoricalFiatValues() && fiatCurrency != null);
            disposals = null;
            fiatValuesRevision.set(fiatValuesRevision.get() + 1);

            if(fiatCol.isVisible()) {
                //Sorting moves the rows, which would end the edit of a label as well. The order is brought up to date by the next change once the edit is over
                if(getSortOrder().contains(fiatCol) && getEditingCell() == null) {
                    sort();
                }
            } else if(getSortOrder().remove(fiatCol)) {
                //The table is not left sorted on a column that is no longer shown
                resetSortColumn();
            }
        }
    }

    public void updateAll(WalletTransactionsEntry rootEntry) {
        setUnitFormat(rootEntry.getWallet());

        RecursiveTreeItem<Entry> rootItem = new RecursiveTreeItem<>(rootEntry, Entry::getChildren);
        setRoot(rootItem);
        rootItem.setExpanded(true);

        updateFiatValues();
        resetSortColumn();
    }

    public void updateHistory() {
        setUnitFormat(getRoot().getValue().getWallet());
        updateFiatValues();

        //Transaction entries should have already been updated using WalletTransactionsEntry.updateHistory, so only a resort required
        sort();
        resetSortColumn();
    }

    public void updateLabels(Collection<Entry> entries) {
        Entry rootEntry = getRoot().getValue();
        rootEntry.updateLabels(entries);
    }
}
