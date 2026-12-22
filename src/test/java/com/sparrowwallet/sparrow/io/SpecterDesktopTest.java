package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class SpecterDesktopTest extends IoTest {
    @Test
    public void testImport() throws ImportException {
        SpecterDesktop specterDesktop = new SpecterDesktop();
        Wallet wallet = specterDesktop.importWallet(getInputStream("specter-wallet.json"), null);

        Assertions.assertEquals(PolicyType.SINGLE_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2SH_P2WPKH, wallet.getScriptType());
        Assertions.assertEquals(1, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("sh(wpkh(keystore1))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("4df18faa", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/49'/0'/0'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("xpub6BgwyseZdeGJj2vB3FPHSGPxR1LLkr8AsAJqedrgjwBXKXXVWkH31fhwtQXgrM7uMrWjLwXhuDhhenNAh5eBdUSjrHkrKfaXutcJdAfgQ8D", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
        Assertions.assertTrue(wallet.isValid());
    }

    @Test
    public void testMultisigImport() throws ImportException {
        SpecterDesktop specterDesktop = new SpecterDesktop();
        Wallet wallet = specterDesktop.importWallet(getInputStream("specter-multisig-wallet.json"), null);

        Assertions.assertEquals(PolicyType.MULTI_HD, wallet.getPolicyType());
        Assertions.assertEquals(ScriptType.P2WSH, wallet.getScriptType());
        Assertions.assertEquals(3, wallet.getDefaultPolicy().getNumSignaturesRequired());
        Assertions.assertEquals("wsh(sortedmulti(3,keystore1,keystore2,keystore3,keystore4))", wallet.getDefaultPolicy().getMiniscript().getScript().toLowerCase(Locale.ROOT));
        Assertions.assertEquals("ca9a2b19", wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint());
        Assertions.assertEquals("m/48'/0'/0'/2'", wallet.getKeystores().get(0).getKeyDerivation().getDerivationPath());
        Assertions.assertEquals("xpub6EhbRDNhmMX863W8RujJyAMw1vtM4MHXnsk14paK1ZBEH75k44gWqfaraXCrzg6w9pzC2yLc28vAdUfpB9ShuEB1HA9xMs6BjmRi4PKbt1K", wallet.getKeystores().get(0).getExtendedPublicKey().toString());
        Assertions.assertTrue(wallet.isValid());
    }

    @Test
    public void testImportSeparateDescriptors() throws ImportException {
        String key = "[a262308d/84h/0h/0h]xpub6DM7CYgaTMdMbhTcLTUWmNUE5WLXK5hx8ZMa4sRw8qYJPqtqKYiKnwsmT8A6AijDVAUZRivdBnXdR8QE7Y9vVnqvzPL3fXCmu1WtCRLdAoz";
        String receive = "\"recv_descriptor\":\"wpkh(" + key + "/0/*)\"";
        String change = "\"change_descriptor\":\"wpkh(" + key + "/1/*)\"";
        for(String json : new String[] {receive, receive + "," + change, receive + "," + change + "," + receive.replace("recv_", ""), receive + ",\"change_descriptor\":null"}) {
            Wallet wallet = importJson(json);
            Assertions.assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
            Assertions.assertTrue(key.endsWith(wallet.getKeystores().getFirst().getExtendedPublicKey().toString()));
        }
        for(String json : new String[] {receive + "," + change + "," + receive.replace("recv_", "").replace("wpkh", "pkh"), receive + "," + change.replace("wpkh", "pkh")}) {
            ImportException e = Assertions.assertThrows(ImportException.class, () -> importJson(json));
            Assertions.assertTrue((e.getCause() == null ? e : e.getCause()).getMessage().contains("different wallets"));
        }
    }

    private Wallet importJson(String fields) throws ImportException {
        return new SpecterDesktop().importWallet(new ByteArrayInputStream(("{\"name\":\"Test\"," + fields + "}").getBytes(StandardCharsets.UTF_8)), null);
    }
}
