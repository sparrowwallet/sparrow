package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.IOUtils;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.OutputDescriptor;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ColdcardMultisig implements WalletImport, KeystoreFileImport, WalletExport {
    private static final Logger log = LoggerFactory.getLogger(ColdcardMultisig.class);
    private static final Pattern POLICY_PATTERN = Pattern.compile("([0-9]+)\\s+of\\s+([0-9]+)", Pattern.CASE_INSENSITIVE);

    @Override
    public String getName() {
        return "Coldcard Multisig";
    }

    @Override
    public WalletModel getWalletModel() {
        return WalletModel.COLDCARD;
    }

    @Override
    public Keystore getKeystore(PolicyType policyType, ScriptType scriptType, InputStream inputStream, String password) throws ImportException {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            inputStream.transferTo(baos);
            InputStream firstClone = new ByteArrayInputStream(baos.toByteArray());
            InputStream secondClone = new ByteArrayInputStream(baos.toByteArray());

            Keystore keystore;
            try {
                keystore = getKeystoreMultisig(policyType, scriptType, firstClone, password);
            } catch(Exception e) {
                try {
                    keystore = getKeystoreSinglesig(policyType, scriptType, secondClone, password);
                } catch(ImportException singlesigException) {
                    //The multisig fields for this script type were present but invalid, so the multisig error is the relevant one
                    if(e instanceof IllegalArgumentException) {
                        throw new ImportException("Error importing keystore for " + scriptType, e);
                    }
                    throw singlesigException;
                }
            }

            return keystore;
        } catch(IOException e) {
            throw new ImportException("Error importing keystore for " + scriptType, e);
        }
    }

    private Keystore getKeystoreSinglesig(PolicyType policyType, ScriptType scriptType, InputStream inputStream, String password) throws ImportException {
        ColdcardSinglesig coldcardSinglesig = new ColdcardSinglesig();
        return coldcardSinglesig.getKeystore(policyType, scriptType, inputStream, password);
    }

    public Keystore getKeystoreMultisig(PolicyType policyType, ScriptType scriptType, InputStream inputStream, String password) throws ImportException {
        InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8);
        ColdcardKeystore cck = JsonPersistence.getGson().fromJson(reader, ColdcardKeystore.class);

        Keystore keystore = new Keystore("Coldcard");
        keystore.setSource(KeystoreSource.HW_AIRGAPPED);
        keystore.setWalletModel(getWalletModel());

        try {
            if(cck.xpub != null && cck.path != null) {
                ExtendedKey.Header header = ExtendedKey.Header.fromExtendedKey(cck.xpub);
                if(header.getDefaultScriptType() != scriptType) {
                    throw new ImportException("This wallet's script type (" + scriptType + ") does not match the " + getName() + " script type (" + header.getDefaultScriptType() + ")");
                }
                keystore.setKeyDerivation(new KeyDerivation(cck.xfp, cck.path, true));
                keystore.setExtendedPublicKey(getExtendedPublicKey(cck.xpub));
            } else if(scriptType.equals(ScriptType.P2SH)) {
                keystore.setKeyDerivation(new KeyDerivation(cck.xfp, cck.p2sh_deriv, true));
                keystore.setExtendedPublicKey(getExtendedPublicKey(cck.p2sh));
            } else if(scriptType.equals(ScriptType.P2SH_P2WSH)) {
                keystore.setKeyDerivation(new KeyDerivation(cck.xfp, cck.p2wsh_p2sh_deriv != null ? cck.p2wsh_p2sh_deriv : cck.p2sh_p2wsh_deriv, true));
                keystore.setExtendedPublicKey(getExtendedPublicKey(cck.p2wsh_p2sh != null ? cck.p2wsh_p2sh : cck.p2sh_p2wsh));
            } else if(scriptType.equals(ScriptType.P2WSH)) {
                keystore.setKeyDerivation(new KeyDerivation(cck.xfp, cck.p2wsh_deriv, true));
                keystore.setExtendedPublicKey(getExtendedPublicKey(cck.p2wsh));
            } else {
                throw new ImportException("Correct derivation not found for script type: " + scriptType);
            }
        } catch(NullPointerException e) {
            throw new ImportException("Correct derivation not found for script type: " + scriptType);
        }

        return keystore;
    }

    private static class ColdcardKeystore {
        public String p2sh_deriv;
        public String p2sh;
        public String p2wsh_p2sh_deriv;
        public String p2wsh_p2sh;
        public String p2sh_p2wsh_deriv;
        public String p2sh_p2wsh;
        public String p2wsh_deriv;
        public String p2wsh;
        public String xpub;
        public String path;
        public String xfp;
    }

    @Override
    public String getKeystoreImportDescription(int account) {
        return "Import file or QR created by using Advanced/Tools > Export Wallet > Sparrow Wallet" + (account > 0 ? " > 1 > " + account : "") + " on your Coldcard. For older firmware use Settings > Multisig Wallets > Export XPUB > " + account + ".";
    }

    @Override
    public String getExportFileExtension(Wallet wallet) {
        return "txt";
    }

    @Override
    public Wallet importWallet(InputStream inputStream, String password) throws ImportException {
        Wallet wallet = new Wallet();
        wallet.setPolicyType(PolicyType.MULTI_HD);

        int threshold = 0;
        int cosigners = 0;
        ScriptType scriptType = ScriptType.P2SH;
        String derivation = null;

        try {
            String text = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
            boolean policyFound = false;
            boolean formatFound = false;
            for(String line : IOUtils.getLines(text)) {
                line = line.trim();
                int separator = line.indexOf(':');
                String key = separator < 0 ? "" : line.substring(0, separator);
                if(line.isEmpty() || (line.startsWith("#") && !key.replaceFirst("\\h+$", "").equalsIgnoreCase("# derivation"))) {
                    continue;
                }
                if(key.matches("(?s).*\\h")) {
                    throw new IllegalStateException("This file contains a label with a space before the colon");
                }

                String value = line.substring(separator + 1).trim();
                switch(key.toLowerCase(Locale.ROOT)) {
                    case "name":
                        wallet.setName(value);
                        break;
                    case "policy":
                        Matcher policyMatcher = POLICY_PATTERN.matcher(value);
                        if(policyFound || !policyMatcher.matches()) {
                            throw new IllegalStateException("Could not determine the multisig policy from \"" + line + "\"");
                        }
                        policyFound = true;
                        threshold = Integer.parseInt(policyMatcher.group(1));
                        cosigners = Integer.parseInt(policyMatcher.group(2));
                        break;
                    case "derivation":
                    case "# derivation":
                        derivation = value;
                        break;
                    case "format":
                        if(formatFound) {
                            throw new IllegalStateException("This file specifies more than one script format");
                        }
                        formatFound = true;
                        scriptType = ScriptType.valueOf(value.toUpperCase(Locale.ROOT).replace("P2WSH-P2SH", "P2SH_P2WSH").replace("P2SH-P2WSH", "P2SH_P2WSH"));
                        break;
                    case "sorted":
                        if(!value.equalsIgnoreCase("true")) {
                            throw new IllegalStateException("This file is for a multisig wallet that does not sort its keys, which is not supported");
                        }
                        break;
                    default:
                        if(key.length() == 8 && Utils.isHex(key)) {
                            Keystore keystore = new Keystore("Coldcard");
                            keystore.setSource(KeystoreSource.HW_AIRGAPPED);
                            keystore.setWalletModel(WalletModel.COLDCARD);
                            keystore.setKeyDerivation(new KeyDerivation(key, derivation, true));
                            keystore.setExtendedPublicKey(getExtendedPublicKey(value));
                            wallet.makeLabelsUnique(keystore);
                            wallet.getKeystores().add(keystore);
                        } else if(OutputDescriptor.containsExtendedKey(line)) {
                            throw new IllegalStateException("This file contains a key that is not labelled with a master fingerprint");
                        }
                }
            }

            if(threshold == 0) {
                throw new IllegalStateException("This file does not specify the multisig policy");
            }

            if(cosigners != wallet.getKeystores().size()) {
                throw new IllegalStateException("This file specifies a policy of " + threshold + " of " + cosigners + ", but contains " + wallet.getKeystores().size() + " cosigner key" + (wallet.getKeystores().size() == 1 ? "" : "s"));
            }

            Policy walletPolicy = Policy.getPolicy(PolicyType.MULTI_HD, scriptType, wallet.getKeystores(), threshold);
            wallet.setDefaultPolicy(walletPolicy);
            wallet.setScriptType(scriptType);

            try {
                wallet.checkWallet();
            } catch(InvalidWalletException e) {
                throw new IllegalStateException("This file does not describe a valid wallet: " + e.getMessage());
            }

            return wallet;
        } catch(Exception e) {
            throw new ImportException("Error importing " + getName() + " wallet", e);
        }
    }

    @Override
    public String getWalletImportDescription() {
        return "Import file or QR created by using Settings > Multisig Wallets > [Wallet Detail] > Coldcard Export on your Coldcard.";
    }

    @Override
    public void exportWallet(Wallet wallet, OutputStream outputStream, String password) throws ExportException {
        if(!wallet.isValid()) {
            throw new ExportException("Cannot export an incomplete wallet");
        }

        if(!wallet.getPolicyType().equals(PolicyType.MULTI_HD)) {
            throw new ExportException(getName() + " import requires a multisig wallet");
        }

        boolean multipleDerivations = false;
        Set<String> derivationSet = new HashSet<>();
        for(Keystore keystore : wallet.getKeystores()) {
            derivationSet.add(keystore.getKeyDerivation().getDerivationPath());
        }
        if(derivationSet.size() > 1) {
            multipleDerivations = true;
        }

        try {
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8));
            writer.append("# " + getName() + " setup file (created by Sparrow)\n");
            writer.append("#\n");
            writer.append("Name: ").append(wallet.getFullName().length() >= 20 ? (wallet.getDisplayName().length() >= 20 ? wallet.getDisplayName().substring(0, 20) : wallet.getDisplayName()) : wallet.getFullName()).append("\n");
            writer.append("Policy: ").append(Integer.toString(wallet.getDefaultPolicy().getNumSignaturesRequired())).append(" of ").append(Integer.toString(wallet.getKeystores().size())).append("\n");
            if(!multipleDerivations) {
                writer.append("Derivation: ").append(wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath()).append("\n");
            }
            writer.append("Format: ").append(wallet.getScriptType().toString().replace("P2SH-P2WSH", "P2WSH-P2SH")).append("\n");
            writer.append("\n");

            for(Keystore keystore : wallet.getKeystores()) {
                if(multipleDerivations) {
                    writer.append("Derivation: ").append(keystore.getKeyDerivation().getDerivationPath()).append("\n");
                }
                writer.append(keystore.getKeyDerivation().getMasterFingerprint().toUpperCase(Locale.ROOT)).append(": ").append(keystore.getExtendedPublicKey().toString()).append("\n");
                if(multipleDerivations) {
                    writer.append("\n");
                }
            }

            writer.flush();
        } catch(Exception e) {
            log.error("Error exporting " + getName() + " wallet", e);
            throw new ExportException("Error exporting " + getName() + " wallet", e);
        }
    }

    @Override
    public String getWalletExportDescription() {
        return "Export file or QR that can be read by your Coldcard using Settings > Multisig Wallets > Import from File or QR.";
    }

    @Override
    public boolean isEncrypted(File file) {
        return false;
    }

    @Override
    public boolean isWalletImportScannable() {
        return true;
    }

    @Override
    public boolean isKeystoreImportScannable() {
        return true;
    }

    @Override
    public boolean isWalletExportScannable() {
        return true;
    }

    @Override
    public boolean walletExportRequiresDecryption() {
        return false;
    }
}
