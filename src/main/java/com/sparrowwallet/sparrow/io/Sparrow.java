package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.IOUtils;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.MnemonicException;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletModel;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.AppServices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

public class Sparrow implements WalletImport, WalletExport {
    private static final Logger log = LoggerFactory.getLogger(Sparrow.class);

    @Override
    public String getName() {
        return "Sparrow";
    }

    @Override
    public WalletModel getWalletModel() {
        return WalletModel.SPARROW;
    }

    @Override
    public void exportWallet(Wallet wallet, OutputStream outputStream, String password) throws ExportException {
        File tempDir = null;
        try {
            Wallet exportedWallet = !wallet.isMasterWallet() ? wallet.getMasterWallet() : wallet;
            PersistenceType persistenceType = PersistenceType.DB;
            Persistence persistence = persistenceType.getInstance();
            Storage storage = AppServices.get().getOpenWallets().get(exportedWallet);
            tempDir = Files.createTempDirectory("sparrow").toFile();
            File tempFile = new File(tempDir, exportedWallet.getName() + "." + persistenceType.getExtension());
            Storage tempStorage = new Storage(persistence, tempFile);
            tempStorage.setKeyDeriver(storage.getKeyDeriver());
            tempStorage.setEncryptionPubKey(storage.getEncryptionPubKey());

            Wallet copy = exportedWallet.copy();
            tempStorage.saveWallet(copy);
            for(Wallet childWallet : copy.getChildWallets()) {
                tempStorage.saveWallet(childWallet);
            }
            for(Wallet skippedWallet : storage.getSkippedNestedWallets()) {
                if(copy.getChildWallet(skippedWallet.getName()) == null) {
                    tempStorage.saveWallet(skippedWallet.copy());
                }
            }
            persistence.close();
            Files.copy(tempStorage.getWalletFile().toPath(), outputStream);
            outputStream.flush();
        } catch(Exception e) {
            log.error("Error exporting Sparrow wallet file", e);
            throw new ExportException("Error exporting Sparrow wallet file", e);
        } finally {
            deleteTempDirectory(tempDir);
        }
    }

    @Override
    public String getWalletExportDescription() {
        return "Exports your Sparrow wallet file, which can be imported into another Sparrow instance running on any supported platform. If the wallet is encrypted, the same password is used to encrypt the exported file.";
    }

    @Override
    public String getExportFileExtension(Wallet wallet) {
        return PersistenceType.DB.getExtension();
    }

    @Override
    public boolean isWalletExportScannable() {
        return false;
    }

    @Override
    public boolean walletExportRequiresDecryption() {
        return false;
    }

    @Override
    public boolean isEncrypted(File file) {
        return Storage.isEncrypted(file);
    }

    @Override
    public String getWalletImportDescription() {
        return "Imports an exported Sparrow wallet file into Sparrow's wallets folder.";
    }

    @Override
    public Wallet importWallet(InputStream inputStream, String password) throws ImportException {
        Storage storage = null;
        File tempDir = null;
        try {
            tempDir = Files.createTempDirectory("sparrow").toFile();
            File tempFile = new File(tempDir, "sparrow");
            Files.copy(inputStream, tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            PersistenceType persistenceType = Storage.detectPersistenceType(tempFile);
            persistenceType = (persistenceType == null ? PersistenceType.JSON : persistenceType);
            if(persistenceType != PersistenceType.JSON || !isEncrypted(tempFile)) {
                File tempTypedFile = new File(tempFile.getParentFile(), tempFile.getName() + "." + persistenceType.getExtension());
                tempFile.renameTo(tempTypedFile);
                tempFile = tempTypedFile;
            }

            storage = new Storage(persistenceType, tempFile);
            Wallet wallet;
            if(!isEncrypted(tempFile)) {
                wallet = storage.loadUnencryptedWallet().getWallet();
            } else {
                WalletAndKey walletAndKey = storage.loadEncryptedWallet(password);
                wallet = walletAndKey.getWallet();
                wallet.decrypt(walletAndKey.getKey());
                for(Map.Entry<WalletAndKey, Storage> entry : walletAndKey.getChildWallets().entrySet()) {
                    entry.getKey().getWallet().decrypt(entry.getKey().getKey());
                }
            }

            storage.restorePublicKeysFromSeed(wallet, null);
            for(Wallet childWallet : wallet.getChildWallets()) {
                storage.restorePublicKeysFromSeed(childWallet, null);
            }

            for(Wallet importedWallet : Stream.concat(Stream.of(wallet), wallet.getChildWallets().stream()).toList()) {
                for(WalletNode purposeNode : importedWallet.getPurposeNodes()) {
                    purposeNode.setAddress(null);
                    for(WalletNode addressNode : purposeNode.getChildren()) {
                        addressNode.setAddress(null);
                    }
                }
            }

            for(Wallet importedWallet : Stream.concat(Stream.of(wallet), wallet.getChildWallets().stream()).toList()) {
                if(!isPassphraseOfHistory(importedWallet)) {
                    throw new ImportException("The passphrase entered is not the one this wallet was used with. Check the passphrase, and import the wallet again.");
                }
            }

            //The history is retrieved from the server again, and the address nodes are those of the keystores
            for(Wallet importedWallet : Stream.concat(Stream.of(wallet), wallet.getChildWallets().stream()).toList()) {
                if(!importedWallet.isNested()) {
                    importedWallet.clearHistory();
                    importedWallet.getSilentPaymentAddresses().clear();
                }
                resetNodes(importedWallet);
            }

            return wallet;
        } catch(IOException | StorageException | MnemonicException e) {
            throw new ImportException("Error importing Sparrow wallet", e);
        } finally {
            if(storage != null) {
                storage.closeAndWait();
            }

            deleteTempDirectory(tempDir);
        }
    }

    /**
     * Compares the addresses derived with a passphrase entered during the import to the outputs recorded for them, including those of nested wallets as their keys are taken from this wallet.
     *
     * @return false if there are recorded outputs and none are paid to the address they are recorded for
     */
    private static boolean isPassphraseOfHistory(Wallet wallet) {
        if(wallet.isNested() || !wallet.isValid() || wallet.getKeystores().stream().noneMatch(Keystore::needsPassphrase)) {
            return true;
        }

        boolean compared = false;
        for(Wallet historyWallet : Stream.concat(Stream.of(wallet), wallet.getChildWallets().stream().filter(childWallet -> childWallet.isNested() && childWallet.isValid())).toList()) {
            for(WalletNode purposeNode : historyWallet.getPurposeNodes()) {
                for(WalletNode addressNode : purposeNode.getChildren()) {
                    for(BlockTransactionHashIndex output : addressNode.getTransactionOutputs()) {
                        BlockTransaction blockTransaction = historyWallet.getTransactions().get(output.getHash());
                        if(blockTransaction != null && blockTransaction.getTransaction() != null && output.getIndex() < blockTransaction.getTransaction().getOutputs().size()) {
                            if(blockTransaction.getTransaction().getOutputs().get((int)output.getIndex()).getScript().equals(addressNode.getOutputScript())) {
                                return true;
                            }
                            compared = true;
                        }
                    }
                }
            }
        }

        return !compared;
    }

    /**
     * Keeps only the address nodes on the receive and change chains with their labels, and adds any missing between them. An index further past the previous one than the gap limit is not kept,
     * and its label is detached to return when the address is next derived.
     */
    private static void resetNodes(Wallet wallet) {
        List<String> purposePaths = KeyPurpose.DEFAULT_PURPOSES.stream().map(keyPurpose -> new WalletNode(wallet, keyPurpose).getDerivationPath()).toList();
        wallet.getPurposeNodes().removeIf(purposeNode -> !purposePaths.contains(purposeNode.getDerivationPath()));

        for(WalletNode purposeNode : wallet.getPurposeNodes()) {
            Set<WalletNode> addressNodes = purposeNode.getChildren();
            addressNodes.removeIf(node -> !new WalletNode(wallet, purposeNode.getKeyPurpose(), node.getIndex()).getDerivationPath().equals(node.getDerivationPath()));
            addressNodes.forEach(addressNode -> addressNode.getChildren().clear());

            if(wallet.getPolicyType() != PolicyType.SINGLE_SP) {
                int lookahead = Math.max(Wallet.DEFAULT_LOOKAHEAD, wallet.getGapLimit());
                int lastIndex = -1;
                for(Iterator<WalletNode> iter = addressNodes.iterator(); iter.hasNext(); ) {
                    WalletNode addressNode = iter.next();
                    int index = addressNode.getIndex();
                    if(index > (long)lastIndex + lookahead) {
                        if(wallet.isValid() && addressNode.getLabel() != null && !addressNode.getLabel().isEmpty()) {
                            wallet.getDetachedLabels().put(addressNode.getAddress().toString(), addressNode.getLabel());
                        }
                        iter.remove();
                    } else {
                        lastIndex = index;
                    }
                }

                if(lastIndex >= 0) {
                    purposeNode.fillToIndex(wallet, lastIndex);
                }
            }
        }
    }

    private void deleteTempDirectory(File tempDir) {
        if(tempDir != null) {
            File[] tempFiles = tempDir.listFiles();
            if(tempFiles != null) {
                for(File file : tempFiles) {
                    IOUtils.secureDelete(file);
                }
            }

            tempDir.delete();
        }
    }

    @Override
    public boolean isWalletImportScannable() {
        return false;
    }

    @Override
    public boolean exportsAllWallets() {
        return true;
    }
}
