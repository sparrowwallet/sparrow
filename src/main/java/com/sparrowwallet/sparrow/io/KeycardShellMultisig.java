package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletModel;

import java.io.InputStream;

public class KeycardShellMultisig extends ColdcardMultisig {
    @Override
    public String getName() {
        return "Keycard Shell Multisig";
    }

    @Override
    public WalletModel getWalletModel() {
        return WalletModel.KEYCARD_SHELL;
    }

    @Override
    public Keystore getKeystore(PolicyType policyType, ScriptType scriptType, InputStream inputStream, String password) throws ImportException {
        Keystore keystore = super.getKeystore(policyType, scriptType, inputStream, password);
        keystore.setLabel("Keycard Shell");
        keystore.setWalletModel(getWalletModel());

        return keystore;
    }

    @Override
    public Wallet importWallet(InputStream inputStream, String password) throws ImportException {
        Wallet wallet = super.importWallet(inputStream, password);
        for(Keystore keystore : wallet.getKeystores()) {
            keystore.setLabel(keystore.getLabel().replace("Coldcard", "Keycard Shell"));
            keystore.setWalletModel(getWalletModel());
        }

        return wallet;
    }

    @Override
    public String getKeystoreImportDescription(int account) {
        return "Import QR created on your Keycard Shell by selecting Connect software wallet > Bitcoin MultiSig";
    }

    @Override
    public String getWalletImportDescription() {
        return "Import QR created on your Keycard Shell by selecting Addresses > Bitcoin multisig > Export multisig.";
    }

    @Override
    public String getWalletExportDescription() {
        return "Export QR that can be read by your Keycard Shell using Addresses > Bitcoin multisig > Import multisig.";
    }

    @Override
    public boolean isFileFormatAvailable() {
        return false;
    }

    @Override
    public boolean isWalletImportFileFormatAvailable() {
        return false;
    }

    @Override
    public boolean isWalletExportFile() {
        return false;
    }
}
