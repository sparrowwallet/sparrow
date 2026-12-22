package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.OutputDescriptor;
import com.sparrowwallet.drongo.crypto.ChildNumber;
import com.sparrowwallet.drongo.crypto.DeterministicKey;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.InteractionServices;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.control.CosignersSlider;
import com.sparrowwallet.sparrow.event.ExistingWalletImportedEvent;
import com.sparrowwallet.sparrow.io.PersistenceType;
import com.sparrowwallet.sparrow.io.Storage;
import javafx.application.Application;
import javafx.scene.Node;
import javafx.scene.control.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The keys configured in the settings of a wallet when a descriptor is scanned or edited there, or an imported wallet completes it.
 */
public class SettingsControllerTest implements InteractionServices {
    private static final String WORDS = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";
    private static final String COLDCARD_WORDS = "response seminar brave tip suit recall often sound stick owner lottery motion";
    private static final String TREZOR_WORDS = "aware report movie exile buyer drum poverty supreme gym oppose float elegant";
    private static final String SERVICE_WORDS = "legal winner thank year wave sausage worth useful legal winner thank yellow";
    private static final String PATH = "m/48'/1'/0'/2'";
    private static final String OTHER_PATH = "m/48'/1'/1'/2'";
    private static final String CONFIRM = "Complete Multisig Wallet?";
    private static final String REPLACE = "Replace Multisig Wallet?";
    private static final String MISMATCH = "Key Mismatch";

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private final List<String> titles = new ArrayList<>();
    private final List<String> contents = new ArrayList<>();
    private ButtonType response = ButtonType.OK;
    private SettingsController controller;
    private Keystore own;
    private Keystore coldcard;
    private Keystore trezor;
    private Keystore service;
    private Keystore other;

    @BeforeAll
    public static void setUpAll() {
        testHome = TestHome.use(tempHome);
        try {
            //Allows controls to be created without starting JavaFX
            Application.setUserAgentStylesheet("none");
        } catch(IllegalStateException e) {
            //already set
        }
    }

    @AfterAll
    public static void tearDownAll() {
        testHome.restore();
    }

    @BeforeEach
    public void setUp() throws Exception {
        Network.set(Network.TESTNET);
        own = seedKeystore(WORDS, PATH, "Own");
        coldcard = publicKeystore(COLDCARD_WORDS, "Coldcard", KeystoreSource.HW_AIRGAPPED, WalletModel.COLDCARD);
        trezor = publicKeystore(TREZOR_WORDS, "Trezor", KeystoreSource.HW_USB, WalletModel.TREZOR_1);
        service = publicKeystore(SERVICE_WORDS, "Service", KeystoreSource.SW_WATCH, WalletModel.SPARROW);
        other = publicKeystore(SERVICE_WORDS, "Other", KeystoreSource.SW_WATCH, WalletModel.SPARROW);
        other.setExtendedPublicKey(seedKeystore(SERVICE_WORDS, OTHER_PATH, "Other").getExtendedPublicKey());
    }

    @AfterEach
    public void tearDown() {
        Network.set(null);
    }

    @Test
    public void scanWithOwnKeys() throws Exception {
        for(List<Keystore> order : List.of(List.of(own, coldcard, service), List.of(service, own, coldcard), List.of(coldcard, service, own))) {
            configure(incomplete(own, coldcard));
            scan(descriptor(2, order));
            assertNoDialog();
            Wallet wallet = assertKeys(order);
            assertTrue(wallet.isValid());
            for(int i = 0; i < order.size(); i++) {
                assertEquals(order.get(i).getSource(), wallet.getKeystores().get(i).getSource());
                assertEquals(order.get(i).getWalletModel(), wallet.getKeystores().get(i).getWalletModel());
                assertEquals(order.get(i) == own, wallet.getKeystores().get(i).hasSeed());
            }
        }
    }

    @Test
    public void scanWithOwnKeysAndOtherQuorum() throws Exception {
        configure(incomplete(own, coldcard));
        scan(descriptor(3, List.of(own, coldcard, trezor, service)));
        assertNoDialog();
        assertEquals(3, assertKeys(List.of(own, coldcard, trezor, service)).getDefaultPolicy().getNumSignaturesRequired());
    }

    @Test
    public void scanWithLabelOfAnotherKeystore() throws Exception {
        coldcard.setLabel("Keystore 2");
        configure(incomplete(coldcard));
        scan(descriptor(2, List.of(coldcard, trezor, service)));
        assertNoDialog();
        Wallet wallet = assertKeys(List.of(coldcard, trezor, service));
        assertTrue(wallet.isValid());
        assertEquals(KeystoreSource.HW_AIRGAPPED, wallet.getKeystores().getFirst().getSource());
    }

    @Test
    public void scanWithoutConfiguredKey() throws Exception {
        for(Keystore configured : List.of(coldcard, service)) {
            for(ButtonType buttonType : List.of(ButtonType.CANCEL, ButtonType.OK)) {
                response = buttonType;
                Wallet existing = configure(incomplete(own, configured));
                scan(descriptor(2, List.of(own, trezor, other)));
                assertEquals(List.of(CONFIRM), titles);
                assertTrue(contents.getFirst().contains("The keystore " + configured.getLabel() + " configured here is not present"));
                assertEquals(configured == coldcard, contents.getFirst().contains("You will not be able to sign with it"));
                assertTrue(contents.getFirst().contains(PATH.substring(1) + "] - your keystore"));
                if(buttonType == ButtonType.OK) {
                    assertKeys(List.of(own, trezor, other));
                } else {
                    assertSame(existing, controller.getWalletForm().getWallet());
                }
            }
        }
    }

    @Test
    public void scanWithPrivateKeyOfCosigner() throws Exception {
        configure(incomplete(coldcard));
        Wallet wallet = OutputDescriptor.getOutputDescriptor(descriptor(2, List.of(own, trezor, service))).toWallet();
        wallet.getKeystores().set(0, own.copy());
        invoke("rederiveAndReplaceWallet", new Class<?>[] {Wallet.class, boolean.class}, wallet, false);
        assertEquals(List.of(CONFIRM), titles);
        assertFalse(contents.getFirst().contains("your keystore"));
    }

    @Test
    public void scanWithOtherKeyForSeed() throws Exception {
        for(String path : List.of(PATH, OTHER_PATH)) {
            for(boolean edited : new boolean[] {false, true}) {
                Wallet existing = configure(incomplete(own));
                provide(descriptor(2, List.of(withKey(own, path, trezor.getExtendedPublicKey()), coldcard, service)), edited);
                assertEquals(List.of(MISMATCH), titles);
                assertSame(existing, controller.getWalletForm().getWallet());
                assertEquals(own.getExtendedPublicKey(), existing.getKeystores().getFirst().getExtendedPublicKey());
            }
        }
    }

    @Test
    public void scanWithSeedAtOtherPath() throws Exception {
        Keystore ownAtOtherPath = seedKeystore(WORDS, OTHER_PATH, "Own");
        configure(incomplete(own));
        scan(descriptor(2, List.of(ownAtOtherPath, coldcard, service)));
        assertNoDialog();
        Wallet wallet = assertKeys(List.of(ownAtOtherPath, coldcard, service));
        assertTrue(wallet.isValid());
        assertTrue(wallet.getKeystores().getFirst().hasSeed());
    }

    @Test
    public void scanWithOwnKeyOfOtherOrigin() throws Exception {
        for(Keystore configured : List.of(own, coldcard)) {
            String fingerprint = configured.getKeyDerivation().getMasterFingerprint();
            for(String origin : List.of("[deadbeef/48h/1h/0h/2h]", "[" + fingerprint + "/48h/1h/1h/2h]", "")) {
                for(boolean edited : new boolean[] {false, true}) {
                    if(!edited || origin.isEmpty() || (configured == own && !origin.contains(fingerprint))) {
                        configure(incomplete(configured));
                        provide("wsh(sortedmulti(2," + origin + configured.getExtendedPublicKey() + "/<0;1>/*," + key(trezor) + "," + key(service) + "))", edited);
                        assertNoDialog();
                        Wallet wallet = assertKeys(List.of(configured, trezor, service));
                        assertTrue(wallet.isValid());
                        Keystore keystore = wallet.getKeystores().getFirst();
                        assertEquals(configured.getSource(), keystore.getSource());
                        assertEquals(configured == own, keystore.hasSeed());
                        assertEquals(fingerprint, keystore.getKeyDerivation().getMasterFingerprint());
                        assertEquals(PATH, keystore.getKeyDerivation().getDerivationPath());
                    }
                }
            }
        }
    }

    @Test
    public void scanSingleSignatureDescriptor() throws Exception {
        String descriptor = "wpkh(" + key(withKey(trezor, "m/84'/1'/0'", trezor.getExtendedPublicKey())) + ")";
        for(ButtonType buttonType : List.of(ButtonType.CANCEL, ButtonType.OK)) {
            response = buttonType;
            Wallet existing = configure(incomplete(own, coldcard));
            scan(descriptor);
            assertEquals(List.of(REPLACE), titles);
            assertTrue(contents.getFirst().contains("The keystore Own configured here is not present"));
            assertTrue(contents.getFirst().contains("The keystore Coldcard configured here is not present"));
            if(buttonType == ButtonType.OK) {
                assertEquals(PolicyType.SINGLE_HD, assertKeys(List.of(trezor)).getPolicyType());
            } else {
                assertSame(existing, controller.getWalletForm().getWallet());
            }
        }

        configure(incomplete());
        scan(descriptor);
        assertNoDialog();
        assertKeys(List.of(trezor));
    }

    @Test
    public void editPathOfSeed() throws Exception {
        configure(multisig(2, own, coldcard, service));
        edit(descriptor(2, List.of(withKey(own, OTHER_PATH, own.getExtendedPublicKey()), coldcard, service)));
        assertNoDialog();
        Wallet wallet = assertKeys(List.of(seedKeystore(WORDS, OTHER_PATH, "Own"), coldcard, service));
        assertTrue(wallet.isValid());
        assertEquals(OTHER_PATH, wallet.getKeystores().getFirst().getKeyDerivation().getDerivationPath());
        assertEquals("Own", wallet.getKeystores().getFirst().getLabel());
    }

    @Test
    public void editPathOfSeedAtTwoPaths() throws Exception {
        String editedPath = "m/48'/1'/2'/2'";
        Keystore ownAtOtherPath = seedKeystore(WORDS, OTHER_PATH, "Own 2");
        configure(multisig(2, own, ownAtOtherPath, service));
        edit(descriptor(2, List.of(own, withKey(own, editedPath, ownAtOtherPath.getExtendedPublicKey()), service)));
        assertNoDialog();
        Wallet wallet = assertKeys(List.of(own, seedKeystore(WORDS, editedPath, "Own 2"), service));
        assertTrue(wallet.isValid());
        assertEquals("Own 2", wallet.getKeystores().get(1).getLabel());
    }

    @Test
    public void editOriginOfDevice() throws Exception {
        String fingerprint = coldcard.getKeyDerivation().getMasterFingerprint();
        for(boolean complete : new boolean[] {true, false}) {
            for(KeyDerivation origin : List.of(new KeyDerivation("deadbeef", PATH), new KeyDerivation(fingerprint, OTHER_PATH))) {
                configure(complete ? multisig(2, coldcard, trezor, service) : incomplete(coldcard));
                Keystore editedKeystore = coldcard.copy();
                editedKeystore.setKeyDerivation(origin);
                edit(descriptor(2, List.of(editedKeystore, trezor, service)));
                assertNoDialog();
                Wallet wallet = assertKeys(List.of(coldcard, trezor, service));
                assertTrue(wallet.isValid());
                Keystore keystore = wallet.getKeystores().getFirst();
                assertEquals(origin.getMasterFingerprint(), keystore.getKeyDerivation().getMasterFingerprint());
                assertEquals(origin.getDerivationPath(), keystore.getKeyDerivation().getDerivationPath());
                assertEquals(KeystoreSource.HW_AIRGAPPED, keystore.getSource());
                assertEquals(WalletModel.COLDCARD, keystore.getWalletModel());
                assertEquals("Coldcard", keystore.getLabel());
            }
        }
    }

    @Test
    public void editSingleSignatureWallet() throws Exception {
        String path = "m/84'/1'/0'";
        String otherPath = "m/84'/1'/1'";
        Keystore keystore = Keystore.fromSeed(seed(WORDS), PolicyType.SINGLE_HD, KeyDerivation.parsePath(path));
        Keystore atOtherPath = Keystore.fromSeed(seed(WORDS), PolicyType.SINGLE_HD, KeyDerivation.parsePath(otherPath));

        configure(singlesig(keystore));
        edit("wpkh(" + key(withKey(keystore, otherPath, keystore.getExtendedPublicKey())) + ")");
        assertNoDialog();
        assertTrue(assertKeys(List.of(atOtherPath)).isValid());

        Wallet existing = configure(singlesig(keystore));
        edit("wpkh(" + key(withKey(keystore, path, trezor.getExtendedPublicKey())) + ")");
        assertEquals(List.of(MISMATCH), titles);
        assertSame(existing, controller.getWalletForm().getWallet());
    }

    @Test
    public void editCompleteWallet() throws Exception {
        configure(multisig(2, own, coldcard, service));
        edit(descriptor(2, List.of(own, trezor, service)));
        assertNoDialog();
        assertKeys(List.of(own, trezor, service));
    }

    @Test
    public void scanWithoutParentFingerprints() throws Exception {
        configure(incomplete(own, coldcard));
        Wallet wallet = withoutParentFingerprints(descriptor(2, List.of(own, coldcard, service)));
        invoke("rederiveAndReplaceWallet", new Class<?>[] {Wallet.class, boolean.class}, wallet, false);
        assertNoDialog();
        assertTrue(assertKeys(List.of(own, coldcard, service)).isValid());
        assertEquals(own.getExtendedPublicKey(), controller.getWalletForm().getWallet().getKeystores().getFirst().getExtendedPublicKey());
    }

    @Test
    public void importWithOwnKeys() throws Exception {
        for(boolean parentFingerprints : new boolean[] {true, false}) {
            configure(incomplete(own, coldcard));
            String descriptor = descriptor(2, List.of(service, coldcard, own));
            Wallet importedWallet = parentFingerprints ? OutputDescriptor.getOutputDescriptor(descriptor).toWallet() : withoutParentFingerprints(descriptor);
            assertTrue(controller.getWalletForm().isCompletedBy(importedWallet));
            assertTrue(controller.getWalletForm().getContradictingKeystore(importedWallet).isEmpty());
            importWallet(importedWallet);
            assertEquals(List.of(CONFIRM), titles);
            assertFalse(contents.getFirst().contains("not present"));
            assertEquals(2, contents.getFirst().split(" - your keystore", -1).length - 1);
            Wallet wallet = assertKeys(List.of(service, coldcard, own));
            assertTrue(wallet.isValid());
            assertEquals(KeystoreSource.HW_AIRGAPPED, wallet.getKeystores().get(1).getSource());
            assertTrue(wallet.getKeystores().get(2).hasSeed());
        }
    }

    @Test
    public void importWithOwnKeyOfInvalidLabel() throws Exception {
        own.setLabel("LabelOfSeventeen1");
        configure(incomplete(own));
        assertFalse(controller.getWalletForm().getWallet().getKeystores().getFirst().isValid());
        importWallet(OutputDescriptor.getOutputDescriptor(descriptor(2, List.of(own, trezor, service))).toWallet());
        assertEquals(List.of(CONFIRM), titles);
        assertTrue(contents.getFirst().contains(PATH.substring(1) + "] - your keystore"));
        Wallet wallet = assertKeys(List.of(own, trezor, service));
        assertTrue(wallet.isValid());
        assertTrue(wallet.getKeystores().getFirst().hasSeed());

        configure(incomplete(own));
        Wallet contradicting = OutputDescriptor.getOutputDescriptor(descriptor(2, List.of(withKey(own, PATH, other.getExtendedPublicKey()), trezor, service))).toWallet();
        assertTrue(controller.getWalletForm().getContradictingKeystore(contradicting).isPresent());
    }

    @Test
    public void importWithoutConfiguredKey() throws Exception {
        for(Keystore configured : List.of(coldcard, service)) {
            configure(incomplete(own, configured));
            importWallet(OutputDescriptor.getOutputDescriptor(descriptor(2, List.of(own, trezor, other))).toWallet());
            assertEquals(List.of(CONFIRM), titles);
            assertTrue(contents.getFirst().contains("The keystore " + configured.getLabel() + " configured here is not present"));
            assertEquals(configured == coldcard, contents.getFirst().contains("You will not be able to sign with it"));
        }
    }

    @Test
    public void importedLabels() throws Exception {
        for(boolean scanned : new boolean[] {true, false}) {
            configure(incomplete(own, coldcard));
            Wallet wallet = OutputDescriptor.getOutputDescriptor(descriptor(2, List.of(own, trezor, service))).toWallet();
            wallet.getKeystores().get(1).setLabel("Bob\n\nCosigner 3");
            if(scanned) {
                invoke("rederiveAndReplaceWallet", new Class<?>[] {Wallet.class, boolean.class}, wallet, false);
            } else {
                importWallet(wallet);
            }
            assertTrue(contents.getFirst().contains("Cosigner 2: Bob Cosigner 3 ["));
        }
    }

    @Test
    public void contradictingKeystore() throws Exception {
        Wallet imported = OutputDescriptor.getOutputDescriptor(descriptor(2, List.of(withKey(coldcard, PATH, other.getExtendedPublicKey()), trezor, service))).toWallet();

        configure(incomplete(coldcard));
        assertFalse(controller.getWalletForm().isCompletedBy(imported));
        assertSame(imported.getKeystores().getFirst(), controller.getWalletForm().getContradictingKeystore(imported).orElseThrow());

        //Complete wallets, other origins, cosigner keys and the placeholder fingerprint
        configure(multisig(2, coldcard, own, service));
        assertTrue(controller.getWalletForm().getContradictingKeystore(imported).isEmpty());
        configure(incomplete(own));
        assertTrue(controller.getWalletForm().getContradictingKeystore(imported).isEmpty());
        Keystore cosigner = coldcard.copy();
        cosigner.setSource(KeystoreSource.SW_WATCH);
        configure(incomplete(cosigner));
        assertTrue(controller.getWalletForm().getContradictingKeystore(imported).isEmpty());
        Keystore placeholder = coldcard.copy();
        placeholder.setKeyDerivation(new KeyDerivation(KeyDerivation.DEFAULT_WATCH_ONLY_FINGERPRINT, PATH));
        imported.getKeystores().getFirst().setKeyDerivation(placeholder.getKeyDerivation());
        configure(incomplete(placeholder));
        assertTrue(controller.getWalletForm().getContradictingKeystore(imported).isEmpty());
    }

    private Wallet configure(Wallet wallet) throws Exception {
        titles.clear();
        contents.clear();
        AppServices.initialize(null, this);
        controller = new SettingsController();
        CosignersSlider multisigControl = new CosignersSlider();
        multisigControl.setMin(1);
        multisigControl.setMax(9);
        multisigControl.setHighValue(Math.max(2, wallet.getKeystores().size()));
        multisigControl.setLowValue(wallet.getDefaultPolicy().getNumSignaturesRequired());
        setField("multisigControl", multisigControl);
        setField("policyType", new ComboBox<PolicyType>());
        setField("scriptType", new ComboBox<ScriptType>());
        setField("keystoreTabs", new TabPane());
        for(String button : List.of("scanDescriptorQR", "export", "addAccount", "revert", "apply")) {
            setField(button, new Button());
        }
        controller.walletForm = new SettingsWalletForm(new Storage(PersistenceType.DB, tempHome.resolve("settings.mv.db").toFile()), wallet, null);

        return controller.getWalletForm().getWallet();
    }

    private void setField(String name, Object value) throws Exception {
        Field field = SettingsController.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(controller, value);
    }

    private void invoke(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = SettingsController.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        try {
            method.invoke(controller, args);
        } catch(InvocationTargetException e) {
            throw new AssertionError(e.getCause());
        }
    }

    private void scan(String descriptor) throws Exception {
        provide(descriptor, false);
    }

    private void edit(String descriptor) throws Exception {
        provide(descriptor, true);
    }

    private void provide(String descriptor, boolean edited) throws Exception {
        invoke("setDescriptorText", new Class<?>[] {String.class, boolean.class}, descriptor, edited);
    }

    private void importWallet(Wallet wallet) {
        controller.existingWalletImported(new ExistingWalletImportedEvent(controller.getWalletForm().getWalletId(), wallet));
    }

    private void assertNoDialog() {
        assertEquals(List.of(), titles, contents.toString());
    }

    private Wallet assertKeys(List<Keystore> expected) {
        Wallet wallet = controller.getWalletForm().getWallet();
        assertEquals(expected.size(), wallet.getKeystores().size());
        for(int i = 0; i < expected.size(); i++) {
            assertTrue(expected.get(i).getExtendedPublicKey().hasSameKey(wallet.getKeystores().get(i).getExtendedPublicKey()), "keystore " + (i + 1));
        }

        return wallet;
    }

    private static DeterministicSeed seed(String words) {
        return new DeterministicSeed(words, "", 0, DeterministicSeed.Type.BIP39);
    }

    private static Keystore seedKeystore(String words, String path, String label) throws MnemonicException {
        Keystore keystore = Keystore.fromSeed(seed(words), PolicyType.MULTI_HD, KeyDerivation.parsePath(path));
        keystore.setLabel(label);
        return keystore;
    }

    private static Keystore publicKeystore(String words, String label, KeystoreSource source, WalletModel walletModel) throws MnemonicException {
        Keystore keystore = seedKeystore(words, PATH, label);
        keystore.setSeed(null);
        keystore.setBip47ExtendedPrivateKey(null);
        keystore.setSource(source);
        keystore.setWalletModel(walletModel);
        return keystore;
    }

    private static Keystore withKey(Keystore origin, String path, ExtendedKey extendedKey) {
        Keystore keystore = new Keystore(origin.getLabel());
        keystore.setKeyDerivation(new KeyDerivation(origin.getKeyDerivation().getMasterFingerprint(), path));
        keystore.setExtendedPublicKey(extendedKey);
        return keystore;
    }

    //A 2 of 3 with the remaining keystores not yet configured
    private static Wallet incomplete(Keystore... keystores) {
        List<Keystore> configured = new ArrayList<>(List.of(keystores));
        while(configured.size() < 3) {
            configured.add(new Keystore("Keystore " + (configured.size() + 7)));
        }

        return multisig(2, configured.toArray(Keystore[]::new));
    }

    private static Wallet multisig(int threshold, Keystore... keystores) {
        return wallet(PolicyType.MULTI_HD, ScriptType.P2WSH, threshold, keystores);
    }

    private static Wallet singlesig(Keystore keystore) {
        return wallet(PolicyType.SINGLE_HD, ScriptType.P2WPKH, 1, keystore);
    }

    private static Wallet wallet(PolicyType policyType, ScriptType scriptType, int threshold, Keystore... keystores) {
        Wallet wallet = new Wallet("settings");
        wallet.setPolicyType(policyType);
        wallet.setScriptType(scriptType);
        for(Keystore keystore : keystores) {
            wallet.getKeystores().add(keystore.copy());
        }
        wallet.setDefaultPolicy(Policy.getPolicy(policyType, scriptType, wallet.getKeystores(), threshold));

        return wallet;
    }

    private static String key(Keystore keystore) {
        KeyDerivation keyDerivation = keystore.getKeyDerivation();
        return "[" + keyDerivation.getMasterFingerprint() + keyDerivation.getDerivationPath().substring(1) + "]" + keystore.getExtendedPublicKey() + "/<0;1>/*";
    }

    private static String descriptor(int threshold, List<Keystore> keystores) {
        return "wsh(sortedmulti(" + threshold + "," + String.join(",", keystores.stream().map(SettingsControllerTest::key).toList()) + "))";
    }

    //As a wallet read from a UR that does not give the parent fingerprints of its keys
    private static Wallet withoutParentFingerprints(String descriptor) {
        Wallet wallet = OutputDescriptor.getOutputDescriptor(descriptor).toWallet();
        for(Keystore keystore : wallet.getKeystores()) {
            ExtendedKey extendedKey = keystore.getExtendedPublicKey();
            ChildNumber childNumber = new ChildNumber(2, true);
            byte[] parentFingerprint = new byte[4];
            DeterministicKey key = new DeterministicKey(List.of(childNumber), extendedKey.getKey().getChainCode(), extendedKey.getKey().getPubKey(), 4, parentFingerprint);
            keystore.setExtendedPublicKey(new ExtendedKey(key, parentFingerprint, childNumber));
        }

        return wallet;
    }

    @Override
    public Optional<ButtonType> showAlert(String title, String content, Alert.AlertType alertType, Node graphic, ButtonType... buttons) {
        titles.add(title);
        contents.add(content);
        return Optional.of(response);
    }

    @Override
    public Optional<String> requestPassphrase(String walletName, Keystore keystore) {
        throw new UnsupportedOperationException();
    }
}
