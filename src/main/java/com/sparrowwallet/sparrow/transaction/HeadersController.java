package com.sparrowwallet.sparrow.transaction;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.psbt.*;
import com.sparrowwallet.drongo.silentpayments.InvalidSilentPaymentException;
import com.sparrowwallet.drongo.silentpayments.SilentPayment;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentAddress;
import com.sparrowwallet.drongo.uri.BitcoinURI;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.hummingbird.UR;
import com.sparrowwallet.hummingbird.registry.CryptoPSBT;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.control.*;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5Brands;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Device;
import com.sparrowwallet.sparrow.io.bbqr.BBQR;
import com.sparrowwallet.sparrow.io.bbqr.BBQRType;
import com.sparrowwallet.sparrow.net.ElectrumServer;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.payjoin.Payjoin;
import com.sparrowwallet.sparrow.wallet.Entry;
import com.sparrowwallet.sparrow.wallet.HashIndexEntry;
import com.sparrowwallet.sparrow.wallet.TransactionEntry;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.collections.FXCollections;
import javafx.collections.ObservableMap;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.AccessibleRole;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.control.DateCell;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import javafx.util.StringConverter;
import org.controlsfx.glyphfont.Glyph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tornadofx.control.DateTimePicker;
import tornadofx.control.Field;
import tornadofx.control.Fieldset;
import com.google.common.eventbus.Subscribe;
import tornadofx.control.Form;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.sparrowwallet.sparrow.AppServices.showErrorDialog;

public class HeadersController extends TransactionFormController implements Initializable, DynamicUpdate {
    private static final Logger log = LoggerFactory.getLogger(HeadersController.class);
    public static final String LOCKTIME_DATE_FORMAT = "yyyy-MM-dd HH:mm:ss";
    public static final String BLOCK_TIMESTAMP_DATE_FORMAT = "yyyy-MM-dd HH:mm:ss ZZZ";
    public static final String UNFINALIZED_TXID_CLASS = "unfinalized-txid";

    public static final String MAX_LOCKTIME_DATE = "2106-02-07T06:28:15Z";
    public static final String MIN_LOCKTIME_DATE = "1985-11-05T00:53:20Z";

    private static final Pattern MIN_MEMPOOL_FEE = Pattern.compile("the transaction was rejected by network rules.*mempool min fee not met, (\\d+) < (\\d+).*", Pattern.DOTALL | Pattern.MULTILINE);
    private static final Pattern RBF_INSUFFICIENT_FEE = Pattern.compile("insufficient fee, rejecting replacement.*?(?<![\\d.])(\\d++\\.?+\\d*+) < (\\d++\\.?+\\d*+)");
    private static final Pattern RBF_INSUFFICIENT_FEE_RATE = Pattern.compile("insufficient fee, rejecting replacement.*new feerate (\\d++\\.?+\\d*+)[^\\d]*+(\\d++\\.?+\\d*+)[^\\d]*+");

    private static final double FEE_MULTIPLE_LIMIT = 100d;

    private HeadersForm headersForm;

    //The txid:height last asked about, so that a redraw does not ask again, and the request that asked it
    private String verificationRequestedPair;

    //The txid:height the connected server answered without proving. Only an answer marks the form, so the wait for one is not itself an accusation,
    //and only this connection's: what one server would not prove is not something the next has been asked, still less refused
    private String verificationUnprovenPair;

    private ElectrumServer.TransactionVerificationService verificationService;

    @FXML
    private IdLabel id;

    @FXML
    private ToggleButton copyTxid;

    @FXML
    private ToggleButton openBlockExplorer;

    @FXML
    private TransactionDiagram transactionDiagram;

    @FXML
    private TransactionDiagramLabel transactionDiagramLabel;

    @FXML
    private IntegerSpinner version;

    @FXML
    private CopyableLabel segwit;

    @FXML
    private ToggleGroup locktimeToggleGroup;

    @FXML
    private ToggleButton locktimeNoneType;

    @FXML
    private ToggleButton locktimeBlockType;

    @FXML
    private ToggleButton locktimeDateType;

    @FXML
    private Fieldset locktimeFieldset;

    @FXML
    private Field locktimeNoneField;

    @FXML
    private Field locktimeBlockField;

    @FXML
    private Field locktimeDateField;

    @FXML
    private IntegerSpinner locktimeNone;

    @FXML
    private IntegerSpinner locktimeBlock;

    @FXML
    private Hyperlink locktimeCurrentHeight;

    @FXML
    private Label futureBlockWarning;

    @FXML
    private DateTimePicker locktimeDate;

    @FXML
    private Label futureDateWarning;

    @FXML
    private CopyableLabel size;

    @FXML
    private CopyableLabel virtualSize;

    @FXML
    private CopyableCoinLabel fee;

    @FXML
    private CopyableLabel feeRate;

    @FXML
    private DynamicForm blockchainForm;

    @FXML
    private Label blockStatus;

    @FXML
    private Label unverifiedWarning;

    @FXML
    private Field blockHeightField;

    @FXML
    private CopyableLabel blockHeight;

    @FXML
    private Field blockTimestampField;

    @FXML
    private CopyableLabel blockTimestamp;

    @FXML
    private Field signedByField;

    @FXML
    private CopyableLabel signedBy;

    @FXML
    private Form blockchainSpacerForm;

    @FXML
    private Form signingWalletForm;

    @FXML
    private ComboBox<Wallet> signingWallet;

    @FXML
    private Label noWalletsWarning;

    @FXML
    private Hyperlink noWalletsWarningLink;

    @FXML
    private Form sigHashForm;

    @FXML
    private ComboBox<SigHash> sigHash;

    @FXML
    private VBox finalizeButtonBox;

    @FXML
    private Button finalizeTransaction;

    @FXML
    private Form signaturesForm;

    @FXML
    private SignaturesProgressBar signaturesProgressBar;

    @FXML
    private ProgressBar broadcastProgressBar;

    @FXML
    private HBox signButtonBox;

    @FXML
    private Button signButton;

    @FXML
    private HBox broadcastButtonBox;

    @FXML
    private Button viewFinalButton;

    @FXML
    private Button broadcastButton;

    @FXML
    private Button showTransactionButton;

    @FXML
    private Button saveFinalButton;

    @FXML
    private Button payjoinButton;

    private ElectrumServer.TransactionMempoolService transactionMempoolService;

    private BitcoinURI payjoinURI;

    private final Map<Integer, String> outputIndexLabels = new TreeMap<>();

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        EventManager.get().register(this);
    }

    void setModel(HeadersForm form) {
        this.headersForm = form;
        initializeView();
    }

    @Override
    protected TransactionForm getTransactionForm() {
        return headersForm;
    }

    private void setTransactionLocktime(Transaction tx, long locktime) {
        tx.setLocktime(locktime);
        if(headersForm.getPsbt() != null) {
            headersForm.getPsbt().setFallbackLocktime(locktime);
            tx.setLocktime(headersForm.getPsbt().getTransaction().getLocktime());
        }
    }

    private void initializeView() {
        Transaction tx = headersForm.getTransaction();

        updateTxId();

        version.setValueFactory(new IntegerSpinner.ValueFactory(1, 3, (int)tx.getVersion()));
        version.valueProperty().addListener((obs, oldValue, newValue) -> {
            if(newValue == null || newValue < 1 || newValue > 3) {
                return;
            }

            tx.setVersion(newValue);
            if(headersForm.getPsbt() != null) {
                headersForm.getPsbt().setTxVersion((long)newValue);
            }
            if(oldValue != null) {
                EventManager.get().post(new TransactionChangedEvent(tx));
            }
        });

        updateType();

        locktimeToggleGroup.selectedToggleProperty().addListener((ov, old_toggle, new_toggle) -> {
            if(new_toggle == null) {
                old_toggle.setSelected(true);
            } else {
                //The first selection shows the locktime the transaction already has, so neither it nor a PSBT's fallback locktime is written until the selection changes
                String selection = locktimeToggleGroup.getSelectedToggle().getUserData().toString();
                if(selection.equals("none")) {
                    locktimeFieldset.getChildren().remove(locktimeDateField);
                    locktimeFieldset.getChildren().remove(locktimeBlockField);
                    locktimeFieldset.getChildren().remove(locktimeNoneField);
                    locktimeFieldset.getChildren().add(locktimeNoneField);
                    if(old_toggle != null) {
                        setTransactionLocktime(tx, 0);
                        EventManager.get().post(new TransactionChangedEvent(tx));
                    }
                } else if(selection.equals("block")) {
                    locktimeFieldset.getChildren().remove(locktimeDateField);
                    locktimeFieldset.getChildren().remove(locktimeBlockField);
                    locktimeFieldset.getChildren().remove(locktimeNoneField);
                    locktimeFieldset.getChildren().add(locktimeBlockField);
                    Integer block = locktimeBlock.getValue();
                    if(block != null) {
                        locktimeCurrentHeight.setVisible(headersForm.isEditable() && AppServices.getCurrentBlockHeight() != null && block < AppServices.getCurrentBlockHeight());
                        futureBlockWarning.setVisible(AppServices.getCurrentBlockHeight() != null && block > AppServices.getCurrentBlockHeight());
                        if(old_toggle != null) {
                            setTransactionLocktime(tx, block);
                            EventManager.get().post(new TransactionChangedEvent(tx));
                        }
                    }
                } else {
                    locktimeFieldset.getChildren().remove(locktimeBlockField);
                    locktimeFieldset.getChildren().remove(locktimeDateField);
                    locktimeFieldset.getChildren().remove(locktimeNoneField);
                    locktimeFieldset.getChildren().add(locktimeDateField);
                    LocalDateTime date = locktimeDate.getDateTimeValue();
                    if(date != null) {
                        locktimeDate.setDateTimeValue(date);
                        futureDateWarning.setVisible(date.isAfter(LocalDateTime.now()));
                        if(old_toggle != null) {
                            setTransactionLocktime(tx, date.atZone(ZoneId.systemDefault()).toEpochSecond());
                            EventManager.get().post(new TransactionChangedEvent(tx));
                        }
                    }
                }
            }
        });

        locktimeCurrentHeight.managedProperty().bind(locktimeCurrentHeight.visibleProperty());
        locktimeCurrentHeight.setVisible(false);
        futureBlockWarning.managedProperty().bind(futureBlockWarning.visibleProperty());
        futureBlockWarning.setVisible(false);
        futureDateWarning.managedProperty().bind(futureDateWarning.visibleProperty());
        futureDateWarning.setVisible(false);
        unverifiedWarning.managedProperty().bind(unverifiedWarning.visibleProperty());
        unverifiedWarning.setVisible(false);

        locktimeNone.setValueFactory(new IntegerSpinner.ValueFactory(0, (int)Transaction.MAX_BLOCK_LOCKTIME-1, 0));
        if(tx.getLocktime() < Transaction.MAX_BLOCK_LOCKTIME) {
            locktimeBlock.setValueFactory(new IntegerSpinner.ValueFactory(0, (int)Transaction.MAX_BLOCK_LOCKTIME-1, (int)tx.getLocktime()));
            if(tx.getLocktime() == 0) {
                locktimeToggleGroup.selectToggle(locktimeNoneType);
            } else {
                locktimeToggleGroup.selectToggle(locktimeBlockType);
            }
            LocalDateTime date = Instant.now().atZone(ZoneId.systemDefault()).toLocalDateTime();
            locktimeDate.setDateTimeValue(date);
        } else {
            locktimeBlock.setValueFactory(new IntegerSpinner.ValueFactory(0, (int)Transaction.MAX_BLOCK_LOCKTIME-1));
            LocalDateTime date = Instant.ofEpochSecond(tx.getLocktime()).atZone(ZoneId.systemDefault()).toLocalDateTime();
            locktimeDate.setDateTimeValue(date);
            locktimeToggleGroup.selectToggle(locktimeDateType);
        }

        locktimeBlock.valueProperty().addListener((obs, oldValue, newValue) -> {
            if(newValue == null || newValue < 0 || newValue >= Transaction.MAX_BLOCK_LOCKTIME) {
                return;
            }

            setTransactionLocktime(tx, newValue);
            locktimeCurrentHeight.setVisible(headersForm.isEditable() && AppServices.getCurrentBlockHeight() != null && newValue < AppServices.getCurrentBlockHeight());
            futureBlockWarning.setVisible(AppServices.getCurrentBlockHeight() != null && newValue > AppServices.getCurrentBlockHeight());
            if(oldValue != null) {
                EventManager.get().post(new TransactionChangedEvent(tx));
                EventManager.get().post(new TransactionLocktimeChangedEvent(tx));
            }
        });

        LocalDateTime maxLocktimeDate = Instant.parse(MAX_LOCKTIME_DATE).atZone(ZoneId.systemDefault()).toLocalDateTime();
        LocalDateTime minLocktimeDate = Instant.parse(MIN_LOCKTIME_DATE).atZone(ZoneId.systemDefault()).toLocalDateTime();
        locktimeDate.setDayCellFactory(d ->
                new DateCell() {
                    @Override
                    public void updateItem(LocalDate item, boolean empty) {
                        super.updateItem(item, empty);
                        setDisable(item.isAfter(maxLocktimeDate.toLocalDate()) || item.isBefore(minLocktimeDate.toLocalDate()));
                    }
                });

        locktimeDate.setFormat(LOCKTIME_DATE_FORMAT);
        locktimeDate.dateTimeValueProperty().addListener((obs, oldValue, newValue) -> {
            int caret = locktimeDate.getEditor().getCaretPosition();
            locktimeDate.getEditor().setText(newValue.format(DateTimeFormatter.ofPattern(locktimeDate.getFormat())));
            locktimeDate.getEditor().positionCaret(caret);
            setTransactionLocktime(tx, newValue.atZone(ZoneId.systemDefault()).toEpochSecond());
            futureDateWarning.setVisible(newValue.isAfter(LocalDateTime.now()));
            if(oldValue != null) {
                EventManager.get().post(new TransactionChangedEvent(tx));
            }
        });

        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(LOCKTIME_DATE_FORMAT);
        locktimeDate.setConverter(new StringConverter<LocalDate>() {
            public String toString(LocalDate object) {
                LocalDateTime value = locktimeDate.getDateTimeValue();
                return (value != null) ? value.format(formatter) : "";
            }

            public LocalDate fromString(String value) {
                if(value == null) {
                    locktimeDate.setDateTimeValue(null);
                    return null;
                }

                LocalDateTime localDateTime = LocalDateTime.parse(value, formatter);
                if(localDateTime.isAfter(maxLocktimeDate) || localDateTime.isBefore(minLocktimeDate)) {
                    throw new IllegalArgumentException("Invalid locktime date");
                }
                locktimeDate.setDateTimeValue(localDateTime);
                return locktimeDate.getDateTimeValue().toLocalDate();
            }
        });

        locktimeDate.getEditor().textProperty().addListener((observable, oldValue, newValue) -> {
            String controlValue = locktimeDate.getDateTimeValue().format(DateTimeFormatter.ofPattern(locktimeDate.getFormat()));
            if(!controlValue.equals(newValue) && !locktimeDate.getStyleClass().contains("edited")) {
                locktimeDate.getStyleClass().add("edited");
            }
        });

        locktimeDate.addEventFilter(KeyEvent.ANY, event -> {
            if(event.getCode() == KeyCode.ENTER) {
                locktimeDate.getStyleClass().remove("edited");
            }
        });

        updateEditable(headersForm.isEditable());

        updateSize();

        Long feeAmt = null;
        if(headersForm.getPsbt() != null) {
            feeAmt = headersForm.getPsbt().getFee();
        } else if(headersForm.getTransaction().getInputs().size() == 1 && headersForm.getTransaction().getInputs().get(0).isCoinBase()) {
            feeAmt = 0L;
        } else if(headersForm.getInputTransactions() != null) {
            feeAmt = calculateFee(headersForm.getInputTransactions());
        } else {
            Wallet wallet = getWalletFromTransactionInputs();
            if(wallet != null) {
                feeAmt = calculateFee(wallet.getWalletTransactions());
            }
        }

        if(feeAmt != null) {
            updateFee(feeAmt);
        }

        boolean silentPaymentOutput = headersForm.getPsbt() != null && headersForm.getPsbt().getPsbtOutputs().stream().anyMatch(o -> o.getSilentPaymentAddress() != null);
        payjoinURI = silentPaymentOutput ? null : getPayjoinURI();
        transactionDiagram.setPayjoinURI(payjoinURI);

        headersForm.walletTransactionProperty().addListener((observable, oldValue, walletTransaction) -> {
            transactionDiagram.update(walletTransaction);
        });
        transactionDiagram.labelProperty().set(transactionDiagramLabel);
        headersForm.setWalletTransaction(getWalletTransaction(headersForm.getInputTransactions()));

        blockchainForm.managedProperty().bind(blockchainForm.visibleProperty());
        blockchainSpacerForm.managedProperty().bind(blockchainForm.managedProperty());

        signingWalletForm.managedProperty().bind(signingWalletForm.visibleProperty());
        sigHashForm.managedProperty().bind(sigHashForm.visibleProperty());
        finalizeButtonBox.managedProperty().bind(finalizeButtonBox.visibleProperty());

        signaturesForm.managedProperty().bind(signaturesForm.visibleProperty());
        signButtonBox.managedProperty().bind(signButtonBox.visibleProperty());
        broadcastButtonBox.managedProperty().bind(broadcastButtonBox.visibleProperty());

        signaturesProgressBar.managedProperty().bind(signaturesProgressBar.visibleProperty());
        broadcastProgressBar.managedProperty().bind(broadcastProgressBar.visibleProperty());
        broadcastProgressBar.visibleProperty().bind(signaturesProgressBar.visibleProperty().not());
        blockStatus.accessibleTextProperty().bind(Bindings.concat("Transaction status: ", blockStatus.textProperty()));
        //A read-only text field rather than text, as VoiceOver keeps reading the first value it saw of text that later changes
        blockStatus.setAccessibleRole(AccessibleRole.TEXT_FIELD);
        //A Tab stop, as confirmations are not announced as they arrive and the status is otherwise reached only once, on broadcast
        blockStatus.setFocusTraversable(true);

        broadcastButton.managedProperty().bind(broadcastButton.visibleProperty());
        showTransactionButton.managedProperty().bind(showTransactionButton.visibleProperty());
        showTransactionButton.visibleProperty().bind(broadcastButton.visibleProperty().not());
        saveFinalButton.managedProperty().bind(saveFinalButton.visibleProperty());
        saveFinalButton.visibleProperty().bind(broadcastButton.visibleProperty().not());
        broadcastButton.visibleProperty().bind(AppServices.onlineProperty());

        boolean isPayjoinOriginalTx = payjoinURI != null && headersForm.getPsbt() != null && headersForm.getPsbt().getPsbtInputs().stream().noneMatch(PSBTInput::isFinalized);
        payjoinButton.managedProperty().bind(payjoinButton.visibleProperty());
        payjoinButton.visibleProperty().set(isPayjoinOriginalTx);
        broadcastButton.setDefaultButton(!isPayjoinOriginalTx);

        blockchainForm.setVisible(false);
        signingWalletForm.setVisible(false);
        sigHashForm.setVisible(false);
        finalizeButtonBox.setVisible(false);
        signaturesForm.setVisible(false);
        signButtonBox.setVisible(false);
        broadcastButtonBox.setVisible(false);

        if(headersForm.getBlockTransaction() != null) {
            updateBlockchainForm(headersForm.getBlockTransaction(), AppServices.getCurrentBlockHeight());
        } else if(headersForm.getPsbt() != null) {
            PSBT psbt = headersForm.getPsbt();

            if(headersForm.isEditable()) {
                signingWalletForm.setVisible(true);
                sigHashForm.setVisible(true);
                finalizeButtonBox.setVisible(true);
            } else if(headersForm.getPsbt().isSigned()) {
                signaturesForm.setVisible(true);
                broadcastButtonBox.setVisible(true);
            } else {
                signingWalletForm.setVisible(true);
                finalizeButtonBox.setVisible(true);
                finalizeTransaction.setText("Set Signing Wallet");
            }

            signingWallet.managedProperty().bind(signingWallet.visibleProperty());
            noWalletsWarning.managedProperty().bind(noWalletsWarning.visibleProperty());
            noWalletsWarningLink.managedProperty().bind(noWalletsWarningLink.visibleProperty());
            noWalletsWarningLink.visibleProperty().bind(noWalletsWarning.visibleProperty());

            boolean taprootInput = psbt.getPsbtInputs().stream().anyMatch(PSBTInput::isTaproot);
            SigHash requiredSigHash = taprootInput ? SigHash.DEFAULT : SigHash.ALL;
            SigHash psbtSigHash = silentPaymentOutput ? requiredSigHash : psbt.getPsbtInputs().stream().map(PSBTInput::getSigHash).filter(Objects::nonNull).findFirst().orElse(requiredSigHash);
            sigHash.setItems(FXCollections.observableList(silentPaymentOutput ? List.of(requiredSigHash) : (taprootInput ? SigHash.TAPROOT_SIGNING_TYPES : SigHash.LEGACY_SIGNING_TYPES)));
            sigHash.setValue(psbtSigHash);
            //Silent payments require every input to sign with SIGHASH_ALL, so the only value offered replaces any other the PSBT requests
            if(silentPaymentOutput && headersForm.isEditable()) {
                for(PSBTInput psbtInput : psbt.getPsbtInputs()) {
                    if(psbtInput.getSigHash() != null && psbtInput.getSigHash() != SigHash.ALL && psbtInput.getSigHash() != SigHash.DEFAULT) {
                        psbtInput.setSigHash(requiredSigHash == SigHash.DEFAULT && !psbtInput.isTaproot() ? SigHash.ALL : requiredSigHash);
                    }
                }
            }
            sigHash.setConverter(new StringConverter<>() {
                @Override
                public String toString(SigHash sigHash) {
                    if(sigHash == null) {
                        return "";
                    }

                    boolean recommended = (taprootInput && sigHash == SigHash.DEFAULT) || (!taprootInput && sigHash == SigHash.ALL);
                    return sigHash.getName() + (recommended ? (silentPaymentOutput ? " (Required)" : " (Recommended)") : "");
                }

                @Override
                public SigHash fromString(String string) {
                    return null;
                }
            });
            sigHash.valueProperty().addListener((observable, oldValue, newValue) -> {
                if(newValue == SigHash.NONE || newValue == SigHash.ANYONECANPAY_NONE) {
                    Optional<ButtonType> optType = AppServices.showWarningDialog("Confirm Sighash None",
                            "A sighash value of none means the signature does not commit to any of the outputs, and can be reused on a transaction with different outputs.\n\nAre you sure?",
                            ButtonType.NO, ButtonType.YES);
                    if(optType.isEmpty() || optType.get() != ButtonType.YES) {
                        Platform.runLater(() -> sigHash.getSelectionModel().select(oldValue));
                        return;
                    }
                }

                for(PSBTInput psbtInput : psbt.getPsbtInputs()) {
                    psbtInput.setSigHash(newValue == SigHash.DEFAULT && !psbtInput.isTaproot() ? SigHash.ALL : newValue);
                }
            });

            Platform.runLater(this::requestOpenWallets);
        }

        headersForm.signingWalletProperty().addListener((observable, oldValue, signingWallet) -> {
            initializeSignButton(signingWallet);
            updateSignedKeystores(signingWallet);

            int threshold = signingWallet.getDefaultPolicy().getNumSignaturesRequired();
            signaturesProgressBar.initialize(headersForm.getSignatureKeystoreMap(), threshold);

            learnSilentPaymentAddresses(signingWallet, headersForm.getPsbt());
        });

        blockchainForm.setDynamicUpdate(this);

        //Offline there is no status to fetch, so derive the signed transaction form directly here
        if(headersForm.getPsbt() == null && headersForm.getBlockTransaction() == null && !AppServices.isConnected()) {
            updateSignedTransactionForm();
        }
    }

    private void requestOpenWallets() {
        if(id.getScene() != null) {
            EventManager.get().post(new RequestOpenWalletsEvent());
        } else {
            Platform.runLater(this::requestOpenWallets);
        }
    }

    private void updateType() {
        String type = "Legacy";
        if(headersForm.getTransaction().isSegwit() || (headersForm.getPsbt() != null && headersForm.getPsbt().getPsbtInputs().stream().anyMatch(in -> in.getWitnessUtxo() != null))) {
            type = "Segwit";
        }
        segwit.setText(type);
    }

    private void updateSize() {
        size.setText(headersForm.getTransaction().getSize() + " B");
        UnitFormat format = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();
        virtualSize.setText(format.formatDecimalValue(getVirtualSize(), 2) + " vB");
    }

    /**
     * Returns the virtual size the transaction will have once broadcast. Until a silent payments transaction is signed its output scripts have not
     * been computed, so the transaction is short of the P2TR outputs they become, and the size the send tab derived the fee from is the larger one.
     */
    private double getVirtualSize() {
        double virtualSize = headersForm.getTransaction().getVirtualSize();
        if(headersForm.getPsbt() != null) {
            List<TransactionOutput> txOutputs = headersForm.getTransaction().getOutputs();
            List<PSBTOutput> psbtOutputs = headersForm.getPsbt().getPsbtOutputs();
            for(int i = 0; i < txOutputs.size(); i++) {
                if(psbtOutputs.get(i).getSilentPaymentAddress() != null && txOutputs.get(i).getScriptBytes().length == 0) {
                    virtualSize += SilentPayment.OUTPUT_SCRIPT_LENGTH;
                }
            }
        }

        return virtualSize;
    }

    private Long calculateFee(Map<Sha256Hash, BlockTransaction> inputTransactions) {
        long feeAmt = 0L;
        for(TransactionInput input : headersForm.getTransaction().getInputs()) {
            if(input.isCoinBase()) {
                return 0L;
            }

            BlockTransaction inputTx = inputTransactions.get(input.getOutpoint().getHash());
            if(inputTx == null && headersForm.getInputTransactions() != null) {
                inputTx = headersForm.getInputTransactions().get(input.getOutpoint().getHash());
            }

            if(inputTx != null && inputTx.getTransaction() == null) {
                fee.setText("Unknown");
                return null;
            }

            if(inputTx == null) {
                if(headersForm.allInputsFetched()) {
                    throw new IllegalStateException("Cannot find transaction for hash " + input.getOutpoint().getHash());
                } else {
                    //Still paging
                    fee.setText("Unknown (" + headersForm.getMaxInputFetched() + " of " + headersForm.getTransaction().getInputs().size() + " inputs fetched)");
                    return null;
                }
            }

            feeAmt += inputTx.getTransaction().getOutputs().get((int)input.getOutpoint().getIndex()).getValue();
        }

        for(TransactionOutput output : headersForm.getTransaction().getOutputs()) {
            feeAmt -= output.getValue();
        }

        return feeAmt;
    }

    private void updateFee(Long feeAmt) {
        fee.setValue(feeAmt);
        double feeRateAmt = feeAmt.doubleValue() / getVirtualSize();
        UnitFormat format = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();
        feeRate.setText(format.formatDecimalValue(feeRateAmt, 2) + " sats/vB" + (headersForm.isTransactionFinalized() ? "" : " (non-final)"));
    }

    private WalletTransaction getWalletTransaction(Map<Sha256Hash, BlockTransaction> inputTransactions) {
        Wallet wallet = getWalletFromTransactionInputs();

        Transaction transaction = headersForm.getTransaction();
        if(wallet != null) {
            Map<Sha256Hash, BlockTransaction> walletInputTransactions = inputTransactions;
            if(walletInputTransactions == null) {
                Set<Sha256Hash> refs = transaction.getInputs().stream().map(txInput -> txInput.getOutpoint().getHash()).collect(Collectors.toSet());
                walletInputTransactions = wallet.getWalletTransactions();
                walletInputTransactions.keySet().retainAll(refs);
            }

            Map<BlockTransactionHashIndex, WalletNode> selectedTxos = new LinkedHashMap<>();
            Map<BlockTransactionHashIndex, WalletNode> walletTxos = wallet.getWalletTxos();
            for(TransactionInput txInput : transaction.getInputs()) {
                BlockTransactionHashIndex selectedTxo = walletTxos.keySet().stream().filter(txo -> txInput.getOutpoint().getHash().equals(txo.getHash()) && txInput.getOutpoint().getIndex() == txo.getIndex())
                        .findFirst().orElse(getBlockTransactionInput(walletInputTransactions, txInput));
                selectedTxos.put(selectedTxo, walletTxos.get(selectedTxo));
            }

            List<Payment> payments = new ArrayList<>();
            List<WalletTransaction.Output> outputs = new ArrayList<>();
            Map<WalletNode, Long> changeMap = new LinkedHashMap<>();
            Map<Script, WalletNode> receiveOutputScripts = wallet.getWalletOutputScripts(KeyPurpose.RECEIVE);
            Map<Script, WalletNode> changeOutputScripts = wallet.getWalletOutputScripts(wallet.getChangeKeyPurpose());
            Set<Payment> matchedPayments = new HashSet<>();
            for(TransactionOutput txOutput : transaction.getOutputs()) {
                WalletNode changeNode = changeOutputScripts.get(txOutput.getScript());
                if(changeNode != null) {
                    if(transaction.getOutputs().size() == 4 && transaction.getOutputs().stream().anyMatch(txo -> txo != txOutput && txo.getValue() == txOutput.getValue())) {
                        Payment.Type type = selectedTxos.values().stream().allMatch(Objects::nonNull) ? Payment.Type.FAKE_MIX : Payment.Type.MIX;
                        WalletNodePayment mixPayment = new WalletNodePayment(changeNode, ".." + changeNode + " (" + type.toDisplayString() + ")", txOutput.getValue(), false, type);
                        payments.add(mixPayment);
                        outputs.add(new WalletTransaction.ConsolidationOutput(txOutput, mixPayment, txOutput.getValue()));
                    } else {
                        if(!changeMap.containsKey(changeNode)) {
                            changeMap.put(changeNode, txOutput.getValue());
                        }
                        outputs.add(new WalletTransaction.ChangeOutput(txOutput, changeNode, txOutput.getValue()));
                    }
                } else {
                    SilentPaymentAddress spAddress = headersForm.getSilentPaymentAddress(txOutput);
                    Address toAddress = headersForm.getDisplayAddress(txOutput);
                    if(spAddress != null && wallet.getPolicyType() == PolicyType.SINGLE_SP && wallet.getSilentPaymentScanAddress().getChangeAddress().getSilentPaymentAddress().equals(spAddress)) {
                        if(transaction.getOutputs().size() == 4 && transaction.getOutputs().stream().anyMatch(txo -> txo != txOutput && txo.getValue() == txOutput.getValue())) {
                            Payment.Type type = selectedTxos.values().stream().allMatch(Objects::nonNull) ? Payment.Type.FAKE_MIX : Payment.Type.MIX;
                            SilentPayment mixPayment = new SilentPayment(spAddress, toAddress, "(" + type.toDisplayString() + ")", txOutput.getValue(), false, type);
                            payments.add(mixPayment);
                            outputs.add(new WalletTransaction.SilentPaymentConsolidationOutput(txOutput, mixPayment));
                        } else {
                            SilentPayment changePayment = new SilentPayment(spAddress, toAddress, null, txOutput.getValue(), false);
                            outputs.add(new WalletTransaction.SilentPaymentChangeOutput(txOutput, changePayment));
                        }
                    } else {
                        Payment.Type paymentType = Payment.Type.DEFAULT;
                        Wallet masterWallet = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
                        Wallet premixWallet = masterWallet.getChildWallet(StandardAccount.WHIRLPOOL_PREMIX);
                        if(premixWallet != null && transaction.getOutputs().stream().anyMatch(premixWallet::isWalletTxo) && txOutput.getIndex() == 1) {
                            paymentType = Payment.Type.WHIRLPOOL_FEE;
                        }

                        BlockTransactionHashIndex receivedTxo = walletTxos.keySet().stream().filter(txo -> txo.getHash().equals(txOutput.getHash()) && txo.getIndex() == txOutput.getIndex()).findFirst().orElse(null);
                        String label = headersForm.getName() == null || (headersForm.getName().startsWith("[") && headersForm.getName().endsWith("]") && headersForm.getName().length() == 8) ? null : headersForm.getName();
                        WalletNode receiveNode = receiveOutputScripts.get(txOutput.getScript());
                        String externalOutputLabel = wallet.getExternalOutputLabel(new HashIndex(txOutput.getHash(), txOutput.getIndex()));
                        if(receivedTxo != null) {
                            label = receivedTxo.getLabel();
                        } else if(externalOutputLabel != null) {
                            label = externalOutputLabel;
                        }
                        if(toAddress != null || spAddress != null) {
                            Payment payment;
                            if(spAddress != null) {
                                payment = new SilentPayment(spAddress, toAddress, label, txOutput.getValue(), false);
                            } else if(receiveNode != null) {
                                payment = new WalletNodePayment(receiveNode, label, txOutput.getValue(), false, paymentType);
                            } else {
                                payment = new Payment(toAddress, label, txOutput.getValue(), false, paymentType);
                            }
                            WalletTransaction createdTx = AppServices.get().getCreatedTransaction(selectedTxos.keySet());
                            Payment createdPayment = createdTx == null ? null : getCreatedPayment(createdTx.getPayments(), matchedPayments, payment, spAddress);
                            if(createdPayment != null) {
                                payment.setLabel(createdPayment.getLabel());
                                outputIndexLabels.put(txOutput.getIndex(), createdPayment.getLabel());
                            }
                            payments.add(payment);
                            if(payment instanceof SilentPayment silentPayment) {
                                if(wallet.getPolicyType() == PolicyType.SINGLE_SP && wallet.getSilentPaymentScanAddress().getSilentPaymentAddress().equals(spAddress)) {
                                    outputs.add(new WalletTransaction.SilentPaymentConsolidationOutput(txOutput, silentPayment));
                                } else {
                                    outputs.add(new WalletTransaction.SilentPaymentOutput(txOutput, silentPayment));
                                }
                            } else if(payment instanceof WalletNodePayment walletNodePayment) {
                                outputs.add(new WalletTransaction.ConsolidationOutput(txOutput, walletNodePayment, walletNodePayment.getAmount()));
                            } else {
                                outputs.add(new WalletTransaction.PaymentOutput(txOutput, payment));
                            }
                        } else {
                            outputs.add(new WalletTransaction.NonAddressOutput(txOutput));
                        }
                    }
                }
            }

            return new WalletTransaction(wallet, transaction, Collections.emptyList(), List.of(selectedTxos), payments, outputs, changeMap, fee.getValue(), walletInputTransactions);
        } else {
            Map<BlockTransactionHashIndex, WalletNode> selectedTxos = transaction.getInputs().stream()
                    .collect(Collectors.toMap(txInput -> getBlockTransactionInput(inputTransactions, txInput),
                            txInput -> new WalletNode("m/0"),
                            (u, v) -> { throw new IllegalStateException("Duplicate TXOs"); },
                            LinkedHashMap::new));
            selectedTxos.entrySet().forEach(entry -> entry.setValue(null));

            List<Payment> payments = new ArrayList<>();
            List<WalletTransaction.Output> outputs = new ArrayList<>();
            for(TransactionOutput txOutput : transaction.getOutputs()) {
                SilentPaymentAddress silentPaymentAddress = headersForm.getSilentPaymentAddress(txOutput);
                Address address = headersForm.getDisplayAddress(txOutput);
                BlockTransactionHashIndex receivedTxo = getBlockTransactionOutput(txOutput);
                String label = receivedTxo != null ? receivedTxo.getLabel() : null;
                if(address != null || silentPaymentAddress != null) {
                    Payment payment = (silentPaymentAddress == null ?
                            new Payment(address, label, txOutput.getValue(), false) :
                            new SilentPayment(silentPaymentAddress, address, label, txOutput.getValue(), false));
                    payments.add(payment);
                    outputs.add(payment instanceof SilentPayment silentPayment ? new WalletTransaction.SilentPaymentOutput(txOutput, silentPayment) :
                            new WalletTransaction.PaymentOutput(txOutput, payment));
                } else {
                    outputs.add(new WalletTransaction.NonAddressOutput(txOutput));
                }
            }

            return new WalletTransaction(null, transaction, Collections.emptyList(), List.of(selectedTxos), payments, outputs, Collections.emptyMap(), fee.getValue(), inputTransactions);
        }
    }

    private BlockTransactionHashIndex getBlockTransactionInput(Map<Sha256Hash, BlockTransaction> inputTransactions, TransactionInput txInput) {
        if(inputTransactions != null) {
            BlockTransaction blockTransaction = inputTransactions.get(txInput.getOutpoint().getHash());
            if(blockTransaction != null && blockTransaction.getTransaction() != null) {
                TransactionOutput txOutput = blockTransaction.getTransaction().getOutputs().get((int) txInput.getOutpoint().getIndex());
                return new BlockTransactionHashIndex(blockTransaction.getHash(), blockTransaction.getHeight(), blockTransaction.getDate(), blockTransaction.getFee(), txInput.getOutpoint().getIndex(), txOutput.getValue());
            }
        }

        return new BlockTransactionHashIndex(txInput.getOutpoint().getHash(), 0, null, null, txInput.getOutpoint().getIndex(), 0);
    }

    /**
     * The payment of the transaction as it was created that an output pays, for the label it was given. Each is matched once, since the same amount may be paid
     * to the same address more than once under different labels.
     */
    static Payment getCreatedPayment(List<Payment> createdPayments, Set<Payment> matchedPayments, Payment payment, SilentPaymentAddress spAddress) {
        for(Payment createdPayment : createdPayments) {
            boolean paysAddress = createdPayment instanceof SilentPayment silentPayment ? silentPayment.getSilentPaymentAddress().equals(spAddress) :
                    createdPayment.getAddress().equals(payment.getAddress());
            if(paysAddress && createdPayment.getAmount() == payment.getAmount() && createdPayment.getLabel() != null && matchedPayments.add(createdPayment)) {
                return createdPayment;
            }
        }

        return null;
    }

    private Wallet getWalletFromTransactionInputs() {
        for(TransactionInput txInput : headersForm.getTransaction().getInputs()) {
            for(Wallet openWallet : AppServices.get().getOpenWallets().keySet()) {
                if(openWallet.isWalletTxo(txInput)) {
                    return openWallet;
                }
            }
        }

        return null;
    }

    private BlockTransactionHashIndex getBlockTransactionOutput(TransactionOutput txOutput) {
        for(Wallet openWallet : AppServices.get().getOpenWallets().keySet()) {
            Optional<BlockTransactionHashIndex> output = openWallet.getWalletTxos().keySet().stream().filter(ref -> ref.getHash().equals(txOutput.getHash()) && ref.getIndex() == txOutput.getIndex()).findFirst();
            if(output.isPresent()) {
                return output.get();
            }
        }

        return null;
    }

    private void updateEditable(boolean editable) {
        version.setDisable(!editable);

        boolean requiredLocktime = headersForm.getPsbt() != null
                && headersForm.getPsbt().getPsbtInputs().stream().anyMatch(psbtInput -> psbtInput.getRequiredTimeLocktime() != null || psbtInput.getRequiredHeightLocktime() != null);
        boolean locktimeEnabled = editable && headersForm.getTransaction().isLocktimeSequenceEnabled() && !requiredLocktime;
        locktimeNoneType.setDisable(!locktimeEnabled);
        locktimeBlockType.setDisable(!locktimeEnabled);
        locktimeDateType.setDisable(!locktimeEnabled);
        locktimeBlock.setDisable(!locktimeEnabled);
        locktimeDate.setDisable(!locktimeEnabled);
        locktimeCurrentHeight.setDisable(!locktimeEnabled);
    }

    private void updateBlockchainForm(BlockTransaction reportedTransaction, Integer currentHeight) {
        boolean broadcasting = broadcastProgressBar.isFocused();
        signaturesForm.setVisible(false);
        blockchainForm.setVisible(true);
        updateEditable(false);

        //Carrying the block it was proven to be in where this session has proved it, so that the form reads the same whichever redraw arrives last:
        //the wallet's own transaction and the one an input fetch reports are both handed over without what a proof has since established
        BlockTransaction blockTransaction = ElectrumServer.getProvenTransaction(reportedTransaction);

        //A block hash is recorded only where the transaction was proven to be in that block, and a wallet's own transaction normally arrives carrying
        //one. What is left is a height this tab took from the server: a transaction no wallet holds, and one a wallet refused and demoted, which is
        //fetched from the server again and reaches this form as its answer rather than as the wallet's
        boolean unproven = blockTransaction.getHeight() > 0 && !ElectrumServer.isProven(blockTransaction) && ElectrumServer.isVerifyingTransactions();

        //Marked where the server was asked and did not prove it, and not while it is still being asked: a proof is the ordinary outcome, so marking
        //the wait for one would put a warning on almost every transaction opened and leave the user nothing to read in the one case it means something
        unverifiedWarning.setVisible(unproven && (blockTransaction.getHashAsString() + ":" + blockTransaction.getHeight()).equals(verificationUnprovenPair));

        if(Sha256Hash.ZERO_HASH.equals(blockTransaction.getBlockHash()) && blockTransaction.getHeight() == 0 && headersForm.getPsbt() == null) {
            //A zero block hash indicates that this blocktransaction is incomplete and the height is likely incorrect if we are not sending a tx
            blockStatus.setText("Unknown");
        } else if(currentHeight == null) {
            blockStatus.setText(blockTransaction.getHeight() > 0 ? "Confirmed" : "Unconfirmed");
        } else {
            int confirmations = blockTransaction.getConfirmations(currentHeight);
            if(confirmations == 0) {
                blockStatus.setText("Unconfirmed");
            } else if(confirmations == 1) {
                blockStatus.setText(confirmations + " Confirmation");
            } else {
                blockStatus.setText(confirmations + " Confirmations");
            }

            if(confirmations <= BlockTransactionHash.BLOCKS_TO_CONFIRM) {
                ConfirmationProgressIndicator indicator;
                if(blockStatus.getGraphic() == null) {
                    indicator = new ConfirmationProgressIndicator(confirmations);
                    blockStatus.setGraphic(indicator);
                } else {
                    indicator = (ConfirmationProgressIndicator)blockStatus.getGraphic();
                    indicator.setConfirmations(confirmations);
                }
            } else {
                blockStatus.setGraphic(null);
            }
        }

        blockHeightField.managedProperty().bind(blockHeightField.visibleProperty());
        blockTimestampField.managedProperty().bind(blockTimestampField.visibleProperty());
        signedByField.managedProperty().bind(signedByField.visibleProperty());

        if(blockTransaction.getHeight() > 0) {
            blockHeightField.setVisible(true);
            blockHeight.setText(Integer.toString(blockTransaction.getHeight()));
            blockHeight.setContextMenu(new BlockHeightContextMenu(blockTransaction));
        } else {
            blockHeightField.setVisible(false);
        }

        if(blockTransaction.getDate() != null) {
            blockTimestampField.setVisible(true);
            SimpleDateFormat dateFormat = new SimpleDateFormat(BLOCK_TIMESTAMP_DATE_FORMAT);
            blockTimestamp.setText(dateFormat.format(blockTransaction.getDate()));
            blockTimestamp.setContextMenu(new BlockHeightContextMenu(blockTransaction));
        } else {
            blockTimestampField.setVisible(false);
        }

        if(headersForm.getWalletTransaction() != null && headersForm.getWalletTransaction().getWallet() != null
                && headersForm.getWalletTransaction().getWallet().getPolicyType() == PolicyType.MULTI_HD
                && headersForm.getWalletTransaction().getWallet().getDefaultPolicy().getNumSignaturesRequired() < headersForm.getWalletTransaction().getWallet().getKeystores().size()) {
            signedByField.setVisible(true);
            Wallet wallet = headersForm.getWalletTransaction().getWallet();
            Map<TransactionInput, Map<TransactionSignature, Keystore>> signedKeystores = wallet.getSignedKeystores(blockTransaction.getTransaction());
            StringJoiner joiner = new StringJoiner(", ");
            signedKeystores.values().stream().flatMap(map -> map.values().stream()).distinct().forEach(keystore -> joiner.add(keystore.getLabel()));
            signedBy.setText(joiner.toString());
        } else {
            signedByField.setVisible(false);
        }

        if(unproven) {
            verifyBlockTransaction(blockTransaction);
        }

        if(broadcasting) {
            blockStatus.requestFocus();
        }
    }

    /**
     * Asks the server to prove the height it reported for a transaction that did not arrive proven, whether or not a wallet holds it: what a wallet
     * proved is carried on the transaction it holds, and a height fetched from the server again is the server's however familiar the txid. Started
     * from the form rather than from the fetch so that the transaction is shown while this runs, the height standing unqualified until the server has
     * had its chance to substantiate it. ElectrumServer raises the dialog for a server that will not; the form marks what the dialog was raised about.
     * <p>
     * The pair records what this server has answered, so only an answer records it. Asked while offline, or cut off partway, nothing has been
     * answered and the next redraw asks again - the capability that decides whether to ask at all is settled at connect and outlives the connection,
     * so without this an offline redraw would settle the pair on a question no server was ever put, and no later redraw would ask it.
     */
    private void verifyBlockTransaction(BlockTransaction blockTransaction) {
        String pair = blockTransaction.getHashAsString() + ":" + blockTransaction.getHeight();
        if(pair.equals(verificationRequestedPair) || !AppServices.isConnected()) {
            return;
        }

        verificationRequestedPair = pair;
        ElectrumServer.TransactionVerificationService transactionVerificationService =
                new ElectrumServer.TransactionVerificationService(blockTransaction.getHash(), blockTransaction.getHeight());
        verificationService = transactionVerificationService;
        transactionVerificationService.setOnSucceeded(workerStateEvent -> {
            BlockHeader provenHeader = transactionVerificationService.getValue();
            //Asked of the chain as it was: a reorg since drops the request, the proof having reconstructed a header that is no longer at that height
            if(verificationService == transactionVerificationService && headersForm.getTransaction().getTxId().equals(blockTransaction.getHash())) {
                //Written only where there is something to write: the transaction captured when this was asked is older than whatever the form has
                //learned since, and a wallet proving what this request was refused is exactly what it would overwrite. Built from the header the proof
                //was verified against rather than looked up, so what is shown does not rest on the proof having been remembered
                if(provenHeader != null) {
                    headersForm.setBlockTransaction(ElectrumServer.getProvenTransaction(blockTransaction, provenHeader));
                } else if(ElectrumServer.isVerifyingTransactions()) {
                    //The server had its retries and did not substantiate the height, which is now the tab's to show. Asked of the capability rather
                    //than of the answer, since a server turning out not to implement the call at all returns the same nothing and has refused nothing
                    verificationUnprovenPair = pair;
                }

                //Redrawn whatever the answer, since a server turning out not to implement the call turns verification off, and the form would else be
                //left qualifying a height on grounds that no longer hold
                BlockTransaction shown = headersForm.getBlockTransaction() == null ? blockTransaction : headersForm.getBlockTransaction();
                updateBlockchainForm(shown, AppServices.getCurrentBlockHeight());
            }
        });
        transactionVerificationService.setOnFailed(workerStateEvent -> {
            log.debug("Could not verify transaction " + blockTransaction.getHashAsString(), workerStateEvent.getSource().getException());
            //Only the request still outstanding releases the pair: one a reconnect has already replaced is asking about the same pair, so the pair
            //cannot tell them apart, and letting the older failure release it would put a third request behind the one in flight
            if(verificationService == transactionVerificationService) {
                //A server still connected has not substantiated the height it reported, whatever the reason, and is not asked again until a reconnect
                if(AppServices.isConnected() && ElectrumServer.isVerifyingTransactions() && headersForm.getTransaction().getTxId().equals(blockTransaction.getHash())) {
                    verificationUnprovenPair = pair;
                    BlockTransaction shown = headersForm.getBlockTransaction() == null ? blockTransaction : headersForm.getBlockTransaction();
                    updateBlockchainForm(shown, AppServices.getCurrentBlockHeight());
                } else {
                    verificationRequestedPair = null;
                }
            }
        });
        transactionVerificationService.start();
    }

    private void initializeSignButton(Wallet signingWallet) {
        Optional<Keystore> softwareKeystore = signingWallet.getKeystores().stream().filter(keystore -> keystore.getSource().equals(KeystoreSource.SW_SEED)).findAny();
        Optional<Keystore> usbKeystore = signingWallet.getKeystores().stream().filter(keystore -> keystore.getSource().equals(KeystoreSource.HW_USB) || keystore.getSource().equals(KeystoreSource.SW_WATCH)).findAny();
        Optional<Keystore> bip47Keystore = signingWallet.getKeystores().stream().filter(keystore -> keystore.getSource().equals(KeystoreSource.SW_PAYMENT_CODE)).findAny();
        Optional<Keystore> cardKeystore = signingWallet.getKeystores().stream().filter(keystore -> keystore.getWalletModel().isCard()).findAny();
        if(softwareKeystore.isEmpty() && usbKeystore.isEmpty() && bip47Keystore.isEmpty() && cardKeystore.isEmpty()) {
            signButton.setDisable(true);
        } else if(softwareKeystore.isEmpty() && bip47Keystore.isEmpty() && usbKeystore.isEmpty()) {
            Glyph tapGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.WIFI);
            tapGlyph.setFontSize(20);
            signButton.setGraphic(tapGlyph);
        } else if(softwareKeystore.isEmpty() && bip47Keystore.isEmpty()) {
            Glyph usbGlyph = new Glyph(FontAwesome5Brands.FONT_NAME, FontAwesome5Brands.Glyph.USB);
            usbGlyph.setFontSize(20);
            signButton.setGraphic(usbGlyph);
        }
    }

    private BitcoinURI getPayjoinURI() {
        return AppServices.getPayjoinURI(headersForm.getPsbt());
    }

    private void registerPayjoinURI() {
        if(payjoinURI != null) {
            AppServices.addPayjoinURI(headersForm.getPsbt(), payjoinURI);
        }
    }

    private static class BlockHeightContextMenu extends ContextMenu {
        public BlockHeightContextMenu(BlockTransaction blockTransaction) {
            if(blockTransaction.getHeight() > 0) {
                MenuItem copyBlockHeight = new MenuItem("Copy Block Height");
                copyBlockHeight.setOnAction(AE -> {
                    hide();
                    ClipboardContent content = new ClipboardContent();
                    content.putString(Integer.toString(blockTransaction.getHeight()));
                    Clipboard.getSystemClipboard().setContent(content);
                });
                getItems().add(copyBlockHeight);
            }
            if(blockTransaction.getDate() != null) {
                MenuItem copyBlockTimestamp = new MenuItem("Copy Block Timestamp");
                copyBlockTimestamp.setOnAction(AE -> {
                    hide();
                    ClipboardContent content = new ClipboardContent();
                    SimpleDateFormat dateFormat = new SimpleDateFormat(BLOCK_TIMESTAMP_DATE_FORMAT);
                    content.putString(dateFormat.format(blockTransaction.getDate()));
                    Clipboard.getSystemClipboard().setContent(content);
                });
                getItems().add(copyBlockTimestamp);
            }
            if(blockTransaction.getBlockHash() != null && !blockTransaction.getBlockHash().equals(Sha256Hash.ZERO_HASH)) {
                MenuItem copyBlockHash = new MenuItem("Copy Block Hash");
                copyBlockHash.setOnAction(AE -> {
                    hide();
                    ClipboardContent content = new ClipboardContent();
                    content.putString(blockTransaction.getBlockHash().toString());
                    Clipboard.getSystemClipboard().setContent(content);
                });
                getItems().add(copyBlockHash);
            }
        }
    }

    private void updateTxId() {
        id.setText(headersForm.getTransaction().calculateTxId(false).toString());
        if(!headersForm.isTransactionFinalized()) {
            addStyleClass(id, UNFINALIZED_TXID_CLASS);
            addStyleClass(size, UNFINALIZED_TXID_CLASS);
            addStyleClass(virtualSize, UNFINALIZED_TXID_CLASS);
            addStyleClass(feeRate, UNFINALIZED_TXID_CLASS);
            openBlockExplorer.setDisable(true);
        } else {
            id.getStyleClass().remove(UNFINALIZED_TXID_CLASS);
            size.getStyleClass().remove(UNFINALIZED_TXID_CLASS);
            virtualSize.getStyleClass().remove(UNFINALIZED_TXID_CLASS);
            feeRate.getStyleClass().remove(UNFINALIZED_TXID_CLASS);
            openBlockExplorer.setDisable(Config.get().isBlockExplorerDisabled());
        }
    }

    private void addStyleClass(Node node, String styleClass) {
        if(!node.getStyleClass().contains(styleClass)) {
            node.getStyleClass().add(styleClass);
        }
    }

    public void copyId(ActionEvent event) {
        copyTxid.setSelected(false);
        ClipboardContent content = new ClipboardContent();
        content.putString(headersForm.getTransaction().calculateTxId(false).toString());
        Clipboard.getSystemClipboard().setContent(content);
    }

    public void openInBlockExplorer(ActionEvent event) {
        openBlockExplorer.setSelected(false);
        String txid = headersForm.getTransaction().calculateTxId(false).toString();
        AppServices.openBlockExplorer(txid);
    }

    public void setLocktimeToCurrentHeight(ActionEvent event) {
        if(AppServices.getCurrentBlockHeight() != null && locktimeBlock.isEditable()) {
            locktimeBlock.getValueFactory().setValue(AppServices.getCurrentBlockHeight());
            Platform.runLater(() -> locktimeBlockType.requestFocus());
        }
    }

    public void openWallet(ActionEvent event) {
        EventManager.get().post(new RequestWalletOpenEvent(noWalletsWarningLink.getScene().getWindow()));
    }

    public void finalizeTransaction(ActionEvent event) {
        EventManager.get().post(new FinalizeTransactionEvent(headersForm.getPsbt(), signingWallet.getValue()));
    }

    public void showPSBT(ActionEvent event) {
        ToggleButton toggleButton = (ToggleButton)event.getSource();
        toggleButton.setSelected(false);

        if(!verifyPSBT(headersForm.getSigningWallet(), headersForm.getPsbt())) {
            return;
        }

        //TODO: Remove once Cobo Vault support has been removed
        boolean addLegacyEncodingOption = headersForm.getSigningWallet().getKeystores().stream().anyMatch(keystore -> keystore.getWalletModel().showLegacyQR());
        boolean addBbqrOption = headersForm.getSigningWallet().getKeystores().stream().anyMatch(keystore -> keystore.getWalletModel().showBbqr());
        QREncoding encoding = headersForm.getSigningWallet().getKeystores().stream().allMatch(keystore -> keystore.getWalletModel().selectBbqr()) ? QREncoding.BBQR : QREncoding.UR;

        //Don't include non witness utxo fields for segwit wallets when displaying the PSBT as a QR unless required - it can add greatly to the time required for scanning
        boolean includeNonWitnessUtxos = !Arrays.asList(ScriptType.WITNESS_TYPES).contains(headersForm.getSigningWallet().getScriptType())
                || (headersForm.getPsbt().getPsbtInputs().size() > 1 && headersForm.getSigningWallet().getKeystores().stream().anyMatch(keystore -> keystore.getWalletModel().includeNonWitnessUtxoForQR()));
        byte[] psbtBytes = headersForm.getPsbt().getForExport().serialize(true, includeNonWitnessUtxos);

        CryptoPSBT cryptoPSBT = new CryptoPSBT(psbtBytes);
        BBQR bbqr = addBbqrOption ? new BBQR(BBQRType.PSBT, psbtBytes) : null;
        QRDisplayDialog qrDisplayDialog = new QRDisplayDialog(cryptoPSBT.toUR(), bbqr, addLegacyEncodingOption, true, encoding);
        qrDisplayDialog.initOwner(toggleButton.getScene().getWindow());
        Optional<ButtonType> optButtonType = qrDisplayDialog.showAndWait();
        if(optButtonType.isPresent() && optButtonType.get().getButtonData() == ButtonBar.ButtonData.OK_DONE) {
            scanPSBT(event);
        }
    }

    public void scanPSBT(ActionEvent event) {
        ToggleButton toggleButton = (ToggleButton)event.getSource();
        toggleButton.setSelected(false);

        QRScanDialog qrScanDialog = new QRScanDialog();
        qrScanDialog.initOwner(toggleButton.getScene().getWindow());
        Optional<QRScanDialog.Result> optionalResult = qrScanDialog.showAndWait();
        if(optionalResult.isPresent()) {
            QRScanDialog.Result result = optionalResult.get();
            if(result.transaction != null) {
                EventManager.get().post(new ViewTransactionEvent(toggleButton.getScene().getWindow(), result.transaction, headersForm.getPsbt()));
            } else if(result.psbt != null) {
                EventManager.get().post(new ViewPSBTEvent(toggleButton.getScene().getWindow(), null, null, result.psbt, headersForm.getPsbt()));
            } else if(result.seed != null) {
                signFromSeed(result.seed);
            } else if(result.exception != null) {
                log.error("Error scanning QR", result.exception);
                showErrorDialog("Error scanning QR", result.exception.getMessage());
            } else {
                AppServices.showErrorDialog("Invalid QR Code", "Cannot parse QR code into a transaction or seed.");
            }
        }
    }

    private void signFromSeed(DeterministicSeed seed) {
        try {
            String masterFingerprint = Keystore.fromSeed(seed, PolicyType.SINGLE_HD, ScriptType.P2PKH.getDefaultDerivation()).getKeyDerivation().getMasterFingerprint();
            Wallet walletCopy = headersForm.getSigningWallet().copy();
            OptionalInt optIndex = IntStream.range(0, walletCopy.getKeystores().size())
                    .filter(i -> walletCopy.getKeystores().get(i).getKeyDerivation().getMasterFingerprint().equals(masterFingerprint)).findFirst();
            if(optIndex.isPresent()) {
                walletCopy.getKeystores().forEach(keystore -> {
                    keystore.setSeed(null);
                    keystore.setMasterPrivateExtendedKey(null);
                });
                Keystore original = walletCopy.getKeystores().get(optIndex.getAsInt());
                Keystore replacement = Keystore.fromSeed(seed, walletCopy.getPolicyType(), original.getKeyDerivation().getDerivation());
                walletCopy.getKeystores().set(optIndex.getAsInt(), replacement);
                signUnencryptedKeystores(walletCopy);
            } else {
                AppServices.showErrorDialog("Invalid seed", "The QR code contains a seed that does not match any of the keystores in the signing wallet.");
            }
        } catch(MnemonicException e) {
            log.error("Invalid seed", e);
            AppServices.showErrorDialog("Invalid seed", e.getMessage());
        } finally {
            seed.clear();
        }
    }

    public void savePSBT(ActionEvent event) {
        ToggleButton toggleButton = (ToggleButton)event.getSource();
        toggleButton.setSelected(false);

        if(!verifyPSBT(headersForm.getSigningWallet(), headersForm.getPsbt())) {
            return;
        }

        Stage window = new Stage();

        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Save PSBT");

        if(headersForm.getName() != null && !headersForm.getName().isEmpty()) {
            AppServices.setInitialFileName(fileChooser, headersForm.getName().replace('/', '_') + ".psbt");
        }

        AppServices.moveToActiveWindowScreen(window, 800, 450);
        File file = fileChooser.showSaveDialog(window);
        if(file != null) {
            if(!file.getName().toLowerCase(Locale.ROOT).endsWith(".psbt")) {
                file = new File(file.getAbsolutePath() + ".psbt");
            }

            try(FileOutputStream outputStream = new FileOutputStream(file)) {
                outputStream.write(headersForm.getPsbt().getForExport().serialize());
            } catch(IOException e) {
                log.error("Error saving PSBT", e);
                AppServices.showErrorDialog("Error saving PSBT", "Cannot write to " + file.getAbsolutePath());
            }
        }
    }

    public void loadPSBT(ActionEvent event) {
        ToggleButton toggleButton = (ToggleButton)event.getSource();
        toggleButton.setSelected(false);

        EventManager.get().post(new RequestTransactionOpenEvent(toggleButton.getScene().getWindow(), null, headersForm.getPsbt()));
    }

    public void signPSBT(ActionEvent event) {
        signSoftwareKeystores();
        signDeviceKeystores();
    }

    private void signSoftwareKeystores() {
        if(headersForm.getSigningWallet().getKeystores().stream().noneMatch(Keystore::hasPrivateKey)) {
            return;
        }

        if(headersForm.getPsbt().isSigned()) {
            return;
        }

        Wallet copy = headersForm.getSigningWallet().copy();
        String walletId = headersForm.getAvailableWallets().get(headersForm.getSigningWallet()).getWalletId(headersForm.getSigningWallet());

        if(copy.isEncrypted()) {
            WalletPasswordDialog dlg = new WalletPasswordDialog(copy.getMasterName(), WalletPasswordDialog.PasswordRequirement.LOAD);
            dlg.initOwner(signButton.getScene().getWindow());
            Optional<SecureString> password = dlg.showAndWait();
            if(password.isPresent()) {
                Storage.DecryptWalletService decryptWalletService = new Storage.DecryptWalletService(copy, password.get());
                decryptWalletService.setOnSucceeded(workerStateEvent -> {
                    EventManager.get().post(new StorageEvent(walletId, TimedEvent.Action.END, "Done"));
                    Wallet decryptedWallet = decryptWalletService.getValue();
                    signUnencryptedKeystores(decryptedWallet);
                });
                decryptWalletService.setOnFailed(workerStateEvent -> {
                    EventManager.get().post(new StorageEvent(walletId, TimedEvent.Action.END, "Failed"));
                    AppServices.showErrorDialog("Incorrect Password", decryptWalletService.getException().getMessage());
                });
                EventManager.get().post(new StorageEvent(walletId, TimedEvent.Action.START, "Decrypting wallet..."));
                decryptWalletService.start();
            }
        } else {
            signUnencryptedKeystores(copy);
        }
    }

    private void signUnencryptedKeystores(Wallet unencryptedWallet) {
        try {
            Map<PSBTInput, WalletNode> signingNodes = unencryptedWallet.getSigningNodes(headersForm.getPsbt());
            List<SilentPayment> silentPayments = unencryptedWallet.computeSilentPaymentOutputs(headersForm.getPsbt(), signingNodes);
            if(!silentPayments.isEmpty()) {
                Wallet signingWallet = headersForm.getSigningWallet();
                for(SilentPayment silentPayment : silentPayments) {
                    signingWallet.addSilentPaymentAddress(silentPayment.getAddress(), silentPayment.getSilentPaymentAddress());
                }
                EventManager.get().post(new WalletSilentPaymentAddressesChangedEvent(signingWallet));
                headersForm.getTransactionData().updateOutputScripts();
                EventManager.get().post(new TransactionOutputsChangedEvent(headersForm.getTransaction()));
            }
            unencryptedWallet.sign(signingNodes);
            updateSignedKeystores(headersForm.getSigningWallet());
        } catch(Exception e) {
            log.warn("Failed to Sign", e);
            AppServices.showErrorDialog("Failed to Sign", e.getMessage());
        }
    }

    private void signDeviceKeystores() {
        if(headersForm.getPsbt().isSigned()) {
            return;
        }

        List<String> fingerprints = headersForm.getSigningWallet().getKeystores().stream().map(keystore -> keystore.getKeyDerivation().getMasterFingerprint()).collect(Collectors.toList());
        List<Device> signingDevices = AppServices.getDevices().stream().filter(device -> fingerprints.contains(device.getFingerprint())).collect(Collectors.toList());
        if(signingDevices.isEmpty() &&
                (headersForm.getSigningWallet().getKeystores().stream().noneMatch(keystore -> keystore.getSource().equals(KeystoreSource.HW_USB) || keystore.getSource().equals(KeystoreSource.SW_WATCH) || keystore.getWalletModel().isCard()) ||
                        (headersForm.getSigningWallet().getKeystores().stream().anyMatch(keystore -> keystore.getSource().equals(KeystoreSource.SW_SEED)) && headersForm.getSigningWallet().getKeystores().stream().anyMatch(keystore -> keystore.getSource().equals(KeystoreSource.SW_WATCH))
                                && headersForm.getSigningWallet().getKeystores().stream().noneMatch(keystore -> keystore.getWalletModel().isCard())))) {
            return;
        }

        //Software signing verifies the silent payment outputs it does not compute, so do the same before the PSBT is sent to a device
        if(!verifyPSBT(headersForm.getSigningWallet(), headersForm.getPsbt())) {
            return;
        }

        DeviceSignDialog dlg = new DeviceSignDialog(headersForm.getSigningWallet(), fingerprints, headersForm.getPsbt());
        dlg.initOwner(signButton.getScene().getWindow());
        dlg.initModality(Modality.NONE);
        Stage stage = (Stage)dlg.getDialogPane().getScene().getWindow();
        stage.setAlwaysOnTop(true);

        Optional<PSBT> optionalSignedPsbt = dlg.showAndWait();
        if(optionalSignedPsbt.isPresent()) {
            PSBT signedPsbt = optionalSignedPsbt.get();
            try {
                PSBT combinedPsbt = headersForm.getPsbt().verifyCombinedSignatures(signedPsbt);
                //A device can resolve a silent payment output script, which is only valid if the metadata provided with it proves the claimed address
                AppServices.verifySilentPaymentScripts(headersForm.getSigningWallet(), combinedPsbt);
                headersForm.getPsbt().combine(signedPsbt);
                EventManager.get().post(new PSBTCombinedEvent(headersForm.getPsbt()));
            } catch(PSBTSignatureException e) {
                AppServices.showErrorDialog("Invalid PSBT", e.getMessage());
            } catch(InvalidSilentPaymentException e) {
                AppServices.showErrorDialog("Unverified Silent Payment Outputs", e.getMessage());
            }
        }
    }

    private boolean verifyPSBT(Wallet signingWallet, PSBT psbt) {
        try {
            AppServices.verifySilentPaymentScripts(signingWallet, psbt);
        } catch(InvalidSilentPaymentException e) {
            showErrorDialog("Unverified Silent Payment Outputs", e.getMessage());
            return false;
        }

        return true;
    }

    private void updateSignedKeystores(Wallet signingWallet) {
        Map<?, Map<TransactionSignature, Keystore>> signedKeystoresMap = headersForm.getPsbt() == null ? signingWallet.getSignedKeystores(headersForm.getTransaction()) : signingWallet.getSignedKeystores(headersForm.getPsbt());
        Optional<Map<TransactionSignature, Keystore>> optSignedKeystores = signedKeystoresMap.values().stream().filter(map -> !map.isEmpty()).min(Comparator.comparingInt(Map::size));
        optSignedKeystores.ifPresent(signedKeystores -> {
            headersForm.getSignatureKeystoreMap().keySet().retainAll(signedKeystores.keySet());
            headersForm.getSignatureKeystoreMap().putAll(signedKeystores);
        });
    }

    private void finalizePSBT() {
        if(headersForm.getPsbt() != null && headersForm.getPsbt().isSigned() && !headersForm.getPsbt().isFinalized()) {
            try {
                headersForm.getSigningWallet().finalise(headersForm.getPsbt());
                EventManager.get().post(new PSBTFinalizedEvent(headersForm.getPsbt()));
            } catch(IllegalArgumentException e) {
                AppServices.showErrorDialog("Cannot finalize PSBT", e.getMessage());
                throw e;
            }
        }
    }

    public void extractTransaction(ActionEvent event) {
        extractTransaction();
    }

    public boolean extractTransaction() {
        viewFinalButton.setDisable(true);

        try {
            Transaction finalTx = headersForm.getPsbt().extractTransaction();
            headersForm.setFinalTransaction(finalTx);
            EventManager.get().post(new TransactionExtractedEvent(headersForm.getPsbt(), finalTx));
            return true;
        } catch(PSBTProofException e) {
            AppServices.showErrorDialog("Invalid Silent Payments Transaction", e.getMessage());
            viewFinalButton.setDisable(false);
            return false;
        }
    }

    public void broadcastTransaction(ActionEvent event) {
        broadcastButton.setDisable(true);
        if(headersForm.getPsbt() != null) {
            if(!extractTransaction()) {
                broadcastButton.setDisable(false);
                broadcastButton.requestFocus();
                return;
            }
        }

        if(fee.getValue() > 0) {
            double feeRateAmt = fee.getValue() / getVirtualSize();
            if(feeRateAmt > AppServices.getLongFeeRatesRange().getLast() || (AppServices.getTargetBlockFeeRates() != null && feeRateAmt > AppServices.getDefaultFeeRate() * FEE_MULTIPLE_LIMIT)) {
                UnitFormat format = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();
                Optional<ButtonType> optType = AppServices.showWarningDialog("Very high fee rate!",
                        "This transaction pays a very high fee rate of " + format.formatDecimalValue(feeRateAmt, 0) + " sats/vB.\n\nBroadcast this transaction?", ButtonType.YES, ButtonType.NO);
                if(optType.isPresent() && optType.get() == ButtonType.NO) {
                    broadcastButton.setDisable(false);
                    broadcastButton.requestFocus();
                    return;
                }
            }
        }

        if(headersForm.getSigningWallet() instanceof FinalizingPSBTWallet) {
            //Ensure the script hashes of the UTXOs in FinalizingPSBTWallet are subscribed to
            ElectrumServer.TransactionHistoryService historyService = new ElectrumServer.TransactionHistoryService(headersForm.getSigningWallet());
            historyService.setOnFailed(workerStateEvent -> {
                log.error("Error subscribing FinalizingPSBTWallet script hashes", workerStateEvent.getSource().getException());
            });
            historyService.start();
        }

        ElectrumServer.BroadcastTransactionService broadcastTransactionService = new ElectrumServer.BroadcastTransactionService(headersForm.getTransaction(), fee.getValue());
        broadcastTransactionService.setOnSucceeded(workerStateEvent -> {
            AppServices.clearPayjoinURI(headersForm.getPsbt());
            payjoinButton.setVisible(false);

            //Although we wait for WalletNodeHistoryChangedEvent to indicate tx is in mempool, start a scheduled service to check the script hashes should notifications fail
            if(headersForm.getSigningWallet() != null) {
                if(transactionMempoolService != null) {
                    transactionMempoolService.cancel();
                }

                transactionMempoolService = new ElectrumServer.TransactionMempoolService(headersForm.getSigningWallet(), headersForm.getTransaction().getTxId(), headersForm.getSigningWalletNodes());
                transactionMempoolService.setDelay(Duration.seconds(3));
                transactionMempoolService.setPeriod(Duration.seconds(10));
                transactionMempoolService.setRestartOnFailure(false);
                transactionMempoolService.setOnSucceeded(mempoolWorkerStateEvent -> {
                    Set<String> scriptHashes = transactionMempoolService.getValue();
                    if(!scriptHashes.isEmpty()) {
                        Platform.runLater(() -> EventManager.get().post(new WalletNodeHistoryChangedEvent(scriptHashes.iterator().next())));
                    }

                    if(transactionMempoolService.getIterationCount() > 12 && !transactionMempoolService.isCancelled()) {
                        transactionMempoolService.cancel();
                        broadcastProgressBar.setProgress(0);
                        log.error("Timeout searching for broadcasted transaction");
                        AppServices.showErrorDialog("Timeout searching for broadcasted transaction", "The transaction was broadcast but the server did not register it in the mempool. It is safe to try broadcasting again.");
                        broadcastButton.setDisable(false);
                        broadcastButton.requestFocus();
                    }
                });
                transactionMempoolService.setOnFailed(mempoolWorkerStateEvent -> {
                    if(!transactionMempoolService.isCancelled()) {
                        transactionMempoolService.cancel();
                        broadcastProgressBar.setProgress(0);
                        log.error("Timeout searching for broadcasted transaction");
                        AppServices.showErrorDialog("Timeout searching for broadcasted transaction", "The transaction was broadcast but the server did not indicate it had entered the mempool. It is safe to try broadcasting again.");
                        broadcastButton.setDisable(false);
                        broadcastButton.requestFocus();
                    }
                });
                transactionMempoolService.start();
            } else {
                Sha256Hash txid = headersForm.getTransaction().getTxId();
                ElectrumServer.TransactionReferenceService transactionReferenceService = new ElectrumServer.TransactionReferenceService(Set.of(txid));
                transactionReferenceService.setOnSucceeded(successEvent -> {
                    Map<Sha256Hash, BlockTransaction> transactionMap = transactionReferenceService.getValue();
                    BlockTransaction blockTransaction = transactionMap.get(txid);
                    if(blockTransaction != null) {
                        headersForm.setBlockTransaction(blockTransaction);
                        updateBlockchainForm(blockTransaction, AppServices.getCurrentBlockHeight());
                    }
                    EventManager.get().post(new TransactionReferencesFinishedEvent(headersForm.getTransaction(), blockTransaction));
                });
                transactionReferenceService.setOnFailed(failedEvent -> {
                    log.error("Error fetching broadcasted transaction", failedEvent.getSource().getException());
                    EventManager.get().post(new TransactionReferencesFailedEvent(headersForm.getTransaction(), failedEvent.getSource().getException()));
                });
                EventManager.get().post(new TransactionReferencesStartedEvent(headersForm.getTransaction()));
                transactionReferenceService.start();
            }
        });
        broadcastTransactionService.setOnFailed(workerStateEvent -> {
            broadcastProgressBar.setProgress(0);
            log.error("Error broadcasting transaction", workerStateEvent.getSource().getException());

            String failMessage = "";
            if(workerStateEvent.getSource().getException() != null && workerStateEvent.getSource().getException().getMessage() != null) {
                failMessage = workerStateEvent.getSource().getException().getMessage();
            }

            UnitFormat format = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();
            if(failMessage.startsWith("min relay fee not met")) {
                if(AppServices.getServerMinimumRelayFeeRate() != null && !AppServices.getServerMinimumRelayFeeRate().equals(AppServices.getMinimumRelayFeeRate())) {
                    AppServices.showErrorDialog("Error broadcasting transaction", "The fee rate for the signed transaction is below the minimum configured relay fee rate for the server of " +
                            format.getCurrencyFormat().format(AppServices.getServerMinimumRelayFeeRate()) + " sats/vB.");
                } else {
                    Double minRelayFeeRate = AppServices.getServerMinimumRelayFeeRate() != null ? AppServices.getServerMinimumRelayFeeRate() : AppServices.getMinimumRelayFeeRate();
                    AppServices.showErrorDialog("Error broadcasting transaction", "The fee rate for the signed transaction is below the minimum " + format.getCurrencyFormat().format(minRelayFeeRate) + " sats/vB. " +
                            "This usually happens because a keystore has created a signature that is larger than necessary.\n\n" +
                            "You can solve this by recreating the transaction with a slightly increased fee rate.");
                }
            } else if(failMessage.startsWith("dust")) {
                AppServices.showErrorDialog("Error broadcasting transaction", "The server will not accept this transaction for broadcast due to its configured dust limit policy.");
            } else if(failMessage.startsWith("bad-txns-inputs-missingorspent")) {
                AppServices.showErrorDialog("Error broadcasting transaction", "The server returned an error indicating some or all of the UTXOs this transaction is spending are missing or have already been spent.");
            } else if(failMessage.contains("mempool min fee not met")) {
                Matcher minMempoolMatcher = MIN_MEMPOOL_FEE.matcher(failMessage);
                if(minMempoolMatcher.matches()) {
                    long requiredFee = Long.parseLong(minMempoolMatcher.group(2));
                    AppServices.showErrorDialog("Error broadcasting transaction", "The fee for the transaction was insufficient for relay by your connected server. Increase the fee to at least " + requiredFee + " sats to try again.");
                } else {
                    AppServices.showErrorDialog("Error broadcasting transaction", "The fee for the transaction was insufficient for relay by your connected server. Increase the fee to try again.");
                }
            } else if(failMessage.startsWith("insufficient fee, rejecting replacement")) {
                Matcher feeMatcher = RBF_INSUFFICIENT_FEE.matcher(failMessage);
                Matcher feeRateMatcher = RBF_INSUFFICIENT_FEE_RATE.matcher(failMessage);
                if(feeMatcher.matches() && fee.getValue() > 0) {
                    long currentAdditionalFee = Math.round(Double.parseDouble(feeMatcher.group(1)) * Transaction.SATOSHIS_PER_BITCOIN);
                    long requiredAdditionalFee = Math.round(Double.parseDouble(feeMatcher.group(2)) * Transaction.SATOSHIS_PER_BITCOIN);
                    long requiredFee = fee.getValue() - currentAdditionalFee + requiredAdditionalFee;
                    if(failMessage.contains("less fees than conflicting txs")) {
                        //Reported against the fees of the replaced transactions alone, which the replacement must also exceed by its own relay cost
                        requiredFee = requiredAdditionalFee + (long)Math.ceil(getVirtualSize() * AppServices.getMinimumRelayFeeRate());
                    }
                    AppServices.showErrorDialog("Error broadcasting transaction", "The fee for the replacement transaction was insufficient. Increase the fee to at least " + requiredFee + " sats to try again.");
                } else if(feeRateMatcher.matches()) {
                    double requiredFeeRate = Double.parseDouble(feeRateMatcher.group(2)) * Transaction.SATOSHIS_PER_BITCOIN / 1000;
                    AppServices.showErrorDialog("Error broadcasting transaction", "The fee rate for the replacement transaction was insufficient. Increase the fee rate to at least " + format.getCurrencyFormat().format(requiredFeeRate) + " sats/vB to try again.");
                } else {
                    AppServices.showErrorDialog("Error broadcasting transaction", "The fee for the replacement transaction was insufficient. Increase the fee to try again.");
                }
            } else if(failMessage.contains("insufficient feerate: does not improve feerate diagram")) {
                AppServices.showErrorDialog("Error broadcasting transaction", "The fee rate for the replacement transaction was insufficient. Increase the fee rate to try again.");
            } else if(failMessage.contains("replacement-adds-unconfirmed")) {
                AppServices.showErrorDialog("Error broadcasting transaction", "The replacement transaction adds an unconfirmed input, which the server's node does not accept. " +
                        "Exclude the unconfirmed input and try again.");
            } else {
                AppServices.showErrorDialog("Error broadcasting transaction", "The server returned an error when broadcasting the transaction. The server response is contained in the log (See Help > Show Log File).");
            }
            broadcastButton.setDisable(false);
            broadcastButton.requestFocus();
        });

        signaturesProgressBar.setVisible(false);
        broadcastProgressBar.setProgress(-1);
        //Pressing Broadcast disables it, so focus is given to the progress, and then to the transaction status once it reaches the mempool
        broadcastProgressBar.requestFocus();
        broadcastTransactionService.start();
    }

    public void showTransaction(ActionEvent event) {
        try {
            Transaction transaction = headersForm.getPsbt().extractTransaction();
            byte[] txBytes = transaction.bitcoinSerialize();
            UR ur = UR.fromBytes(txBytes);
            BBQR bbqr = new BBQR(BBQRType.TXN, txBytes);
            String raw = Utils.bytesToHex(txBytes);
            QRDisplayDialog qrDisplayDialog = new QRDisplayDialog(ur, bbqr, raw, false, false, QREncoding.UR);
            qrDisplayDialog.initOwner(showTransactionButton.getScene().getWindow());
            qrDisplayDialog.showAndWait();
        } catch (Exception exception) {
            log.error("Error creating UR", exception);
            AppServices.showErrorDialog("Error displaying transaction QR code", exception.getMessage());
        }
    }

    public void saveFinalTransaction(ActionEvent event) {
        Stage window = new Stage();

        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Save Final Transaction");

        if(headersForm.getName() != null && !headersForm.getName().isEmpty()) {
            AppServices.setInitialFileName(fileChooser, headersForm.getName().replace(".psbt", "") + ".txn");
        }

        AppServices.moveToActiveWindowScreen(window, 800, 450);
        File file = fileChooser.showSaveDialog(window);
        if(file != null) {
            try {
                Transaction finalTx = headersForm.getPsbt().extractTransaction();
                try(PrintWriter writer = new PrintWriter(file, StandardCharsets.UTF_8)) {
                    writer.print(Utils.bytesToHex(finalTx.bitcoinSerialize()));
                }
            } catch(PSBTProofException e) {
                AppServices.showErrorDialog("Invalid Silent Payments Transaction", e.getMessage());
            } catch(IOException e) {
                log.error("Error saving transaction", e);
                AppServices.showErrorDialog("Error saving transaction", "Cannot write to " + file.getAbsolutePath());
            }
        }
    }

    public void getPayjoinTransaction(ActionEvent event) {
        BitcoinURI currentPayjoinURI = getPayjoinURI();
        if(currentPayjoinURI == null) {
            throw new IllegalStateException("No valid Payjoin URI");
        }

        Payjoin payjoin = new Payjoin(currentPayjoinURI, headersForm.getSigningWallet(), headersForm.getPsbt());
        Payjoin.RequestPayjoinPSBTService requestPayjoinPSBTService = new Payjoin.RequestPayjoinPSBTService(payjoin, true);
        requestPayjoinPSBTService.setOnSucceeded(successEvent -> {
            PSBT proposalPsbt = requestPayjoinPSBTService.getValue();
            EventManager.get().post(new ViewPSBTEvent(payjoinButton.getScene().getWindow(), headersForm.getName() + " Payjoin", null, proposalPsbt));
        });
        requestPayjoinPSBTService.setOnFailed(failedEvent -> {
            Throwable exception = failedEvent.getSource().getException();
            AppServices.showErrorDialog(exception instanceof PSBTProofException ? "Invalid Silent Payments Transaction" : "Error Requesting Payjoin Transaction", exception.getMessage());
        });
        requestPayjoinPSBTService.start();
    }

    private void learnSilentPaymentAddresses(Wallet wallet, PSBT psbt) {
        if(wallet == null || psbt == null) {
            return;
        }

        Map<Address, SilentPaymentAddress> verified = wallet.verifySilentPaymentOutputs(psbt);

        boolean changed = false;
        for(Map.Entry<Address, SilentPaymentAddress> entry : verified.entrySet()) {
            if(!entry.getValue().equals(wallet.getSilentPaymentAddress(entry.getKey()))) {
                wallet.addSilentPaymentAddress(entry.getKey(), entry.getValue());
                changed = true;
            }
        }

        if(changed) {
            EventManager.get().post(new WalletSilentPaymentAddressesChangedEvent(wallet));
        }
    }

    @Override
    public void update() {
        BlockTransaction blockTransaction = headersForm.getBlockTransaction();
        Sha256Hash txId = headersForm.getTransaction().getTxId();
        if(headersForm.getSigningWallet() != null && headersForm.getSigningWallet().getWalletTransaction(txId) != null) {
            blockTransaction = headersForm.getSigningWallet().getWalletTransaction(txId);
        }

        if(blockTransaction != null && AppServices.getCurrentBlockHeight() != null) {
            updateBlockchainForm(blockTransaction, AppServices.getCurrentBlockHeight());
        }
    }

    @Override
    public void close() {
        super.close();
        if(transactionMempoolService != null) {
            transactionMempoolService.cancel();
        }
        if(verificationService != null) {
            verificationService.cancel();
        }
    }

    @Subscribe
    public void transactionChanged(TransactionChangedEvent event) {
        if(headersForm.getTransaction().equals(event.getTransaction())) {
            updateTxId();
            updateEditable(headersForm.isEditable());
            registerPayjoinURI();
        }
    }

    @Subscribe
    public void blockTransactionFetched(BlockTransactionFetchedEvent event) {
        if(event.getTxId().equals(headersForm.getTransaction().getTxId())) {
            if(event.getBlockTransaction() != null && (!Sha256Hash.ZERO_HASH.equals(event.getBlockTransaction().getBlockHash()) || headersForm.getBlockTransaction() == null)) {
                //Kept as well as shown, including where no input transaction could be fetched, so that the confirmation count follows new blocks
                headersForm.setBlockTransaction(event.getBlockTransaction());
                updateBlockchainForm(event.getBlockTransaction(), AppServices.getCurrentBlockHeight());
            } else if(headersForm.getPsbt() == null && headersForm.getBlockTransaction() == null && event.getPageStart() == 0) {
                //Only the first page asks about the transaction itself, so only its silence says the transaction is not on chain
                updateSignedTransactionForm();
            }

            if(!event.getInputTransactions().isEmpty()) {
                Long feeAmt = calculateFee(event.getInputTransactions());
                if(feeAmt != null) {
                    updateFee(feeAmt);
                }

                Map<Sha256Hash, BlockTransaction> allFetchedInputTransactions = new HashMap<>(event.getInputTransactions());
                if(headersForm.getInputTransactions() != null) {
                    allFetchedInputTransactions.putAll(headersForm.getInputTransactions());
                }
                headersForm.setWalletTransaction(getWalletTransaction(allFetchedInputTransactions));
            }
        }
    }

    private void updateSignedTransactionForm() {
        boolean isSigned = true;
        ObservableMap<TransactionSignature, Keystore> signatureKeystoreMap = FXCollections.observableMap(new LinkedHashMap<>());
        for(TransactionInput txInput : headersForm.getTransaction().getInputs()) {
            //Every input has a witness where any input of the transaction has one, empty for a non-witness input which has its signatures in the scriptSig
            boolean witnessSigned = txInput.hasWitness() && txInput.getWitness().getPushCount() > 0;
            List<TransactionSignature> signatures = witnessSigned ? txInput.getWitness().getSignatures() : txInput.getScriptSig().getSignatures();

            if(signatures.isEmpty()) {
                isSigned = false;
                break;
            }

            if(signatureKeystoreMap.isEmpty()) {
                for(int i = 0; i < signatures.size(); i++) {
                    signatureKeystoreMap.put(signatures.get(i), new Keystore("Keystore " + (i+1)));
                }
            }
        }

        if(isSigned) {
            blockchainForm.setVisible(false);
            signaturesForm.setVisible(true);
            broadcastButtonBox.setVisible(true);
            viewFinalButton.setDisable(true);

            if(headersForm.getSigningWallet() == null) {
                for(Wallet wallet : AppServices.get().getOpenWallets().keySet()) {
                    if(wallet.canSign(headersForm.getTransaction())) {
                        headersForm.setSigningWallet(wallet);
                        break;
                    }
                }
            }

            if(headersForm.getSigningWallet() == null) {
                signaturesProgressBar.initialize(signatureKeystoreMap, signatureKeystoreMap.size());
            }
        }
    }

    @Subscribe
    public void transactionFetchFailed(TransactionFetchFailedEvent event) {
        if(event.getTransaction().getTxId().equals(headersForm.getTransaction().getTxId())
                && !blockchainForm.isVisible() && !signingWalletForm.isVisible() && !signaturesForm.isVisible()) {
            blockchainForm.setVisible(true);
            blockStatus.setText("Unknown transaction status, server failed to respond");
            Glyph errorGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.EXCLAMATION_CIRCLE);
            errorGlyph.setFontSize(12);
            blockStatus.setGraphic(errorGlyph);
            blockStatus.setContentDisplay(ContentDisplay.LEFT);
            errorGlyph.getStyleClass().add("failure");
            blockHeightField.setVisible(false);
            blockTimestampField.setVisible(false);
            signedByField.setVisible(false);
        }
    }

    @Subscribe
    public void unitFormatChanged(UnitFormatChangedEvent event) {
        transactionDiagram.update(transactionDiagram.getWalletTransaction());
        fee.refresh(event.getUnitFormat(), event.getBitcoinUnit());
        updateSize();
        if(fee.getValue() >= 0) {
            updateFee(fee.getValue());
        }
    }

    @Subscribe
    public void openWallets(OpenWalletsEvent event) {
        if(id.getScene().getWindow().equals(event.getWindow()) && headersForm.getPsbt() != null && headersForm.getBlockTransaction() == null) {
            List<Wallet> availableWallets = event.getWallets().stream().filter(wallet -> wallet.canSign(headersForm.getPsbt())).sorted(new WalletSignComparator()).collect(Collectors.toList());
            List<Wallet> signingAllInputsWallets = event.getWallets().stream().filter(wallet -> wallet.canSignAllInputs(headersForm.getPsbt())).sorted(new WalletSignComparator()).collect(Collectors.toList());
            if(availableWallets.isEmpty() || !availableWallets.equals(signingAllInputsWallets)) {
                for(Wallet wallet : event.getWalletsMap().keySet()) {
                    if(wallet.isValid() && !wallet.getSigningKeystores(headersForm.getPsbt()).isEmpty()) {
                        int currentGapLimit = wallet.getGapLimit();
                        Integer requiredGapLimit = wallet.getRequiredGapLimit(headersForm.getPsbt());
                        if(requiredGapLimit != null && requiredGapLimit > currentGapLimit) {
                            wallet.setGapLimit(requiredGapLimit);
                            EventManager.get().post(new WalletGapLimitChangedEvent(event.getStorage(wallet).getWalletId(wallet), wallet, currentGapLimit));
                            Platform.runLater(() -> EventManager.get().post(new RequestOpenWalletsEvent()));
                        }
                    }
                }
            }

            Map<Wallet, Storage> availableWalletsMap = new LinkedHashMap<>(event.getWalletsMap());
            availableWalletsMap.keySet().retainAll(availableWallets);
            headersForm.getAvailableWallets().keySet().retainAll(availableWallets);
            headersForm.getAvailableWallets().putAll(availableWalletsMap);
            signingWallet.setItems(FXCollections.observableList(availableWallets));

            if(!availableWallets.isEmpty()) {
                if(!headersForm.isEditable() && (availableWallets.size() == 1 || headersForm.getPsbt().isSigned())) {
                    signingWalletForm.setVisible(false);
                    sigHashForm.setVisible(false);
                    finalizeButtonBox.setVisible(false);

                    signaturesForm.setVisible(true);
                    headersForm.setSigningWallet(availableWallets.get(0));
                    signButton.setDisable(false);

                    if(headersForm.getPsbt().isSigned()) {
                        finalizePSBT();
                        broadcastButtonBox.setVisible(true);
                    } else {
                        signButtonBox.setVisible(true);
                    }
                } else {
                    if(availableWallets.contains(headersForm.getSigningWallet())) {
                        signingWallet.setValue(headersForm.getSigningWallet());
                    } else {
                        signingWallet.setValue(availableWallets.get(0));
                    }
                    noWalletsWarning.setVisible(false);
                    signingWallet.setVisible(true);
                    finalizeTransaction.setDisable(false);
                    signButton.setDisable(false);
                }
            } else {
                if(headersForm.getPsbt().isSigned()) {
                    if(headersForm.getSigningWallet() == null) {
                        //As no signing wallet is available, but we want to show the PSBT has been signed and automatically finalize it, construct a special wallet with default named keystores
                        Wallet signedWallet = new FinalizingPSBTWallet(headersForm.getPsbt());
                        headersForm.setSigningWallet(signedWallet);
                    }

                    //Finalize this PSBT if necessary as fully signed PSBTs are automatically finalized on once the signature threshold has been reached
                    finalizePSBT();
                    broadcastButtonBox.setVisible(true);
                } else {
                    noWalletsWarning.setVisible(true);
                    signingWallet.setVisible(false);
                    finalizeTransaction.setDisable(true);
                    signButton.setDisable(true);
                }
            }
        }
    }

    @Subscribe
    public void finalizeTransaction(FinalizeTransactionEvent event) {
        if(headersForm.getPsbt() == event.getPsbt()) {
            version.setDisable(true);
            locktimeNoneType.setDisable(true);
            locktimeBlockType.setDisable(true);
            locktimeDateType.setDisable(true);
            locktimeBlock.setDisable(true);
            locktimeDate.setDisable(true);
            locktimeCurrentHeight.setVisible(false);
            updateTxId();

            headersForm.setSigningWallet(event.getSigningWallet());

            signingWalletForm.setVisible(false);
            sigHashForm.setVisible(false);
            finalizeButtonBox.setVisible(false);
            signaturesForm.setVisible(true);

            if(event.getPsbt().isSigned()) {
                broadcastButtonBox.setVisible(true);
            } else {
                signButtonBox.setVisible(true);
                event.getPsbt().addKeyPathInformation(event.getSigningWallet());
            }
        }
    }

    @Subscribe
    public void psbtCombined(PSBTCombinedEvent event) {
        if(event.getPsbt().equals(headersForm.getPsbt())) {
            updateEditable(headersForm.isEditable());
            if(!headersForm.isEditable() && headersForm.getSigningWallet() == null) {
                //A combine can add the first signature, which commits to the values that could be edited until now
                locktimeCurrentHeight.setVisible(false);
                sigHashForm.setVisible(false);
                finalizeTransaction.setText("Set Signing Wallet");
            }

            learnSilentPaymentAddresses(headersForm.getSigningWallet(), headersForm.getPsbt());
            if(headersForm.getSigningWallet() != null) {
                updateSignedKeystores(headersForm.getSigningWallet());
            } else if(headersForm.getPsbt().isSigned()) {
                Wallet signedWallet = new FinalizingPSBTWallet(headersForm.getPsbt());
                headersForm.setSigningWallet(signedWallet);
                finalizePSBT();
                EventManager.get().post(new FinalizeTransactionEvent(headersForm.getPsbt(), signedWallet));
            }
        }
    }

    @Subscribe
    public void psbtFinalized(PSBTFinalizedEvent event) {
        if(event.getPsbt().equals(headersForm.getPsbt())) {
            updateEditable(headersForm.isEditable());
            learnSilentPaymentAddresses(headersForm.getSigningWallet(), headersForm.getPsbt());
            if(headersForm.getSigningWallet() != null) {
                updateSignedKeystores(headersForm.getSigningWallet());
            } else {
                //A finalized PSBT can be merged before a signing wallet is set, so show it as if it had been opened already finalized
                locktimeCurrentHeight.setVisible(false);
                signingWalletForm.setVisible(false);
                sigHashForm.setVisible(false);
                finalizeButtonBox.setVisible(false);
                if(headersForm.getBlockTransaction() == null) {
                    signaturesForm.setVisible(true);
                    requestOpenWallets();
                }
            }

            //Signing from the sign buttons hides them, so focus is given to the signatures, which are read as a summary
            boolean signing = false;
            for(Node node = signButtonBox.getScene() == null ? null : signButtonBox.getScene().getFocusOwner(); node != null && !signing; node = node.getParent()) {
                signing = node == signButtonBox;
            }
            signButtonBox.setVisible(false);
            broadcastButtonBox.setVisible(true);
            if(signing) {
                signaturesProgressBar.requestFocus();
            }

            if(Config.get().hasServer() && !AppServices.isConnected() && !AppServices.isConnecting()) {
                if(Config.get().getConnectToBroadcast() == null) {
                    Platform.runLater(() -> {
                        ConfirmationAlert confirmationAlert = new ConfirmationAlert("Connect to broadcast?", "Connect to the configured server to broadcast the transaction?", ButtonType.NO, ButtonType.YES);
                        Optional<ButtonType> optType = confirmationAlert.showAndWait();
                        if(confirmationAlert.isDontAskAgain() && optType.isPresent()) {
                            Config.get().setConnectToBroadcast(optType.get() == ButtonType.YES);
                        }
                        if(optType.isPresent() && optType.get() == ButtonType.YES) {
                            EventManager.get().post(new RequestConnectEvent());
                        }
                    });
                } else if(Config.get().getConnectToBroadcast()) {
                    Platform.runLater(() -> EventManager.get().post(new RequestConnectEvent()));
                }
            }
        }
    }

    @Subscribe
    public void keystoreSigned(KeystoreSignedEvent event) {
        if(headersForm.getSignedKeystores().contains(event.getKeystore()) && headersForm.getPsbt() != null) {
            //Attempt to finalize PSBT - will do nothing if all inputs are not signed
            finalizePSBT();
        }
    }

    @Subscribe
    public void transactionOutputsChanged(TransactionOutputsChangedEvent event) {
        if(event.getTransaction().equals(headersForm.getTransaction())) {
            updateSize();
            headersForm.setWalletTransaction(getWalletTransaction(headersForm.getInputTransactions()));
        }
    }

    @Subscribe
    public void transactionExtracted(TransactionExtractedEvent event) {
        if(event.getPsbt().equals(headersForm.getPsbt())) {
            updateTxId();
            updateType();
            updateSize();
            updateFee(headersForm.getPsbt().getFee());
            headersForm.setWalletTransaction(getWalletTransaction(headersForm.getInputTransactions()));
        }
    }

    @Subscribe
    public void walletNodeHistoryChanged(WalletNodeHistoryChangedEvent event) {
        if(headersForm.getSigningWallet() != null && event.getWalletNode(headersForm.getSigningWallet()) != null && headersForm.isTransactionFinalized()) {
            if(transactionMempoolService != null) {
                transactionMempoolService.cancel();
            }
        }
    }

    @Subscribe
    public void walletHistoryFinished(WalletHistoryFinishedEvent event) {
        if(headersForm.getSigningWallet() != null && headersForm.getSigningWallet().equals(event.getWallet()) && headersForm.isTransactionFinalized()) {
            Sha256Hash txid = headersForm.getTransaction().getTxId();
            BlockTransaction blockTransaction = event.getWallet().getWalletTransaction(txid);
            if(blockTransaction != null && !blockTransaction.equals(headersForm.getBlockTransaction())) {
                headersForm.setBlockTransaction(blockTransaction);
                updateBlockchainForm(blockTransaction, AppServices.getCurrentBlockHeight());
            }
        }
    }

    /**
     * The labels to store for the payments of a transaction sent from this wallet: those of the outputs it pays to others, where no label is stored yet.
     * A wallet that only receives from the transaction, or one in which it has been replaced, stores none.
     */
    static Map<HashIndex, String> getExternalOutputLabels(Wallet labelWallet, Transaction transaction, Map<Integer, String> paymentLabels) {
        Map<HashIndex, String> externalOutputLabels = new LinkedHashMap<>();
        Sha256Hash txid = transaction.getTxId();
        for(Map.Entry<Integer, String> paymentLabel : paymentLabels.entrySet()) {
            HashIndex output = new HashIndex(txid, paymentLabel.getKey());
            String label = paymentLabel.getValue();
            if(paymentLabel.getKey() < transaction.getOutputs().size() && !label.isBlank() && labelWallet.getExternalOutputLabel(output) == null
                    && !labelWallet.isWalletTxo(transaction.getOutputs().get(paymentLabel.getKey()))) {
                externalOutputLabels.put(output, label.length() > Persistable.MAX_LABEL_LENGTH ? label.substring(0, Persistable.MAX_LABEL_LENGTH) : label);
            }
        }

        //The coins of the wallet are searched for one the transaction spends only where there is a label to store, as this is asked on each change to its history
        boolean spendsWalletCoin = !externalOutputLabels.isEmpty()
                && labelWallet.getWalletTxos().keySet().stream().anyMatch(txo -> txo.isSpent() && txo.getSpentBy().getHash().equals(txid));

        return spendsWalletCoin ? externalOutputLabels : Collections.emptyMap();
    }

    /**
     * Labels a transaction created in this tab once it reaches the wallet history, with the labels of the outputs it pays the wallet and of the inputs
     * it spends, and returns the entries labelled.
     */
    static List<Entry> labelSentTransaction(WalletHistoryChangedEvent event, Sha256Hash txid, BlockTransaction blockTransaction, String firstPaymentLabel,
                                            Map<Integer, String> outputIndexLabels) {
        //A label cleared since the transaction was sent is not given again, leaving its inputs and outputs to take the next label entered
        if(blockTransaction != null && blockTransaction.getLabel() != null && blockTransaction.getLabel().isEmpty()) {
            return Collections.emptyList();
        }

        List<Entry> changedLabelEntries = new ArrayList<>();
        if(blockTransaction != null && blockTransaction.getLabel() == null) {
            String name = firstPaymentLabel;
            if(outputIndexLabels.size() > 1) {
                StringJoiner joiner = new StringJoiner(", ");
                outputIndexLabels.values().forEach(joiner::add);
                name = joiner.toString();

                Matcher matcher = TransactionEntry.REPLACED_BY_FEE_SUFFIX.matcher(name);
                name = matcher.replaceAll("$1");
                matcher.reset();
                if(matcher.find()) {
                    name += matcher.group(2);
                }
            }
            blockTransaction.setLabel(name != null && name.length() > BlockTransaction.MAX_LABEL_LENGTH ? name.substring(0, BlockTransaction.MAX_LABEL_LENGTH) : name);
            changedLabelEntries.add(new TransactionEntry(event.getWallet(), blockTransaction, Collections.emptyMap(), Collections.emptyMap()));
        }

        //Inputs and change take the label of the transaction, which joins the labels of its payments where it makes several
        String transactionLabel = blockTransaction != null && blockTransaction.getLabel() != null ? blockTransaction.getLabel() : firstPaymentLabel;
        for(WalletNode walletNode : event.getHistoryChangedNodes()) {
            for(BlockTransactionHashIndex output : walletNode.getTransactionOutputs()) {
                if(output.getHash().equals(txid) && output.getLabel() == null) { //If we send to ourselves, usually change
                    String label = outputIndexLabels.containsKey((int)output.getIndex()) ? outputIndexLabels.get((int)output.getIndex()) : transactionLabel;
                    output.setLabel(label + (walletNode.getKeyPurpose() == KeyPurpose.CHANGE ? (walletNode.getWallet().isBip47() ? " (sent)" : " (change)") : " (received)"));
                    changedLabelEntries.add(new HashIndexEntry(event.getWallet(), output, HashIndexEntry.Type.OUTPUT, walletNode.getKeyPurpose()));
                }
                if(output.getSpentBy() != null && output.getSpentBy().getHash().equals(txid) && output.getSpentBy().getLabel() == null && transactionLabel != null) { //The norm - sending out
                    output.getSpentBy().setLabel(transactionLabel + " (input)");
                    changedLabelEntries.add(new HashIndexEntry(event.getWallet(), output.getSpentBy(), HashIndexEntry.Type.INPUT, walletNode.getKeyPurpose()));
                }
            }
        }

        return changedLabelEntries;
    }

    @Subscribe
    public void walletHistoryChanged(WalletHistoryChangedEvent event) {
        //Update tx and input/output reference labels on history changed wallet if this txid matches and label is null
        if(headersForm.getSigningWallet() != null && !(headersForm.getSigningWallet() instanceof FinalizingPSBTWallet)) {
            Sha256Hash txid = headersForm.getTransaction().getTxId();

            BlockTransaction blockTransaction = event.getWallet().getWalletTransaction(txid);
            List<Entry> changedLabelEntries = labelSentTransaction(event, txid, blockTransaction, headersForm.getName(), outputIndexLabels);

            if(!changedLabelEntries.isEmpty()) {
                Platform.runLater(() -> EventManager.get().post(new WalletEntryLabelsChangedEvent(event.getWallet(), changedLabelEntries)));
            }

            //Keep the label of each payment to another, which unlike those above has no entry in the wallet to hold it
            if(blockTransaction != null && !outputIndexLabels.isEmpty()) {
                Wallet labelWallet = event.getWallet().resolveMasterWallet();
                Map<HashIndex, String> externalOutputLabels = getExternalOutputLabels(labelWallet, headersForm.getTransaction(), outputIndexLabels);
                if(!externalOutputLabels.isEmpty()) {
                    externalOutputLabels.forEach(labelWallet::setExternalOutputLabel);
                    Platform.runLater(() -> EventManager.get().post(new WalletExternalOutputLabelsChangedEvent(labelWallet, externalOutputLabels)));
                }
            }
        } else if(headersForm.getBlockTransaction() != null && headersForm.getBlockTransaction().getHeight() <= 0) {
            BlockTransaction walletTransaction = event.getWallet().getWalletTransaction(headersForm.getBlockTransaction().getHash());
            if(walletTransaction != null && walletTransaction.getHeight() > 0) {
                headersForm.setBlockTransaction(walletTransaction);
                updateBlockchainForm(headersForm.getBlockTransaction(), AppServices.getCurrentBlockHeight());
            }
        }
    }

    @Subscribe
    public void newBlock(NewBlockEvent event) {
        if(headersForm.getBlockTransaction() != null) {
            updateBlockchainForm(headersForm.getBlockTransaction(), event.getHeight());
        }
        if(futureBlockWarning.isVisible()) {
            futureBlockWarning.setVisible(AppServices.getCurrentBlockHeight() != null && locktimeBlock.getValue() > event.getHeight());
        }
    }

    @Subscribe
    public void psbtReordered(PSBTReorderedEvent event) {
        if(event.getPsbt().equals(headersForm.getPsbt())) {
            updateTxId();
            outputIndexLabels.clear();
            headersForm.setWalletTransaction(getWalletTransaction(headersForm.getInputTransactions()));
            registerPayjoinURI();
        }
    }

    /**
     * A block above the fork is no longer the block a transaction at that height was proven to be in, so what was proven is dropped and asked again.
     * Posted on the syncing thread while it holds the sync lock, so nothing is done here beyond hopping to the application thread.
     */
    @Subscribe
    public void chainReorg(ChainReorgEvent event) {
        Platform.runLater(() -> {
            BlockTransaction blockTransaction = headersForm.getBlockTransaction();
            if(blockTransaction != null && blockTransaction.getHeight() > event.getForkHeight()) {
                BlockTransaction reorganised = new BlockTransaction(blockTransaction.getHash(), blockTransaction.getHeight(), null,
                        blockTransaction.getFee(), blockTransaction.getTransaction(), null);
                headersForm.setBlockTransaction(reorganised);
                //All dropped, so that the proof is asked again, an answer already on its way is not applied to a chain it was not asked of, and a
                //refusal to prove the block that was there is not shown against the block that replaced it
                verificationRequestedPair = null;
                verificationUnprovenPair = null;
                verificationService = null;
                updateBlockchainForm(reorganised, AppServices.getCurrentBlockHeight());
            }
        });
    }

    @Subscribe
    public void connection(ConnectionEvent event) {
        broadcastProgressBar.setDisable(false);
        boolean serverReported = headersForm.getTransactionData().isServerReported(AppServices.get().getOpenWallets().keySet());
        if(headersForm.getBlockTransaction() != null && !serverReported) {
            updateBlockchainForm(headersForm.getBlockTransaction(), event.getBlockHeight());
        } else if(headersForm.getPsbt() == null) {
            //What an earlier server reported is fetched again from this one, so nothing is shown until it answers
            verificationRequestedPair = null;
            verificationUnprovenPair = null;
            verificationService = null;
            blockchainForm.setVisible(false);
        }
    }

    @Subscribe
    public void disconnection(DisconnectionEvent event) {
        verificationRequestedPair = null;
        verificationUnprovenPair = null;
        broadcastProgressBar.setDisable(true);
        if(broadcastProgressBar.getProgress() < 0) {
            broadcastProgressBar.setProgress(0);
        }
    }

    @Subscribe
    public void hideAmountsStatusChanged(HideAmountsStatusEvent event) {
        transactionDiagram.update(transactionDiagram.getWalletTransaction());
        fee.refresh();
    }

    private static class WalletSignComparator implements Comparator<Wallet> {
        private static final List<KeystoreSource> sourceOrder = List.of(KeystoreSource.SW_WATCH, KeystoreSource.HW_AIRGAPPED, KeystoreSource.HW_USB, KeystoreSource.SW_SEED);

        @Override
        public int compare(Wallet wallet1, Wallet wallet2) {
            return getHighestSourceIndex(wallet2) - getHighestSourceIndex(wallet1);

        }

        private int getHighestSourceIndex(Wallet wallet) {
            return wallet.getKeystores().stream().map(keystore -> sourceOrder.indexOf(keystore.getSource())).mapToInt(v -> v).max().orElse(0);
        }
    }
}
