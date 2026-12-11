package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.TableType;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletTable;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.CurrencyRate;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.net.HistoricalRateCache;
import com.sparrowwallet.sparrow.wallet.*;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TreeTableColumn;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Currency;
import java.util.Map;

public class UtxosTreeTable extends CoinTreeTable {
    //The current rate is the one last given to this table, so that the values shown are those of the rate it was last refreshed for
    private CurrencyRate currentRate;
    private final FiatValues fiatValues = new FiatValues(HistoricalRateCache.get(), () -> currentRate);
    private TreeTableColumn<Entry, Entry> costBasisCol;
    private Currency fiatCurrency;
    //The cells of the cost basis column follow this, so that a change to the rates or to the coins of the wallet updates them alone
    private final IntegerProperty fiatValuesRevision = new SimpleIntegerProperty();
    //The cost basis of a coin follows from every coin spent to create it, so the rates of the transactions of the wallet are worked out once for all of its coins
    private Map<Sha256Hash, FiatValues.AcquisitionRate> acquisitionRates;

    public void initialize(WalletUtxosEntry rootEntry) {
        getStyleClass().add("utxos-treetable");
        setUnitFormat(rootEntry.getWallet());

        updateAll(rootEntry);
        setShowRoot(false);

        TreeTableColumn<Entry, Entry> dateCol = new TreeTableColumn<>("Date");
        dateCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, Entry> param) -> {
            return new ReadOnlyObjectWrapper<>(param.getValue().getValue());
        });
        dateCol.setCellFactory(p -> new DateCell());
        dateCol.setSortable(true);
        dateCol.setComparator(dateCol.getComparator().reversed());
        getColumns().add(dateCol);

        TreeTableColumn<Entry, Entry> outputCol = new TreeTableColumn<>("Output");
        outputCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, Entry> param) -> {
            return new ReadOnlyObjectWrapper<>(param.getValue().getValue());
        });
        outputCol.setCellFactory(p -> new EntryCell());
        outputCol.setSortable(true);
        outputCol.setComparator((o1, o2) -> {
            UtxoEntry entry1 = (UtxoEntry)o1;
            UtxoEntry entry2 = (UtxoEntry)o2;
            int hashCompare = entry1.getHashIndex().getHash().toString().compareTo(entry2.getHashIndex().getHash().toString());
            if(hashCompare != 0) {
                return hashCompare;
            }

            return (int)(entry1.getHashIndex().getIndex() - entry2.getHashIndex().getIndex());
        });
        getColumns().add(outputCol);

        if(rootEntry.getWallet().isWhirlpoolMixWallet()) {
            TreeTableColumn<Entry, UtxoEntry.MixStatus> mixStatusCol = new TreeTableColumn<>("Mixes");
            mixStatusCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, UtxoEntry.MixStatus> param) -> {
                return ((UtxoEntry)param.getValue().getValue()).mixStatusProperty();
            });
            mixStatusCol.setCellFactory(p -> new MixStatusCell());
            mixStatusCol.setSortable(true);
            mixStatusCol.setComparator(Comparator.comparingInt(UtxoEntry.MixStatus::getMixesDone));
            getColumns().add(mixStatusCol);
        } else {
            TreeTableColumn<Entry, UtxoEntry.AddressStatus> addressCol = new TreeTableColumn<>("Address");
            addressCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, UtxoEntry.AddressStatus> param) -> {
                return ((UtxoEntry)param.getValue().getValue()).addressStatusProperty();
            });
            addressCol.setCellFactory(p -> {
                AddressCell addressCell = new AddressCell();
                addressCell.setSkin(new AddressTreeTableCellSkin<>(addressCell));
                return addressCell;
            });
            addressCol.setSortable(true);
            addressCol.setComparator(Comparator.comparing(o -> o.getAddress().toString()));
            getColumns().add(addressCol);
        }

        TreeTableColumn<Entry, String> labelCol = new TreeTableColumn<>("Label");
        labelCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, String> param) -> {
            return param.getValue().getValue().labelProperty();
        });
        labelCol.setCellFactory(p -> new LabelCell());
        labelCol.setSortable(true);
        getColumns().add(labelCol);

        //The value column stays the last, as the column the table is sorted on unless another is chosen
        costBasisCol = new TreeTableColumn<>();
        //The value of a cell observes nothing, as it is requested for both entries of every comparison when the table is sorted on the column
        costBasisCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, Entry> param) -> {
            return new ReadOnlyObjectWrapper<>(param.getValue().getValue());
        });
        costBasisCol.setCellFactory(p -> new CostBasisCell(fiatValuesRevision));
        costBasisCol.setComparator(Comparator.comparing(entry -> {
            CostBasis costBasis = getCostBasis(entry);
            return costBasis == null ? null : costBasis.value();
        }, Comparator.nullsFirst(Comparator.naturalOrder())));
        costBasisCol.setSortable(true);
        getColumns().add(costBasisCol);

        TreeTableColumn<Entry, Number> amountCol = new TreeTableColumn<>("Value");
        amountCol.setCellValueFactory((TreeTableColumn.CellDataFeatures<Entry, Number> param) -> {
            return new ReadOnlyObjectWrapper<>(param.getValue().getValue().getValue());
        });
        amountCol.setCellFactory(p -> new CoinCell());
        amountCol.setSortable(true);
        getColumns().add(amountCol);
        setTreeColumn(amountCol);

        ContextMenu contextMenu = createHistoricalFiatValuesMenu(() -> fiatCurrency);
        getColumns().forEach(col -> col.setContextMenu(contextMenu));

        //A table stored before the cost basis column was added has the widths and the sort column of the other columns
        Wallet wallet = rootEntry.getWallet();
        WalletTable walletTable = wallet.getWalletTable(TableType.UTXOS);
        if(walletTable != null && walletTable.getWidths() != null && walletTable.getWidths().length == getColumns().size() - 1) {
            wallet.getWalletTables().put(TableType.UTXOS, walletTable.insertColumn(getColumns().indexOf(costBasisCol), STANDARD_WIDTH));
        }

        setPlaceholder(getDefaultPlaceholder(rootEntry.getWallet()));
        setEditable(true);
        //The widths stored are those the columns had, so the cost basis column is shown or hidden first and the other columns do not then make room for it
        costBasisCol.setVisible(Config.get().isShowHistoricalFiatValues() && FiatValues.getCurrency() != null);
        setupColumnWidths();
        setupColumnSort(getColumns().size() - 1, TreeTableColumn.SortType.DESCENDING);
        setCurrentRate(AppServices.getFiatCurrencyExchangeRate());

        getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
    }

    public void setCurrentRate(CurrencyRate currentRate) {
        this.currentRate = currentRate;
        updateFiatValues();
    }

    /**
     * Returns the currency the cost basis of the coins of the table is in, or null where fiat values are not shown.
     */
    public Currency getFiatCurrency() {
        return fiatCurrency;
    }

    /**
     * Returns the cost basis of the coin of an entry, which is null where a rate it follows from is not known.
     */
    public CostBasis getCostBasis(Entry entry) {
        if(fiatCurrency != null && entry instanceof UtxoEntry utxoEntry) {
            if(acquisitionRates == null) {
                try {
                    acquisitionRates = fiatValues.getAcquisitionRates(utxoEntry.getWallet(), FiatValues.getExchangeSource(), fiatCurrency);
                } catch(ConcurrentModificationException e) {
                    //Another account of the wallet is taking a change to its coins, and the table is refreshed once it has
                    acquisitionRates = Map.of();
                }
            }

            FiatValues.AcquisitionRate acquisitionRate = acquisitionRates.get(utxoEntry.getHashIndex().getHash());
            if(acquisitionRate != null) {
                return new CostBasis(FiatValues.getValue(acquisitionRate.rate(), entry.getValue(), fiatCurrency), acquisitionRate, fiatCurrency);
            }
        }

        return null;
    }

    /**
     * The cost basis shown for a coin, with the rate it was acquired at and the currency it was calculated for.
     */
    public record CostBasis(BigDecimal value, FiatValues.AcquisitionRate acquisitionRate, Currency currency) {}

    /**
     * Shows the cost basis of the coins for the selected currency, the rates now held, the coins the wallet now has and whether the column is to be shown.
     */
    public void updateFiatValues() {
        if(costBasisCol != null) {
            fiatCurrency = FiatValues.getCurrency();
            costBasisCol.setText(fiatCurrency == null ? "Cost Basis" : "Cost Basis (" + fiatCurrency.getCurrencyCode() + ")");
            setFiatColumnVisible(costBasisCol, Config.get().isShowHistoricalFiatValues() && fiatCurrency != null);

            acquisitionRates = null;
            fiatValuesRevision.set(fiatValuesRevision.get() + 1);

            if(costBasisCol.isVisible()) {
                //Sorting moves the rows, which would end the edit of a label. The order is brought up to date by the next change once the edit is over
                if(getSortOrder().contains(costBasisCol) && getEditingCell() == null) {
                    sort();
                }
            } else if(getSortOrder().remove(costBasisCol)) {
                //The table is not left sorted on a column that is no longer shown
                resetSortColumn();
            }
        }
    }

    public void updateAll(WalletUtxosEntry rootEntry) {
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

        //Utxo entries should have already been updated, so only a resort required
        if(!getRoot().getChildren().isEmpty()) {
            sort();
            resetSortColumn();
        }
    }

    public void updateLabels(Collection<Entry> entries) {
        Entry rootEntry = getRoot().getValue();
        rootEntry.updateLabels(entries);
    }
}
