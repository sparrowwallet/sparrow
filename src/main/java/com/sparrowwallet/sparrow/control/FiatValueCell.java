package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.OsType;
import com.sparrowwallet.drongo.wallet.FiatRate;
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
 * Shows the fiat value of a transaction in the transactions table, at the rate stored for it or otherwise that of the exchange source for the day it was confirmed.
 */
public class FiatValueCell extends TreeTableCell<Entry, Entry> {
    private static final String EDITED_RATE_STYLE = "edited-rate";

    private final Tooltip tooltip;
    private final ContextMenu contextMenu;
    //The table refers to this weakly, so that it does not keep a cell it has discarded
    private final ChangeListener<Number> fiatValuesListener = (_, _, _) -> updateItem(getItem(), isEmpty());

    /**
     * @param fiatValuesRevision changes when the fiat values of the table may have, at which the cell shows the value of its entry again
     */
    public FiatValueCell(ReadOnlyIntegerProperty fiatValuesRevision) {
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

        setText(null);
        setGraphic(null);
        setTooltip(null);
        setContextMenu(null);
        getStyleClass().remove(EDITED_RATE_STYLE);

        if(!empty && entry != null) {
            EntryCell.applyRowStyles(this, entry);

            TransactionsTreeTable transactionsTable = (TransactionsTreeTable)getTreeTableView();
            TransactionsTreeTable.FiatValue fiatValue = transactionsTable.getFiatValue(entry);
            if(fiatValue != null && Config.get().isHideAmounts()) {
                setText(CoinLabel.HIDDEN_AMOUNT_TEXT);
            } else if(fiatValue != null) {
                UnitFormat format = transactionsTable.getUnitFormat();
                Currency currency = fiatValue.currency();
                FiatValues.Rate rate = fiatValue.rate();

                setText(format.formatCurrencyValue(fiatValue.value()));
                String roundedRate = format.formatCurrencyValue(FiatValues.round(rate.rate(), currency));
                tooltip.setText("1 BTC = " + currency.getSymbol() + " " + roundedRate + "\n" + getRateDescription(fiatValue));
                setTooltip(tooltip);
                setContextMenu(contextMenu);

                if(fiatValue.value().signum() < 0) {
                    getStyleClass().add("negative-amount");
                }
                if(rate.source() == FiatRate.Source.USER) {
                    getStyleClass().add(EDITED_RATE_STYLE);
                }
            }
        }
    }

    private static String getRateDescription(TransactionsTreeTable.FiatValue fiatValue) {
        FiatValues.Rate rate = fiatValue.rate();
        if(rate.source() == FiatRate.Source.USER) {
            return "Rate set for this transaction";
        } else if(rate.source() == FiatRate.Source.IMPORTED) {
            return "Rate from imported labels";
        } else if(rate.source() == FiatRate.Source.RECORDED) {
            return "Rate when this transaction was first seen";
        } else if(rate.day() != null) {
            return "Daily rate for " + rate.day() + " (UTC) from " + fiatValue.exchangeSource().getName();
        }

        return "Current rate from " + fiatValue.exchangeSource().getName();
    }

    private void copy(String text) {
        contextMenu.hide();
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }
}
