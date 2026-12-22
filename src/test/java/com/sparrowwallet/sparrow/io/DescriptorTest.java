package com.sparrowwallet.sparrow.io;

import com.lowagie.text.Document;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

public class DescriptorTest extends IoTest {
    @Test
    public void testImport() throws ImportException {
        Descriptor descriptor = new Descriptor();
        Wallet wallet = descriptor.importWallet(getInputStream("descriptor-receive.txt"), null);

        Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
        Keystore keystore = wallet.getKeystores().getFirst();
        Assertions.assertEquals("m/84'/0'/0'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("a262308d", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void testImportMultipath() throws ImportException {
        Descriptor descriptor = new Descriptor();
        Wallet wallet = descriptor.importWallet(getInputStream("descriptor-multipath.txt"), null);

        Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
        Keystore keystore = wallet.getKeystores().getFirst();
        Assertions.assertEquals("m/84'/0'/0'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("a262308d", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void testImportSeparateDescriptors() throws ImportException {
        Descriptor descriptor = new Descriptor();
        Wallet wallet = descriptor.importWallet(getInputStream("descriptor-receive-change1.txt"), null);

        Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
        Keystore keystore = wallet.getKeystores().getFirst();
        Assertions.assertEquals("m/84'/0'/0'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("a262308d", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void testExport() throws ImportException, ExportException {
        Descriptor descriptor = new Descriptor();
        Wallet wallet = descriptor.importWallet(getInputStream("descriptor-multipath.txt"), null);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        descriptor.exportWallet(wallet, baos, null);
        String export = baos.toString();

        Assertions.assertTrue(export.contains("wpkh([a262308d/84h/0h/0h]xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz/<0;1>/*)#cpx4ean7"));
        Assertions.assertTrue(export.contains("wpkh([a262308d/84h/0h/0h]xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz/0/*)#s5x06kda"));
        Assertions.assertTrue(export.contains("wpkh([a262308d/84h/0h/0h]xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz/1/*)#pqrw8ra9"));
    }

    @Test
    public void testImportExport() throws ImportException, ExportException {
        Descriptor descriptor = new Descriptor();
        Wallet wallet = descriptor.importWallet(getInputStream("descriptor-multipath.txt"), null);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        descriptor.exportWallet(wallet, baos, null);

        Wallet reimported = descriptor.importWallet(new ByteArrayInputStream(baos.toByteArray()), null);

        Assertions.assertEquals(wallet.getScriptType(), reimported.getScriptType());
        Keystore keystore = wallet.getKeystores().getFirst();
        Keystore reimportedKeystore = reimported.getKeystores().getFirst();
        Assertions.assertEquals(keystore.getKeyDerivation().getDerivationPath(), reimportedKeystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals(keystore.getKeyDerivation().getMasterFingerprint(), reimportedKeystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(keystore.getExtendedPublicKey(), reimportedKeystore.getExtendedPublicKey());
        Assertions.assertTrue(reimportedKeystore.isValid());
    }

    @Test
    public void testImportLabelled() throws ImportException {
        Descriptor descriptor = new Descriptor();
        Wallet wallet = descriptor.importWallet(getInputStream("descriptor-labelled.txt"), null);

        Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
        Keystore keystore = wallet.getKeystores().getFirst();
        Assertions.assertEquals("m/84'/0'/0'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("a262308d", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void testImportSeparateDescriptorsNoBlankLine() throws ImportException {
        Descriptor descriptor = new Descriptor();
        Wallet wallet = descriptor.importWallet(getInputStream("descriptor-receive-change2.txt"), null);

        Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
        Keystore keystore = wallet.getKeystores().getFirst();
        Assertions.assertEquals("m/84'/0'/0'", keystore.getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("a262308d", keystore.getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals(ExtendedKey.fromDescriptor("xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz"), keystore.getExtendedPublicKey());
        Assertions.assertTrue(keystore.isValid());
    }

    @Test
    public void testImportWrappedMultisigDescriptor() throws ImportException {
        String text = "wsh(sortedmulti(2,[04fefef0/48h/0h/0h/2h]xpub661MyMwAqRbcFW31YEwpkMuc5THy2PSt5bDMsktWQcFF8syAmRUapSCGu8ED9W6oDMSgv6Zz8idoc4a6mr8BDzTJY47LJhkJ8UB7WEGuduB/0/*,\n"
                + "[04ba1ef0/48h/0h/0h/2h]xpub69H7F5d8KSRgmmdJg2KhpAK8SR3DjMwAdkxj3ZuxV27CprR9LgpeyGmXUbC6wb7ERfvrnKZjXoUmmDznezpbZb7ap6r1D3tgFxHmwMkQTPH/0/*,\n"
                + "[04fefef1/48h/0h/0h/2h]xpub6ERApfZwUNrhLCkDtcHTcxd75RbzS1ed54G1LkBUHQVHQKqhMkhgbmJbZRkrgZw4koxb5JaHWkY4ALHY2grBGRjaDMzQLcgJvLJuZZvRcEL/0/*))\n";
        Wallet wallet = new Descriptor().importWallet(new ByteArrayInputStream(text.getBytes()), null);

        Assertions.assertEquals(3, wallet.getKeystores().size());
        Assertions.assertEquals(2, wallet.getDefaultPolicy().getNumSignaturesRequired());
    }

    private static final String XPUB = "xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz";
    private static final String KEY = "[a262308d/84h/0h/0h]" + XPUB;
    private static final String RECEIVE = "wpkh(" + KEY + "/0/*)";
    private static final String CHANGE = "wpkh(" + KEY + "/1/*)";
    private static final String OTHER = "pkh(" + KEY + "/0/*)";

    private static Wallet importText(String text) throws ImportException {
        return new Descriptor().importWallet(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), null);
    }

    private static byte[] getPdf(String... paragraphs) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try(Document document = new Document()) {
            document.setMargins(36, 36, 48, 36);
            PdfWriter.getInstance(document, baos);
            document.open();
            document.add(new Paragraph("Output descriptor for Test", FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16)));
            for(String paragraph : paragraphs) {
                document.add(new Paragraph(paragraph, FontFactory.getFont(FontFactory.COURIER, 14)));
            }
        }

        return baos.toByteArray();
    }

    @Test
    public void testImportText() throws ImportException {
        for(String text : new String[] {RECEIVE + "\n" + CHANGE, "External: " + RECEIVE + "\n\nInternal: " + CHANGE,
                "\uFEFF# Receive:\r\n" + RECEIVE + "\r\n",
                RECEIVE + "\nSeed is in the safe\nFirst address: bc1q", "Descriptor #1: " + RECEIVE, "# " + XPUB + "\n# " + OTHER + "\n" + RECEIVE}) {
            Wallet wallet = importText(text);
            Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType(), text);
            Assertions.assertEquals(XPUB, wallet.getKeystores().getFirst().getExtendedPublicKey().toString(), text);
        }
        for(String key : new String[] {XPUB, "Carol: " + XPUB}) {
            Assertions.assertEquals(XPUB, importText(key).getKeystores().getFirst().getExtendedPublicKey().toString());
        }
    }

    @Test
    public void testImportTextDifferentWallets() {
        for(String text : new String[] {OTHER + "\n" + RECEIVE, RECEIVE + "\n" + OTHER, "Old wallet: " + OTHER + "\n" + RECEIVE, "\u200B# Old: " + OTHER + "\n" + RECEIVE}) {
            ImportException e = Assertions.assertThrows(ImportException.class, () -> importText(text), text);
            Assertions.assertTrue(e.getCause().getMessage().contains("different wallets"), e.getCause().getMessage());
        }
        for(String text : new String[] {"Family wallet\n" + RECEIVE, "Policy: 2 of 3\n" + RECEIVE,
                XPUB + "\n" + RECEIVE, RECEIVE + "\nAlice: " + XPUB, "A262308D: " + XPUB + "\nName: Test\nPolicy: 2 of 3", XPUB + "\nCarol"}) {
            ImportException e = Assertions.assertThrows(ImportException.class, () -> importText(text), text);
            Assertions.assertTrue(e.getCause().getMessage().contains("not part of an output descriptor"), e.getCause().getMessage());
            Assertions.assertFalse(e.getCause().getMessage().contains(XPUB));
        }
        ImportException e = Assertions.assertThrows(ImportException.class, () -> importText(RECEIVE + " Alternative: " + OTHER));
        Assertions.assertTrue(e.getCause().getMessage().contains("same line"));
        Assertions.assertThrows(ImportException.class, () -> importText("# Old:\r" + OTHER + "\n" + RECEIVE));
    }

    @Test
    public void testImportPdf() throws ImportException {
        for(byte[] pdf : new byte[][] {getPdf(RECEIVE), getPdf(RECEIVE, CHANGE), getPdf(RECEIVE, "Notes")}) {
            Wallet wallet = new Descriptor().importWallet(new ByteArrayInputStream(pdf), null);
            Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
            Assertions.assertEquals(XPUB, wallet.getKeystores().getFirst().getExtendedPublicKey().toString());
        }

        ImportException e = Assertions.assertThrows(ImportException.class, () -> new Descriptor().importWallet(new ByteArrayInputStream(getPdf(OTHER, RECEIVE)), null));
        Assertions.assertTrue(e.getCause().getMessage().contains("different wallets"), e.getCause().getMessage());
    }

    @Test
    public void testImportTextContainingPdf() throws ImportException {
        String pdf = new String(getPdf(OTHER), StandardCharsets.ISO_8859_1);
        byte[] text = (RECEIVE + "\n" + pdf).getBytes(StandardCharsets.ISO_8859_1);
        Assertions.assertThrows(ImportException.class, () -> new Descriptor().importWallet(new ByteArrayInputStream(text), null));
        Assertions.assertEquals(ScriptType.P2WPKH, importText(RECEIVE + "\n# %PDF-1.4").getScriptType());
    }

    @Test
    public void testImportBsmsRecord() throws Exception {
        String record = new String(getInputStream("bsms/multisig-1.bsms").readAllBytes(), StandardCharsets.UTF_8).replace("/**", "/<0;1>/*");
        Assertions.assertTrue(new Bip129().importWallet(new ByteArrayInputStream(record.getBytes(StandardCharsets.UTF_8)), null).isValid());
        String[] lines = record.split("\\R");
        for(String text : new String[] {record, "\n" + record, " " + record, "\nBSMS 1.0: " + lines[1] + "\n" + lines[2] + "\n" + lines[3]}) {
            Assertions.assertThrows(ImportException.class, () -> importText(text), text);
        }
    }

    @Test
    public void testImportTextUnreadableKey() {
        String unreadable = OTHER.replace("xpub6", "xpub6\u2060");
        for(String text : new String[] {"Vault - " + unreadable + "\n" + RECEIVE, "Vault - " + unreadable + ": " + RECEIVE, RECEIVE + "\nVault - " + unreadable}) {
            Assertions.assertThrows(ImportException.class, () -> importText(text), text);
        }
    }

    @Test
    public void testImportPdfOtherText() {
        String otherKey = "xpub6FMGmJccz6dqLo9TMmXYPpZ7HUDm71RHHSTXqTUgkyP9TZmF2uexoB7qttEBtHaotopPwfAVfKfwmdEjCGabVpND1m7ix2AW2LxPuNfLZhi";
        for(String[] paragraphs : new String[][] {{"Old:" + OTHER, RECEIVE}, {RECEIVE, "Old:" + OTHER}, {"Alice: " + otherKey, RECEIVE},
                {RECEIVE, "Alice: " + otherKey}, {RECEIVE + " Old: " + OTHER}}) {
            Assertions.assertThrows(ImportException.class, () -> new Descriptor().importWallet(new ByteArrayInputStream(getPdf(paragraphs)), null), String.join("\n", paragraphs));
        }
    }

    @Test
    public void testImportPdfSeparateLines() throws ImportException {
        String otherKey = "[0f056943/48h/0h/0h/2h]xpub6FMGmJccz6dqLo9TMmXYPpZ7HUDm71RHHSTXqTUgkyP9TZmF2uexoB7qttEBtHaotopPwfAVfKfwmdEjCGabVpND1m7ix2AW2LxPuNfLZhi/0/*";
        byte[] pdf = getPdf("wsh(", "sortedmulti(2,", KEY.replace("84h/0h/0h", "48h/0h/0h/2h") + "/0/*,", otherKey, "))", "Notes (printed", "for the safe)");
        Wallet wallet = new Descriptor().importWallet(new ByteArrayInputStream(pdf), null);
        Assertions.assertEquals(ScriptType.P2WSH, wallet.getScriptType());
        Assertions.assertEquals(2, wallet.getKeystores().size());
        Assertions.assertEquals(2, wallet.getDefaultPolicy().getNumSignaturesRequired());
    }
}
