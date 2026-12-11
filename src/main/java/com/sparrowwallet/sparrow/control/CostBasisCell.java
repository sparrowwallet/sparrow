package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.OsType;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.wallet.Entry;
import com.sparrowwallet.sparrow.wallet.FiatValues;
import javafx.beans.property.ReadOnlyIntegerProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeTableCell;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;

import java.util.Currency;

/**
 * Shows the cost basis of a coin in the UTXOs table: its amount at the rate it was acquired at, which is the rate of the transaction it was received in
 * or, for a coin returned to the wallet by a transaction that spent coins of the wallet, the rate those were acquired at.
 * It is not entered here. It follows from the fiat values of the transactions the coin came from, which are entered in the transactions table.
 */
public class CostBasisCell extends TreeTableCell<Entry, Entry> {
    private final Tooltip tooltip;
    private final ContextMenu contextMenu;
    private Entry menuEntry;
    //The table refers to this weakly, so that it does not keep a cell it has discarded
    private final ChangeListener<Number> fiatValuesListener = (_, _, _) -> updateItem(getItem(), isEmpty());

    /**
     * @param fiatValuesRevision changes when the cost basis of the coins of the table may have, at which the cell shows that of its entry again
     */
    public CostBasisCell(ReadOnlyIntegerProperty fiatValuesRevision) {
        super();
        fiatValuesRevision.addListener(new WeakChangeListener<>(fiatValuesListener));
        tooltip = new Tooltip();
        contextMenu = new ContextMenu();
        getStyleClass().add("coin-cell");
        if(OsType.getCurrent() == OsType.MACOS) {
            getStyleClass().add("number-field");
        }

        MenuItem copyValue = new MenuItem("Copy Value");
        copyValue.setOnAction(_ -> copy(getText()));
        MenuItem copyRate = new MenuItem("Copy Rate");
        copyRate.setOnAction(_ -> copy(tooltip.getText().lines().findFirst().orElse("")));
        contextMenu.getItems().addAll(copyValue, copyRate);
    }

    @Override
    protected void updateItem(Entry entry, boolean empty) {
        super.updateItem(entry, empty);

        //The items of an open menu copy what the cell shows, which is no longer that of the entry the menu was opened for
        if(entry != menuEntry) {
            contextMenu.hide();
            menuEntry = entry;
        }

        setText(null);
        setGraphic(null);
        setTooltip(null);
        setContextMenu(null);

        if(!empty && entry != null) {
            EntryCell.applyRowStyles(this, entry);

            UtxosTreeTable utxosTable = (UtxosTreeTable)getTreeTableView();
            UtxosTreeTable.CostBasis costBasis = utxosTable.getCostBasis(entry);
            if(costBasis != null && Config.get().isHideAmounts()) {
                setText(CoinLabel.HIDDEN_AMOUNT_TEXT);
            } else if(costBasis != null) {
                UnitFormat format = utxosTable.getUnitFormat();
                Currency currency = costBasis.currency();
                FiatValues.AcquisitionRate acquisitionRate = costBasis.acquisitionRate();

                setText(format.formatCurrencyValue(costBasis.value()));
                String roundedRate = format.formatCurrencyValue(FiatValues.round(acquisitionRate.rate(), currency));
                tooltip.setText("1 BTC = " + currency.getSymbol() + " " + roundedRate + "\n" + getRateDescription(acquisitionRate));
                setTooltip(tooltip);
                setContextMenu(contextMenu);
            }
        }
    }

    private static String getRateDescription(FiatValues.AcquisitionRate acquisitionRate) {
        if(acquisitionRate.carried() && acquisitionRate.transactionRate() != null) {
            return "Average rate of the coins spent to create it, and the rate of its transaction for the amount added";
        } else if(acquisitionRate.carried()) {
            return "Average rate of the coins spent to create it";
        }

        return "Rate of the transaction it was received in";
    }

    private void copy(String text) {
        contextMenu.hide();
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }
}
