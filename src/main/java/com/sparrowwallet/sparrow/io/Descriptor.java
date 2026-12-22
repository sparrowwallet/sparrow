package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.IOUtils;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.OutputDescriptor;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.wallet.InvalidWalletException;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletModel;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class Descriptor implements WalletImport, WalletExport {

    @Override
    public String getName() {
        return "Output Descriptor";
    }

    @Override
    public WalletModel getWalletModel() {
        return WalletModel.BITCOIN_CORE;
    }

    @Override
    public void exportWallet(Wallet wallet, OutputStream outputStream, String password) throws ExportException {
        try {
            BufferedWriter bufferedWriter = new BufferedWriter(new OutputStreamWriter(outputStream));
            if(wallet.getPolicyType() == PolicyType.SINGLE_SP) {
                OutputDescriptor outputDescriptor = OutputDescriptor.getOutputDescriptor(wallet);

                bufferedWriter.write("# Single argument descriptor:");
                bufferedWriter.newLine();

                bufferedWriter.write(outputDescriptor.toString(true));
                bufferedWriter.newLine();
                bufferedWriter.newLine();

                bufferedWriter.write("# Two argument descriptor:");
                bufferedWriter.newLine();

                bufferedWriter.write(outputDescriptor.toString(true, true, true, true));
                bufferedWriter.newLine();
            } else {
                bufferedWriter.write("# Receive and change descriptor:");
                bufferedWriter.newLine();

                OutputDescriptor outputDescriptor = OutputDescriptor.getOutputDescriptor(wallet, KeyPurpose.DEFAULT_PURPOSES, null);
                bufferedWriter.write(outputDescriptor.toString(true));
                bufferedWriter.newLine();
                bufferedWriter.newLine();
                bufferedWriter.newLine();

                bufferedWriter.write("# Receive descriptor:");
                bufferedWriter.newLine();
                OutputDescriptor receiveDescriptor = OutputDescriptor.getOutputDescriptor(wallet, KeyPurpose.RECEIVE, null);
                bufferedWriter.write(receiveDescriptor.toString(true));
                bufferedWriter.newLine();
                bufferedWriter.newLine();
                bufferedWriter.write("# Change descriptor:");
                bufferedWriter.newLine();
                OutputDescriptor changeDescriptor = OutputDescriptor.getOutputDescriptor(wallet, KeyPurpose.CHANGE, null);
                bufferedWriter.write(changeDescriptor.toString(true));
                bufferedWriter.newLine();
            }

            bufferedWriter.flush();
        } catch(Exception e) {
            throw new ExportException("Error writing output descriptor", e);
        }
    }

    @Override
    public String getWalletExportDescription() {
        return "The output descriptor is a standardized description of the wallet compatible with Bitcoin Core, and can be used to create a watch-only copy using the Edit button on the Settings tab of a new Sparrow wallet.";
    }

    @Override
    public String getExportFileExtension(Wallet wallet) {
        return "txt";
    }

    @Override
    public boolean isWalletExportScannable() {
        return true;
    }

    @Override
    public boolean walletExportRequiresDecryption() {
        return false;
    }

    @Override
    public boolean isEncrypted(File file) {
        return false;
    }

    @Override
    public String getWalletImportDescription() {
        return "Import a file containing the output descriptor of a wallet. The output descriptor is a standardized description of the wallet compatible with Bitcoin Core.";
    }

    @Override
    public Wallet importWallet(InputStream inputStream, String password) throws ImportException {
        try {
            byte[] bytes = inputStream.readAllBytes();
            OutputDescriptor descriptor = PdfUtils.isPdf(bytes) ? PdfUtils.getOutputDescriptor(new ByteArrayInputStream(bytes)) :
                    getOutputDescriptor(new String(bytes, StandardCharsets.UTF_8));
            descriptor.verifyStandardChildDerivations();

            return checkWallet(ensureKeyDerivations(descriptor.toWallet()));
        } catch(Exception e) {
            throw new ImportException("Error importing output descriptor", e);
        }
    }

    private static OutputDescriptor getOutputDescriptor(String text) throws ImportException {
        List<String> paragraphs = getParagraphs(text);
        if(paragraphs.size() == 1) {
            return OutputDescriptor.getOutputDescriptor(paragraphs.getFirst());
        }

        List<OutputDescriptor> descriptors = new ArrayList<>();
        for(String paragraph : paragraphs) {
            if(OutputDescriptor.isDescriptor(paragraph)) {
                descriptors.add(OutputDescriptor.getOutputDescriptor(paragraph));
            } else if(descriptors.isEmpty() || OutputDescriptor.containsExtendedKey(paragraph)) {
                throw new ImportException("This file contains text that is not part of an output descriptor. Start any line that is a note with #.");
            }
        }

        return getOnlyWalletDescriptor(descriptors);
    }

    /**
     * The first of the descriptors, which must all be for the same wallet. A file may provide separate descriptors for the receive and change chains.
     */
    static OutputDescriptor getOnlyWalletDescriptor(List<OutputDescriptor> descriptors) throws ImportException {
        if(descriptors.isEmpty()) {
            throw new ImportException("Could not find an output descriptor in the file");
        }

        OutputDescriptor first = descriptors.getFirst();
        for(OutputDescriptor descriptor : descriptors) {
            descriptor.verifyStandardChildDerivations();
            if(!first.describesSameWallet(descriptor)) {
                throw new ImportException("This file contains output descriptors for different wallets");
            }
        }

        return first;
    }

    private static List<String> getParagraphs(String fileText) throws ImportException {
        List<StringBuilder> paragraphs = new ArrayList<>();
        long unclosed = 0;

        for(String line : IOUtils.getLines(fileText).stream().map(String::trim).toList()) {
            if(!line.isEmpty() && !line.startsWith("#")) {
                if(line.startsWith(Bip129.HEADER_PREFIX)) {
                    throw new ImportException("This is a BSMS file, and must be imported as one so that its first address is checked");
                }

                String text = line;
                if(unclosed > 0) {
                    paragraphs.getLast().append(text);
                } else {
                    text = line.replaceFirst("^.+:", "").trim();
                    if(OutputDescriptor.containsExtendedKey(line.substring(0, line.length() - text.length()))) {
                        throw new ImportException("This file contains more than one output descriptor or key on the same line");
                    }
                    paragraphs.add(new StringBuilder(text));
                    unclosed = 0;
                }

                unclosed += text.chars().filter(c -> c == '(').count() - text.chars().filter(c -> c == ')').count();
            }
        }

        return paragraphs.stream().map(StringBuilder::toString).toList();
    }

    private static Wallet ensureKeyDerivations(Wallet wallet) {
        for(Keystore keystore : wallet.getKeystores()) {
            if(keystore.getKeyDerivation().getMasterFingerprint() == null || keystore.getKeyDerivation().getDerivationPath() == null) {
                keystore.setKeyDerivation(new KeyDerivation(KeyDerivation.DEFAULT_WATCH_ONLY_FINGERPRINT, wallet.getScriptType().getDefaultDerivationPath(wallet.getPolicyType())));
            }
        }

        return wallet;
    }

    private static Wallet checkWallet(Wallet wallet) {
        try {
            wallet.checkWallet();
        } catch(InvalidWalletException e) {
            throw new IllegalStateException("This file does not describe a valid wallet: " + e.getMessage());
        }

        return wallet;
    }

    @Override
    public boolean isWalletImportScannable() {
        return true;
    }
}
