package com.sparrowwallet.sparrow.wallet;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.*;
import com.sparrowwallet.drongo.crypto.*;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.hummingbird.UR;
import com.sparrowwallet.hummingbird.registry.*;
import com.sparrowwallet.hummingbird.registry.pathcomponent.IndexPathComponent;
import com.sparrowwallet.hummingbird.registry.pathcomponent.PathComponent;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.control.*;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.io.bbqr.BBQR;
import com.sparrowwallet.sparrow.io.bbqr.BBQRType;
import com.sparrowwallet.sparrow.net.ElectrumServer;
import com.sparrowwallet.sparrow.net.ServerType;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.collections.FXCollections;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.fxml.Initializable;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.util.StringConverter;
import org.controlsfx.control.RangeSlider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tornadofx.control.Fieldset;

import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static com.sparrowwallet.drongo.OutputDescriptor.KEY_ORIGIN_PATTERN;
import static com.sparrowwallet.drongo.OutputDescriptor.LEGACY_MULTI_PATTERN;
import static com.sparrowwallet.drongo.OutputDescriptor.XPUB_PATTERN;
import static com.sparrowwallet.sparrow.AppServices.showErrorDialog;
import static com.sparrowwallet.sparrow.AppServices.showWarningDialog;

public class SettingsController extends WalletFormController implements Initializable {
    private static final Logger log = LoggerFactory.getLogger(SettingsController.class);

    @FXML
    private ComboBox<PolicyType> policyType;

    @FXML
    private DescriptorArea descriptor;

    @FXML
    private Button scanDescriptorQR;

    @FXML
    private Button showDescriptorQR;

    @FXML
    private Button editDescriptor;

    @FXML
    private Button showDescriptor;

    @FXML
    private ComboBox<ScriptType> scriptType;

    @FXML
    private Fieldset multisigFieldset;

    @FXML
    private RangeSlider multisigControl;

    @FXML
    private CopyableLabel multisigLabel;

    @FXML
    private StackPane keystoreTabsPane;

    private TabPane keystoreTabs;

    @FXML
    private Button export;

    @FXML
    private Button addAccount;

    @FXML
    private Button apply;

    @FXML
    private Button revert;

    private final SimpleIntegerProperty totalKeystores = new SimpleIntegerProperty(0);

    private boolean initialising = true;
    private boolean reverting;
    private boolean replacing;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        EventManager.get().register(this);
    }

    @Override
    public void initializeView() {
        keystoreTabs = new TabPane();
        keystoreTabsPane.getChildren().add(keystoreTabs);

        policyType.setButtonCell(new PolicyTypeButtonCell());
        policyType.setCellFactory(_ -> new PolicyTypeListCell());
        policyType.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, policyType) -> {
            walletForm.getWallet().setPolicyType(policyType);

            scriptType.setItems(FXCollections.observableArrayList(ScriptType.getAddressableScriptTypes(policyType)));
            if(!initialising) {
                scriptType.getSelectionModel().select(policyType.getDefaultScriptType());
                clearKeystoreTabs();
            }
            initialising = false;

            multisigFieldset.setVisible(policyType.equals(PolicyType.MULTI_HD));
            if(policyType.equals(PolicyType.MULTI_HD)) {
                totalKeystores.bind(multisigControl.highValueProperty());
            } else {
                totalKeystores.set(1);
            }
        });

        scriptType.setConverter(new StringConverter<>() {
            @Override
            public String toString(ScriptType scriptType) {
                return scriptType == null ? "" : scriptType.getDescription();
            }

            @Override
            public ScriptType fromString(String string) {
                return Arrays.stream(ScriptType.values()).filter(type -> type.getDescription().equals(string)).findFirst().orElse(null);
            }
        });

        scriptType.getSelectionModel().selectedItemProperty().addListener((observable, oldValue, newValue) -> {
            if(newValue != null) {
                if(oldValue != null && !replacing && !reverting && walletForm.getWallet().getKeystores().stream().anyMatch(keystore -> keystore.getExtendedPublicKey() != null)) {
                    Optional<ButtonType> optType = showWarningDialog("Clear keystores?",
                            "You are changing the script type on a wallet with existing key information. Usually this means the keys need to be re-imported using a different derivation path.\n\n" +
                                    "Do you want to clear the current key information?", ButtonType.YES, ButtonType.NO, ButtonType.CANCEL);
                    if(optType.isPresent()) {
                        if(optType.get() == ButtonType.CANCEL) {
                            reverting = true;
                            Platform.runLater(() -> {
                                scriptType.getSelectionModel().select(oldValue);
                                reverting = false;
                            });
                            return;
                        } else if(optType.get() == ButtonType.YES) {
                            clearKeystoreTabs();
                            if(walletForm.getWallet().getPolicyType() == PolicyType.MULTI_HD) {
                                totalKeystores.bind(multisigControl.highValueProperty());
                            } else {
                                totalKeystores.set(1);
                            }
                        }
                    }
                }

                walletForm.getWallet().setScriptType(newValue);

                if(oldValue != null && !replacing && !reverting) {
                    if(multisigControl.getMax() > newValue.getMaxCosigners()) {
                        multisigControl.setMax(newValue.getMaxCosigners());
                    } else if(multisigControl.getMax() == multisigControl.getHighValue() && multisigControl.getMax() < newValue.getMaxCosigners()) {
                        multisigControl.setMax(multisigControl.getMax() + 1.0);
                    }
                }
            }

            EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.SCRIPT_TYPE));
        });

        multisigLabel.textProperty().bind(Bindings.format("%.0f / %.0f", multisigControl.lowValueProperty(), multisigControl.highValueProperty()));
        //Spoken as "2 of 3" rather than with a slash
        multisigLabel.accessibleTextProperty().bind(Bindings.format("%.0f of %.0f", multisigControl.lowValueProperty(), multisigControl.highValueProperty()));

        multisigControl.lowValueProperty().addListener((observable, oldValue, threshold) -> {
            EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.MUTLISIG_THRESHOLD));
        });
        multisigControl.highValueProperty().addListener((observable, oldValue, newValue) -> {
            ScriptType walletScriptType = walletForm.getWallet().getScriptType();
            int maxCosigners = walletScriptType == null ? PolicyType.MULTI_HD.getDefaultScriptType().getMaxCosigners() : walletScriptType.getMaxCosigners();
            if(newValue.doubleValue() == multisigControl.getMax() && newValue.doubleValue() < maxCosigners) {
                multisigControl.setMax(newValue.doubleValue() + 1.0);
            }
        });

        multisigFieldset.managedProperty().bind(multisigFieldset.visibleProperty());

        totalKeystores.addListener((observable, oldValue, numCosigners) -> {
            int keystoreCount = walletForm.getWallet().getKeystores().size();
            int keystoreNameCount = keystoreCount + 1;
            while(keystoreCount < numCosigners.intValue()) {
                keystoreCount++;
                String name = "Keystore " + keystoreNameCount;
                while(walletForm.getWallet().getKeystores().stream().map(Keystore::getLabel).collect(Collectors.toList()).contains(name)) {
                    name = "Keystore " + (++keystoreNameCount);
                }
                Keystore keystore = new Keystore(name);
                keystore.setSource(KeystoreSource.SW_WATCH);
                keystore.setWalletModel(WalletModel.SPARROW);
                walletForm.getWallet().getKeystores().add(keystore);
            }
            List<Keystore> newKeystoreList = new ArrayList<>(walletForm.getWallet().getKeystores().subList(0, numCosigners.intValue()));
            walletForm.getWallet().getKeystores().clear();
            walletForm.getWallet().getKeystores().addAll(newKeystoreList);

            for(int i = 0; i < walletForm.getWallet().getKeystores().size(); i++) {
                Keystore keystore = walletForm.getWallet().getKeystores().get(i);
                if(keystoreTabs.getTabs().size() == i) {
                    Tab tab = getKeystoreTab(walletForm.getWallet(), keystore);
                    keystoreTabs.getTabs().add(tab);
                }
            }
            while(keystoreTabs.getTabs().size() > walletForm.getWallet().getKeystores().size()) {
                keystoreTabs.getTabs().remove(keystoreTabs.getTabs().size() - 1);
            }

            if(walletForm.getWallet().getPolicyType().equals(PolicyType.MULTI_HD)) {
                EventManager.get().post(new SettingsChangedEvent(walletForm.getWallet(), SettingsChangedEvent.Type.MULTISIG_TOTAL));
            }
        });

        initializeDescriptorField(descriptor);
        scanDescriptorQR.managedProperty().bind(scanDescriptorQR.visibleProperty());
        scanDescriptorQR.prefHeightProperty().bind(descriptor.prefHeightProperty());
        showDescriptorQR.managedProperty().bind(showDescriptorQR.visibleProperty());
        showDescriptorQR.prefHeightProperty().bind(descriptor.prefHeightProperty());
        showDescriptorQR.visibleProperty().bind(scanDescriptorQR.visibleProperty().not());
        editDescriptor.managedProperty().bind(editDescriptor.visibleProperty());
        showDescriptor.managedProperty().bind(showDescriptor.visibleProperty());
        showDescriptor.visibleProperty().bind(editDescriptor.visibleProperty().not());
        editDescriptor.prefHeightProperty().bind(scanDescriptorQR.prefHeightProperty());
        showDescriptor.prefHeightProperty().bind(scanDescriptorQR.prefHeightProperty());

        revert.setOnAction(event -> {
            keystoreTabs.getTabs().removeAll(keystoreTabs.getTabs());
            totalKeystores.unbind();
            totalKeystores.setValue(0);
            walletForm.revert();
            initialising = true;
            reverting = true;
            setFieldsFromWallet(walletForm.getWallet());
            reverting = false;
            initialising = false;
        });

        apply.setOnAction(event -> {
            revert.setDisable(true);
            apply.setDisable(true);
            boolean addressChange = ((SettingsWalletForm)walletForm).isAddressChange();
            if(walletForm.getWallet().getPolicyType() == PolicyType.SINGLE_SP && walletForm.getWallet().getBirthDate() == null && walletForm.getStorage().getEncryptionPubKey() == null) {
                walletForm.getWallet().setBirthDate(new Date());
            }
            saveWallet(walletForm.getStorage().getEncryptionPubKey(), null, false, false);

            Wallet wallet = walletForm.getWallet();
            if(wallet.getPolicyType() == PolicyType.MULTI_HD && wallet.getDefaultPolicy().getNumSignaturesRequired() < wallet.getKeystores().size() && addressChange) {
                String outputDescriptor = OutputDescriptor.getOutputDescriptor(wallet, KeyPurpose.DEFAULT_PURPOSES, null).toString(true);
                RegistryItem registryItem = getUROutputDescriptor(wallet);
                MultisigBackupDialog dialog = new MultisigBackupDialog(wallet, outputDescriptor, registryItem.toUR());
                dialog.initOwner(apply.getScene().getWindow());
                dialog.showAndWait();
            }
        });

        setFieldsFromWallet(walletForm.getWallet());
        setInputFieldsDisabled(!walletForm.getWallet().isMasterWallet() || !walletForm.getWallet().getChildWallets().isEmpty());
    }

    private void clearKeystoreTabs() {
        totalKeystores.unbind();
        totalKeystores.set(0);
    }

    private void setFieldsFromWallet(Wallet wallet) {
        if(wallet.getPolicyType() == null) {
            wallet.setPolicyType(PolicyType.SINGLE_HD);
            wallet.setScriptType(ScriptType.P2WPKH);
            Keystore keystore = new Keystore("Keystore 1");
            keystore.setSource(KeystoreSource.SW_WATCH);
            keystore.setWalletModel(WalletModel.SPARROW);
            wallet.getKeystores().add(keystore);
            wallet.setDefaultPolicy(Policy.getPolicy(wallet.getPolicyType(), wallet.getScriptType(), wallet.getKeystores(), 1));
        }

        if(wallet.getPolicyType().equals(PolicyType.SINGLE_HD) || wallet.getPolicyType().equals(PolicyType.SINGLE_SP)) {
            totalKeystores.setValue(1);
        } else if(wallet.getPolicyType().equals(PolicyType.MULTI_HD)) {
            int maxCosigners = wallet.getScriptType() == null ? PolicyType.MULTI_HD.getDefaultScriptType().getMaxCosigners() : wallet.getScriptType().getMaxCosigners();
            multisigControl.setMax(Math.max(Math.min(maxCosigners, multisigControl.getMax()), wallet.getKeystores().size()));
            multisigControl.highValueProperty().set(wallet.getKeystores().size());
            multisigControl.lowValueProperty().set(wallet.getDefaultPolicy().getNumSignaturesRequired());
            totalKeystores.bind(multisigControl.highValueProperty());
        }

        if(wallet.getPolicyType() != null) {
            policyType.getSelectionModel().select(walletForm.getWallet().getPolicyType());
        }

        if(wallet.getScriptType() != null) {
            scriptType.getSelectionModel().select(walletForm.getWallet().getScriptType());
        }

        scanDescriptorQR.setVisible(!walletForm.getWallet().isValid());
        export.setDisable(!walletForm.getWallet().isValid());
        addAccount.setDisable(!walletForm.getWallet().isValid() || walletForm.getWallet().getScriptType() == ScriptType.P2SH);
        revert.setDisable(true);
        apply.setDisable(true);
    }

    private Tab getKeystoreTab(Wallet wallet, Keystore keystore) {
        Tab tab = new Tab(keystore.getLabel());
        tab.setClosable(false);

        try {
            FXMLLoader keystoreLoader = new FXMLLoader(AppServices.class.getResource("wallet/keystore.fxml"));
            tab.setContent(keystoreLoader.load());
            KeystoreController controller = keystoreLoader.getController();
            controller.setKeystore(getWalletForm(), keystore);
            tab.textProperty().bind(controller.getLabel().textProperty());
            tab.setUserData(keystore);

            controller.getValidationSupport().validationResultProperty().addListener((o, oldValue, result) -> {
                if(result.getErrors().isEmpty()) {
                    tab.getStyleClass().remove("tab-error");
                    tab.setTooltip(null);
                } else {
                    if(!tab.getStyleClass().contains("tab-error")) {
                        tab.getStyleClass().add("tab-error");
                    }
                    tab.setTooltip(new Tooltip(result.getErrors().iterator().next().getText()));
                }
            });

            return tab;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    public void scanDescriptorQR(ActionEvent event) {
        QRScanDialog qrScanDialog = new QRScanDialog();
        qrScanDialog.initOwner(scanDescriptorQR.getScene().getWindow());
        Optional<QRScanDialog.Result> optionalResult = qrScanDialog.showAndWait();
        if(optionalResult.isPresent()) {
            QRScanDialog.Result result = optionalResult.get();
            if(result.outputDescriptor != null) {
                replaceWalletFromDescriptor(result.outputDescriptor, false);
            } else if(result.wallets != null) {
                for(Wallet wallet : result.wallets) {
                    if(scriptType.getValue().equals(wallet.getScriptType()) && !wallet.getKeystores().isEmpty()) {
                        OutputDescriptor outputDescriptor = OutputDescriptor.getOutputDescriptor(wallet);
                        rederiveAndReplaceWallet(outputDescriptor.toWallet(), false);
                        break;
                    }
                }
            } else if(result.payload != null && !result.payload.isEmpty()) {
                setDescriptorText(result.payload, false);
            } else if(result.exception != null) {
                log.error("Error scanning QR", result.exception);
                AppServices.showErrorDialog("Error scanning QR", result.exception.getMessage());
            }
        }
    }

    public void showDescriptorQR(ActionEvent event) {
        if(!walletForm.getWallet().isValid()) {
            AppServices.showErrorDialog("Wallet Invalid", "Cannot show a descriptor for an invalid wallet.");
            return;
        }

        OutputDescriptor outputDescriptor = OutputDescriptor.getOutputDescriptor(walletForm.getWallet(), KeyPurpose.DEFAULT_PURPOSES, null);
        RegistryItem registryItem = getUROutputDescriptor(walletForm.getWallet());
        if(registryItem == null) {
            AppServices.showErrorDialog("Unsupported Wallet Policy", "Cannot show a descriptor for this wallet.");
            return;
        }

        boolean addBbqrOption = walletForm.getWallet().getKeystores().stream().anyMatch(keystore -> keystore.getWalletModel().showBbqr());
        QREncoding encoding = walletForm.getWallet().getKeystores().stream().allMatch(keystore -> keystore.getWalletModel().selectBbqr()) ? QREncoding.BBQR : QREncoding.UR;

        UR cryptoOutputUR = registryItem.toUR();
        BBQR bbqr = addBbqrOption ? new BBQR(BBQRType.UNICODE, outputDescriptor.toString(true).getBytes(StandardCharsets.UTF_8)) : null;
        QRDisplayDialog qrDisplayDialog = new DescriptorQRDisplayDialog(walletForm.getWallet().getFullDisplayName(), outputDescriptor.toString(true), cryptoOutputUR, bbqr, encoding);
        qrDisplayDialog.initOwner(showDescriptorQR.getScene().getWindow());
        qrDisplayDialog.showAndWait();
    }

    public static RegistryItem getUROutputDescriptor(Wallet wallet) {
        List<ScriptExpression> scriptExpressions = getScriptExpressions(wallet.getScriptType());

        RegistryItem registryItem = null;
        if(wallet.getPolicyType() == PolicyType.SINGLE_HD) {
            Keystore keystore = wallet.getKeystores().getFirst();
            KeyDerivation keyDerivation = keystore.getKeyDerivation();
            registryItem = new CryptoOutput(scriptExpressions, getCryptoHDKey(keyDerivation.getMasterFingerprint(), keyDerivation.getDerivation(), keystore.getExtendedPublicKey(), keystore.getLabel()));
        } else if(wallet.getPolicyType() == PolicyType.MULTI_HD) {
            WalletNode firstReceive = new WalletNode(wallet, KeyPurpose.RECEIVE, 0);
            Utils.LexicographicByteArrayComparator lexicographicByteArrayComparator = new Utils.LexicographicByteArrayComparator();
            List<CryptoHDKey> cryptoHDKeys = wallet.getKeystores().stream().sorted((keystore1, keystore2) -> {
                return lexicographicByteArrayComparator.compare(keystore1.getPubKey(firstReceive).getPubKey(), keystore2.getPubKey(firstReceive).getPubKey());
            }).map(keystore -> {
                KeyDerivation keyDerivation = keystore.getKeyDerivation();
                return getCryptoHDKey(keyDerivation.getMasterFingerprint(), keyDerivation.getDerivation(), keystore.getExtendedPublicKey(), keystore.getLabel());
            }).collect(Collectors.toList());
            MultiKey multiKey = new MultiKey(wallet.getDefaultPolicy().getNumSignaturesRequired(), null, cryptoHDKeys);
            List<ScriptExpression> multiScriptExpressions = new ArrayList<>(scriptExpressions);
            multiScriptExpressions.add(ScriptExpression.SORTED_MULTISIG);
            registryItem = new CryptoOutput(multiScriptExpressions, multiKey);
        } else if(wallet.getPolicyType() == PolicyType.SINGLE_SP) {
            Keystore keystore = wallet.getKeystores().getFirst();
            KeyDerivation keyDerivation = keystore.getKeyDerivation();
            SilentPaymentScanAddress spScanAddress = keystore.getSilentPaymentScanAddress();
            URHDKey scanKey = getURHDKey(keyDerivation.getMasterFingerprint(), KeyDerivation.getBip352ScanDerivation(keyDerivation.getDerivation()), spScanAddress.getScanKey(), keystore.getLabel());
            URHDKey spendKey = getURHDKey(keyDerivation.getMasterFingerprint(), KeyDerivation.getBip352SpendDerivation(keyDerivation.getDerivation()), spScanAddress.getSpendKey(), keystore.getLabel());
            String annotations = wallet.getBirthHeight() != null ? "?" + OutputDescriptor.ANNOTATION_BLOCK_HEIGHT + "=" + wallet.getBirthHeight() : "";
            registryItem = new UROutputDescriptor("sp(@0,@1)" + annotations, List.of(scanKey, spendKey), wallet.getFullDisplayName(), null);
        }

        return registryItem;
    }

    private static List<ScriptExpression> getScriptExpressions(ScriptType scriptType) {
        if(scriptType == ScriptType.P2PK) {
            return List.of(ScriptExpression.PUBLIC_KEY);
        } else if(scriptType == ScriptType.P2PKH) {
            return List.of(ScriptExpression.PUBLIC_KEY_HASH);
        } else if(scriptType == ScriptType.P2SH_P2WPKH) {
            return List.of(ScriptExpression.SCRIPT_HASH, ScriptExpression.WITNESS_PUBLIC_KEY_HASH);
        } else if(scriptType == ScriptType.P2WPKH) {
            return List.of(ScriptExpression.WITNESS_PUBLIC_KEY_HASH);
        } else if(scriptType == ScriptType.P2SH) {
            return List.of(ScriptExpression.SCRIPT_HASH);
        } else if(scriptType == ScriptType.P2SH_P2WSH) {
            return List.of(ScriptExpression.SCRIPT_HASH, ScriptExpression.WITNESS_SCRIPT_HASH);
        } else if(scriptType == ScriptType.P2WSH) {
            return List.of(ScriptExpression.WITNESS_SCRIPT_HASH);
        } else if(scriptType == ScriptType.P2TR) {
            return List.of(ScriptExpression.TAPROOT);
        }

        throw new IllegalArgumentException("Unknown script type of " + scriptType);
    }

    private static CryptoHDKey getCryptoHDKey(String masterFingerprint, List<ChildNumber> derivation, ExtendedKey extendedKey, String label) {
        CryptoCoinInfo cryptoCoinInfo = new CryptoCoinInfo(CryptoCoinInfo.Type.BITCOIN.ordinal(), Network.get() == Network.MAINNET ? CryptoCoinInfo.Network.MAINNET.ordinal() : CryptoCoinInfo.Network.TESTNET.ordinal());
        List<PathComponent> pathComponents = derivation.stream().map(cNum -> new IndexPathComponent(cNum.num(), cNum.isHardened())).collect(Collectors.toList());
        CryptoKeypath cryptoKeypath = new CryptoKeypath(pathComponents, Utils.hexToBytes(masterFingerprint), pathComponents.size());
        return new CryptoHDKey(false, extendedKey.getKey().getPubKey(), extendedKey.getKey().getChainCode(), cryptoCoinInfo, cryptoKeypath, null, extendedKey.getParentFingerprint(), label, null);
    }

    private static URHDKey getURHDKey(String masterFingerprint, List<ChildNumber> derivation, ECKey key, String label) {
        URCoinInfo cryptoCoinInfo = new URCoinInfo(URCoinInfo.Type.BITCOIN.ordinal(), Network.get() == Network.MAINNET ? URCoinInfo.Network.MAINNET.ordinal() : URCoinInfo.Network.TESTNET.ordinal());
        List<PathComponent> pathComponents = derivation.stream().map(cNum -> new IndexPathComponent(cNum.num(), cNum.isHardened())).collect(Collectors.toList());
        URKeypath cryptoKeypath = new URKeypath(pathComponents, Utils.hexToBytes(masterFingerprint), pathComponents.size());
        return new URHDKey(key.hasPrivKey(), key.hasPrivKey() ? key.getPrivKeyBytes() : key.getPubKey(), null, cryptoCoinInfo, cryptoKeypath, null, null, label, null);
    }

    public void editDescriptor(ActionEvent event) {
        OutputDescriptor outputDescriptor = OutputDescriptor.getOutputDescriptor(walletForm.getWallet(), KeyPurpose.DEFAULT_PURPOSES, null);
        String outputDescriptorString = outputDescriptor.toString(walletForm.getWallet().isValid());

        TextAreaDialog dialog = new TextAreaDialog(outputDescriptorString);
        dialog.initOwner(editDescriptor.getScene().getWindow());
        dialog.setTitle("Edit wallet output descriptor");
        dialog.getDialogPane().setHeaderText("The wallet configuration is specified in the output descriptor.\nChanges to the output descriptor will modify the wallet configuration." +
                (walletForm.getWallet().getPolicyType() == PolicyType.MULTI_HD ? "\nKey expressions are shown in canonical order." : ""));
        Optional<String> text = dialog.showAndWait();
        if(text.isPresent() && !text.get().isEmpty() && !text.get().equals(outputDescriptorString)) {
            if(LEGACY_MULTI_PATTERN.matcher(text.get()).find()) {
                AppServices.showWarningDialog("Legacy multisig wallet detected", "Sparrow supports BIP67 compatible multisig wallets only.\n\nThe public keys will be lexicographically sorted, and the output descriptor represented with sortedmulti.");
            }

            Matcher matcher = XPUB_PATTERN.matcher(text.get());
            while(matcher.find()) {
                String keyDerivationPath = null;
                if(matcher.group(1) != null) {
                    Matcher keyOriginMatcher = KEY_ORIGIN_PATTERN.matcher(matcher.group(1));
                    if(keyOriginMatcher.matches()) {
                        keyDerivationPath = keyOriginMatcher.group(2);
                    }
                }
                String extKey = matcher.group(2);

                if(keyDerivationPath != null && ExtendedKey.Header.getHeaders(Network.get()).stream().anyMatch(header -> header.isPrivateKey() && extKey.startsWith(header.name()))) {
                    AppServices.showWarningDialog("Private extended key detected", "Sparrow will convert the provided private key to a public key for use in a watch only wallet.\n\nTo import a private key, use the Master Private Key option when creating a Software Wallet.");
                }
            }

            setDescriptorText(text.get().replace("\n", ""), true);
        }
    }

    private void setDescriptorText(String text, boolean edited) {
        try {
            replaceWalletFromDescriptor(OutputDescriptor.getOutputDescriptor(text.trim().replace("\\", "")), edited);
        } catch(Exception e) {
            AppServices.showErrorDialog("Invalid output descriptor", e.getMessage());
        }
    }

    private void replaceWalletFromDescriptor(OutputDescriptor outputDescriptor, boolean edited) {
        if(!outputDescriptor.hasStandardChildDerivations()) {
            AppServices.showWarningDialog("Non standard child derivation detected",
                    "Sparrow does not support non-BIP32 wallets without standard receive and change chains.\n\nThe provided descriptor will be amended if necessary.");
        }

        rederiveAndReplaceWallet(outputDescriptor.toWallet(), edited);
    }

    //The user's own keystores are kept wherever their key is provided, whatever its origin. Only an edit made here can change the path of a seed, or the origin of a device
    private void rederiveAndReplaceWallet(Wallet editedWallet, boolean edited) {
        if(!walletForm.getWallet().isMasterWallet() && (editedWallet.getPolicyType() != walletForm.getMasterWallet().getPolicyType() || editedWallet.getScriptType() != walletForm.getMasterWallet().getScriptType())) {
            AppServices.showErrorDialog("Policy or Script Type Mismatch", "The provided output descriptor does not match the policy or script type of this wallet.");
            return;
        }

        if(editedWallet.getScriptType() != null && editedWallet.getKeystores().size() > editedWallet.getScriptType().getMaxCosigners()) {
            AppServices.showErrorDialog("Too Many Cosigners", "The provided output descriptor has " + editedWallet.getKeystores().size() + " cosigners, but " +
                    editedWallet.getScriptType().getName() + " supports a maximum of " + editedWallet.getScriptType().getMaxCosigners() + ".");
            return;
        }

        if(AppServices.disallowAnyInvalidDerivationPaths(editedWallet)) {
            return;
        }

        //The password may have been changed in the settings of another account
        ((SettingsWalletForm)walletForm).updateKeystoreEncryption();

        boolean rederive = false;
        Map<Integer, Keystore> providedKeystores = new LinkedHashMap<>();
        Set<Integer> ownIndexes = new HashSet<>();
        List<Keystore> absentKeystores = walletForm.getWallet().getKeystores().stream().filter(k -> k.getExtendedPublicKey() != null).collect(Collectors.toList());
        for(int i = 0; i < editedWallet.getKeystores().size(); i++) {
            Keystore keystore = editedWallet.getKeystores().get(i);
            absentKeystores.removeIf(k -> isSameKey(keystore, k));
            Optional<Keystore> optExisting = getExistingKeystore(keystore);
            if(optExisting.isPresent() && !keystore.hasMasterPrivateKey()) {
                Keystore existing = optExisting.get();
                Keystore providedKeystore = keystore.copy();
                boolean sameKey = isSameKey(providedKeystore, existing);
                boolean samePath = hasSameOrigin(providedKeystore, existing);
                boolean editedPath = edited && existing.hasMasterPrivateKey() && !samePath && hasSameFingerprint(providedKeystore, existing);
                //Another keystore may have been given the label of this one, and a wallet with duplicate labels is not valid
                if(editedWallet.getKeystores().stream().noneMatch(k -> k != keystore && Objects.equals(k.getLabel(), existing.getLabel()))) {
                    keystore.setLabel(existing.getLabel());
                }
                keystore.setSource(existing.getSource());
                keystore.setWalletModel(existing.getWalletModel());
                if(sameKey && !editedPath) {
                    boolean editedOrigin = edited && !existing.hasMasterPrivateKey() && keystore.getKeyDerivation() != null
                            && keystore.getKeyDerivation().getMasterFingerprint() != null;
                    if(!editedOrigin) {
                        keystore.setKeyDerivation(existing.getKeyDerivation());
                    }
                    keystore.setExtendedPublicKey(existing.getExtendedPublicKey());
                    keystore.setSilentPaymentScanAddress(existing.getSilentPaymentScanAddress());
                } else if(samePath) {
                    showKeyMismatch(providedKeystore);
                    return;
                } else {
                    rederive = true;
                    if(!sameKey) {
                        providedKeystores.put(i, providedKeystore);
                        keystore.setExtendedPublicKey(null);
                        keystore.setSilentPaymentScanAddress(null);
                    }
                }
                if(existing.hasSeed()) {
                    keystore.setSeed(existing.getSeed());
                } else if(existing.hasMasterPrivateExtendedKey()) {
                    keystore.setMasterPrivateExtendedKey(existing.getMasterPrivateExtendedKey());
                }
                ownIndexes.add(i);
                absentKeystores.removeIf(k -> k == existing);
            }
        }

        if(rederive && editedWallet.isEncrypted()) {
            rederiveAndReplaceEncryptedWallet(editedWallet, providedKeystores, ownIndexes, absentKeystores);
        } else {
            try {
                if(rederive) {
                    walletForm.getStorage().restorePublicKeysFromSeed(editedWallet, null);
                }
                checkAndReplaceWallet(editedWallet, providedKeystores, ownIndexes, absentKeystores);
            } catch(MnemonicException e) {
                log.error("Error restoring public keys from seed", e);
            }
        }
    }

    //The user's own keystore configured here with the key of the provided keystore, or else the seed keystore with its master fingerprint, which can derive any path
    private Optional<Keystore> getExistingKeystore(Keystore keystore) {
        List<Keystore> ownKeystores = walletForm.getWallet().getKeystores().stream().filter(k -> k.getSource() != KeystoreSource.SW_WATCH && k.getKeyDerivation() != null).toList();
        List<Keystore> seedKeystores = ownKeystores.stream().filter(k -> k.hasMasterPrivateKey() && hasSameFingerprint(keystore, k)).toList();

        return ownKeystores.stream().filter(k -> isSameKey(keystore, k)).findFirst()
                .or(() -> seedKeystores.stream().filter(k -> hasSameOrigin(keystore, k)).findFirst())
                .or(() -> seedKeystores.stream().findFirst());
    }

    private static boolean hasSameFingerprint(Keystore provided, Keystore existing) {
        return provided.getKeyDerivation() != null && provided.getKeyDerivation().getMasterFingerprint() != null
                && provided.getKeyDerivation().getMasterFingerprint().equals(existing.getKeyDerivation().getMasterFingerprint());
    }

    private static boolean hasSameOrigin(Keystore provided, Keystore existing) {
        return hasSameFingerprint(provided, existing) && provided.getKeyDerivation().getDerivation().equals(existing.getKeyDerivation().getDerivation());
    }

    private static boolean isSameKey(Keystore provided, Keystore existing) {
        if(provided.getExtendedPublicKey() != null) {
            return provided.getExtendedPublicKey().hasSameKey(existing.getExtendedPublicKey());
        }

        return provided.getSilentPaymentScanAddress() != null && provided.getSilentPaymentScanAddress().equals(existing.getSilentPaymentScanAddress());
    }

    private void showKeyMismatch(Keystore provided) {
        showErrorDialog("Key Mismatch", "The key provided for " + getKeyOrigin(provided) + " is not the key of the keystore configured here with that master fingerprint.\n\n" +
                "The wallet has not been changed. Check the key against the one exported from this wallet.");
    }

    private static String getKeyOrigin(Keystore keystore) {
        KeyDerivation keyDerivation = keystore.getKeyDerivation();
        return "[" + keyDerivation.getMasterFingerprint() + KeyDerivation.writePath(keyDerivation.getDerivation()).substring(1) + "]";
    }

    private void checkAndReplaceWallet(Wallet editedWallet, Map<Integer, Keystore> providedKeystores, Set<Integer> ownIndexes, List<Keystore> absentKeystores) {
        for(Map.Entry<Integer, Keystore> entry : providedKeystores.entrySet()) {
            if(!isSameKey(entry.getValue(), editedWallet.getKeystores().get(entry.getKey()))) {
                showKeyMismatch(entry.getValue());
                return;
            }
        }

        Wallet existingWallet = walletForm.getWallet();
        boolean incomplete = existingWallet.getPolicyType() == PolicyType.MULTI_HD && !existingWallet.isValid();
        if(incomplete && !absentKeystores.isEmpty()) {
            boolean confirmed = editedWallet.getPolicyType() == PolicyType.MULTI_HD ? confirmImportedPolicy(editedWallet, ownIndexes, absentKeystores) :
                    confirmSingleSignature(absentKeystores);
            if(!confirmed) {
                return;
            }
        }

        replaceWallet(editedWallet);
    }

    private void rederiveAndReplaceEncryptedWallet(Wallet editedWallet, Map<Integer, Keystore> providedKeystores, Set<Integer> ownIndexes, List<Keystore> absentKeystores) {
        WalletPasswordDialog dlg = new WalletPasswordDialog(walletForm.getWallet().getMasterName(), WalletPasswordDialog.PasswordRequirement.LOAD);
        dlg.initOwner(apply.getScene().getWindow());
        Optional<SecureString> password = dlg.showAndWait();
        if(password.isPresent()) {
            Storage storage = walletForm.getStorage();
            Storage.KeyDerivationService keyDerivationService = new Storage.KeyDerivationService(storage, password.get(), true);
            keyDerivationService.setOnSucceeded(workerStateEvent -> {
                EventManager.get().post(new StorageEvent(getWalletForm().getWalletId(), TimedEvent.Action.END, "Done"));
                ECKey encryptionFullKey = keyDerivationService.getValue();
                Key key = new Key(encryptionFullKey.getPrivKeyBytes(), storage.getKeyDeriver().getSalt(), EncryptionType.Deriver.ARGON2);
                try {
                    storage.restorePublicKeysFromSeed(editedWallet, key);
                    checkAndReplaceWallet(editedWallet, providedKeystores, ownIndexes, absentKeystores);
                } catch(Exception e) {
                    log.error("Error restoring public keys from seed", e);
                } finally {
                    key.clear();
                    password.get().clear();
                }
            });
            keyDerivationService.setOnFailed(workerStateEvent -> {
                EventManager.get().post(new StorageEvent(getWalletForm().getWalletId(), TimedEvent.Action.END, "Failed"));
                if(keyDerivationService.getException() instanceof InvalidPasswordException) {
                    Optional<ButtonType> optResponse = showErrorDialog("Invalid Password", "The wallet password was invalid. Try again?", ButtonType.CANCEL, ButtonType.OK);
                    if(optResponse.isPresent() && optResponse.get().equals(ButtonType.OK)) {
                        Platform.runLater(() -> rederiveAndReplaceEncryptedWallet(editedWallet, providedKeystores, ownIndexes, absentKeystores));
                    }
                } else {
                    log.error("Error deriving wallet key", keyDerivationService.getException());
                }
            });
            EventManager.get().post(new StorageEvent(getWalletForm().getWalletId(), TimedEvent.Action.START, "Decrypting wallet..."));
            keyDerivationService.start();
        }
    }

    private void replaceWallet(Wallet editedWallet) {
        editedWallet.setName(getWalletForm().getWallet().getName());
        editedWallet.setBirthDate(getWalletForm().getWallet().getBirthDate());
        editedWallet.setBirthHeight(getWalletForm().getWallet().getBirthHeight());
        editedWallet.setGapLimit(getWalletForm().getWallet().getGapLimit());
        editedWallet.setWatchLast(getWalletForm().getWallet().getWatchLast());
        editedWallet.setMasterWallet(getWalletForm().getWallet().getMasterWallet());
        keystoreTabs.getTabs().removeAll(keystoreTabs.getTabs());
        totalKeystores.unbind();
        totalKeystores.setValue(0);
        walletForm.setWallet(editedWallet);
        initialising = true;
        replacing = true;
        setFieldsFromWallet(editedWallet);
        replacing = false;
        initialising = false;

        EventManager.get().post(new SettingsChangedEvent(editedWallet, SettingsChangedEvent.Type.POLICY));
    }

    public void showDescriptor(ActionEvent event) {
        OutputDescriptor outputDescriptor = OutputDescriptor.getOutputDescriptor(walletForm.getWallet(), KeyPurpose.DEFAULT_PURPOSES, null);
        String outputDescriptorString = outputDescriptor.toString(walletForm.getWallet().isValid());

        TextAreaDialog dialog = new TextAreaDialog(outputDescriptorString, false);
        dialog.initOwner(showDescriptor.getScene().getWindow());
        dialog.setTitle("Show wallet output descriptor");
        dialog.getDialogPane().setHeaderText("The wallet configuration is specified in the output descriptor.\nThis wallet is no longer editable - create a new wallet to change the descriptor." +
                (walletForm.getWallet().getPolicyType() == PolicyType.MULTI_HD ? "\nKey expressions are shown in canonical order." : ""));
        dialog.showAndWait();
    }

    public void showAdvanced(ActionEvent event) {
        AdvancedDialog advancedDialog = new AdvancedDialog(walletForm);
        advancedDialog.initOwner(apply.getScene().getWindow());
        Optional<Boolean> optApply = advancedDialog.showAndWait();
        if(optApply.isPresent() && optApply.get() && walletForm.getWallet().isValid()) {
            revert.setDisable(true);
            apply.setDisable(true);
            saveWallet(walletForm.getStorage().getEncryptionPubKey(), null, true, false);
        }
    }

    public void exportWallet(ActionEvent event) {
        if(walletForm.getWalletFile() == null) {
            throw new IllegalStateException("Cannot export unsaved wallet");
        }

        if(walletForm instanceof SettingsWalletForm settingsWalletForm) {
            WalletExportDialog dlg = new WalletExportDialog(settingsWalletForm.getAppWalletForm(), List.of(settingsWalletForm.getAppWalletForm()));
            dlg.initOwner(export.getScene().getWindow());
            dlg.showAndWait();
        } else {
            AppServices.showErrorDialog("Cannot export wallet", "Wallet cannot be exported, please save it first.");
        }
    }

    public void addAccount(ActionEvent event) {
        Wallet openWallet = AppServices.get().getOpenWallets().entrySet().stream().filter(entry -> walletForm.getWalletFile().equals(entry.getValue().getWalletFile())).map(Map.Entry::getKey).findFirst().orElseThrow();
        Wallet masterWallet = openWallet.isMasterWallet() ? openWallet : openWallet.getMasterWallet();

        AddAccountDialog addAccountDialog = new AddAccountDialog(masterWallet);
        addAccountDialog.initOwner(addAccount.getScene().getWindow());
        Optional<List<StandardAccount>> optAccounts = addAccountDialog.showAndWait();
        if(optAccounts.isPresent()) {
            List<StandardAccount> standardAccounts = optAccounts.get();
            if(addAccountDialog.isDiscoverAccounts() && !AppServices.isConnected()) {
                return;
            }

            addAccounts(masterWallet, standardAccounts, addAccountDialog.isDiscoverAccounts());
        }
    }

    private void addAccounts(Wallet masterWallet, List<StandardAccount> standardAccounts, boolean discoverAccounts) {
        if(masterWallet.getKeystores().stream().anyMatch(ks -> ks.getSource() == KeystoreSource.SW_SEED)) {
            if(masterWallet.isEncrypted()) {
                String walletId = walletForm.getWalletId();
                WalletPasswordDialog dlg = new WalletPasswordDialog(masterWallet.getName(), WalletPasswordDialog.PasswordRequirement.LOAD);
                dlg.initOwner(addAccount.getScene().getWindow());
                Optional<SecureString> password = dlg.showAndWait();
                if(password.isPresent()) {
                    Storage.KeyDerivationService keyDerivationService = new Storage.KeyDerivationService(walletForm.getStorage(), password.get(), true);
                    keyDerivationService.setOnSucceeded(workerStateEvent -> {
                        EventManager.get().post(new StorageEvent(walletId, TimedEvent.Action.END, "Done"));
                        ECKey encryptionFullKey = keyDerivationService.getValue();
                        Key key = new Key(encryptionFullKey.getPrivKeyBytes(), walletForm.getStorage().getKeyDeriver().getSalt(), EncryptionType.Deriver.ARGON2);
                        if(masterWallet.getKeystores().stream().anyMatch(ks -> ks.getSource() != KeystoreSource.SW_SEED)) {
                            masterWallet.decrypt(key);
                            try {
                                for(StandardAccount standardAccount : standardAccounts) {
                                    Wallet childWallet = masterWallet.addChildWallet(standardAccount);
                                    childWallet.encrypt(key);
                                    EventManager.get().post(new ChildWalletsAddedEvent(getWalletForm().getStorage(), masterWallet, childWallet));
                                }
                            } finally {
                                masterWallet.encrypt(key);
                                key.clear();
                            }
                        } else if(discoverAccounts) {
                            //Discovery can take a while, during which the open wallet stays encrypted
                            Wallet discoveryWallet = masterWallet.copy();
                            discoveryWallet.decrypt(key);
                            ElectrumServer.AccountDiscoveryService accountDiscoveryService = new ElectrumServer.AccountDiscoveryService(discoveryWallet, standardAccounts);
                            accountDiscoveryService.setOnSucceeded(event -> {
                                if(!((SettingsWalletForm)walletForm).decryptMasterWallet(masterWallet, ECKey.fromPublicOnly(encryptionFullKey), key)) {
                                    key.clear();
                                    AppServices.showErrorDialog("Password Changed", "The wallet password was changed while discovering accounts, so none were added. Try again.");
                                    return;
                                }

                                addAndEncryptAccounts(masterWallet, accountDiscoveryService.getValue(), key);
                                if(accountDiscoveryService.getValue().isEmpty()) {
                                    AppServices.showAlertDialog("No Accounts Found", "No new accounts with existing transactions were found. " +
                                                    (Config.get().getServerType() == ServerType.BITCOIN_CORE ? "Note the configured server type is Bitcoin Core, which does not support account discovery." : "Note only the next 10 accounts are scanned."),
                                            Alert.AlertType.INFORMATION, ButtonType.OK);
                                }
                            });
                            accountDiscoveryService.setOnFailed(event -> {
                                log.error("Failed to discover accounts", event.getSource().getException());
                                key.clear();
                                AppServices.showErrorDialog("Failed to discover accounts", event.getSource().getException().getMessage());
                            });
                            accountDiscoveryService.start();
                        } else {
                            masterWallet.decrypt(key);
                            addAndEncryptAccounts(masterWallet, standardAccounts, key);
                        }
                    });
                    keyDerivationService.setOnFailed(workerStateEvent -> {
                        EventManager.get().post(new StorageEvent(walletId, TimedEvent.Action.END, "Failed"));
                        if(keyDerivationService.getException() instanceof InvalidPasswordException) {
                            Optional<ButtonType> optResponse = showErrorDialog("Invalid Password", "The wallet password was invalid. Try again?", ButtonType.CANCEL, ButtonType.OK);
                            if(optResponse.isPresent() && optResponse.get().equals(ButtonType.OK)) {
                                Platform.runLater(() -> addAccount(null));
                            }
                        } else {
                            log.error("Error deriving wallet key", keyDerivationService.getException());
                        }
                    });
                    EventManager.get().post(new StorageEvent(walletId, TimedEvent.Action.START, "Decrypting wallet..."));
                    keyDerivationService.start();
                }
            } else {
                if(masterWallet.getKeystores().stream().anyMatch(ks -> ks.getSource() != KeystoreSource.SW_SEED)) {
                    for(StandardAccount standardAccount : standardAccounts) {
                        Wallet childWallet = masterWallet.addChildWallet(standardAccount);
                        EventManager.get().post(new ChildWalletsAddedEvent(getWalletForm().getStorage(), masterWallet, childWallet));
                    }
                } else if(discoverAccounts) {
                    ElectrumServer.AccountDiscoveryService accountDiscoveryService = new ElectrumServer.AccountDiscoveryService(masterWallet, standardAccounts);
                    accountDiscoveryService.setOnSucceeded(event -> {
                        addAndSaveAccounts(masterWallet, accountDiscoveryService.getValue(), null);
                        if(accountDiscoveryService.getValue().isEmpty()) {
                            AppServices.showAlertDialog("No Accounts Found", "No new accounts with existing transactions were found. " +
                                    (Config.get().getServerType() == ServerType.BITCOIN_CORE ? "Note the configured server type is Bitcoin Core, which does not support account discovery." : "Note only the next 10 accounts are scanned."),
                                    Alert.AlertType.INFORMATION, ButtonType.OK);
                        }
                    });
                    accountDiscoveryService.setOnFailed(event -> {
                        log.error("Failed to discover accounts", event.getSource().getException());
                        AppServices.showErrorDialog("Failed to discover accounts", event.getSource().getException().getMessage());
                    });
                    accountDiscoveryService.start();
                } else {
                    addAndSaveAccounts(masterWallet, standardAccounts, null);
                }
            }
        } else {
            if(discoverAccounts && masterWallet.getPolicyType() == PolicyType.SINGLE_HD && masterWallet.getKeystores().stream().allMatch(ks -> ks.getSource() == KeystoreSource.HW_USB)) {
                String fingerprint = masterWallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint();
                DeviceKeystoreDiscoverDialog deviceKeystoreDiscoverDialog = new DeviceKeystoreDiscoverDialog(List.of(fingerprint), masterWallet, standardAccounts);
                deviceKeystoreDiscoverDialog.initOwner(addAccount.getScene().getWindow());
                Optional<Map<StandardAccount, Keystore>> optDiscoveredKeystores = deviceKeystoreDiscoverDialog.showAndWait();
                if(optDiscoveredKeystores.isPresent()) {
                    Map<StandardAccount, Keystore> discoveredKeystores = optDiscoveredKeystores.get();
                    if(discoveredKeystores.isEmpty()) {
                        AppServices.showAlertDialog("No Accounts Found", "No new accounts with existing transactions were found. Note only the first 10 accounts are scanned.", Alert.AlertType.INFORMATION, ButtonType.OK);
                    } else {
                        for(Map.Entry<StandardAccount, Keystore> entry : discoveredKeystores.entrySet()) {
                            Wallet childWallet = masterWallet.addChildWallet(entry.getKey());
                            childWallet.getKeystores().clear();
                            childWallet.getKeystores().add(entry.getValue());
                            EventManager.get().post(new ChildWalletsAddedEvent(getWalletForm().getStorage(), masterWallet, childWallet));
                        }
                        saveChildWallets(masterWallet);
                    }
                }
            } else {
                for(StandardAccount standardAccount : standardAccounts) {
                    Wallet childWallet = masterWallet.addChildWallet(standardAccount);
                    EventManager.get().post(new ChildWalletsAddedEvent(getWalletForm().getStorage(), masterWallet, childWallet));
                }
            }
        }
    }

    private void addAndEncryptAccounts(Wallet masterWallet, List<StandardAccount> standardAccounts, Key key) {
        try {
            addAndSaveAccounts(masterWallet, standardAccounts, key);
        } finally {
            masterWallet.encrypt(key);
            key.clear();
        }
    }

    private void addAndSaveAccounts(Wallet masterWallet, List<StandardAccount> standardAccounts, Key key) {
        for(StandardAccount standardAccount : standardAccounts) {
            addAndSaveAccount(masterWallet, standardAccount, key);
        }
    }

    private void addAndSaveAccount(Wallet masterWallet, StandardAccount standardAccount, Key key) {
        List<Wallet> childWallets;
        if(standardAccount == StandardAccount.WHIRLPOOL_PREMIX) {
            childWallets = AppServices.addWhirlpoolWallets(masterWallet, getWalletForm().getWalletId(), getWalletForm().getStorage());
        } else {
            Wallet childWallet = masterWallet.addChildWallet(standardAccount);
            EventManager.get().post(new ChildWalletsAddedEvent(getWalletForm().getStorage(), masterWallet, childWallet));
            childWallets = List.of(childWallet);
        }

        if(key != null) {
            for(Wallet childWallet : childWallets) {
                childWallet.encrypt(key);
            }
        }

        saveChildWallets(masterWallet);
    }

    private void saveChildWallets(Wallet masterWallet) {
        for(Wallet childWallet : masterWallet.getChildWallets()) {
            if(!childWallet.isNested()) {
                Storage storage = AppServices.get().getOpenWallets().get(childWallet);
                if(!storage.isPersisted(childWallet)) {
                    try {
                        storage.saveWallet(childWallet);
                    } catch(Exception e) {
                        log.error("Error saving wallet", e);
                        AppServices.showErrorDialog("Error saving wallet " + childWallet.getName(), e.getMessage());
                    }
                }
            }
        }
    }

    private void setInputFieldsDisabled(boolean disabled) {
        policyType.setDisable(disabled);
        scriptType.setDisable(disabled);
        multisigControl.setDisable(disabled);
        editDescriptor.setVisible(!disabled || (!walletForm.getWallet().isValid() && walletForm.getMasterWallet().getKeystores().stream().allMatch(k -> k.getSource() == KeystoreSource.SW_WATCH)));
    }

    @Override
    protected String describeKeystore(Keystore keystore) {
        if(!keystore.isValid()) {
            for(Tab tab : keystoreTabs.getTabs()) {
                if(tab.getUserData() == keystore && tab.getTooltip() != null) {
                    return tab.getTooltip().getText();
                }
            }
        }

        return super.describeKeystore(keystore);
    }

    @Subscribe
    public void update(SettingsChangedEvent event) {
        Wallet wallet = event.getWallet();
        if(walletForm.getWallet().equals(wallet)) {
            if(wallet.getPolicyType() == PolicyType.SINGLE_HD || wallet.getPolicyType() == PolicyType.SINGLE_SP) {
                wallet.setDefaultPolicy(Policy.getPolicy(wallet.getPolicyType(), wallet.getScriptType(), wallet.getKeystores(), 1));
            } else if(wallet.getPolicyType() == PolicyType.MULTI_HD) {
                wallet.setDefaultPolicy(Policy.getPolicy(wallet.getPolicyType(), wallet.getScriptType(), wallet.getKeystores(), (int)multisigControl.getLowValue()));
            }

            if(ScriptType.getAddressableScriptTypes(wallet.getPolicyType()).contains(wallet.getScriptType())) {
                descriptor.setWallet(wallet);
            }

            revert.setDisable(false);
            apply.setDisable(!wallet.isValid());
            export.setDisable(true);
            addAccount.setDisable(true);
            scanDescriptorQR.setVisible(!wallet.isValid());
        }
    }

    @Subscribe
    public void walletSettingsChanged(WalletSettingsChangedEvent event) {
        if(event.getWalletId().equals(walletForm.getWalletId())) {
            export.setDisable(!event.getWallet().isValid());
            addAccount.setDisable(!event.getWallet().isValid() || event.getWallet().getScriptType() == ScriptType.P2SH);
            scanDescriptorQR.setVisible(!event.getWallet().isValid());
        }
    }

    @Subscribe
    public void walletAddressesChanged(WalletAddressesChangedEvent event) {
        if(event.getWalletId().equals(walletForm.getWalletId())) {
            updateBirth(event.getWallet());
        }
    }

    @Subscribe
    public void walletHistoryChanged(WalletHistoryChangedEvent event) {
        if(event.getWalletId().equals(walletForm.getWalletId())) {
            updateBirth(event.getWallet());
        }
    }

    private void updateBirth(Wallet wallet) {
        if(!Objects.equals(wallet.getBirthDate(), walletForm.getWallet().getBirthDate())) {
            walletForm.getWallet().setBirthDate(wallet.getBirthDate());
        }
        if(!Objects.equals(wallet.getBirthHeight(), walletForm.getWallet().getBirthHeight())) {
            walletForm.getWallet().setBirthHeight(wallet.getBirthHeight());
        }
    }

    @Subscribe
    public void childWalletsAdded(ChildWalletsAddedEvent event) {
        if(event.getMasterWalletId().equals(walletForm.getWalletId())) {
            setInputFieldsDisabled(true);
        }
    }

    @Subscribe
    public void walletGapLimitChanged(WalletGapLimitChangedEvent event) {
        if(walletForm.getWalletId().equals(event.getWalletId())) {
            ((SettingsWalletForm)walletForm).gapLimitChanged(event.getGapLimit());
        }
    }

    @Subscribe
    public void existingWalletImported(ExistingWalletImportedEvent event) {
        if(event.getExistingWalletId().equals(getWalletForm().getWalletId())) {
            Wallet importedWallet = event.getImportedWallet();
            List<Keystore> importedKeystores = importedWallet.getKeystores();

            //BIP129 requires a signer to verify its own key is present in the imported descriptor by an exact match, and not by a shortcut such as the master fingerprint
            Map<Integer, Keystore> ownKeystores = new LinkedHashMap<>();
            List<Keystore> absentKeystores = new ArrayList<>();
            for(Keystore keystore : walletForm.getWallet().getKeystores()) {
                if(keystore.getExtendedPublicKey() != null) {
                    int index = IntStream.range(0, importedKeystores.size()).filter(i -> isSameKey(importedKeystores.get(i), keystore)).findFirst().orElse(-1);
                    if(index < 0) {
                        absentKeystores.add(keystore);
                    } else if(keystore.getSource() != KeystoreSource.SW_WATCH) {
                        ownKeystores.put(index, keystore);
                    }
                }
            }

            if(AppServices.disallowAnyInvalidDerivationPaths(importedWallet)) {
                return;
            }

            try {
                importedWallet.checkWallet();
            } catch(InvalidWalletException e) {
                showErrorDialog("Error Importing Wallet", "The imported wallet is not valid: " + e.getMessage());
                return;
            }

            if(!confirmImportedPolicy(importedWallet, ownKeystores.keySet(), absentKeystores)) {
                return;
            }

            //Substituted only once the import is accepted, so the current wallet is untouched if it is not. Cosigners of the same model share a label, and the coordinator has
            //already made those unique, so the label of the replaced cosigner is taken rather than the local one - which would often duplicate another cosigner's label.
            ownKeystores.forEach((index, ownKeystore) -> {
                ownKeystore.setLabel(importedKeystores.get(index).getLabel());
                importedKeystores.set(index, ownKeystore);
            });

            replaceWallet(importedWallet);
        }
    }

    //The imported policy, cosigners and the position of the user's own keys are adopted wholesale, so BIP129 requires the signer be shown them before they are
    private boolean confirmImportedPolicy(Wallet importedWallet, Set<Integer> ownIndexes, List<Keystore> absentKeystores) {
        List<Keystore> importedKeystores = importedWallet.getKeystores();
        importedKeystores.stream().filter(keystore -> keystore.getLabel() != null)
                .forEach(keystore -> keystore.setLabel(keystore.getLabel().replaceAll("[\\p{Cc}\\p{Cf}]+", " ").trim()));
        int threshold = importedWallet.getDefaultPolicy().getNumSignaturesRequired();

        StringBuilder content = new StringBuilder("This import completes the configuration of ").append(walletForm.getWallet().getFullDisplayName()).append(".\n\n");
        content.append("Quorum: ").append(threshold).append(" of ").append(importedKeystores.size());
        int configuredThreshold = (int)multisigControl.getLowValue();
        int configuredCosigners = (int)multisigControl.getHighValue();
        if(threshold != configuredThreshold || importedKeystores.size() != configuredCosigners) {
            content.append(", replacing the ").append(configuredThreshold).append(" of ").append(configuredCosigners).append(" configured here");
        }
        content.append("\n\n");

        for(int i = 0; i < importedKeystores.size(); i++) {
            Keystore keystore = importedKeystores.get(i);
            content.append("Cosigner ").append(i + 1).append(": ").append(keystore.getLabel());
            if(keystore.getKeyDerivation() != null && keystore.getKeyDerivation().getMasterFingerprint() != null) {
                content.append(" ").append(getKeyOrigin(keystore));
            }
            if(ownIndexes.contains(i)) {
                content.append(" - your keystore");
            }
            content.append("\n");
        }

        appendAbsentKeystores(content, absentKeystores);
        content.append("\nVerify the quorum and the cosigner key origins above against those provided by the coordinator before applying.");

        Optional<ButtonType> optResponse = showWarningDialog("Complete Multisig Wallet?", content.toString(), ButtonType.CANCEL, ButtonType.OK);
        return optResponse.isPresent() && optResponse.get() == ButtonType.OK;
    }

    private boolean confirmSingleSignature(List<Keystore> absentKeystores) {
        StringBuilder content = new StringBuilder("This is a single signature wallet, and will replace the multisig configuration of ");
        content.append(walletForm.getWallet().getFullDisplayName()).append(".\n");
        appendAbsentKeystores(content, absentKeystores);

        Optional<ButtonType> optResponse = showWarningDialog("Replace Multisig Wallet?", content.toString(), ButtonType.CANCEL, ButtonType.OK);
        return optResponse.isPresent() && optResponse.get() == ButtonType.OK;
    }

    private void appendAbsentKeystores(StringBuilder content, List<Keystore> absentKeystores) {
        for(Keystore absentKeystore : absentKeystores) {
            content.append("\nThe keystore ").append(absentKeystore.getLabel()).append(" configured here is not present in this import and will be removed.");
            if(absentKeystore.getSource() != KeystoreSource.SW_WATCH) {
                content.append(" You will not be able to sign with it.");
            }
            content.append("\n");
        }
    }

    //Saves the wallet given the current key of the wallet file, and to change the password the existing key to decrypt the keystores with, which is cleared once the save completes
    //Returns true if the wallet save was initiated, and false if it was abandoned without any change to the wallet or its storage
    private boolean saveWallet(ECKey existingPubKey, Key existingKey, boolean suggestChangePassword, boolean deleteBackups) {
        boolean changePassword = (existingKey != null);

        WalletPasswordDialog.PasswordRequirement requirement;
        if(changePassword) {
            requirement = WalletPasswordDialog.PasswordRequirement.UPDATE_CHANGE;
        } else if(existingPubKey == null) {
            requirement = WalletPasswordDialog.PasswordRequirement.UPDATE_NEW;
        } else if(Storage.NO_PASSWORD_KEY.equals(existingPubKey)) {
            requirement = WalletPasswordDialog.PasswordRequirement.UPDATE_EMPTY;
        } else {
            requirement = WalletPasswordDialog.PasswordRequirement.UPDATE_SET;
        }

        if(!changePassword && ((SettingsWalletForm)walletForm).isAddressChange() && walletForm.getWallet().hasTransactions()) {
            Optional<ButtonType> optResponse = AppServices.showWarningDialog("Change Wallet Addresses?", "This wallet has existing transactions which will be replaced as the wallet addresses will change. Ok to proceed?", ButtonType.CANCEL, ButtonType.OK);
            if(optResponse.isPresent() && optResponse.get().equals(ButtonType.CANCEL)) {
                revert.setDisable(false);
                apply.setDisable(false);
                return false;
            }
        }

        WalletPasswordDialog dlg = new WalletPasswordDialog(null, requirement, suggestChangePassword, walletForm.getStorage().isInWalletsDir(),
                walletForm.getStorage().isInWalletsDir() || walletForm.getStorage().hasBackups());
        dlg.initOwner(apply.getScene().getWindow());
        Optional<SecureString> password = walletForm.isLocked() ? Optional.empty() : dlg.showAndWait();
        if(password.isPresent() && walletForm.isLocked()) {
            AppServices.showErrorDialog("Wallet Locked", "The wallet was locked before the password was entered. Unlock the wallet and apply the change again.");
            password = Optional.empty();
        }

        if(password.isPresent()) {
            if(dlg.isBackupExisting()) {
                try {
                    walletForm.saveBackup();
                } catch(IOException e) {
                    log.error("Error saving wallet backup", e);
                    AppServices.showErrorDialog("Error saving wallet backup", e.getMessage());
                    revert.setDisable(false);
                    apply.setDisable(false);
                    return false;
                }
            }

            if(password.get().length() == 0 && requirement != WalletPasswordDialog.PasswordRequirement.UPDATE_SET) {
                try {
                    ((SettingsWalletForm)walletForm).changeEncryptionAndSave(existingPubKey, existingKey, Storage.NO_PASSWORD_KEY, null, deleteBackups);
                    EventManager.get().post(new RequestOpenWalletsEvent());
                } catch (Exception e) {
                    log.error("Error saving wallet", e);
                    AppServices.showErrorDialog("Error saving wallet", e.getMessage());
                    revert.setDisable(false);
                    apply.setDisable(false);
                } finally {
                    if(existingKey != null) {
                        existingKey.clear();
                    }
                }
            } else {
                Storage.KeyDerivationService keyDerivationService = new Storage.KeyDerivationService(walletForm.getStorage(), password.get());
                keyDerivationService.setOnSucceeded(workerStateEvent -> {
                    EventManager.get().post(new StorageEvent(walletForm.getWalletId(), TimedEvent.Action.END, "Done"));
                    ECKey encryptionFullKey = keyDerivationService.getValue();
                    Key key = null;

                    try {
                        ECKey encryptionPubKey = ECKey.fromPublicOnly(encryptionFullKey);

                        //When changing the password, the existing encryption key is retained until the new one is derived, so a different key is expected here
                        if(!changePassword && existingPubKey != null && !Storage.NO_PASSWORD_KEY.equals(existingPubKey) && !existingPubKey.equals(encryptionPubKey)) {
                            AppServices.showErrorDialog("Incorrect Password", "The password was incorrect.");
                            revert.setDisable(false);
                            apply.setDisable(false);
                            return;
                        }

                        key = new Key(encryptionFullKey.getPrivKeyBytes(), walletForm.getStorage().getKeyDeriver().getSalt(), EncryptionType.Deriver.ARGON2);

                        if(dlg.isChangePassword()) {
                            //The wallet stays encrypted with the existing key until a new password is provided
                            if(saveWallet(encryptionPubKey, key, false, dlg.isDeleteBackups())) {
                                key = null;
                            }
                            return;
                        }

                        ((SettingsWalletForm)walletForm).changeEncryptionAndSave(existingPubKey, existingKey, encryptionPubKey, key, deleteBackups || dlg.isDeleteBackups());
                        EventManager.get().post(new RequestOpenWalletsEvent());
                    } catch (Exception e) {
                        log.error("Error saving wallet", e);
                        AppServices.showErrorDialog("Error saving wallet", e.getMessage());
                        revert.setDisable(false);
                        apply.setDisable(false);
                    } finally {
                        if(key != null) {
                            key.clear();
                        }
                        if(existingKey != null) {
                            existingKey.clear();
                        }
                    }
                });
                keyDerivationService.setOnFailed(workerStateEvent -> {
                    EventManager.get().post(new StorageEvent(walletForm.getWalletId(), TimedEvent.Action.END, "Failed"));
                    if(existingKey != null) {
                        existingKey.clear();
                    }
                    AppServices.showErrorDialog("Error saving wallet", keyDerivationService.getException().getMessage());
                    revert.setDisable(false);
                    apply.setDisable(false);
                });
                EventManager.get().post(new StorageEvent(walletForm.getWalletId(), TimedEvent.Action.START, "Encrypting wallet..."));
                keyDerivationService.start();
            }

            return true;
        } else {
            revert.setDisable(false);
            apply.setDisable(false);
            return false;
        }
    }

    private static class PolicyTypeButtonCell extends ListCell<PolicyType> {
        @Override
        protected void updateItem(PolicyType policyType, boolean empty) {
            super.updateItem(policyType, empty);
            if(policyType == null || empty) {
                setText("");
                setGraphic(null);
            } else {
                setText(policyType.getName());
                setGraphic(null);
                setGraphicTextGap(8.0d);
            }
        }
    }

    private static class PolicyTypeListCell extends ListCell<PolicyType> {
        @Override
        protected void updateItem(PolicyType policyType, boolean empty) {
            super.updateItem(policyType, empty);
            if(policyType == null || empty) {
                setText("");
                setGraphic(null);
            } else {
                setText(policyType.getDescription());
                setGraphic(null);
                setGraphicTextGap(8.0d);
            }
        }
    }
}
