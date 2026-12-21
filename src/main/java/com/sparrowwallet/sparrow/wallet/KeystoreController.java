package com.sparrowwallet.sparrow.wallet;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.*;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.control.*;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5Brands;
import com.sparrowwallet.sparrow.io.CardApi;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.keystoreimport.KeystoreImportDialog;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.concurrent.Service;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.StackPane;
import org.controlsfx.control.SegmentedButton;
import org.controlsfx.glyphfont.Glyph;
import org.controlsfx.validation.ValidationResult;
import org.controlsfx.validation.ValidationSupport;
import org.controlsfx.validation.Validator;
import org.controlsfx.validation.decoration.StyleClassValidationDecoration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tornadofx.control.Field;
import tornadofx.control.Form;

import javax.smartcardio.CardException;
import java.net.URL;
import java.util.*;
import java.util.stream.Collectors;

import static com.sparrowwallet.sparrow.io.CardApi.isReaderAvailable;

public class KeystoreController extends WalletFormController implements Initializable {
    private static final Logger log = LoggerFactory.getLogger(KeystoreController.class);

    private Keystore keystore;

    @FXML
    private Form keystoreForm;

    @FXML
    private StackPane selectSourcePane;

    @FXML
    private ToggleGroup keystoreSourceToggleGroup;

    @FXML
    private Label type;

    @FXML
    private Button exportButton;

    @FXML
    private Button viewSeedButton;

    @FXML
    private Button viewKeyButton;

    @FXML
    private ToggleGroup cardServiceToggleGroup;

    @FXML
    private SegmentedButton cardServiceButtons;

    @FXML
    private ToggleButton backupButton;

    @FXML
    private Button importButton;

    @FXML
    private TextField label;

    @FXML
    private Field xpubField;

    @FXML
    private TextArea xpub;

    @FXML
    private Field spScanField;

    @FXML
    private TextArea spScan;

    @FXML
    private TextField derivation;

    @FXML
    private TextField fingerprint;

    @FXML
    private LifeHashIcon fingerprintIcon;

    @FXML
    private Button scanXpubQR;

    @FXML
    private Button displayXpubQR;

    @FXML
    private Button switchXpubHeader;

    private final ValidationSupport validationSupport = new ValidationSupport();

    private final ChangeListener<String> labelChangeListener = (observable, oldValue, newValue) -> {
        keystore.setLabel(newValue);
        EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.KEYSTORE_LABEL));
    };

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        EventManager.get().register(this);
        AppServices.moveFocusOnTab(xpub);
        AppServices.moveFocusOnTab(spScan);
    }

    public void setKeystore(WalletForm walletForm, Keystore keystore) {
        this.keystore = keystore;
        setWalletForm(walletForm);
    }

    @Override
    public void initializeView() {
        Platform.runLater(this::setupValidation);

        selectSourcePane.managedProperty().bind(selectSourcePane.visibleProperty());
        //The source choice covers the keystore form, so its fields must not be reachable by keyboard or screen reader underneath
        keystoreForm.visibleProperty().bind(selectSourcePane.visibleProperty().not());
        if(keystore.isValid() || keystore.getExtendedPublicKey() != null) {
            selectSourcePane.setVisible(false);
        } else if(!getWalletForm().getWallet().isMasterWallet() && keystore.getKeyDerivation() != null) {
           Wallet masterWallet = getWalletForm().getWallet().getMasterWallet();
           int keystoreIndex = getWalletForm().getWallet().getKeystores().indexOf(keystore);
           KeystoreSource keystoreSource = masterWallet.getKeystores().get(keystoreIndex).getSource();
           for(Toggle toggle : keystoreSourceToggleGroup.getToggles()) {
               ToggleButton toggleButton = (ToggleButton)toggle;
               toggleButton.setDisable(toggleButton.getUserData() != keystoreSource);
           }
        }

        exportButton.managedProperty().bind(exportButton.visibleProperty());
        viewSeedButton.managedProperty().bind(viewSeedButton.visibleProperty());
        viewKeyButton.managedProperty().bind(viewKeyButton.visibleProperty());
        cardServiceButtons.managedProperty().bind(cardServiceButtons.visibleProperty());
        scanXpubQR.managedProperty().bind(scanXpubQR.visibleProperty());
        displayXpubQR.managedProperty().bind(displayXpubQR.visibleProperty());
        displayXpubQR.visibleProperty().bind(scanXpubQR.visibleProperty().not());

        updateType(keystore.isValid() && !getWalletForm().getWallet().isValid());

        label.setText(keystore.getLabel());

        derivation.setPromptText(getWalletForm().getWallet().getScriptType().getDefaultDerivationPath(getWalletForm().getWallet().getPolicyType()));

        xpubField.managedProperty().bind(xpubField.visibleProperty());
        spScanField.managedProperty().bind(spScanField.visibleProperty());
        spScanField.visibleProperty().bind(xpubField.visibleProperty().not());

        if(getWalletForm().getWallet().getPolicyType() == PolicyType.SINGLE_SP && keystore.getSilentPaymentScanAddress() != null) {
            spScan.setText(keystore.getSilentPaymentScanAddress().toKeyString());
            setSpScanContext(keystore.getSilentPaymentScanAddress());
        } else if(keystore.getExtendedPublicKey() != null) {
            xpub.setText(keystore.getExtendedPublicKey().toString());
            setXpubContext(keystore.getExtendedPublicKey());
        } else {
            switchXpubHeader.setDisable(true);
            xpubField.setText(Network.get().getXpubHeader().getDisplayName() + ":");
            spScanField.setText(Network.get().getSilentPaymentsScanKeyHrp() + ":");
        }

        if(keystore.getKeyDerivation() != null) {
            derivation.setText(keystore.getKeyDerivation().getDerivationPath());
            fingerprint.setText(keystore.getKeyDerivation().getMasterFingerprint());
            fingerprintIcon.setHex(fingerprint.getText());
        } else {
            keystore.setKeyDerivation(new KeyDerivation("",""));
        }

        label.textProperty().addListener(labelChangeListener);
        fingerprint.textProperty().addListener((observable, oldValue, newValue) -> {
            keystore.setKeyDerivation(new KeyDerivation(newValue, keystore.getKeyDerivation().getDerivationPath()));
            fingerprintIcon.setHex(newValue.length() == 8 ? newValue : null);
            EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.KEYSTORE_FINGERPRINT));
        });
        fingerprint.setTextFormatter(new TextFormatter<>(change -> {
            String input = change.getText();
            if(input.matches("[0-9a-fA-F]*")) {
                return change;
            }
            return null;
        }));
        derivation.textProperty().addListener((observable, oldValue, newValue) -> {
            if(KeyDerivation.isValid(newValue) && !walletForm.getWallet().derivationMatchesAnotherScriptType(newValue) && !walletForm.getWallet().derivationMatchesAnotherNetwork(newValue)) {
                keystore.setKeyDerivation(new KeyDerivation(keystore.getKeyDerivation().getMasterFingerprint(), newValue));
                EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.KEYSTORE_DERIVATION));
            }
        });
        xpub.textProperty().addListener((observable, oldValue, newValue) -> {
            ExtendedKey extendedKey = ExtendedKey.isValid(newValue) ? ExtendedKey.fromDescriptor(newValue) : null;
            boolean valid = extendedKey != null && extendedKey.getKey().isPubKeyOnly();
            if(valid) {
                setXpubContext(extendedKey);
                if(!extendedKey.equals(keystore.getExtendedPublicKey())) {
                    keystore.setExtendedPublicKey(extendedKey);
                    EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.KEYSTORE_XPUB));

                    ExtendedKey.Header header = ExtendedKey.Header.fromExtendedKey(newValue);
                    ExtendedKey.Header defaultHeader = Network.get().getXpubHeader();
                    ScriptType scriptType = walletForm.getWallet().getScriptType();
                    if(keystore.getSource() == KeystoreSource.SW_WATCH && header.getDefaultScriptType() != defaultHeader.getDefaultScriptType() && scriptType != header.getDefaultScriptType()) {
                        AppServices.showWarningDialog("Script type mismatch", "You have entered a " + header.getDisplayName() + " into a " + scriptType.getDescription() + " wallet. " +
                                "Consider changing the script type to " + header.getDefaultScriptType().getDescription() + " to match the default value for a " + header.getDisplayName() + ".");
                    }
                }
            } else {
                xpub.setContextMenu(null);
                switchXpubHeader.setDisable(true);
            }
            scanXpubQR.setVisible(!valid);
        });
        spScan.textProperty().addListener((observable, oldValue, newValue) -> {
            boolean valid = SilentPaymentScanAddress.isValid(newValue);
            if(valid) {
                SilentPaymentScanAddress silentPaymentScanAddress = SilentPaymentScanAddress.fromKeyString(newValue);
                setSpScanContext(silentPaymentScanAddress);
                if(!silentPaymentScanAddress.equals(keystore.getSilentPaymentScanAddress())) {
                    keystore.setSilentPaymentScanAddress(silentPaymentScanAddress);
                    EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.KEYSTORE_SP_SCAN));
                }
            } else {
                spScan.setContextMenu(null);
            }
        });

        if(keystore.getSource() != KeystoreSource.SW_WATCH && (!walletForm.getWallet().isMasterWallet() || !walletForm.getWallet().getChildWallets().isEmpty())) {
            setInputFieldsDisabled(true);
        }
    }

    private void setXpubContext(ExtendedKey extendedKey) {
        ContextMenu contextMenu = new ContextMenu();
        MenuItem copyXPub = new MenuItem("Copy " + Network.get().getXpubHeader().getDisplayName());
        copyXPub.setOnAction(AE -> {
            contextMenu.hide();
            ClipboardContent content = new ClipboardContent();
            content.putString(extendedKey.toString());
            Clipboard.getSystemClipboard().setContent(content);
        });
        contextMenu.getItems().add(copyXPub);

        ExtendedKey.Header header = ExtendedKey.Header.fromScriptType(walletForm.getWallet().getScriptType(), false);
        if(header != Network.get().getXpubHeader()) {
            String otherPub = extendedKey.getExtendedKey(header);

            MenuItem copyOtherPub = new MenuItem("Copy " + header.getDisplayName());
            copyOtherPub.setOnAction(AE -> {
                contextMenu.hide();
                ClipboardContent content = new ClipboardContent();
                content.putString(otherPub);
                Clipboard.getSystemClipboard().setContent(content);
            });
            contextMenu.getItems().add(copyOtherPub);

            xpubField.setText(Network.get().getXpubHeader().getDisplayName() + " / " + header.getDisplayName() + ":");
            switchXpubHeader.setDisable(false);
            switchXpubHeader.setTooltip(new Tooltip("Show as " + header.getDisplayName()));
            switchXpubHeader.setAccessibleText("Show as " + header.getDisplayName());
        } else {
            xpubField.setText(Network.get().getXpubHeader().getDisplayName() + ":");
            switchXpubHeader.setDisable(true);
        }

        xpub.setContextMenu(contextMenu);
        scanXpubQR.setVisible(false);
    }

    private void setSpScanContext(SilentPaymentScanAddress silentPaymentScanAddress) {
        ContextMenu contextMenu = new ContextMenu();
        MenuItem copySpScan = new MenuItem("Copy " + Network.get().getSilentPaymentsScanKeyHrp());
        copySpScan.setOnAction(AE -> {
            contextMenu.hide();
            ClipboardContent content = new ClipboardContent();
            content.putString(silentPaymentScanAddress.toKeyString());
            Clipboard.getSystemClipboard().setContent(content);
        });
        contextMenu.getItems().add(copySpScan);

        spScanField.setText(Network.get().getSilentPaymentsScanKeyHrp() + ":");
        spScan.setContextMenu(contextMenu);
    }

    public void selectSource(ActionEvent event) {
        keystoreSourceToggleGroup.selectToggle(null);
        ToggleButton sourceButton = (ToggleButton)event.getSource();
        KeystoreSource keystoreSource = (KeystoreSource)sourceButton.getUserData();
        if(keystoreSource != KeystoreSource.SW_WATCH) {
            launchImportDialog(keystoreSource);
        } else {
            fingerprint.setText(KeyDerivation.DEFAULT_WATCH_ONLY_FINGERPRINT);
            derivation.setText(getWalletForm().getWallet().getScriptType().getDefaultDerivationPath(getWalletForm().getWallet().getPolicyType()));
            selectSourcePane.setVisible(false);
            label.requestFocus();
        }
    }

    public TextField getLabel() {
        return label;
    }

    public ValidationSupport getValidationSupport() {
        return validationSupport;
    }

    private void setupValidation() {
        validationSupport.setValidationDecorator(new StyleClassValidationDecoration());

        validationSupport.registerValidator(label, Validator.combine(
                Validator.createEmptyValidator("Label is required"),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, "Label is not unique", walletForm.getWallet().getKeystores().stream().filter(k -> k != keystore).map(Keystore::getLabel).collect(Collectors.toList()).contains(newValue)),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, "Label is too long", newValue.replace(" ", "").length() > Keystore.MAX_LABEL_LENGTH)
        ));

        validationSupport.registerValidator(xpub, Validator.combine(
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, Network.get().getXpubHeader().getDisplayName() + " is required", getWalletForm().getWallet().getPolicyType() != PolicyType.SINGLE_SP && newValue.trim().isEmpty()),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, Network.get().getXpubHeader().getDisplayName() + " is invalid", getWalletForm().getWallet().getPolicyType() != PolicyType.SINGLE_SP && !ExtendedKey.isValid(newValue)),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, "An extended private key cannot be used in a watch only wallet", getWalletForm().getWallet().getPolicyType() != PolicyType.SINGLE_SP && ExtendedKey.isValid(newValue) && !ExtendedKey.fromDescriptor(newValue).getKey().isPubKeyOnly()),
                (Control c, String newValue) -> {
                    if(getWalletForm().getWallet().getPolicyType() == PolicyType.SINGLE_SP || !ExtendedKey.isValid(newValue)) {
                        return new ValidationResult();
                    }

                    ExtendedKey extendedPublicKey = ExtendedKey.fromDescriptor(newValue);
                    return walletForm.getWallet().getKeystores().stream().filter(k -> k != keystore && extendedPublicKey.hasSameKey(k.getExtendedPublicKey())).findFirst()
                            .map(k -> ValidationResult.fromError(c, "Extended key matches " + k.getLabel())).orElseGet(ValidationResult::new);
                }
        ));

        validationSupport.registerValidator(spScan, Validator.combine(
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, Network.get().getSilentPaymentsScanKeyHrp() + " is required", getWalletForm().getWallet().getPolicyType() == PolicyType.SINGLE_SP && newValue.trim().isEmpty()),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, Network.get().getSilentPaymentsScanKeyHrp() + " is invalid", getWalletForm().getWallet().getPolicyType() == PolicyType.SINGLE_SP && !SilentPaymentScanAddress.isValid(newValue)),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c,  Network.get().getSilentPaymentsScanKeyHrp() + " is not unique", SilentPaymentScanAddress.isValid(newValue) && getWalletForm().getWallet().getPolicyType() == PolicyType.SINGLE_SP &&
                        walletForm.getWallet().getKeystores().stream().filter(k -> k != keystore && k.getSilentPaymentScanAddress() != null).map(Keystore::getSilentPaymentScanAddress).collect(Collectors.toList()).contains(SilentPaymentScanAddress.fromKeyString(newValue)))
        ));

        validationSupport.registerValidator(derivation, Validator.combine(
                Validator.createEmptyValidator("Derivation is required"),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, "Derivation is invalid", !KeyDerivation.isValid(newValue)),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, "Derivation matches another script type", walletForm.getWallet().derivationMatchesAnotherScriptType(newValue)),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, "Derivation matches another network", walletForm.getWallet().derivationMatchesAnotherNetwork(newValue))
        ));

        validationSupport.registerValidator(fingerprint, Validator.combine(
                Validator.createEmptyValidator("Master fingerprint is required"),
                (Control c, String newValue) -> ValidationResult.fromErrorIf( c, "Master fingerprint is invalid", (newValue == null || newValue.length() != 8 || !Utils.isHex(newValue)))
        ));
    }

    private void updateType(boolean showExport) {
        type.setText(getTypeLabel(keystore));
        type.setGraphic(getTypeIcon(keystore));
        exportButton.setVisible(showExport && getWalletForm().getWallet().getPolicyType() == PolicyType.MULTI_HD);
        viewSeedButton.setVisible(keystore.getSource() == KeystoreSource.SW_SEED && keystore.hasSeed());
        viewKeyButton.setVisible(keystore.getSource() == KeystoreSource.SW_SEED && keystore.hasMasterPrivateExtendedKey());
        cardServiceButtons.setVisible(keystore.getWalletModel().isCard());
        backupButton.setDisable(!keystore.getWalletModel().supportsBackup());

        importButton.setText(keystore.getSource() == KeystoreSource.SW_WATCH ? "Import..." : "Replace...");
        importButton.setTooltip(new Tooltip(keystore.getSource() == KeystoreSource.SW_WATCH ? "Import a keystore from an external source" : "Replace this keystore with another source"));

        boolean editable = (keystore.getSource() == KeystoreSource.SW_WATCH);
        setEditable(fingerprint, editable);
        setEditable(derivation, editable);
        setEditable(xpub, editable);
        scanXpubQR.setVisible(editable);
        setEditable(spScan, editable);

        xpubField.setVisible(getWalletForm().getWallet().getPolicyType() != PolicyType.SINGLE_SP);
    }

    private void setEditable(TextInputControl textInputControl, boolean editable) {
        textInputControl.setEditable(editable);
        if(!editable && !textInputControl.getStyleClass().contains("readonly")) {
            textInputControl.getStyleClass().add("readonly");
        } else if(editable) {
            textInputControl.getStyleClass().remove("readonly");
        }
    }

    private String getTypeLabel(Keystore keystore) {
        switch (keystore.getSource()) {
            case HW_USB:
                return "Connected Wallet (" + keystore.getWalletModel().toDisplayString() + ")";
            case HW_AIRGAPPED:
                return "Airgapped Wallet (" + keystore.getWalletModel().toDisplayString() + ")";
            case SW_SEED:
                return "Software Wallet";
            case SW_WATCH:
            default:
                return "Watch Only Wallet";
        }
    }

    private Node getTypeIcon(Keystore keystore) {
        return new WalletIcon(getWalletForm().getStorage(), getWalletForm().getWallet(), keystore, getDefaultTypeIcon(keystore));
    }

    private Glyph getDefaultTypeIcon(Keystore keystore) {
        switch (keystore.getSource()) {
            case HW_USB:
                return new Glyph(FontAwesome5Brands.FONT_NAME, FontAwesome5Brands.Glyph.USB);
            case HW_AIRGAPPED:
                return new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.SD_CARD);
            case SW_SEED:
                return new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.LAPTOP);
            case SW_WATCH:
            default:
                return new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.EYE);
        }
    }

    public void importKeystore(ActionEvent event) {
        KeystoreSource initialSource = keystore.getSource();
        if(initialSource == null || !KeystoreImportDialog.getSupportedSources().contains(initialSource)) {
            initialSource = KeystoreImportDialog.getSupportedSources().get(0);
        }

        launchImportDialog(initialSource);
    }

    private void launchImportDialog(KeystoreSource initialSource) {
        boolean restrictImport = keystore.getSource() != KeystoreSource.SW_WATCH && keystoreSourceToggleGroup.getToggles().stream().anyMatch(toggle -> ((ToggleButton)toggle).isDisabled());
        KeyDerivation currentDerivation = keystore.getKeyDerivation();
        if((currentDerivation == null || currentDerivation.getDerivation().isEmpty()) && getWalletForm().getWallet().getPolicyType() == PolicyType.SINGLE_SP) {
            currentDerivation = new KeyDerivation(KeyDerivation.DEFAULT_WATCH_ONLY_FINGERPRINT, KeyDerivation.getBip352Derivation(0));
        }
        WalletModel currentModel = keystore.getWalletModel();
        String currentLabel = keystore.getLabel();
        KeystoreImportDialog dlg = new KeystoreImportDialog(getWalletForm().getWallet(), initialSource, currentDerivation, currentModel, currentLabel, restrictImport);
        dlg.initOwner(selectSourcePane.getScene().getWindow());
        Optional<Keystore> result = dlg.showAndWait();
        if(result.isPresent()) {
            selectSourcePane.setVisible(false);
            label.requestFocus();

            Keystore importedKeystore = result.get();
            if(keystore.getSource() == KeystoreSource.SW_SEED && importedKeystore.getSource() != KeystoreSource.SW_SEED) {
                Optional<ButtonType> optType = AppServices.showWarningDialog("Confirm Replacement",
                        "You are replacing a software wallet with a " + importedKeystore.getSource().getDisplayName().toLowerCase(Locale.ROOT) + ", which will remove the seed. Are you sure?",
                        ButtonType.NO, ButtonType.YES);
                if(optType.isPresent() && optType.get() == ButtonType.NO) {
                    return;
                }
            }
            if(!keystore.getLabel().equals(importedKeystore.getLabel())) {
                List<Keystore> changedKeystores = walletForm.getWallet().makeLabelsUnique(importedKeystore);
                if(!changedKeystores.isEmpty()) {
                    EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.KEYSTORE_LABEL));
                }
            }
            keystore.setSource(importedKeystore.getSource());
            keystore.setWalletModel(importedKeystore.getWalletModel());
            keystore.setLabel(importedKeystore.getLabel());
            keystore.setKeyDerivation(importedKeystore.getKeyDerivation());
            keystore.setExtendedPublicKey(importedKeystore.getExtendedPublicKey());
            keystore.setMasterPrivateExtendedKey(importedKeystore.getMasterPrivateExtendedKey());
            keystore.setSeed(importedKeystore.getSeed());
            keystore.setBip47ExtendedPrivateKey(importedKeystore.getBip47ExtendedPrivateKey());
            keystore.setSilentPaymentScanAddress(importedKeystore.getSilentPaymentScanAddress());

            updateType(keystore.isValid());
            label.setText(keystore.getLabel());
            fingerprint.setText(keystore.getKeyDerivation().getMasterFingerprint());
            derivation.setText(keystore.getKeyDerivation().getDerivationPath());

            if(getWalletForm().getWallet().getPolicyType() == PolicyType.SINGLE_SP && keystore.getSilentPaymentScanAddress() != null) {
                spScan.setText(keystore.getSilentPaymentScanAddress().toKeyString());
                setSpScanContext(keystore.getSilentPaymentScanAddress());
            } else if(keystore.getExtendedPublicKey() != null) {
                xpub.setText(keystore.getExtendedPublicKey().toString());
                setXpubContext(keystore.getExtendedPublicKey());
            } else {
                xpub.setText("");
                spScan.setText("");
            }
        }
    }

    public void export(ActionEvent event) {
        KeystoreExportDialog keystoreExportDialog = new KeystoreExportDialog(keystore);
        keystoreExportDialog.initOwner(exportButton.getScene().getWindow());
        keystoreExportDialog.showAndWait();
    }

    public void showPrivate(ActionEvent event) {
        //The password may have been changed in the settings of another account
        ((SettingsWalletForm)getWalletForm()).updateKeystoreEncryption();

        int keystoreIndex = getWalletForm().getWallet().getKeystores().indexOf(keystore);
        Wallet copy = getWalletForm().getWallet().copy();

        if(copy.isEncrypted()) {
            WalletPasswordDialog dlg = new WalletPasswordDialog(copy.getMasterName(), WalletPasswordDialog.PasswordRequirement.LOAD);
            dlg.initOwner(viewSeedButton.getScene().getWindow());
            Optional<SecureString> password = dlg.showAndWait();
            if(password.isPresent()) {
                Storage.DecryptWalletService decryptWalletService = new Storage.DecryptWalletService(copy, password.get());
                decryptWalletService.setOnSucceeded(workerStateEvent -> {
                    EventManager.get().post(new StorageEvent(getWalletForm().getWalletId(), TimedEvent.Action.END, "Done"));

                    if(getWalletForm().isLocked()) {
                        AppServices.showErrorDialog("Wallet Locked", "The wallet was locked before the keystore could be displayed.");
                        return;
                    }

                    Wallet decryptedWallet = decryptWalletService.getValue();
                    showPrivate(decryptedWallet.getKeystores().get(keystoreIndex));
                });
                decryptWalletService.setOnFailed(workerStateEvent -> {
                    EventManager.get().post(new StorageEvent(getWalletForm().getWalletId(), TimedEvent.Action.END, "Failed"));
                    AppServices.showErrorDialog("Incorrect Password", decryptWalletService.getException().getMessage());
                });
                EventManager.get().post(new StorageEvent(getWalletForm().getWalletId(), TimedEvent.Action.START, "Decrypting wallet..."));
                decryptWalletService.start();
            }
        } else {
            showPrivate(keystore);
        }
    }

    private void showPrivate(Keystore keystore) {
        if(keystore.hasSeed()) {
            SeedDisplayDialog dlg = new SeedDisplayDialog(keystore);
            dlg.initOwner(viewSeedButton.getScene().getWindow());
            dlg.showAndWait();
        } else if(keystore.hasMasterPrivateExtendedKey()) {
            MasterKeyDisplayDialog dlg = new MasterKeyDisplayDialog(keystore);
            dlg.initOwner(viewKeyButton.getScene().getWindow());
            dlg.showAndWait();
        }
    }

    public void changeCardPin(ActionEvent event) {
        cardServiceToggleGroup.selectToggle(null);
        changeCardPinOrBackup(false);
    }

    public void backupCard(ActionEvent event) {
        cardServiceToggleGroup.selectToggle(null);
        changeCardPinOrBackup(true);
    }

    public void changeCardPinOrBackup(boolean backupOnly) {
        if(!isReaderAvailable()) {
            AppServices.showErrorDialog("No card reader", "Connect a card reader to change the card PIN.");
            return;
        }

        CardPinDialog cardPinDialog = new CardPinDialog(keystore.getWalletModel(), backupOnly);
        cardPinDialog.initOwner(cardServiceButtons.getScene().getWindow());
        Optional<CardPinDialog.CardPinChange> optPinChange = cardPinDialog.showAndWait();
        if(optPinChange.isPresent()) {
            String currentPin = optPinChange.get().currentPin();
            String newPin = optPinChange.get().newPin();
            boolean backupFirst = optPinChange.get().backupFirst();
            try {
                CardApi cardApi = CardApi.getCardApi(keystore.getWalletModel(), currentPin);
                Service<Void> authDelayService = cardApi.getAuthDelayService();
                if(authDelayService != null) {
                    authDelayService.setOnSucceeded(event1 -> {
                        try {
                            changeCardPin(newPin, backupFirst, backupOnly, cardApi);
                        } catch(CardException e) {
                            log.error("Error communicating with card", e);
                            AppServices.showErrorDialog("Error communicating with card", e.getMessage());
                        }
                    });
                    authDelayService.setOnFailed(event1 -> {
                        Throwable e = event1.getSource().getException();
                        log.error("Error communicating with card", e);
                        AppServices.showErrorDialog("Error communicating with card", e.getMessage());
                    });
                    ServiceProgressDialog serviceProgressDialog = new ServiceProgressDialog("Authentication Delay", "Waiting for authentication delay to clear...", new WalletModelImage(cardApi.getCardType()), authDelayService);
                    serviceProgressDialog.initOwner(cardServiceButtons.getScene().getWindow());
                    AppServices.moveToActiveWindowScreen(serviceProgressDialog);
                    authDelayService.start();
                } else {
                    changeCardPin(newPin, backupFirst, backupOnly, cardApi);
                }
            } catch(CardException e) {
                log.error("Error communicating with card", e);
                AppServices.showErrorDialog("Error communicating with card", e.getMessage());
            }
        }
    }

    private void changeCardPin(String newPin, boolean backupFirst, boolean backupOnly, CardApi cardApi) throws CardException {
        boolean requiresBackup = cardApi.requiresBackup();
        if(backupOnly || backupFirst || requiresBackup) {
            Service<String> backupService = cardApi.getBackupService();
            backupService.setOnSucceeded(event -> {
                String backup = backupService.getValue();
                String filename = fingerprint.getText() + ".aes";
                TextAreaDialog backupDialog = new TextAreaDialog(backup, false, filename, Base64.getDecoder().decode(backup));
                backupDialog.initOwner(cardServiceButtons.getScene().getWindow());
                backupDialog.setTitle("Backup Private Key");
                backupDialog.getDialogPane().setHeaderText((requiresBackup && !backupOnly ? "Please backup first by saving" : "Save") + " the following text in a safe place. It contains an encrypted copy of the card's private key, and can be decrypted using the backup key written on the back of the card.");
                backupDialog.showAndWait();
                if(!backupOnly) {
                    try {
                        changePin(newPin, cardApi);
                    } catch(Exception e) {
                        log.error("Error communicating with card", e);
                        AppServices.showErrorDialog("Error communicating with card", e.getMessage());
                    }
                }
            });
            backupService.setOnFailed(event -> {
                Throwable e = event.getSource().getException();
                log.error("Error communicating with card", e);
                AppServices.showErrorDialog("Error communicating with card", e.getMessage());
            });
            backupService.start();
        } else {
            changePin(newPin, cardApi);
        }
    }

    private void changePin(String newPin, CardApi cardApi) throws CardException {
        if(cardApi.changePin(newPin)) {
            AppServices.showSuccessDialog("PIN changed", "The card's PIN has been changed.");
        } else {
            AppServices.showSuccessDialog("Could not change PIN", "The card's PIN was not changed.");
        }
    }

    public void scanXpubQR(ActionEvent event) {
        QRScanDialog qrScanDialog = new QRScanDialog();
        qrScanDialog.initOwner(scanXpubQR.getScene().getWindow());
        Optional<QRScanDialog.Result> optionalResult = qrScanDialog.showAndWait();
        if(optionalResult.isPresent()) {
            QRScanDialog.Result result = optionalResult.get();
            if(result.extendedKey != null && result.extendedKey.getKey().isPubKeyOnly()) {
                xpub.setText(result.extendedKey.getExtendedKey());
                if(result.extendedKeyName != null) {
                    label.setText(result.extendedKeyName);
                }
            } else if(result.outputDescriptor != null && !result.outputDescriptor.getExtendedPublicKeys().isEmpty()) {
                setScannedKeystore(result.outputDescriptor);
            } else if(result.wallets != null) {
                for(Wallet wallet : result.wallets) {
                    if(getWalletForm().getWallet().getScriptType().equals(wallet.getScriptType()) && !wallet.getKeystores().isEmpty()) {
                        Keystore keystore = wallet.getKeystores().get(0);
                        fingerprint.setText(keystore.getKeyDerivation().getMasterFingerprint());
                        derivation.setText(keystore.getKeyDerivation().getDerivationPath());
                        xpub.setText(keystore.getExtendedPublicKey().toString());
                        if(!Keystore.DEFAULT_LABEL.equals(keystore.getLabel())) {
                            label.setText(keystore.getLabel());
                        }
                        return;
                    }
                }

                AppServices.showErrorDialog("Missing Script Type", "QR Code did not contain any information for the " + getWalletForm().getWallet().getScriptType().getDescription() + " script type.");
            } else if(result.seed != null) {
                try {
                    try {
                        result.seed.check();
                    } catch(MnemonicException e) {
                        Optional<ButtonType> optType = AppServices.showWarningDialog("Invalid checksum", "The scanned seed does not have a valid checksum, which usually indicates a scanning or transcription error. " +
                                "Other wallets will not accept it, so any funds sent to this keystore may not be recoverable from a backup of these words.\n\nUse this seed anyway?", ButtonType.NO, ButtonType.YES);
                        if(optType.isEmpty() || optType.get() != ButtonType.YES) {
                            return;
                        }
                    }

                    Keystore keystore = Keystore.fromSeed(result.seed, getWalletForm().getWallet().getPolicyType(),
                            getWalletForm().getWallet().getScriptType().getDefaultDerivation(getWalletForm().getWallet().getPolicyType()));
                    fingerprint.setText(keystore.getKeyDerivation().getMasterFingerprint());
                    derivation.setText(keystore.getKeyDerivation().getDerivationPath());
                    xpub.setText(keystore.getExtendedPublicKey().toString());
                } catch(MnemonicException e) {
                    log.error("Error parsing seed", e);
                    AppServices.showErrorDialog("Error parsing seed", e.getMessage());
                } finally {
                    result.seed.clear();
                }
            } else if(result.payload != null) {
                OutputDescriptor outputDescriptor;
                try {
                    outputDescriptor = getScannedDescriptor(result.payload, getWalletForm().getWallet().getScriptType());
                } catch(Exception e) {
                    AppServices.showErrorDialog("Invalid QR Code", "QR Code did not contain a valid " + Network.get().getXpubHeader().getDisplayName());
                    return;
                }

                setScannedKeystore(outputDescriptor);
            } else if(result.exception != null) {
                log.error("Error scanning QR", result.exception);
                AppServices.showErrorDialog("Error scanning QR", result.exception.getMessage());
            } else {
                AppServices.showErrorDialog("Invalid QR Code", "QR Code did not contain a valid " + Network.get().getXpubHeader().getDisplayName());
            }
        }
    }

    private void setScannedKeystore(OutputDescriptor outputDescriptor) {
        try {
            Keystore scannedKeystore = getScannedKeystore(outputDescriptor, getWalletForm().getWallet());
            if(scannedKeystore.getKeyDerivation() != null && scannedKeystore.getKeyDerivation().getMasterFingerprint() != null) {
                fingerprint.setText(scannedKeystore.getKeyDerivation().getMasterFingerprint());
                derivation.setText(scannedKeystore.getKeyDerivation().getDerivationPath());
            }
            xpub.setText(scannedKeystore.getExtendedPublicKey().toString());
            String scannedLabel = outputDescriptor.getExtendedPublicKeyLabel(scannedKeystore.getExtendedPublicKey());
            if(scannedLabel != null) {
                label.setText(scannedLabel);
            }
        } catch(Exception e) {
            AppServices.showErrorDialog("Invalid QR Code", e.getMessage());
        }
    }

    /**
     * The descriptor in scanned text, which may also be a key with its origin only. Such a key has no script type of its own, and is given that of the wallet.
     */
    static OutputDescriptor getScannedDescriptor(String text, ScriptType walletScriptType) {
        String descriptor = text.trim();
        if(ScriptType.fromDescriptor(descriptor) == null) {
            descriptor = walletScriptType.getDescriptor() + descriptor + walletScriptType.getCloseDescriptor();
        }

        return OutputDescriptor.getOutputDescriptor(descriptor);
    }

    static Keystore getScannedKeystore(OutputDescriptor outputDescriptor, Wallet wallet) {
        if(outputDescriptor.isMultisig()) {
            throw new IllegalArgumentException("The QR code contains a multisig wallet with " + outputDescriptor.getExtendedPublicKeys().size() + " keys. " +
                    "Scan a QR code containing a single key.");
        }

        outputDescriptor.verifyStandardChildDerivations();

        //A signer may export the key of a multisig cosigner in a singlesig descriptor
        if(wallet.getPolicyType() == PolicyType.SINGLE_HD && outputDescriptor.getScriptType() != wallet.getScriptType()) {
            throw new IllegalArgumentException("The QR code contains a key for the " + outputDescriptor.getScriptType().getDescription() + " script type, but this wallet uses " +
                    wallet.getScriptType().getDescription() + ".");
        }

        return outputDescriptor.toWallet().getKeystores().getFirst();
    }

    public void displayXpubQR(ActionEvent event) {
        QRDisplayDialog qrDisplayDialog = new QRDisplayDialog(xpub.getText());
        qrDisplayDialog.initOwner(xpub.getScene().getWindow());
        qrDisplayDialog.showAndWait();
    }

    public void switchXpubHeader(ActionEvent event) {
        if(keystore.getExtendedPublicKey() != null) {
            ExtendedKey.Header header = ExtendedKey.Header.fromScriptType(walletForm.getWallet().getScriptType(), false);
            if(!xpub.getText().startsWith(header.getName())) {
                String otherPub = keystore.getExtendedPublicKey().getExtendedKey(header);
                xpub.setText(otherPub);
                switchXpubHeader.setTooltip(new Tooltip("Show as " + Network.get().getXpubHeader().getDisplayName()));
                switchXpubHeader.setAccessibleText("Show as " + Network.get().getXpubHeader().getDisplayName());
            } else {
                String xPub = keystore.getExtendedPublicKey().getExtendedKey();
                xpub.setText(xPub);
                switchXpubHeader.setTooltip(new Tooltip("Show as " + header.getDisplayName()));
                switchXpubHeader.setAccessibleText("Show as " + header.getDisplayName());
            }
        }
    }

    private void setInputFieldsDisabled(boolean disabled) {
        setEditable(fingerprint, !disabled);
        setEditable(derivation, !disabled);
        setEditable(xpub, !disabled);
        setEditable(spScan, !disabled);
        importButton.setDisable(disabled);
    }

    @Subscribe
    public void childWalletsAdded(ChildWalletsAddedEvent event) {
        if(event.getMasterWalletId().equals(walletForm.getWalletId())) {
            setInputFieldsDisabled(keystore.getSource() != KeystoreSource.SW_WATCH);
        }
    }

    @Subscribe
    public void update(SettingsChangedEvent event) {
        if(walletForm.getWallet().equals(event.getWallet())) {
            if(event.getType().equals(SettingsChangedEvent.Type.SCRIPT_TYPE)) {
                if(keystore.getSource() == KeystoreSource.SW_WATCH && derivation.getPromptText().equals(derivation.getText())) {
                    derivation.setText(event.getWallet().getScriptType().getDefaultDerivationPath(event.getWallet().getPolicyType()));
                }
                derivation.setPromptText(event.getWallet().getScriptType().getDefaultDerivationPath(event.getWallet().getPolicyType()));
                if(derivation.getText() != null && !derivation.getText().isEmpty()) {
                    String derivationPath = derivation.getText();
                    derivation.setText(derivationPath + " ");
                    derivation.setText(derivationPath);
                }
                if(keystore.getExtendedPublicKey() != null && walletForm.getWallet().getPolicyType() != PolicyType.SINGLE_SP) {
                    setXpubContext(keystore.getExtendedPublicKey());
                }
                if(keystore.getSilentPaymentScanAddress() != null && walletForm.getWallet().getPolicyType() == PolicyType.SINGLE_SP) {
                    setSpScanContext(keystore.getSilentPaymentScanAddress());
                }
            } else if(event.getType().equals(SettingsChangedEvent.Type.KEYSTORE_LABEL)) {
                if(!keystore.getLabel().equals(label.getText())) {
                    label.setText(keystore.getLabel());
                }
            }

            if(event.getType().equals(SettingsChangedEvent.Type.KEYSTORE_LABEL) || event.getType().equals(SettingsChangedEvent.Type.KEYSTORE_FINGERPRINT) ||
                    event.getType().equals(SettingsChangedEvent.Type.KEYSTORE_DERIVATION) || event.getType().equals(SettingsChangedEvent.Type.KEYSTORE_XPUB)) {
                if(keystore.getSource() == KeystoreSource.SW_WATCH) {
                    exportButton.setVisible(keystore.isValid() && getWalletForm().getWallet().getPolicyType() == PolicyType.MULTI_HD);
                }
            }
        }
    }

    @Subscribe
    public void keystoreLabelsChanged(KeystoreLabelsChangedEvent event) {
        if(event.getWalletId().equals(walletForm.getWalletId())) {
            for(Keystore changedKeystore : event.getChangedKeystores()) {
                if((changedKeystore.getExtendedPublicKey() != null && xpub.getText().trim().equals(changedKeystore.getExtendedPublicKey().toString()) && !label.getText().equals(changedKeystore.getLabel()))
                        || (changedKeystore.getSilentPaymentScanAddress() != null && spScan.getText().trim().equals(changedKeystore.getSilentPaymentScanAddress().toKeyString()) && !label.getText().equals(changedKeystore.getLabel()))) {
                    label.textProperty().removeListener(labelChangeListener);
                    label.setText(changedKeystore.getLabel());
                    keystore.setLabel(changedKeystore.getLabel());
                    label.textProperty().addListener(labelChangeListener);
                }
            }
        }
    }

    @Subscribe
    public void walletSettingsChanged(WalletSettingsChangedEvent event) {
        if(event.getWalletId().equals(walletForm.getWalletId())) {
            exportButton.setVisible(false);
        }
    }
}
