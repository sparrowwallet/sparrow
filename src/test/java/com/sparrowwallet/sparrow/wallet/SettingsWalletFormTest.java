package com.sparrowwallet.sparrow.wallet;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.Argon2KeyDeriver;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.EncryptedData;
import com.sparrowwallet.drongo.crypto.EncryptionType;
import com.sparrowwallet.drongo.crypto.Key;
import com.sparrowwallet.drongo.crypto.KeyCrypterException;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.KeystoreSource;
import com.sparrowwallet.drongo.wallet.MasterPrivateExtendedKey;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.event.KeystoreEncryptionChangedEvent;
import com.sparrowwallet.sparrow.event.KeystoreLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletPasswordChangeFailedEvent;
import com.sparrowwallet.sparrow.event.WalletPasswordChangedEvent;
import com.sparrowwallet.sparrow.io.PersistenceType;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.io.StorageException;
import com.sparrowwallet.sparrow.io.WalletAndKey;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public class SettingsWalletFormTest {
    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private static final String EXISTING = "existing";
    private static final String NEW = "new";
    private static final String NO_PASSWORD = null;

    private final List<KeystoreEncryptionChangedEvent> encryptionEvents = new ArrayList<>();
    private final List<Wallet> walletsToUpdate = new ArrayList<>();

    @BeforeAll
    public static void setUpAll() {
        testHome = TestHome.use(tempHome);
    }

    @AfterAll
    public static void tearDownAll() {
        testHome.restore();
    }

    @BeforeEach
    public void setUp() {
        EventManager.get().register(this);
    }

    @AfterEach
    public void tearDown() {
        EventManager.get().unregister(this);
    }

    @Subscribe
    public void keystoreEncryptionChanged(KeystoreEncryptionChangedEvent event) {
        encryptionEvents.add(event);
        walletsToUpdate.add(event.getWallet());
    }

    @Subscribe
    public void keystoreLabelsChanged(KeystoreLabelsChangedEvent event) {
        walletsToUpdate.add(event.getWallet());
    }

    @Subscribe
    public void walletPasswordChanged(WalletPasswordChangedEvent event) {
        walletsToUpdate.add(event.getWallet());
    }

    private static Wallet seedWallet() throws Exception {
        return seedWallet(new Wallet("settings"));
    }

    private static Wallet seedWallet(Wallet wallet) throws Exception {
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        DeterministicSeed seed = new DeterministicSeed(Utils.hexToBytes(String.format("%032x", 3)), "", 0);
        wallet.getKeystores().add(Keystore.fromSeed(seed, PolicyType.SINGLE_HD, ScriptType.P2WPKH.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), null));
        return wallet;
    }

    private Storage savedStorage(Wallet masterWallet) throws Exception {
        Storage storage = new Storage(PersistenceType.DB, new File(tempHome.toFile(), "settings-" + System.nanoTime() + ".mv.db"));
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        storage.saveWallet(masterWallet);
        for(Wallet childWallet : masterWallet.getChildWallets()) {
            storage.saveWallet(childWallet);
        }
        return storage;
    }

    @Test
    public void accountCopyIsChildOfMasterCopy() throws Exception {
        Wallet masterWallet = seedWallet();
        Wallet account = masterWallet.addChildWallet(StandardAccount.ACCOUNT_1);
        Storage storage = savedStorage(masterWallet);
        SettingsWalletForm form = new SettingsWalletForm(storage, account, null);

        Wallet accountCopy = form.getWallet();
        Assertions.assertNotSame(account, accountCopy);
        Assertions.assertTrue(accountCopy.getMasterWallet().getChildWallets().stream().anyMatch(child -> child == accountCopy));

        Wallet replacement = accountCopy.copy();
        replacement.setMasterWallet(accountCopy.getMasterWallet());
        form.setWallet(replacement);
        Assertions.assertTrue(replacement.getMasterWallet().getChildWallets().stream().anyMatch(child -> child == replacement));
        Assertions.assertTrue(replacement.getMasterWallet().getChildWallets().stream().noneMatch(child -> child == accountCopy));
        storage.closeAndWait();
    }

    @Test
    public void passwordAddedWithGapLimitChangeEncryptsAccounts() throws Exception {
        Wallet masterWallet = seedWallet();
        Wallet account = masterWallet.addChildWallet(StandardAccount.ACCOUNT_1);
        Storage storage = savedStorage(masterWallet);
        SettingsWalletForm form = new SettingsWalletForm(storage, masterWallet, null);

        Wallet masterCopy = form.getWallet();
        Key key = new Argon2KeyDeriver().deriveKey("pass");
        masterCopy.encrypt(key);
        masterCopy.getChildWallets().forEach(child -> child.encrypt(key));
        form.gapLimitChanged(masterCopy.getGapLimit() + 5);

        form.saveAndRefresh();

        Assertions.assertTrue(encryptionEvents.stream().anyMatch(event -> event.getWallet() == account), "the account's keystores were not re-encrypted");
        Assertions.assertTrue(account.getKeystores().getFirst().getSeed().isEncrypted());
        storage.closeAndWait();
    }

    //Signals each write of the wallet file, so that an update queued by one save is written before the next, as it is in the time it takes to enter a password
    private static class SignallingStorage extends Storage {
        private final Semaphore writes = new Semaphore(0);
        private SaveFailure saveFailure;

        public SignallingStorage(File walletFile) {
            super(PersistenceType.DB, walletFile);
        }

        @Override
        public void encryptionKeySaved(ECKey savedKey) {
            super.encryptionKeySaved(savedKey);
            writes.release();
        }

        //Fails once, either on changing the password of the file or on writing the wallet to it afterwards
        @Override
        public void saveWallet(Wallet wallet) throws IOException, StorageException {
            SaveFailure failure = saveFailure;
            saveFailure = null;
            if(failure == SaveFailure.CHANGING_PASSWORD) {
                throw new StorageException("Test failure");
            } else if(failure == SaveFailure.WRITING_WALLET) {
                super.saveWallet(new Wallet("failing") {
                    @Override
                    public boolean isMasterWallet() {
                        throw new IllegalStateException("Test failure");
                    }
                });
            }

            super.saveWallet(wallet);
        }
    }

    private enum SaveFailure {
        CHANGING_PASSWORD, WRITING_WALLET
    }

    private static Key key(Storage storage, String password) throws Exception {
        return password == null ? null : new Key(storage.getEncryptionKey(password).getPrivKeyBytes(), storage.getKeyDeriver().getSalt(), EncryptionType.Deriver.ARGON2);
    }

    private static ECKey pubKey(Storage storage, String password) throws Exception {
        return password == null ? Storage.NO_PASSWORD_KEY : ECKey.fromPublicOnly(storage.getEncryptionKey(password));
    }

    private static SignallingStorage savedStorage(Wallet masterWallet, String password) throws Exception {
        SignallingStorage storage = new SignallingStorage(new File(tempHome.toFile(), "settings-" + System.nanoTime() + ".mv.db"));
        storage.setEncryptionPubKey(pubKey(storage, password));
        Key key = key(storage, password);
        for(Wallet wallet : masterWallet.getAllWallets()) {
            if(key != null) {
                wallet.encrypt(key);
            }
            storage.saveWallet(wallet);
        }
        return storage;
    }

    private static Wallet walletWithAccounts(StandardAccount... accounts) throws Exception {
        Wallet masterWallet = seedWallet();
        for(StandardAccount account : accounts) {
            masterWallet.addChildWallet(account);
        }
        return masterWallet;
    }

    private static Map<String, List<String>> getXpubs(Wallet masterWallet) {
        Map<String, List<String>> xpubs = new TreeMap<>();
        for(Wallet wallet : masterWallet.getAllWallets()) {
            xpubs.put(wallet.isMasterWallet() ? "" : wallet.getName(), wallet.getKeystores().stream().map(keystore -> keystore.getExtendedPublicKey().toString()).toList());
        }
        return xpubs;
    }

    //Saves the settings as they are once the password of the wallet file has been entered
    private void apply(SignallingStorage storage, SettingsWalletForm form, String password) throws Exception {
        apply(storage, form, null, password);
    }

    //Saves the settings as they are once the existing and then the new password, if any, have been entered
    private void apply(SignallingStorage storage, SettingsWalletForm form, String existingPassword, String newPassword) throws Exception {
        form.changeEncryptionAndSave(storage.getEncryptionPubKey(), key(storage, existingPassword), pubKey(storage, newPassword), key(storage, newPassword), false);

        //As WalletForm does on receiving the events for its wallet
        storage.writes.drainPermits();
        for(Wallet wallet : walletsToUpdate) {
            storage.updateWallet(wallet);
        }
        Assertions.assertTrue(storage.writes.tryAcquire(walletsToUpdate.size(), 20, TimeUnit.SECONDS), "the wallet file was not updated");
        walletsToUpdate.clear();
    }

    //Opens the wallet file again and checks that each of its wallets opens with the same keys, and has its keystores encrypted with the password and no other
    private static Wallet assertReopens(Storage storage, String password, Map<String, List<String>> expectedXpubs) throws Exception {
        storage.closeAndWait();
        Assertions.assertEquals(password != null, Storage.isEncrypted(storage.getWalletFile()));
        Storage reopened = new Storage(storage.getWalletFile());
        try {
            WalletAndKey walletAndKey = password == null ? reopened.loadUnencryptedWallet() : reopened.loadEncryptedWallet(password);
            Key key = key(reopened, password);
            for(Wallet wallet : walletAndKey.getWallet().getAllWallets()) {
                for(Keystore keystore : wallet.getKeystores()) {
                    Assertions.assertEquals(password != null && keystore.hasMasterPrivateKey(), keystore.isEncrypted(), keystore.getLabel() + " of " + wallet.getName());
                }
                reopened.restorePublicKeysFromSeed(wallet, key);
                wallet.checkWallet();
            }
            Assertions.assertEquals(expectedXpubs, getXpubs(walletAndKey.getWallet()));
            return walletAndKey.getWallet();
        } finally {
            reopened.closeAndWait();
        }
    }

    private static Wallet getWallet(Wallet masterWallet, int index) {
        return masterWallet.getAllWallets().get(index);
    }

    private static Keystore getKeystore(Wallet masterWallet, int index) {
        return getWallet(masterWallet, index).getKeystores().getFirst();
    }

    private void changePasswordInOpenSettings(String existingPassword, String newPassword, boolean changeGapLimit) throws Exception {
        //The password is changed in the settings of the master wallet, and then of an account
        for(int changed = 0; changed < 2; changed++) {
            Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1, StandardAccount.ACCOUNT_2);
            Map<String, List<String>> xpubs = getXpubs(masterWallet);
            SignallingStorage storage = savedStorage(masterWallet, existingPassword);
            List<SettingsWalletForm> forms = new ArrayList<>();
            for(Wallet wallet : masterWallet.getAllWallets()) {
                forms.add(new SettingsWalletForm(storage, wallet, null));
            }

            if(changeGapLimit) {
                forms.get(changed).gapLimitChanged(30);
            }
            apply(storage, forms.get(changed), existingPassword, newPassword);

            for(int i = 0; i < forms.size(); i++) {
                if(i != changed) {
                    forms.get(i).getWallet().getKeystores().getFirst().setLabel("Renamed" + i);
                    apply(storage, forms.get(i), newPassword);
                }
            }

            Wallet reopened = assertReopens(storage, newPassword, xpubs);
            for(int i = 0; i < forms.size(); i++) {
                Assertions.assertEquals(i != changed, getKeystore(reopened, i).getLabel().equals("Renamed" + i));
                Assertions.assertEquals(changeGapLimit && i == changed ? 30 : 20, getWallet(reopened, i).getGapLimit());
            }
        }
    }

    @Test
    public void passwordAddedIsKeptOnSavingOtherOpenSettings() throws Exception {
        changePasswordInOpenSettings(NO_PASSWORD, NEW, false);
        changePasswordInOpenSettings(NO_PASSWORD, NEW, true);
    }

    @Test
    public void passwordChangedIsKeptOnSavingOtherOpenSettings() throws Exception {
        changePasswordInOpenSettings(EXISTING, NEW, false);
        changePasswordInOpenSettings(EXISTING, NEW, true);
    }

    @Test
    public void passwordRemovedIsKeptOnSavingOtherOpenSettings() throws Exception {
        changePasswordInOpenSettings(EXISTING, NO_PASSWORD, false);
        changePasswordInOpenSettings(EXISTING, NO_PASSWORD, true);
    }

    //The password is added, changed and removed in the same settings, with no others open
    private void changePasswordInSingleSettings(Wallet masterWallet, int index, boolean changeGapLimit) throws Exception {
        Map<String, List<String>> xpubs = getXpubs(masterWallet);
        SignallingStorage storage = savedStorage(masterWallet, NO_PASSWORD);
        SettingsWalletForm form = new SettingsWalletForm(storage, getWallet(masterWallet, index), null);

        String password = NO_PASSWORD;
        int gapLimit = 20;
        for(String newPassword : new String[] {EXISTING, NEW, NO_PASSWORD, EXISTING}) {
            if(changeGapLimit) {
                form.gapLimitChanged(++gapLimit);
            }
            apply(storage, form, password, newPassword);
            Key key = key(storage, newPassword);
            for(Wallet wallet : form.getMasterWallet().getAllWallets()) {
                DeterministicSeed seed = wallet.getKeystores().getFirst().getSeed();
                Assertions.assertEquals(key != null, seed.isEncrypted());
                Assertions.assertEquals(seedWallet().getKeystores().getFirst().getSeed().getMnemonicCode(), (key == null ? seed : seed.decrypt(key)).getMnemonicCode());
            }
            password = newPassword;
        }

        Assertions.assertEquals(gapLimit, getWallet(assertReopens(storage, EXISTING, xpubs), index).getGapLimit());
    }

    @Test
    public void passwordChangedInOnlyOpenSettings() throws Exception {
        changePasswordInSingleSettings(walletWithAccounts(StandardAccount.ACCOUNT_1, StandardAccount.ACCOUNT_2), 0, false);
        changePasswordInSingleSettings(walletWithAccounts(StandardAccount.ACCOUNT_1, StandardAccount.ACCOUNT_2), 1, false);
        changePasswordInSingleSettings(walletWithAccounts(StandardAccount.ACCOUNT_1, StandardAccount.ACCOUNT_2), 1, true);
    }

    @Test
    public void passwordChangedInWalletWithoutAccounts() throws Exception {
        changePasswordInSingleSettings(seedWallet(), 0, false);
        changePasswordInSingleSettings(seedWallet(), 0, true);
    }

    @Test
    public void seedImportedInAccountIsEncryptedOnAddingPasswordInMaster() throws Exception {
        Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1);
        Map<String, List<String>> xpubs = getXpubs(masterWallet);
        Keystore importedKeystore = setWatchOnly(getKeystore(masterWallet, 1));
        SignallingStorage storage = savedStorage(masterWallet, NO_PASSWORD);
        SettingsWalletForm masterForm = new SettingsWalletForm(storage, masterWallet, null);
        SettingsWalletForm accountForm = new SettingsWalletForm(storage, getWallet(masterWallet, 1), null);

        accountForm.getWallet().getKeystores().set(0, importedKeystore);
        apply(storage, accountForm, NO_PASSWORD);
        apply(storage, masterForm, NEW);

        assertReopens(storage, NEW, xpubs);
    }

    private static Keystore setWatchOnly(Keystore keystore) {
        Keystore seedKeystore = keystore.copy();
        keystore.setSource(KeystoreSource.SW_WATCH);
        keystore.setSeed(null);
        return seedKeystore;
    }

    @Test
    public void unsavedImportIsKeptWhenPasswordIsChangedInOtherSettings() throws Exception {
        for(String existingPassword : new String[] {EXISTING, NO_PASSWORD}) {
            Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1);
            Map<String, List<String>> xpubs = getXpubs(masterWallet);
            Keystore importedKeystore = setWatchOnly(getKeystore(masterWallet, 1));
            SignallingStorage storage = savedStorage(masterWallet, existingPassword);
            SettingsWalletForm masterForm = new SettingsWalletForm(storage, masterWallet, null);
            SettingsWalletForm accountForm = new SettingsWalletForm(storage, getWallet(masterWallet, 1), null);

            Wallet accountCopy = accountForm.getWallet();
            accountCopy.getKeystores().set(0, importedKeystore);
            importedKeystore.setLabel("Imported");
            accountCopy.setGapLimit(30);
            apply(storage, masterForm, existingPassword, NEW);
            Assertions.assertFalse(getKeystore(masterWallet, 1).hasSeed());

            //The keystore being edited is the one shown, so must remain the same object
            apply(storage, accountForm, NEW);
            Assertions.assertSame(accountCopy, accountForm.getWallet());
            Assertions.assertSame(importedKeystore, accountCopy.getKeystores().getFirst());

            Wallet reopened = assertReopens(storage, NEW, xpubs);
            Assertions.assertEquals("Imported", getKeystore(reopened, 1).getLabel());
            Assertions.assertEquals(30, getWallet(reopened, 1).getGapLimit());
        }
    }

    private static Keystore multisigKeystore(int seed, String passphrase, int account) throws Exception {
        DeterministicSeed deterministicSeed = new DeterministicSeed(Utils.hexToBytes(String.format("%032x", seed)), passphrase, 0);
        Keystore keystore = Keystore.fromSeed(deterministicSeed, PolicyType.MULTI_HD, ScriptType.P2WSH.getDefaultDerivation(account));
        keystore.setLabel("Cosigner " + seed);
        return keystore;
    }

    private static Keystore cosignerKeystore(int seed, int account) throws Exception {
        Keystore keystore = multisigKeystore(seed, "", account);
        setWatchOnly(keystore);
        return keystore;
    }

    private static Wallet multisigWallet(Keystore... keystores) {
        Wallet wallet = new Wallet("settings");
        wallet.setPolicyType(PolicyType.MULTI_HD);
        wallet.setScriptType(ScriptType.P2WSH);
        wallet.getKeystores().addAll(List.of(keystores));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.MULTI_HD, ScriptType.P2WSH, wallet.getKeystores(), 2));
        return wallet;
    }

    //An account of a wallet with a cosigner is added without its cosigner's key, and is not saved until that is entered in its settings
    private static Wallet addAccountWithoutCosigner(Storage storage, Wallet masterWallet, String password) throws Exception {
        Key key = key(storage, password);
        if(key != null) {
            masterWallet.decrypt(key);
        }
        Wallet account = masterWallet.addChildWallet(StandardAccount.ACCOUNT_1);
        if(key != null) {
            account.encrypt(key);
            masterWallet.encrypt(key);
        }
        return account;
    }

    @Test
    public void passwordChangeReachesAccountAddedWithoutCosigner() throws Exception {
        for(String existingPassword : new String[] {EXISTING, NO_PASSWORD}) {
            for(boolean completeFirst : new boolean[] {true, false}) {
                Wallet masterWallet = multisigWallet(multisigKeystore(3, "", 0), cosignerKeystore(4, 0));
                SignallingStorage storage = savedStorage(masterWallet, existingPassword);
                SettingsWalletForm masterForm = new SettingsWalletForm(storage, masterWallet, null);
                Wallet account = addAccountWithoutCosigner(storage, masterWallet, existingPassword);
                Assertions.assertFalse(account.isValid());
                SettingsWalletForm accountForm = new SettingsWalletForm(storage, account, null);

                accountForm.getWallet().getKeystores().set(1, cosignerKeystore(4, 1));
                if(completeFirst) {
                    apply(storage, accountForm, existingPassword);
                    apply(storage, masterForm, existingPassword, NEW);
                } else {
                    //The update of an account that is not yet saved is not written, but completes
                    apply(storage, masterForm, existingPassword, NEW);
                    apply(storage, accountForm, NEW);
                }

                Map<String, List<String>> xpubs = getXpubs(multisigWallet(multisigKeystore(3, "", 0), cosignerKeystore(4, 0)));
                xpubs.put(StandardAccount.ACCOUNT_1.getName(), getXpubs(multisigWallet(multisigKeystore(3, "", 1), cosignerKeystore(4, 1))).get(""));
                assertReopens(storage, NEW, xpubs);
            }
        }
    }

    @Test
    public void reorderedKeystoresKeepTheirOwnKeys() throws Exception {
        Keystore masterKeyKeystore = multisigKeystore(5, "", 0);
        masterKeyKeystore = Keystore.fromMasterPrivateExtendedKey(new MasterPrivateExtendedKey(masterKeyKeystore.getExtendedMasterPrivateKey().getKey()), PolicyType.MULTI_HD,
                ScriptType.P2WSH.getDefaultDerivation());
        //The same words with and without a passphrase are different seeds
        Wallet wallet = multisigWallet(multisigKeystore(3, "", 0), multisigKeystore(3, "passphrase", 0), masterKeyKeystore);
        List<String> labels = List.of("Words", "Words and passphrase", "Master key");
        for(int i = 0; i < labels.size(); i++) {
            wallet.getKeystores().get(i).setLabel(labels.get(i));
        }
        List<String> xpubs = getXpubs(wallet).get("");
        SignallingStorage storage = savedStorage(wallet, EXISTING);
        SettingsWalletForm form = new SettingsWalletForm(storage, wallet, null);

        Collections.rotate(form.getWallet().getKeystores(), 1);
        apply(storage, form, EXISTING, NEW);

        List<Keystore> keystores = form.getMasterWallet().getKeystores();
        Assertions.assertEquals(List.of("Master key", "Words", "Words and passphrase"), keystores.stream().map(Keystore::getLabel).toList());
        storage.closeAndWait();

        //The passphrase is not saved, so is provided again
        Storage reopened = new Storage(storage.getWalletFile());
        WalletAndKey walletAndKey = reopened.loadEncryptedWallet(NEW);
        for(Keystore keystore : walletAndKey.getWallet().getKeystores()) {
            if(keystore.hasSeed()) {
                Assertions.assertEquals(keystore.getLabel().equals("Words and passphrase"), keystore.getSeed().needsPassphrase());
                keystore.getSeed().setPassphrase(keystore.getSeed().needsPassphrase() ? "passphrase" : "");
            }
        }
        reopened.restorePublicKeysFromSeed(walletAndKey.getWallet(), walletAndKey.getKey());
        for(Keystore keystore : walletAndKey.getWallet().getKeystores()) {
            Assertions.assertEquals(xpubs.get(labels.indexOf(keystore.getLabel())), keystore.getExtendedPublicKey().toString(), keystore.getLabel());
        }
        reopened.closeAndWait();
    }

    @Test
    public void masterPrivateKeysFollowPasswordChangedInOtherSettings() throws Exception {
        Wallet masterWallet = seedWallet();
        MasterPrivateExtendedKey masterPrivateKey = new MasterPrivateExtendedKey(masterWallet.getKeystores().getFirst().getExtendedMasterPrivateKey().getKey());
        masterWallet.getKeystores().set(0, Keystore.fromMasterPrivateExtendedKey(masterPrivateKey, PolicyType.SINGLE_HD, ScriptType.P2WPKH.getDefaultDerivation()));
        masterWallet.addChildWallet(StandardAccount.ACCOUNT_1);
        Map<String, List<String>> xpubs = getXpubs(masterWallet);
        SignallingStorage storage = savedStorage(masterWallet, EXISTING);
        SettingsWalletForm masterForm = new SettingsWalletForm(storage, masterWallet, null);
        SettingsWalletForm accountForm = new SettingsWalletForm(storage, getWallet(masterWallet, 1), null);

        apply(storage, masterForm, EXISTING, NEW);
        accountForm.getWallet().getKeystores().getFirst().setLabel("Renamed");
        apply(storage, accountForm, NEW);

        assertReopens(storage, NEW, xpubs);
    }

    @Test
    public void changeIsRefusedWherePasswordWasChangedWhileEnteringIt() throws Exception {
        Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1);
        Map<String, List<String>> xpubs = getXpubs(masterWallet);
        SignallingStorage storage = savedStorage(masterWallet, EXISTING);
        SettingsWalletForm masterForm = new SettingsWalletForm(storage, masterWallet, null);
        SettingsWalletForm accountForm = new SettingsWalletForm(storage, getWallet(masterWallet, 1), null);

        ECKey requestedPubKey = storage.getEncryptionPubKey();
        apply(storage, masterForm, EXISTING, NEW);
        Assertions.assertThrows(StorageException.class, () -> accountForm.changeEncryptionAndSave(requestedPubKey, null, requestedPubKey, key(storage, EXISTING), false));
        Assertions.assertThrows(StorageException.class, () -> accountForm.changeEncryptionAndSave(requestedPubKey, key(storage, EXISTING), Storage.NO_PASSWORD_KEY, null, false));
        Assertions.assertEquals(pubKey(storage, NEW), storage.getEncryptionPubKey());

        apply(storage, accountForm, NEW);
        assertReopens(storage, NEW, xpubs);
    }

    private static DeterministicSeed withIncompleteBlock(DeterministicSeed seed) {
        EncryptedData data = seed.getEncryptedData();
        byte[] encryptedBytes = Arrays.copyOf(data.getEncryptedBytes(), data.getEncryptedBytes().length - 1);
        return new DeterministicSeed(new EncryptedData(data.getInitialisationVector(), encryptedBytes, data.getKeySalt(), data.getEncryptionType()), false, 0, seed.getType());
    }

    @Test
    public void failedChangeLeavesEncryptionAsItWas() throws Exception {
        //The account fails to decrypt after the master wallet has been. A wrong key is not certain to fail, but an incomplete last block is
        Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1);
        SignallingStorage storage = savedStorage(masterWallet, EXISTING);
        getKeystore(masterWallet, 1).setSeed(withIncompleteBlock(getKeystore(masterWallet, 1).getSeed()));
        SettingsWalletForm form = new SettingsWalletForm(storage, masterWallet, null);

        Assertions.assertThrows(KeyCrypterException.class,
                () -> form.changeEncryptionAndSave(storage.getEncryptionPubKey(), key(storage, EXISTING), pubKey(storage, NEW), key(storage, NEW), false));
        Assertions.assertEquals(pubKey(storage, EXISTING), storage.getEncryptionPubKey());
        Assertions.assertTrue(form.getWallet().isEncrypted());
        Assertions.assertEquals(masterWallet.getKeystores().getFirst().getSeed().getEncryptedData(), form.getWallet().getKeystores().getFirst().getSeed().getEncryptedData());
        storage.closeAndWait();
    }

    @Test
    public void seedViewedInOtherOpenSettingsNeedsCurrentPassword() throws Exception {
        for(String existingPassword : new String[] {EXISTING, NO_PASSWORD}) {
            Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1);
            SignallingStorage storage = savedStorage(masterWallet, existingPassword);
            SettingsWalletForm masterForm = new SettingsWalletForm(storage, masterWallet, null);
            SettingsWalletForm accountForm = new SettingsWalletForm(storage, getWallet(masterWallet, 1), null);
            Keystore shownKeystore = accountForm.getWallet().getKeystores().getFirst();
            apply(storage, masterForm, existingPassword, NEW);

            accountForm.updateKeystoreEncryption();
            Assertions.assertSame(shownKeystore, accountForm.getWallet().getKeystores().getFirst());
            Assertions.assertTrue(shownKeystore.isEncrypted());
            Assertions.assertEquals(seedWallet().getKeystores().getFirst().getSeed().getMnemonicCode(), shownKeystore.getSeed().decrypt(key(storage, NEW)).getMnemonicCode());
            storage.closeAndWait();
        }
    }

    //Saving the edited wallet fails with its gap limit and the password both changed, as where the disk is full. The next write is then made as given
    private void failPasswordChange(String existingPassword, String newPassword, SaveFailure saveFailure, String nextPassword) throws Exception {
        failPasswordChange(0, existingPassword, newPassword, saveFailure, nextPassword);
        failPasswordChange(1, existingPassword, newPassword, saveFailure, nextPassword);
    }

    private void failPasswordChange(int index, String existingPassword, String newPassword, SaveFailure saveFailure, String nextPassword) throws Exception {
        Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1, StandardAccount.ACCOUNT_2);
        Map<String, List<String>> xpubs = getXpubs(masterWallet);
        SignallingStorage storage = savedStorage(masterWallet, existingPassword);
        Wallet editedWallet = getWallet(masterWallet, index);
        SettingsWalletForm form = new SettingsWalletForm(storage, editedWallet, null);
        form.gapLimitChanged(30);

        storage.saveFailure = saveFailure;
        Assertions.assertThrows(Exception.class, () -> apply(storage, form, existingPassword, newPassword));
        Assertions.assertSame(editedWallet, getWallet(form.getMasterWallet(), index));
        Assertions.assertSame(masterWallet, getWallet(masterWallet, 2).getMasterWallet());
        Assertions.assertEquals(pubKey(storage, existingPassword), storage.getEncryptionPubKey());
        Assertions.assertEquals(existingPassword != null, Storage.isEncrypted(storage.getWalletFile()));

        if(nextPassword == null) {
            //As on the next block
            storage.writes.drainPermits();
            storage.updateWallet(masterWallet);
            Assertions.assertTrue(storage.writes.tryAcquire(20, TimeUnit.SECONDS), "the wallet file was not updated");
            Assertions.assertEquals(20, getWallet(assertReopens(storage, existingPassword, xpubs), index).getGapLimit());
        } else {
            apply(storage, form, nextPassword.equals(existingPassword) ? null : existingPassword, nextPassword);
            Assertions.assertEquals(30, getWallet(assertReopens(storage, nextPassword, xpubs), index).getGapLimit());
        }
    }

    @Test
    public void failedSaveLeavesPasswordAsItWas() throws Exception {
        failPasswordChange(EXISTING, NEW, SaveFailure.CHANGING_PASSWORD, null);
        failPasswordChange(EXISTING, NO_PASSWORD, SaveFailure.CHANGING_PASSWORD, null);
        failPasswordChange(NO_PASSWORD, NEW, SaveFailure.CHANGING_PASSWORD, null);
    }

    @Test
    public void failedSaveAfterChangingFilePasswordRestoresIt() throws Exception {
        failPasswordChange(EXISTING, NEW, SaveFailure.WRITING_WALLET, null);
        failPasswordChange(EXISTING, NO_PASSWORD, SaveFailure.WRITING_WALLET, null);
        failPasswordChange(NO_PASSWORD, NEW, SaveFailure.WRITING_WALLET, null);
    }

    @Test
    public void passwordChangedAgainAfterFailedSave() throws Exception {
        failPasswordChange(EXISTING, NEW, SaveFailure.CHANGING_PASSWORD, NEW);
        failPasswordChange(EXISTING, NEW, SaveFailure.WRITING_WALLET, NEW);
        failPasswordChange(EXISTING, NEW, SaveFailure.CHANGING_PASSWORD, EXISTING);
        failPasswordChange(NO_PASSWORD, NEW, SaveFailure.CHANGING_PASSWORD, NEW);
    }

    //A seed imported in the settings is saved with the password given after a save with another has failed
    private void failSavingImport(String existingPassword, String failedPassword, String nextPassword, SaveFailure saveFailure) throws Exception {
        Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1);
        Map<String, List<String>> xpubs = getXpubs(masterWallet);
        Keystore importedKeystore = setWatchOnly(getKeystore(masterWallet, 1));
        SignallingStorage storage = savedStorage(masterWallet, existingPassword);
        SettingsWalletForm form = new SettingsWalletForm(storage, getWallet(masterWallet, 1), null);
        form.getWallet().getKeystores().set(0, importedKeystore);

        storage.saveFailure = saveFailure;
        Assertions.assertThrows(Exception.class, () -> apply(storage, form, existingPassword, failedPassword));
        Assertions.assertSame(importedKeystore, form.getWallet().getKeystores().getFirst());
        apply(storage, form, Objects.equals(existingPassword, nextPassword) ? null : existingPassword, nextPassword);
        assertReopens(storage, nextPassword, xpubs);
    }

    @Test
    public void importIsSavedWithPasswordGivenAfterFailedSave() throws Exception {
        for(SaveFailure saveFailure : SaveFailure.values()) {
            failSavingImport(EXISTING, NEW, EXISTING, saveFailure);
            failSavingImport(EXISTING, NEW, NO_PASSWORD, saveFailure);
            failSavingImport(EXISTING, NEW, NEW, saveFailure);
            failSavingImport(EXISTING, NO_PASSWORD, EXISTING, saveFailure);
            failSavingImport(NO_PASSWORD, NEW, NO_PASSWORD, saveFailure);
            failSavingImport(NO_PASSWORD, NEW, EXISTING, saveFailure);
        }
    }

    @Test
    public void newWalletIsSavedWithPasswordGivenAfterFailedSave() throws Exception {
        for(String nextPassword : new String[] {NEW, EXISTING, NO_PASSWORD}) {
            for(SaveFailure saveFailure : SaveFailure.values()) {
                SignallingStorage storage = new SignallingStorage(new File(tempHome.toFile(), "new-" + System.nanoTime()));
                SettingsWalletForm form = new SettingsWalletForm(storage, new Wallet("settings", PolicyType.SINGLE_HD, ScriptType.P2WPKH), null);
                form.setWallet(seedWallet());
                //Deriving a key sets the salt for a new file, as on entering the password
                storage.getEncryptionKey(NEW);

                storage.saveFailure = saveFailure;
                Assertions.assertThrows(Exception.class, () -> apply(storage, form, NEW));
                Assertions.assertNull(storage.getEncryptionPubKey());
                apply(storage, form, nextPassword);
                assertReopens(storage, nextPassword, getXpubs(seedWallet()));
            }
        }
    }

    //A wallet that fails to be copied once, as where its history is updated on another thread while it is
    private static class HistoryUpdatedWallet extends Wallet {
        private int copiesToFailure;

        public HistoryUpdatedWallet() {
            super("settings");
        }

        @Override
        public Wallet copy(boolean includeHistory) {
            if(copiesToFailure > 0 && --copiesToFailure == 0) {
                throw new ConcurrentModificationException("Test failure");
            }

            return super.copy(includeHistory);
        }
    }

    //The same for a wallet whose labels are read
    private static class HistoryUpdatedTransaction extends BlockTransaction {
        private boolean failing;

        public HistoryUpdatedTransaction() {
            super(Sha256Hash.ZERO_HASH, 1, new Date(0), 0L, null);
        }

        @Override
        public String getLabel() {
            if(failing) {
                failing = false;
                throw new ConcurrentModificationException("Test failure");
            }

            return super.getLabel();
        }
    }

    private void assertPasswordAsItWas(SignallingStorage storage, SettingsWalletForm form, Map<String, List<String>> xpubs, boolean applyAgain) throws Exception {
        Assertions.assertEquals(pubKey(storage, EXISTING), storage.getEncryptionPubKey());
        walletsToUpdate.clear();
        if(applyAgain) {
            apply(storage, form, EXISTING, NEW);
        } else {
            storage.updateWallet(form.getMasterWallet());
        }
        assertReopens(storage, applyAgain ? NEW : EXISTING, xpubs);
    }

    private int failCopying(int index, boolean changeGapLimit, boolean applyAgain) throws Exception {
        for(int copies = 1; ; copies++) {
            HistoryUpdatedWallet masterWallet = new HistoryUpdatedWallet();
            seedWallet(masterWallet).addChildWallet(StandardAccount.ACCOUNT_1);
            Map<String, List<String>> xpubs = getXpubs(masterWallet);
            SignallingStorage storage = savedStorage(masterWallet, EXISTING);
            SettingsWalletForm form = new SettingsWalletForm(storage, getWallet(masterWallet, index), null);
            if(changeGapLimit) {
                form.gapLimitChanged(30);
            }

            masterWallet.copiesToFailure = copies;
            try {
                apply(storage, form, EXISTING, NEW);
                masterWallet.copiesToFailure = 0;
                assertReopens(storage, NEW, xpubs);
                return copies - 1;
            } catch(ConcurrentModificationException e) {
                assertPasswordAsItWas(storage, form, xpubs, applyAgain);
            }
        }
    }

    @Test
    public void historyUpdatedWhileCopyingLeavesPasswordAsItWas() throws Exception {
        for(int index = 0; index < 2; index++) {
            for(boolean changeGapLimit : new boolean[] {false, true}) {
                Assertions.assertTrue(failCopying(index, changeGapLimit, false) > 0);
                Assertions.assertTrue(failCopying(index, changeGapLimit, true) > 0);
            }
        }
    }

    @Test
    public void historyUpdatedWhileReadingLabelsLeavesPasswordAsItWas() throws Exception {
        for(boolean applyAgain : new boolean[] {false, true}) {
            Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1);
            Map<String, List<String>> xpubs = getXpubs(masterWallet);
            SignallingStorage storage = savedStorage(masterWallet, EXISTING);
            Wallet account = getWallet(masterWallet, 1);
            HistoryUpdatedTransaction transaction = new HistoryUpdatedTransaction();
            account.updateTransactions(Map.of(transaction.getHash(), transaction));
            SettingsWalletForm form = new SettingsWalletForm(storage, account, null);
            form.gapLimitChanged(30);

            transaction.failing = true;
            Assertions.assertThrows(ConcurrentModificationException.class, () -> apply(storage, form, EXISTING, NEW));
            assertPasswordAsItWas(storage, form, xpubs, applyAgain);
        }
    }

    //The password changed in the settings of the master wallet fails to be written, and that of an account is then saved with the new password
    private void saveAccountAfterUnwrittenPasswordChange(String existingPassword, String newPassword, boolean changeGapLimit) throws Exception {
        Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1, StandardAccount.ACCOUNT_2);
        Map<String, List<String>> xpubs = getXpubs(masterWallet);
        SignallingStorage storage = savedStorage(masterWallet, existingPassword);
        SettingsWalletForm masterForm = new SettingsWalletForm(storage, masterWallet, null);
        SettingsWalletForm accountForm = new SettingsWalletForm(storage, getWallet(masterWallet, 1), null);

        CountDownLatch failed = new CountDownLatch(1);
        Object subscriber = new Object() {
            @Subscribe
            public void walletPasswordChangeFailed(WalletPasswordChangeFailedEvent event) {
                failed.countDown();
            }
        };
        Set<PosixFilePermission> permissions;
        try {
            permissions = Files.getPosixFilePermissions(tempHome);
        } catch(UnsupportedOperationException e) {
            throw Assumptions.<RuntimeException>abort("POSIX permissions are not supported: " + e.getMessage());
        }

        EventManager.get().register(subscriber);
        Files.setPosixFilePermissions(tempHome, PosixFilePermissions.fromString("r-x------"));
        try {
            Assumptions.assumeFalse(Files.isWritable(tempHome), "folder permissions are not enforced for this user");
            masterForm.changeEncryptionAndSave(storage.getEncryptionPubKey(), key(storage, existingPassword), pubKey(storage, newPassword), key(storage, newPassword), false);
            storage.updateWallet(masterWallet);
            Assertions.assertTrue(failed.await(20, TimeUnit.SECONDS), "the password change did not fail");
        } finally {
            Files.setPosixFilePermissions(tempHome, permissions);
            EventManager.get().unregister(subscriber);
        }
        walletsToUpdate.clear();

        accountForm.getWallet().getKeystores().getFirst().setLabel("Renamed");
        if(changeGapLimit) {
            accountForm.gapLimitChanged(30);
        }
        apply(storage, accountForm, newPassword);

        Wallet reopened = assertReopens(storage, newPassword, xpubs);
        Assertions.assertEquals("Renamed", getKeystore(reopened, 1).getLabel());
        Assertions.assertEquals(changeGapLimit ? 30 : 20, getWallet(reopened, 1).getGapLimit());
    }

    @Test
    public void accountSavedAfterUnwrittenPasswordChangeLeavesAWalletThatOpens() throws Exception {
        for(boolean changeGapLimit : new boolean[] {false, true}) {
            saveAccountAfterUnwrittenPasswordChange(EXISTING, NEW, changeGapLimit);
            saveAccountAfterUnwrittenPasswordChange(NO_PASSWORD, NEW, changeGapLimit);
            saveAccountAfterUnwrittenPasswordChange(EXISTING, NO_PASSWORD, changeGapLimit);
        }
    }

    @Test
    public void accountsDiscoveredAfterPasswordIsRemovedLeaveMasterUnencrypted() throws Exception {
        Wallet masterWallet = walletWithAccounts(StandardAccount.ACCOUNT_1);
        Map<String, List<String>> xpubs = getXpubs(masterWallet);
        SignallingStorage storage = savedStorage(masterWallet, EXISTING);
        SettingsWalletForm form = new SettingsWalletForm(storage, masterWallet, null);
        ECKey discoveryPubKey = pubKey(storage, EXISTING);
        Key discoveryKey = key(storage, EXISTING);
        apply(storage, form, EXISTING, NO_PASSWORD);

        //As on completing discovery with the key it was started with
        if(form.decryptMasterWallet(masterWallet, discoveryPubKey, discoveryKey)) {
            masterWallet.encrypt(discoveryKey);
        }
        Assertions.assertFalse(masterWallet.isEncrypted());

        form.gapLimitChanged(30);
        apply(storage, form, NO_PASSWORD);
        assertReopens(storage, NO_PASSWORD, xpubs);
    }
}
