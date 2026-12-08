package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.wallet.WalletModel;

public class Goldfish extends SpecterDIY {
    @Override
    public String getName() {
        return "Goldfish";
    }

    @Override
    public String getKeystoreImportDescription(int account) {
        return "Import QR created on your Goldfish by selecting Connect wallet once you have loaded your seed. For multisig, select Wallet options, Multisig, then Show my key.";
    }

    @Override
    public WalletModel getWalletModel() {
        return WalletModel.GOLDFISH;
    }

    @Override
    public boolean isFileFormatAvailable() {
        return false;
    }
}
