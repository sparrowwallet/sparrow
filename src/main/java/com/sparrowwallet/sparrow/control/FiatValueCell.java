package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.BitcoinUnit;
import com.sparrowwallet.drongo.OsType;
import com.sparrowwallet.drongo.wallet.FiatRate;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.wallet.Entry;
import com.sparrowwallet.sparrow.wallet.FiatValues;
import com.sparrowwallet.sparrow.wallet.TransactionEntry;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyIntegerProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.WeakChangeListener;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeTableCell;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

import org.controlsfx.glyphfont.Glyph;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;

/**
 * Shows the fiat value of a transaction in the transactions table, at the rate stored for it or otherwise that of the exchange source for the day it was confirmed.
 * A value entered in the cell is stored as the rate it implies for the transaction, and an empty one removes the rate stored for it.
 * As for a label, the value is stored when the enter key is pressed or the field loses the focus, and the escape key abandons it.
 */
public class FiatValueCell extends TreeTableCell<Entry, Entry> {
    private static final String EDITED_RATE_STYLE = "edited-rate";

    private final Tooltip tooltip;
    private final ContextMenu contextMenu;
    private final MenuItem copyValue;
    private final MenuItem copyRate;
    private final MenuItem editValue;
    private final MenuItem resetValue;
    private TextField textField;
    private TransactionEntry editingEntry;
    private BigDecimal editingValue;
    private Entry menuEntry;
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

        copyValue = new MenuItem("Copy Value");
        copyValue.setOnAction(_ -> copy(getText()));
        copyRate = new MenuItem("Copy Rate");
        copyRate.setOnAction(_ -> copy(tooltip.getText().lines().findFirst().orElse("")));
        editValue = new MenuItem("Edit Value...");
        editValue.setOnAction(_ -> {
            contextMenu.hide();
            startEdit();
        });
        resetValue = new MenuItem("Reset Value");
        resetValue.setOnAction(_ -> {
            contextMenu.hide();
            if(getItem() instanceof TransactionEntry transactionEntry) {
                ((TransactionsTreeTable)getTreeTableView()).setFiatValue(transactionEntry, "", null);
            }
        });
        contextMenu.getItems().addAll(copyValue, copyRate, editValue, resetValue);
    }

    @Override
    public void startEdit() {
        TransactionsTreeTable transactionsTable = (TransactionsTreeTable)getTreeTableView();
        if(textField != null) {
            return;
        } else if(isValueEditable(transactionsTable, getItem())) {
            super.startEdit();
        } else {
            //A click makes this the cell the table is editing. It is not left as that, or the edit would start by itself once the value can be edited
            transactionsTable.edit(-1, null);
        }

        if(isEditing() && getItem() instanceof TransactionEntry transactionEntry) {
            UnitFormat format = transactionsTable.getUnitFormat();
            int fractionDigits = FiatValues.getFractionDigits(transactionsTable.getFiatCurrency());
            TransactionsTreeTable.FiatValue fiatValue = transactionsTable.getFiatValue(transactionEntry);

            TextField valueField = new TextField();
            valueField.setTextFormatter(new TextFormatter<String>(change -> format.isCurrencyValueEntry(change.getControlNewText(), fractionDigits) ? change : null));
            valueField.setText(fiatValue == null ? "" : format.tableFormatCurrencyValue(fiatValue.value()));
            valueField.setOnAction(_ -> endEdit(true));
            //The escape key is taken before the table cancels the edit, which moves the focus as any other end to the edit does
            valueField.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
                if(event.getCode() == KeyCode.ESCAPE) {
                    endEdit(false);
                    event.consume();
                }
            });
            //As for a label, the value is stored when the field loses the focus
            valueField.focusedProperty().addListener((_, _, focused) -> {
                if(!focused && textField == valueField) {
                    endEdit(true);
                }
            });

            textField = valueField;
            editingEntry = transactionEntry;
            editingValue = fiatValue == null ? null : fiatValue.value();
            setText(null);
            setTooltip(null);
            setGraphic(valueField);
            valueField.selectAll();
            valueField.requestFocus();
        }
    }

    @Override
    public void cancelEdit() {
        //The table takes the focus from the field here, at which the value in it is stored. A field that did not have the focus has had no value entered
        super.cancelEdit();
        endEdit(false);
    }

    /**
     * Ends the edit of the value, which is stored for the transaction the edit was started for unless the edit is abandoned.
     */
    private void endEdit(boolean store) {
        TextField valueField = textField;
        if(valueField != null) {
            TransactionEntry transactionEntry = editingEntry;
            BigDecimal shownValue = editingValue;
            textField = null;
            editingEntry = null;
            editingValue = null;
            cancelEdit();
            updateItem(getItem(), isEmpty());

            if(store && getTreeTableView() instanceof TransactionsTreeTable transactionsTable) {
                String text = valueField.getText();
                //The focus can be lost while the table is laid out, when a message could not be shown
                Platform.runLater(() -> transactionsTable.setFiatValue(transactionEntry, text, shownValue));
            }
        }
    }

    private static boolean isValueEditable(TransactionsTreeTable transactionsTable, Entry entry) {
        //A rate cannot be derived from a value for a transaction of no net amount
        return entry instanceof TransactionEntry && entry.getValue() != 0 && transactionsTable.getFiatCurrency() != null && !Config.get().isHideAmounts();
    }

    @Override
    protected void updateItem(Entry entry, boolean empty) {
        super.updateItem(entry, empty);

        if(textField != null) {
            //The rates can change while a value is being entered, which is left as it is. It is the value of one transaction, so the edit is abandoned if the row becomes that of another
            if(!isEditing() || entry != editingEntry) {
                endEdit(false);
            }

            return;
        }

        //The items of an open menu act on the entry it was opened for, which is no longer the entry of this cell
        if(entry != menuEntry) {
            contextMenu.hide();
            menuEntry = entry;
        }

        setText(null);
        setGraphic(null);
        setTooltip(null);
        setContextMenu(null);
        getStyleClass().remove(EDITED_RATE_STYLE);

        if(!empty && entry != null) {
            EntryCell.applyRowStyles(this, entry);

            TransactionsTreeTable transactionsTable = (TransactionsTreeTable)getTreeTableView();
            TransactionsTreeTable.FiatValue fiatValue = transactionsTable.getFiatValue(entry);
            boolean valueShown = fiatValue != null && !Config.get().isHideAmounts();
            copyValue.setVisible(valueShown);
            copyRate.setVisible(valueShown);
            editValue.setVisible(isValueEditable(transactionsTable, entry));
            resetValue.setVisible(valueShown && fiatValue.rate().source() != null);
            if(editValue.isVisible()) {
                setContextMenu(contextMenu);
            }

            if(fiatValue != null && Config.get().isHideAmounts()) {
                setText(CoinLabel.HIDDEN_AMOUNT_TEXT);
            } else if(fiatValue != null) {
                UnitFormat format = transactionsTable.getUnitFormat();
                Currency currency = fiatValue.currency();
                FiatValues.Rate rate = fiatValue.rate();

                setText(format.formatCurrencyValue(fiatValue.value()));
                String roundedRate = format.formatCurrencyValue(FiatValues.round(rate.rate(), currency));
                FiatValues.Disposal disposal = transactionsTable.getDisposal(entry);
                tooltip.setText("1 BTC = " + currency.getSymbol() + " " + roundedRate + "\n" + getRateDescription(fiatValue) +
                        (disposal == null ? "" : "\n" + getDisposalDescription(disposal, entry, transactionsTable, currency)));
                setTooltip(tooltip);
                setContextMenu(contextMenu);

                if(fiatValue.value().signum() < 0) {
                    getStyleClass().add("negative-amount");
                }
                if(rate.source() == FiatRate.Source.USER) {
                    getStyleClass().add(EDITED_RATE_STYLE);
                    Glyph editedGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.PEN);
                    editedGlyph.setFontSize(9);
                    setGraphic(editedGlyph);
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

    private static String getDisposalDescription(FiatValues.Disposal disposal, Entry entry, TransactionsTreeTable transactionsTable, Currency currency) {
        UnitFormat format = transactionsTable.getUnitFormat();
        String description = "Cost basis: ";
        //A transaction can move more out of the account than leaves the wallet, as a transfer to another account of it does
        if(disposal.amount().compareTo(BigDecimal.valueOf(-entry.getValue())) != 0) {
            long amount = disposal.amount().setScale(0, RoundingMode.HALF_UP).longValueExact();
            description = "Cost basis of the " + (BitcoinUnit.BTC.equals(transactionsTable.getBitcoinUnit()) ? format.formatBtcValue(amount) + " " + BitcoinUnit.BTC.getLabel() :
                    format.formatSatsValue(amount) + " " + BitcoinUnit.SATOSHIS.getLabel()) + " that left the wallet: ";
        }

        description += currency.getSymbol() + " " + format.formatCurrencyValue(disposal.costBasis());
        if(disposal.gain() != null) {
            description += "\n" + (disposal.gain().signum() < 0 ? "Loss: " : "Gain: ") + currency.getSymbol() + " " + format.formatCurrencyValue(disposal.gain().abs());
        }

        return description;
    }

    private void copy(String text) {
        contextMenu.hide();
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }
}
