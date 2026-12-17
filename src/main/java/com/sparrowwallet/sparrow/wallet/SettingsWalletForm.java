package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.Key;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.MasterPrivateExtendedKey;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.io.StorageException;
import javafx.beans.property.BooleanProperty;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * This class extends WalletForm to allow rollback of wallet changes. It is used exclusively by SettingsController for this purpose.
 * Note it should not be registered to listen for events - this will cause double wallet updates.
 */
public class SettingsWalletForm extends WalletForm {
    private Wallet walletCopy;
    private final WalletForm appWalletForm;

    public SettingsWalletForm(Storage storage, Wallet currentWallet, WalletForm appWalletForm) {
        super(storage, currentWallet);
        this.walletCopy = copyWallet(currentWallet);
        this.appWalletForm = appWalletForm;
        disposeRefreshNodes();
    }

    @Override
    public Wallet getWallet() {
        return walletCopy;
    }

    @Override
    public void setWallet(Wallet wallet) {
        //An account replaced in settings takes the place of the one in the master copy, so that changes made to the master copy's accounts reach it
        if(!wallet.isMasterWallet() && walletCopy != null && !walletCopy.isMasterWallet() && wallet.getMasterWallet() == walletCopy.getMasterWallet()) {
            List<Wallet> childWallets = wallet.getMasterWallet().getChildWallets();
            for(int i = 0; i < childWallets.size(); i++) {
                if(childWallets.get(i) == walletCopy) {
                    childWallets.set(i, wallet);
                }
            }
        }

        this.walletCopy = wallet;
    }

    //An account is copied as the child of a copy of its master wallet, rather than as a copy of its own, so that a change made to the master copy and
    //its accounts, such as encrypting them all, also applies to it
    private static Wallet copyWallet(Wallet wallet) {
        if(wallet.isMasterWallet()) {
            return wallet.copy();
        }

        Wallet masterWalletCopy = wallet.getMasterWallet().copy();
        int childIndex = wallet.getMasterWallet().getChildWallets().indexOf(wallet);
        return masterWalletCopy.getChildWallets().get(childIndex);
    }

    public WalletForm getAppWalletForm() {
        return appWalletForm;
    }

    @Override
    public boolean isLocked() {
        return appWalletForm.isLocked();
    }

    @Override
    public BooleanProperty lockedProperty() {
        return appWalletForm.lockedProperty();
    }

    @Override
    public void setLocked(boolean locked) {
        appWalletForm.setLocked(locked);
    }

    @Override
    public void revert() {
        this.walletCopy = copyWallet(super.getWallet());
    }

    @Override
    public void saveAndRefresh() throws IOException, StorageException {
        saveAndRefresh(getStorage().getEncryptionPubKey(), false);
    }

    private void saveAndRefresh(ECKey encryptionPubKey, boolean deleteBackups) throws IOException, StorageException {
        //The history of the open wallets may be updated while it is read, which fails, so all that is needed of it is read before the key of the file is set
        Wallet pastWallet = copyWallet(wallet);
        Wallet pastMasterWallet = pastWallet.isMasterWallet() ? pastWallet : pastWallet.getMasterWallet();

        if(isRefreshNecessary(wallet, walletCopy)) {
            boolean addressChange = isAddressChange();

            if(wallet.isValid()) {
                //Clear transaction history cache before we clear the nodes
                AppServices.clearTransactionHistoryCache(wallet);
            }

            //Clear node tree, detaching and saving any labels from the existing wallet
            walletCopy.clearNodes(wallet);

            //Retrieve master or child wallets from current active wallet before overwriting
            Wallet existingWallet = wallet;
            Wallet masterWallet = wallet.isMasterWallet() ? null : wallet.getMasterWallet();
            Integer childIndex = wallet.isMasterWallet() ? null : wallet.getMasterWallet().getChildWallets().indexOf(wallet);
            List<Wallet> childWallets = wallet.getChildWallets();

            //Replace the SettingsWalletForm wallet reference - note that this reference is only shared with the WalletForm wallet with WalletAddressesChangedEvent below
            wallet = walletCopy.copy();

            //Restore bidirectional links between original master or child wallets
            if(wallet.isMasterWallet()) {
                wallet.setChildWallets(childWallets);
                wallet.getChildWallets().forEach(childWallet -> childWallet.setMasterWallet(wallet));
            } else if(masterWallet != null && childIndex != null) {
                wallet.setMasterWallet(masterWallet);
                masterWallet.getChildWallets().set(childIndex, wallet);
            }

            ECKey existingPubKey = getStorage().getEncryptionPubKey();
            getStorage().setEncryptionPubKey(encryptionPubKey, deleteBackups);

            try {
                save();
            } catch(IOException | StorageException | RuntimeException e) {
                //The other wallets in the file are still encrypted with the existing key, so it remains the key of the file
                wallet = existingWallet;
                if(wallet.isMasterWallet()) {
                    wallet.getChildWallets().forEach(childWallet -> childWallet.setMasterWallet(wallet));
                } else if(masterWallet != null && childIndex != null) {
                    masterWallet.getChildWallets().set(childIndex, wallet);
                }

                getStorage().setEncryptionPubKey(existingPubKey);
                throw e;
            }

            EventManager.get().post(new WalletAddressesChangedEvent(wallet, addressChange ? null : pastWallet, getWalletId()));

            //A password changed along with a change needing a refresh must still reach the keystores the save above does not write
            postEncryptionChangedKeystores(pastMasterWallet);
        } else {
            getStorage().setEncryptionPubKey(encryptionPubKey, deleteBackups);

            List<Keystore> labelChangedKeystores = getLabelChangedKeystores(wallet, walletCopy);
            if(!labelChangedKeystores.isEmpty()) {
                EventManager.get().post(new KeystoreLabelsChangedEvent(wallet, pastWallet, getWalletId(), labelChangedKeystores));
            }

            if(!Objects.equals(wallet.getWatchLast(), walletCopy.getWatchLast())) {
                EventManager.get().post(new WalletWatchLastChangedEvent(wallet, pastWallet, getWalletId(), walletCopy.getWatchLast()));
            }

            List<Keystore> encryptionChangedKeystores = postEncryptionChangedKeystores(pastMasterWallet);

            if(labelChangedKeystores.isEmpty() && encryptionChangedKeystores.isEmpty()) {
                //Can only be a wallet password change on a wallet without private keys
                EventManager.get().post(new WalletPasswordChangedEvent(wallet, pastWallet, getWalletId()));
            }
        }
    }

    //Posts the keystores of the master wallet and its accounts whose encryption the copy changed, returning those of the master wallet
    private List<Keystore> postEncryptionChangedKeystores(Wallet pastMasterWallet) {
        Wallet masterWallet = getMasterWallet();
        Wallet masterWalletCopy = walletCopy.isMasterWallet() ? walletCopy : walletCopy.getMasterWallet();
        List<Keystore> encryptionChangedKeystores = getEncryptionChangedKeystores(masterWallet, masterWalletCopy);
        if(!encryptionChangedKeystores.isEmpty()) {
            EventManager.get().post(new KeystoreEncryptionChangedEvent(masterWallet, pastMasterWallet, getStorage().getWalletId(masterWallet), encryptionChangedKeystores));
        }

        for(Wallet childWallet : masterWallet.getChildWallets()) {
            Wallet childWalletCopy = masterWalletCopy.getChildWallet(childWallet.getName());
            if(childWalletCopy != null) {
                List<Keystore> childEncryptionChangedKeystores = getEncryptionChangedKeystores(childWallet, childWalletCopy);
                if(!childEncryptionChangedKeystores.isEmpty()) {
                    EventManager.get().post(new KeystoreEncryptionChangedEvent(childWallet, pastMasterWallet.getChildWallet(childWallet.getName()),
                            getStorage().getWalletId(childWallet), childEncryptionChangedKeystores));
                }
            }
        }

        return encryptionChangedKeystores;
    }

    //Returns true for any change, other than a keystore label change, to trigger a full wallet refresh
    //Even though this is not strictly necessary for some changes, it it better to refresh on saving so background transaction history updates on the old wallet have no effect/are not lost
    private boolean isRefreshNecessary(Wallet original, Wallet changed) {
        if(!original.isValid() || !changed.isValid()) {
            return true;
        }

        if(isAddressChange(original, changed)) {
            return true;
        }

        for(int i = 0; i < original.getKeystores().size(); i++) {
            Keystore originalKeystore = original.getKeystores().get(i);
            Keystore changedKeystore = changed.getKeystores().get(i);

            if(originalKeystore.getSource() != changedKeystore.getSource()) {
                return true;
            }

            if(originalKeystore.getWalletModel() != changedKeystore.getWalletModel()) {
                return true;
            }

            if((originalKeystore.getSeed() == null && changedKeystore.getSeed() != null) || (originalKeystore.getSeed() != null && changedKeystore.getSeed() == null)) {
                return true;
            }

            if((originalKeystore.getMasterPrivateExtendedKey() == null && changedKeystore.getMasterPrivateExtendedKey() != null) || (originalKeystore.getMasterPrivateExtendedKey() != null && changedKeystore.getMasterPrivateExtendedKey() == null)) {
                return true;
            }
        }

        if(original.getGapLimit() != changed.getGapLimit()) {
            return true;
        }

        if(!Objects.equals(original.getBirthDate(), changed.getBirthDate())) {
            return true;
        }

        return false;
    }

    protected boolean isAddressChange() {
        return isAddressChange(wallet, walletCopy);
    }

    private boolean isAddressChange(Wallet original, Wallet changed) {
        if(original.getPolicyType() != changed.getPolicyType()) {
            return true;
        }

        if(original.getScriptType() != changed.getScriptType()) {
            return true;
        }

        //TODO: Determine if Miniscript has changed for custom policies

        if(!Objects.equals(getNumSignaturesRequired(original.getDefaultPolicy()), getNumSignaturesRequired(changed.getDefaultPolicy()))) {
            return true;
        }

        if(original.getKeystores().size() != changed.getKeystores().size()) {
            return true;
        }

        for(int i = 0; i < original.getKeystores().size(); i++) {
            Keystore originalKeystore = original.getKeystores().get(i);
            Keystore changedKeystore = changed.getKeystores().get(i);

            if(!Objects.equals(originalKeystore.getKeyDerivation(), changedKeystore.getKeyDerivation())) {
                return true;
            }

            if(!Objects.equals(originalKeystore.getExtendedPublicKey(), changedKeystore.getExtendedPublicKey())) {
                return true;
            }

            if(!Objects.equals(originalKeystore.getSilentPaymentScanAddress(), changedKeystore.getSilentPaymentScanAddress())) {
                return true;
            }
        }

        return false;
    }

    private Integer getNumSignaturesRequired(Policy policy) {
        return policy == null ? null : policy.getNumSignaturesRequired();
    }

    private List<Keystore> getLabelChangedKeystores(Wallet original, Wallet changed) {
        List<Keystore> changedKeystores = new ArrayList<>();
        for(int i = 0; i < original.getKeystores().size(); i++) {
            Keystore originalKeystore = original.getKeystores().get(i);
            Keystore changedKeystore = changed.getKeystores().get(i);

            if(!Objects.equals(originalKeystore.getLabel(), changedKeystore.getLabel())) {
                originalKeystore.setLabel(changedKeystore.getLabel());
                changedKeystores.add(originalKeystore);
            }
        }

        return changedKeystores;
    }

    private List<Keystore> getEncryptionChangedKeystores(Wallet original, Wallet changed) {
        List<Keystore> changedKeystores = new ArrayList<>();
        //A wallet whose keystores were replaced may have a different number of them
        for(int i = 0; i < Math.min(original.getKeystores().size(), changed.getKeystores().size()); i++) {
            Keystore originalKeystore = original.getKeystores().get(i);
            Keystore changedKeystore = changed.getKeystores().get(i);

            if(originalKeystore.hasSeed() && changedKeystore.hasSeed()) {
                if(!Objects.equals(originalKeystore.getSeed().getEncryptedData(), changedKeystore.getSeed().getEncryptedData())) {
                    DeterministicSeed changedSeed = changedKeystore.getSeed().copy();
                    changedSeed.setId(originalKeystore.getSeed().getId());
                    originalKeystore.setSeed(changedSeed);
                    changedKeystores.add(originalKeystore);
                }
            }

            if(originalKeystore.hasMasterPrivateExtendedKey() && changedKeystore.hasMasterPrivateExtendedKey()) {
                if(!Objects.equals(originalKeystore.getMasterPrivateExtendedKey().getEncryptedData(), changedKeystore.getMasterPrivateExtendedKey().getEncryptedData())) {
                    MasterPrivateExtendedKey changedMpek = changedKeystore.getMasterPrivateExtendedKey().copy();
                    changedMpek.setId(originalKeystore.getMasterPrivateExtendedKey().getId());
                    originalKeystore.setMasterPrivateExtendedKey(changedMpek);
                    changedKeystores.add(originalKeystore);
                }
            }
        }

        return changedKeystores;
    }

    /**
     * Changes the encryption of the copies held here of all the wallets in the wallet file, and saves them with the key given. The copies are first brought up to date
     * with the open wallets, as accounts may have been added and other settings saved since they were taken. Doing so would undo a decryption already made, so both keys
     * are provided together. If an exception is thrown the open wallets, the settings edited here and the key of the file are as they were.
     *
     * @param existingPubKey the key of the wallet file when the password was requested
     * @param existingKey the key to decrypt the keystores with if the password is being changed, otherwise null
     * @param newPubKey the key to save the wallet file with
     * @param newKey the key to encrypt the keystores with, or null for no password
     */
    public void changeEncryptionAndSave(ECKey existingPubKey, Key existingKey, ECKey newPubKey, Key newKey, boolean deleteBackups) throws IOException, StorageException {
        if(!Objects.equals(existingPubKey, getStorage().getEncryptionPubKey())) {
            throw new StorageException("The wallet password was changed elsewhere while it was being entered here. Apply the change again.");
        }

        updateKeystoreEncryption();
        updateOtherWallets();

        Wallet masterWalletCopy = walletCopy.isMasterWallet() ? walletCopy : walletCopy.getMasterWallet();
        List<Wallet> walletCopies = masterWalletCopy.getAllWallets();
        List<Keystore> existingKeystores = walletCopy.getKeystores().stream().map(Keystore::copy).toList();
        try {
            if(existingKey != null) {
                walletCopies.forEach(copy -> copy.decrypt(existingKey));
            }

            if(newKey != null) {
                walletCopies.forEach(copy -> copy.encrypt(newKey));
            }

            saveAndRefresh(newPubKey, deleteBackups);
        } catch(IOException | StorageException | RuntimeException e) {
            //A seed imported here is not yet in the open wallet, so cannot be taken from it when another password is given
            for(int i = 0; i < existingKeystores.size(); i++) {
                walletCopy.getKeystores().get(i).setSeed(existingKeystores.get(i).getSeed());
                walletCopy.getKeystores().get(i).setMasterPrivateExtendedKey(existingKeystores.get(i).getMasterPrivateExtendedKey());
            }
            updateOtherWallets();
            throw e;
        }
    }

    /**
     * Decrypts the open master wallet with a key derived earlier, unless the password of the wallet file has been changed since. Encrypting with that key again would then leave
     * the wallet encrypted with a key that is not that of the file.
     *
     * @return true if the wallet was decrypted
     */
    public boolean decryptMasterWallet(Wallet masterWallet, ECKey encryptionPubKey, Key key) {
        if(!encryptionPubKey.equals(getStorage().getEncryptionPubKey())) {
            return false;
        }

        masterWallet.decrypt(key);
        return true;
    }

    /**
     * Takes the seeds and master private keys of the open wallet as they are now encrypted, leaving any imported here and not yet saved. The keystores may have been reordered
     * here, so each is matched by its master fingerprint.
     */
    public void updateKeystoreEncryption() {
        for(Keystore keystoreCopy : walletCopy.getKeystores()) {
            for(Keystore keystore : wallet.getKeystores()) {
                if(hasSameSeed(keystore, keystoreCopy)) {
                    keystoreCopy.setSeed(keystore.getSeed().copy());
                    break;
                } else if(hasSameMasterPrivateExtendedKey(keystore, keystoreCopy)) {
                    keystoreCopy.setMasterPrivateExtendedKey(keystore.getMasterPrivateExtendedKey().copy());
                    break;
                }
            }
        }
    }

    private static boolean hasSameSeed(Keystore keystore, Keystore keystoreCopy) {
        return keystore.hasSeed() && keystoreCopy.hasSeed() && keystore.getSeed().getType() == keystoreCopy.getSeed().getType() && hasSameMasterFingerprint(keystore, keystoreCopy);
    }

    private static boolean hasSameMasterPrivateExtendedKey(Keystore keystore, Keystore keystoreCopy) {
        return keystore.hasMasterPrivateExtendedKey() && keystoreCopy.hasMasterPrivateExtendedKey() && hasSameMasterFingerprint(keystore, keystoreCopy);
    }

    private static boolean hasSameMasterFingerprint(Keystore keystore, Keystore keystoreCopy) {
        return keystore.getKeyDerivation() != null && keystoreCopy.getKeyDerivation() != null && keystore.getKeyDerivation().getMasterFingerprint() != null
                && keystore.getKeyDerivation().getMasterFingerprint().equals(keystoreCopy.getKeyDerivation().getMasterFingerprint());
    }

    //Takes new copies of the other wallets in the wallet file, keeping the copy of the wallet edited here
    private void updateOtherWallets() {
        if(walletCopy.isMasterWallet()) {
            List<Wallet> childWalletCopies = new ArrayList<>();
            for(Wallet childWallet : wallet.getChildWallets()) {
                Wallet childWalletCopy = childWallet.copy();
                childWalletCopy.setMasterWallet(walletCopy);
                childWalletCopies.add(childWalletCopy);
            }
            walletCopy.setChildWallets(childWalletCopies);
        } else {
            Wallet masterWalletCopy = wallet.getMasterWallet().copy();
            masterWalletCopy.getChildWallets().set(wallet.getMasterWallet().getChildWallets().indexOf(wallet), walletCopy);
            walletCopy.setMasterWallet(masterWalletCopy);
        }
    }

    public void gapLimitChanged(int gapLimit) {
        walletCopy.setGapLimit(gapLimit);
    }
}
