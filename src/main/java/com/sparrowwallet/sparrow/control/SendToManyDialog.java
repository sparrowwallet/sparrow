package com.sparrowwallet.sparrow.control;

import com.csvreader.CsvReader;
import com.sparrowwallet.drongo.BitcoinUnit;
import com.sparrowwallet.drongo.OsType;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.address.InvalidAddressException;
import com.sparrowwallet.drongo.dns.DnsPayment;
import com.sparrowwallet.drongo.dns.DnsPaymentCache;
import com.sparrowwallet.drongo.dns.DnsPaymentResolver;
import com.sparrowwallet.drongo.dns.DnsPaymentValidationException;
import com.sparrowwallet.drongo.silentpayments.SilentPayment;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentAddress;
import com.sparrowwallet.drongo.uri.BitcoinURIParseException;
import com.sparrowwallet.drongo.wallet.Payment;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.event.RequestConnectEvent;
import com.sparrowwallet.sparrow.glyphfont.GlyphUtils;
import com.sparrowwallet.sparrow.io.Config;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.TraversalDirection;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import javafx.stage.FileChooser;
import javafx.util.StringConverter;
import org.controlsfx.control.spreadsheet.*;

import java.io.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

public class SendToManyDialog extends Dialog<List<Payment>> {
    private final Wallet wallet;
    private final BitcoinUnit bitcoinUnit;
    private final UnitFormat unitFormat;
    private final UnitFormatDoubleCellType amountCellType;
    private final SpreadsheetView spreadsheetView;
    public static final SendToAddressCellType SEND_TO_ADDRESS = new SendToAddressCellType();

    public SendToManyDialog(Wallet wallet, BitcoinUnit bitcoinUnit, UnitFormat unitFormat, List<Payment> payments) {
        this.wallet = wallet;
        this.bitcoinUnit = bitcoinUnit;
        this.unitFormat = unitFormat == null ? UnitFormat.DOT : unitFormat;
        this.amountCellType = new UnitFormatDoubleCellType(this.unitFormat, bitcoinUnit);

        final DialogPane dialogPane = new SendToManyDialogPane();
        setDialogPane(dialogPane);
        setTitle("Send to Many");
        dialogPane.getStylesheets().add(AppServices.class.getResource("general.css").toExternalForm());
        dialogPane.setHeaderText("Send to many recipients by specifying addresses and amounts.\nOnly the first row's label is necessary.");
        dialogPane.setGraphic(new DialogImage(DialogImage.Type.SPARROW));

        List<Payment> initialPayments = IntStream.range(0, 100)
                .mapToObj(i -> i < payments.size() ? payments.get(i) : new Payment(null, null, -1, false)).collect(Collectors.toList());
        Grid grid = getGrid(initialPayments);

        spreadsheetView = new SpreadsheetView(grid) {
            @Override
            public void pasteClipboard() {
                final Clipboard clipboard = Clipboard.getSystemClipboard();
                if(clipboard.hasString()) {
                    final TablePosition<?,?> tp = getSelectionModel().getFocusedCell();
                    SpreadsheetCell cell = getGrid().getRows().get(tp.getRow()).get(tp.getColumn());
                    getGrid().setCellValue(cell.getRow(), cell.getColumn(), cell.getCellType().convertValue(clipboard.getString()));
                } else {
                    super.pasteClipboard();
                }
            }
        };
        spreadsheetView.getColumns().get(0).setPrefWidth(400);
        spreadsheetView.getColumns().get(1).setPrefWidth(150);
        spreadsheetView.getColumns().get(2).setPrefWidth(247);

        //The grid uses Tab to move between cells, so Control-Tab leaves it, as for other controls that keep Tab for themselves
        spreadsheetView.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if(event.getCode() == KeyCode.TAB && event.isControlDown() && event.getTarget() instanceof TableView<?> gridView) {
                gridView.requestFocusTraversal(event.isShiftDown() ? TraversalDirection.PREVIOUS : TraversalDirection.NEXT);
                event.consume();
            }
        });
        //The view is a separate, invisible Tab stop before its grid, where Return reached the OK button
        spreadsheetView.setFocusTraversable(false);
        spreadsheetView.getChildrenUnmodifiable().stream().filter(TableView.class::isInstance).findFirst().ifPresent(gridView -> {
            gridView.setAccessibleText("Recipients");
            gridView.setAccessibleHelp("Press Control-Tab to leave the table");
        });
        //A grid reached from the keyboard has no cell to move from, so the arrow keys did nothing until a cell was clicked
        spreadsheetView.focusWithinProperty().addListener((_, _, focused) -> {
            if(focused && spreadsheetView.getSelectionModel().getSelectedCells().isEmpty()) {
                spreadsheetView.getSelectionModel().clearAndSelect(0, spreadsheetView.getColumns().getFirst());
            }
        });
        //A hidden label names the cell editor by column and row, as a name set on the editor itself would replace its text for screen readers
        Label editorLabel = new Label();
        editorLabel.setVisible(false);
        editorLabel.setManaged(false);
        spreadsheetView.editingCellProperty().addListener((_, _, position) -> {
            if(position != null) {
                SpreadsheetCell cell = spreadsheetView.getGrid().getRows().get(position.getRow()).get(position.getColumn());
                editorLabel.setText(spreadsheetView.getGrid().getColumnHeaders().get(position.getColumn()) + ", row " + (position.getRow() + 1));
                spreadsheetView.getEditor(cell.getCellType()).ifPresent(editor -> editorLabel.setLabelFor(editor.getEditor()));
            }
        });

        StackPane stackPane = new StackPane();
        stackPane.getChildren().addAll(spreadsheetView, editorLabel);
        dialogPane.setContent(stackPane);

        dialogPane.getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        Button okButton = (Button) dialogPane.lookupButton(ButtonType.OK);
        okButton.addEventFilter(ActionEvent.ACTION, event -> {
            getPayments();
            event.consume();
        });

        final ButtonType loadCsvButtonType = new javafx.scene.control.ButtonType("Load CSV", ButtonBar.ButtonData.LEFT);
        dialogPane.getButtonTypes().add(loadCsvButtonType);

        setResultConverter((_) -> null);

        dialogPane.setPrefWidth(850);
        dialogPane.setPrefHeight(500);
        setResizable(true);
        AppServices.setStageIcon(dialogPane.getScene().getWindow());
        AppServices.moveToActiveWindowScreen(this);
    }

    private Grid getGrid(List<Payment> payments) {
        return createGrid(payments.stream().map(payment -> new SendToPayment(payment, SendToAddress.fromPayment(payment))).collect(Collectors.toList()));
    }

    private Grid createGrid(List<SendToPayment> sendToPayments) {
        int rowCount = sendToPayments.size();
        int columnCount = 3;
        GridBase grid = new GridBase(rowCount, columnCount);
        ObservableList<ObservableList<SpreadsheetCell>> rows = FXCollections.observableArrayList();
        for(int row = 0; row < grid.getRowCount(); ++row) {
            SendToPayment sendToPayment = sendToPayments.get(row);
            final ObservableList<SpreadsheetCell> list = FXCollections.observableArrayList();

            SendToAddress sendToAddress = sendToPayment.sendToAddress();
            SpreadsheetCell addressCell = SEND_TO_ADDRESS.createCell(row, 0, 1, 1, sendToAddress);
            addressCell.getStyleClass().add("fixed-width");
            list.add(addressCell);

            long rawAmount = sendToPayment.payment().getAmount();
            Double amount = rawAmount < 0 ? null : bitcoinUnit.getValue(rawAmount);
            SpreadsheetCell amountCell = amountCellType.createCell(row, 1, 1, 1, amount);
            amountCell.setFormat(bitcoinUnit == BitcoinUnit.BTC ? "0.00000000" : "###,###");
            amountCell.getStyleClass().add("number-value");
            if(OsType.getCurrent() == OsType.MACOS) {
                amountCell.getStyleClass().add("number-field");
            }
            list.add(amountCell);

            list.add(SpreadsheetCellType.STRING.createCell(row, 2, 1, 1, sendToPayment.payment().getLabel()));
            rows.add(list);
        }
        grid.setRows(rows);
        grid.getColumnHeaders().setAll("Address", "Amount (" + bitcoinUnit.getLabel() + ")", "Label");

        return grid;
    }

    private void getPayments() {
        if(needsResolution() && AppServices.isTorStarting()) {
            AppServices.showErrorDialog("Tor Starting", "Sparrow connects once Tor has started. Try again once Sparrow is connected to resolve the addresses.");
            return;
        } else if(needsResolution() && Config.get().hasServer() && !AppServices.isConnected() && !AppServices.isConnecting()) {
            if(Config.get().getConnectToResolve() == null || Config.get().getConnectToResolve() == Boolean.FALSE) {
                Platform.runLater(() -> {
                    ConfirmationAlert confirmationAlert = new ConfirmationAlert("Connect to resolve?", "You are currently offline. Connect to resolve the addresses?", ButtonType.NO, ButtonType.YES);
                    Optional<ButtonType> optType = confirmationAlert.showAndWait();
                    if(confirmationAlert.isDontAskAgain() && optType.isPresent()) {
                        Config.get().setConnectToResolve(optType.get() == ButtonType.YES);
                    }
                    if(optType.isPresent() && optType.get() == ButtonType.YES) {
                        EventManager.get().post(new RequestConnectEvent());
                    }
                });
            } else {
                Platform.runLater(() -> EventManager.get().post(new RequestConnectEvent()));
            }
            return;
        }

        CreatePaymentsService createPaymentsService = new CreatePaymentsService();
        createPaymentsService.setOnSucceeded(_ -> {
            List<Payment> payments = createPaymentsService.getValue();
            if(payments != null) {
                setResult(payments);
            }
        });
        createPaymentsService.setOnFailed(event -> {
            Throwable ex = event.getSource().getException();
            AppServices.showErrorDialog("Error creating payments", ex.getMessage());
        });
        createPaymentsService.start();
    }

    private boolean needsResolution() {
        for(int row = 0; row < spreadsheetView.getGrid().getRowCount(); row++) {
            ObservableList<SpreadsheetCell> rowCells = spreadsheetView.getItems().get(row);
            SendToAddress sendToAddress = (SendToAddress)rowCells.getFirst().getItem();
            if(sendToAddress != null && sendToAddress.hrn != null && sendToAddress.address == null && sendToAddress.silentPaymentAddress == null && DnsPaymentCache.getDnsPayment(sendToAddress.hrn) == null) {
                return true;
            }
        }

        return false;
    }

    private class SendToManyDialogPane extends DialogPane {
        @Override
        protected Node createButton(ButtonType buttonType) {
            Node button;
            if(buttonType.getButtonData() == ButtonBar.ButtonData.LEFT) {
                Button loadButton = new Button(buttonType.getText());
                loadButton.setGraphicTextGap(5);
                loadButton.setGraphic(GlyphUtils.getUpArrowGlyph());
                final ButtonBar.ButtonData buttonData = buttonType.getButtonData();
                ButtonBar.setButtonData(loadButton, buttonData);
                loadButton.setOnAction(event -> {
                    FileChooser fileChooser = new FileChooser();
                    fileChooser.setTitle("Open CSV");
                    fileChooser.getExtensionFilters().addAll(
                            new FileChooser.ExtensionFilter("All Files", OsType.getCurrent().equals(OsType.UNIX) ? "*" : "*.*"),
                            new FileChooser.ExtensionFilter("CSV", "*.csv")
                    );

                    AppServices.moveToActiveWindowScreen(this.getScene().getWindow(), 800, 450);
                    File file = fileChooser.showOpenDialog(this.getScene().getWindow());
                    if(file != null) {
                        try {
                            CsvPayments csvPayments;
                            try(Reader reader = new FileReader(file, StandardCharsets.UTF_8)) {
                                csvPayments = CsvPayments.read(reader, unitFormat, bitcoinUnit);
                            }

                            csvPayments.invalidAddresses().forEach(message -> AppServices.showErrorDialog("Invalid Address", message));

                            List<String> unreadAmounts = csvPayments.unreadAmounts();
                            if(!unreadAmounts.isEmpty()) {
                                String rows = unreadAmounts.stream().limit(10).collect(Collectors.joining(", "));
                                String more = unreadAmounts.size() > 10 ? " and " + (unreadAmounts.size() - 10) + " more" : "";
                                AppServices.showErrorDialog("Invalid Amount", "These rows were not loaded as their amounts could not be read: " + rows + more + ". " +
                                        "Ensure amounts are in " + bitcoinUnit.getLabel() + " and written in the " + unitFormat.formatDecimalValue(1234.56, 2) + " unit format.");
                            }

                            if(csvPayments.payments().isEmpty()) {
                                AppServices.showErrorDialog("No recipients found", "No valid recipients were found. Use a CSV file with three columns, and ensure amounts are in " + bitcoinUnit.getLabel() + ".");
                                return;
                            }

                            spreadsheetView.setGrid(createGrid(csvPayments.payments()));
                        } catch(IOException e) {
                            AppServices.showErrorDialog("Cannot load CSV", e.getMessage());
                        }
                    }
                });

                button = loadButton;
            } else {
                button = super.createButton(buttonType);
            }

            return button;
        }
    }

    public static class SendToAddressCellType extends SpreadsheetCellType<SendToAddress> {
        public SendToAddressCellType() {
            this(new StringConverterWithFormat<>(new SendToAddressStringConverter()) {
                @Override
                public String toString(SendToAddress item) {
                    return toStringFormat(item, ""); //$NON-NLS-1$
                }

                @Override
                public SendToAddress fromString(String str) {
                    if(str == null || str.isEmpty()) { //$NON-NLS-1$
                        return null;
                    } else {
                        return myConverter.fromString(str);
                    }
                }

                @Override
                public String toStringFormat(SendToAddress item, String format) {
                    try {
                        if(item == null) {
                            return ""; //$NON-NLS-1$
                        } else {
                            return item.toString();
                        }
                    } catch (Exception ex) {
                        return myConverter.toString(item);
                    }
                }
            });
        }

        public SendToAddressCellType(StringConverter<SendToAddress> converter) {
            super(converter);
        }

        @Override
        public String toString() {
            return "address";
        }

        public SpreadsheetCell createCell(final int row, final int column, final int rowSpan, final int columnSpan,
                                          final SendToAddress value) {
            SpreadsheetCell cell = new SpreadsheetCellBase(row, column, rowSpan, columnSpan, this);
            cell.setItem(value);
            return cell;
        }

        @Override
        public SpreadsheetCellEditor createEditor(SpreadsheetView view) {
            return new SpreadsheetCellEditor.StringEditor(view);
        }

        @Override
        public boolean match(Object value, Object... options) {
            if(value instanceof SendToAddress)
                return true;
            else {
                try {
                    converter.fromString(value == null ? null : value.toString());
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }
        }

        @Override
        public SendToAddress convertValue(Object value) {
            if(value instanceof SendToAddress)
                return (SendToAddress)value;
            else {
                try {
                    return converter.fromString(value == null ? null : value.toString());
                } catch (Exception e) {
                    return null;
                }
            }
        }

        @Override
        public String toString(SendToAddress item) {
            return converter.toString(item);
        }

        @Override
        public String toString(SendToAddress item, String format) {
            return ((StringConverterWithFormat<SendToAddress>)converter).toStringFormat(item, format);
        }
    };

    private static class UnitFormatDoubleCellType extends SpreadsheetCellType<Double> {
        private final UnitFormat unitFormat;
        private final BitcoinUnit bitcoinUnit;

        UnitFormatDoubleCellType(UnitFormat unitFormat, BitcoinUnit bitcoinUnit) {
            super(new UnitFormatDoubleConverter(unitFormat, bitcoinUnit));
            this.unitFormat = unitFormat;
            this.bitcoinUnit = bitcoinUnit;
        }

        @Override
        public String toString() {
            return "double";
        }

        public SpreadsheetCell createCell(int row, int column, int rowSpan, int columnSpan, Double value) {
            SpreadsheetCell cell = new SpreadsheetCellBase(row, column, rowSpan, columnSpan, this);
            cell.setItem(value);
            return cell;
        }

        @Override
        public SpreadsheetCellEditor createEditor(SpreadsheetView view) {
            return new UnitFormatDoubleEditor(view, unitFormat, bitcoinUnit);
        }

        @Override
        public boolean match(Object value, Object... options) {
            if(value == null || value instanceof Number) {
                return true;
            }
            try {
                String s = value.toString();
                return s == null || s.isEmpty() || converter.fromString(s) != null;
            } catch(Exception e) {
                return false;
            }
        }

        @Override
        public Double convertValue(Object value) {
            if(value instanceof Double d) {
                return d;
            }
            if(value instanceof Number n) {
                return n.doubleValue();
            }
            return converter.fromString(value == null ? null : value.toString());
        }

        @Override
        public String toString(Double item) {
            return converter.toString(item);
        }

        @Override
        public String toString(Double item, String format) {
            return ((StringConverterWithFormat<Double>)converter).toStringFormat(item, format);
        }
    }

    static class UnitFormatDoubleConverter extends StringConverterWithFormat<Double> {
        //2,100,000,000,000,000 sats is every bitcoin there will be
        private static final int MAX_SATS_DIGITS = 16;

        private final UnitFormat unitFormat;
        private final BitcoinUnit bitcoinUnit;
        private final Pattern groupedAmount;

        UnitFormatDoubleConverter(UnitFormat unitFormat, BitcoinUnit bitcoinUnit) {
            this.unitFormat = unitFormat;
            this.bitcoinUnit = bitcoinUnit;
            String grouping = Pattern.quote(unitFormat.getGroupingSeparator());
            this.groupedAmount = Pattern.compile("[+-]?[1-9]\\d{0,2}(" + grouping + "\\d{3})+(?!\\d)[^eE" + grouping + "]*");
        }

        @Override
        public Double fromString(String str) {
            if(str == null || str.isEmpty()) {
                return null;
            }
            String text = unitFormat.normaliseGroupingSeparators(str).trim();
            //The unit format groups whole digits in threes after a leading group that is not zero, and an amount written with an exponent is not grouped. A grouping
            //separator anywhere else is probably the decimal separator of an amount written in another format, and removing it would read a multiple of that amount
            if(text.contains(unitFormat.getGroupingSeparator()) && !groupedAmount.matcher(text).matches()) {
                return null;
            }
            String normalised = text.replaceAll(Pattern.quote(unitFormat.getGroupingSeparator()), "").replaceAll(Pattern.quote(unitFormat.getDecimalSeparator()), ".");
            try {
                //Read as an exact decimal, which takes the exponent a script writes a small amount with, but not the hexadecimal, NaN or Infinity a double parses
                BigDecimal sats = new BigDecimal(normalised).scaleByPowerOfTen(bitcoinUnit == BitcoinUnit.BTC ? 8 : 0);
                //Sized by its digits before the point without rescaling it, as rescaling an exponent far out of range takes minutes
                long wholeDigits = (long)sats.precision() - sats.scale();
                if(sats.signum() < 0 || wholeDigits > MAX_SATS_DIGITS) {
                    return null;
                }

                //Digits beyond the places of the unit are cut rather than rounded, so the cell shows the amount of the payment
                return bitcoinUnit.getValue(wholeDigits < 1 ? 0 : sats.setScale(0, RoundingMode.DOWN).longValueExact());
            } catch(NumberFormatException | ArithmeticException e) {
                return null;
            }
        }

        @Override
        public String toString(Double item) {
            return toStringFormat(item, "");
        }

        @Override
        public String toStringFormat(Double item, String format) {
            if(item == null || item.isNaN()) {
                return "";
            }
            if(format == null || format.isEmpty()) {
                return Double.toString(item);
            }
            return new DecimalFormat(format, unitFormat.getDecimalFormatSymbols()).format(item);
        }
    }

    private static class UnitFormatDoubleEditor extends SpreadsheetCellEditor {
        private final UnitFormat unitFormat;
        private final TextField textField;

        UnitFormatDoubleEditor(SpreadsheetView view, UnitFormat unitFormat, BitcoinUnit bitcoinUnit) {
            super(view);
            this.unitFormat = unitFormat;
            this.textField = new TextField();
            this.textField.setTextFormatter(new CoinTextFormatter(unitFormat, bitcoinUnit));
        }

        @Override
        public void startEdit(Object item, String format, Object... options) {
            if(item instanceof Double d && !d.isNaN()) {
                String text = (format == null || format.isEmpty())
                        ? Double.toString(d)
                        : new DecimalFormat(format, unitFormat.getDecimalFormatSymbols()).format(d);
                textField.setText(text);
            } else {
                textField.setText("");
            }
            textField.getStyleClass().removeAll("error");
            textField.setOnKeyPressed(this::onKeyPressed);
            textField.requestFocus();
            textField.selectAll();
        }

        @Override
        public void end() {
            textField.setOnKeyPressed(null);
            textField.setOnKeyReleased(null);
            textField.getStyleClass().removeAll("error");
        }

        @Override
        public TextField getEditor() {
            return textField;
        }

        @Override
        public String getControlValue() {
            String raw = textField.getText();
            return raw == null ? "" : raw.trim();
        }

        private void onKeyPressed(KeyEvent event) {
            if(event.getCode() == KeyCode.ENTER) {
                endEdit(true);
                event.consume();
            } else if(event.getCode() == KeyCode.ESCAPE) {
                endEdit(false);
                event.consume();
            }
        }
    }

    public static class SendToAddress {
        private final String hrn;
        private final Address address;
        private final SilentPaymentAddress silentPaymentAddress;

        public SendToAddress(String hrn) {
            this.hrn = hrn;
            this.address = null;
            this.silentPaymentAddress = null;
        }

        private SendToAddress(String hrn, Address address, SilentPaymentAddress silentPaymentAddress) {
            this.hrn = hrn;
            this.address = address;
            this.silentPaymentAddress = silentPaymentAddress;
        }

        public SendToAddress(Address address) {
            this.hrn = null;
            this.address = address;
            this.silentPaymentAddress = null;
        }

        public SendToAddress(SilentPaymentAddress silentPaymentAddress) {
            this.hrn = null;
            this.address = null;
            this.silentPaymentAddress = silentPaymentAddress;
        }

        public String toString() {
            return hrn == null ? silentPaymentAddress == null ? (address == null ? null : address.toString()) : silentPaymentAddress.toString() : hrn;
        }

        public static SendToAddress fromPayment(Payment payment) {
            DnsPayment dnsPayment = DnsPaymentCache.getDnsPayment(payment);
            if(payment instanceof SilentPayment silentPayment) {
                return new SendToAddress(dnsPayment == null ? null : dnsPayment.hrn(), null, silentPayment.getSilentPaymentAddress());
            }
            return new SendToAddress(dnsPayment == null ? null : dnsPayment.hrn(), payment.getAddress(), null);
        }

        public Payment toPayment(Wallet wallet, String label, long value, boolean sendMax) throws DnsPaymentValidationException, IOException, ExecutionException, InterruptedException, BitcoinURIParseException {
            //A name shown for a payment's own recipient is not resolved again
            if(hrn != null && address == null && silentPaymentAddress == null) {
                DnsPayment dnsPayment = DnsPaymentCache.getDnsPayment(hrn);
                if(dnsPayment == null) {
                    DnsPaymentResolver resolver = new DnsPaymentResolver(hrn);
                    Optional<DnsPayment> optDnsPayment = resolver.resolve(AppServices.getProxy());
                    if(optDnsPayment.isEmpty()) {
                        throw new IllegalArgumentException("Payment to " + hrn + " could not be resolved.");
                    }

                    dnsPayment = optDnsPayment.get();
                }

                //Cached under the address this payment will be looked up by, which is how its proof chain reaches the PSBT output. A name found by
                //hrn alone can be held under the other address, having been resolved for a wallet of the other silent payments capability
                Payment payment = getPayment(wallet, dnsPayment, label, value, sendMax);
                if(payment instanceof SilentPayment silentPayment) {
                    DnsPaymentCache.putDnsPayment(silentPayment.getSilentPaymentAddress(), dnsPayment);
                } else {
                    DnsPaymentCache.putDnsPayment(payment.getAddress(), dnsPayment);
                }

                return payment;
            }

            if(silentPaymentAddress != null) {
                return new SilentPayment(silentPaymentAddress, label, value, sendMax);
            } else {
                return new Payment(address, label, value, sendMax);
            }
        }

        private static Payment getPayment(Wallet wallet, DnsPayment dnsPayment, String label, long value, boolean sendMax) {
            if(dnsPayment.hasSilentPaymentAddress() && (!dnsPayment.hasAddress() || wallet.canSendSilentPayments())) {
                return new SilentPayment(dnsPayment.bitcoinURI().getSilentPaymentAddress(), label, value, sendMax);
            } else if(dnsPayment.hasAddress()) {
                return new Payment(dnsPayment.bitcoinURI().getAddress(), label, value, sendMax);
            } else if(dnsPayment.hasMisplacedSilentPaymentAddress()) {
                throw new IllegalArgumentException("Payment to " + dnsPayment + " is set incorrectly, placing its silent payment address under the parameter for a different network.");
            } else if(dnsPayment.hasOtherNetworkSilentPaymentAddress()) {
                throw new IllegalArgumentException("Payment to " + dnsPayment + " contains a silent payment address for a different network.");
            } else {
                throw new IllegalArgumentException("Payment to " + dnsPayment + " has no associated address.");
            }
        }
    }

    private static class SendToAddressStringConverter extends StringConverter<SendToAddress> {
        private final AddressStringConverter addressStringConverter = new AddressStringConverter();

        @Override
        public SendToAddress fromString(String value) {
            Optional<String> optDnsPaymentHrn = DnsPayment.getHrn(value);
            if(optDnsPaymentHrn.isPresent()) {
                return new SendToAddress(optDnsPaymentHrn.get());
            }

            try {
                SilentPaymentAddress silentPaymentAddress = SilentPaymentAddress.from(value);
                return new SendToAddress(silentPaymentAddress);
            } catch(Exception e) {
                Address address = addressStringConverter.fromString(value);
                return address == null ? null : new SendToAddress(address);
            }
        }

        @Override
        public String toString(SendToAddress value) {
            return value.toString();
        }
    }

    private class CreatePaymentsService extends Service<List<Payment>> {
        @Override
        protected Task<List<Payment>> createTask() {
            return new Task<>() {
                @Override
                protected List<Payment> call() throws Exception {
                    return getPayments();
                }
            };
        }

        private List<Payment> getPayments() throws DnsPaymentValidationException, IOException, ExecutionException, InterruptedException, BitcoinURIParseException {
            List<Payment> payments = new ArrayList<>();
            Grid grid = spreadsheetView.getGrid();
            String firstLabel = null;
            for(int row = 0; row < grid.getRowCount(); row++) {
                ObservableList<SpreadsheetCell> rowCells = spreadsheetView.getItems().get(row);
                SendToAddress sendToAddress = (SendToAddress)rowCells.get(0).getItem();
                Double value = (Double)rowCells.get(1).getItem();
                String label = (String)rowCells.get(2).getItem();
                if(firstLabel == null) {
                    firstLabel = label;
                }
                if(label == null || label.isEmpty()) {
                    label = firstLabel;
                }

                if(sendToAddress != null && value != null) {
                    payments.add(sendToAddress.toPayment(wallet, label, bitcoinUnit.getSatsValue(value), false));
                }
            }

            return payments;
        }
    }

    record SendToPayment(Payment payment, SendToAddress sendToAddress) {}

    record CsvPayments(List<SendToPayment> payments, List<String> invalidAddresses, List<String> unreadAmounts) {
        static CsvPayments read(Reader reader, UnitFormat unitFormat, BitcoinUnit bitcoinUnit) throws IOException {
            CsvPayments csvPayments = new CsvPayments(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
            UnitFormatDoubleConverter amountConverter = new UnitFormatDoubleConverter(unitFormat, bitcoinUnit);
            //A spreadsheet saves a UTF-8 CSV with a byte order mark, which is not part of the first recipient
            BufferedReader bufferedReader = new BufferedReader(reader);
            bufferedReader.mark(1);
            if(bufferedReader.read() != '\uFEFF') {
                bufferedReader.reset();
            }

            CsvReader csvReader = new CsvReader(bufferedReader);
            //Blank lines are counted, so a row is reported by its place in the file
            csvReader.setSkipEmptyRecords(false);
            boolean firstRow = true;
            while(csvReader.readRecord()) {
                if(Arrays.stream(csvReader.getValues()).allMatch(String::isBlank)) {
                    continue;
                }

                //Read as a pasted amount is, so digits beyond the places of the unit are cut
                Double value = amountConverter.fromString(csvReader.get(1));
                long amount = value == null ? -1 : bitcoinUnit.getSatsValue(value);
                String label = csvReader.get(2);
                SendToPayment sendToPayment = null;
                String invalidAddress = null;
                Optional<String> optDnsPaymentHrn = DnsPayment.getHrn(csvReader.get(0));
                if(optDnsPaymentHrn.isPresent()) {
                    Payment payment = new Payment(null, label, amount, false);
                    sendToPayment = new SendToPayment(payment, new SendToAddress(optDnsPaymentHrn.get()));
                } else {
                    try {
                        Payment payment;
                        try {
                            payment = new SilentPayment(SilentPaymentAddress.from(csvReader.get(0)), label, amount, false);
                        } catch(Exception e) {
                            payment = new Payment(Address.fromString(csvReader.get(0)), label, amount, false);
                        }
                        sendToPayment = new SendToPayment(payment, SendToAddress.fromPayment(payment));
                    } catch(InvalidAddressException e) {
                        invalidAddress = e.getMessage();
                    }
                }

                if(sendToPayment != null && value != null) {
                    csvPayments.payments().add(sendToPayment);
                } else if(value != null) {
                    csvPayments.invalidAddresses().add(invalidAddress);
                } else if(sendToPayment != null || !firstRow) {
                    //A first row with neither a recipient nor an amount is a header line. Any other row is a payment, and one left out of the batch needs to be known of
                    String unreadAmount = csvReader.get(1).trim();
                    csvPayments.unreadAmounts().add("row " + (csvReader.getCurrentRecord() + 1) + (unreadAmount.isEmpty() ? "" : " (" + unreadAmount + ")"));
                }

                firstRow = false;
            }

            return csvPayments;
        }
    }
}
