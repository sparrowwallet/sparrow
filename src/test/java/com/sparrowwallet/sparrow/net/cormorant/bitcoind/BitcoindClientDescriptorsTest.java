package com.sparrowwallet.sparrow.net.cormorant.bitcoind;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Server;
import com.sparrowwallet.sparrow.net.CoreAuthType;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class BitcoindClientDescriptorsTest {
    private static final Date BIRTH_DATE = new Date(1577836800000L);
    private static final long PRUNE_TIME = 1690000000L;

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    @BeforeAll
    public static void setUp() {
        testHome = TestHome.use(tempHome);
        Network.set(Network.TESTNET);
    }

    @AfterAll
    public static void tearDown() {
        Network.set(null);
        testHome.restore();
    }

    @Test
    public void walletWithClearedHistoryIsScannedFromItsBirthDate() throws Exception {
        Wallet wallet = wallet();
        wallet.clearHistory();
        Collection<BitcoindClient.ScanDate> scanDates = getScanDates(wallet);
        //Receive, change and notification
        assertEquals(3, scanDates.size());
        for(BitcoindClient.ScanDate scanDate : scanDates) {
            assertEquals(BIRTH_DATE, scanDate.rescanSince());
            assertTrue(scanDate.historyCleared());
        }
    }

    @Test
    public void walletWithHistoryRetrievedIsNotScannedAgain() throws Exception {
        for(Integer storedBlockHeight : new Integer[] {null, 100}) {
            Wallet wallet = wallet();
            wallet.setStoredBlockHeight(storedBlockHeight);
            getScanDates(wallet).forEach(scanDate -> assertFalse(scanDate.forceRescan() || scanDate.historyCleared()));
        }
    }

    @Test
    public void walletScannedFromThePruneDateIsNotRefused() throws Exception {
        //The descriptors were given a start of two hours after the prune date when their range was extended
        addDescriptorsToPrunedNode(PRUNE_TIME + 7200, (client, descriptors) -> {
            assertTrue(client.addDescriptors(descriptors).isEmpty());
            //It has its history if it was open before
            assertEquals(List.of(), client.getPartlyScannedDescriptors(descriptors, descriptors.keySet()));
        });
    }

    @Test
    public void walletScannedFromAfterItsBirthDateIsReported() throws Exception {
        for(long descriptorTime : new long[] {PRUNE_TIME - 100 * 86400, PRUNE_TIME + 7200}) {
            addDescriptorsToPrunedNode(descriptorTime, (client, descriptors) -> {
                assertTrue(client.addDescriptors(descriptors).isEmpty());
                assertEquals(List.copyOf(descriptors.keySet()), client.getPartlyScannedDescriptors(descriptors, Set.of()));
            });
        }
    }

    @Test
    public void walletScannedFromItsBirthDateIsNotReported() throws Exception {
        addDescriptorsToPrunedNode(BIRTH_DATE.getTime() / 1000, (client, descriptors) -> {
            assertTrue(client.addDescriptors(descriptors).isEmpty());
            assertEquals(List.of(), client.getPartlyScannedDescriptors(descriptors, Set.of()));
        });
    }

    @Test
    public void walletNotScannedFromThePruneDateIsRefused() {
        assertThrows(ScanDateBeforePruneException.class, () -> addDescriptorsToPrunedNode(PRUNE_TIME + 100 * 86400, BitcoindClient::addDescriptors));
    }

    private interface DescriptorsCheck {
        void check(BitcoindClient client, Map<String, BitcoindClient.ScanDate> descriptors) throws Exception;
    }

    //Checks the descriptors of a wallet with its history cleared, and a birth date before the prune date, with a node that has them from the given time
    private static void addDescriptorsToPrunedNode(long descriptorTime, DescriptorsCheck descriptorsCheck) throws Exception {
        Wallet wallet = wallet();
        wallet.clearHistory();
        HttpServer node = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        BitcoindClient client = createClient(node.getAddress().getPort());
        try {
            client.pruned = true;
            Map<String, BitcoindClient.ScanDate> descriptors = client.getWalletDescriptors(List.of(wallet));
            ObjectMapper mapper = new ObjectMapper();
            node.createContext("/", exchange -> {
                JsonNode request = mapper.readTree(exchange.getRequestBody());
                Object result = switch(request.get("method").asText()) {
                    case "listdescriptors" -> Map.of("wallet_name", "cormorant", "descriptors", descriptors.entrySet().stream().map(entry -> {
                        Map<String, Object> descriptor = new HashMap<>(Map.of("desc", entry.getKey(), "timestamp", descriptorTime, "active", false, "internal", false));
                        if(entry.getValue().range() != null) {
                            descriptor.put("range", List.of(0, entry.getValue().range()));
                        }
                        return descriptor;
                    }).toList());
                    case "getblockchaininfo" -> Map.of("blocks", 900000, "headers", 900000, "pruned", true, "pruneheight", 800000);
                    case "getblockhash" -> "00".repeat(32);
                    case "getblockheader" -> Map.of("height", 800000, "time", PRUNE_TIME);
                    default -> throw new IllegalStateException(request.toString());
                };
                byte[] response = mapper.writeValueAsBytes(Map.of("jsonrpc", "2.0", "id", request.get("id"), "result", result));
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
                exchange.close();
            });
            node.start();

            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> descriptorsCheck.check(client, descriptors));
        } finally {
            client.stop();
            node.stop(0);
        }
    }

    private static BitcoindClient createClient(int port) {
        Config.get().setCoreServer(new Server("http://127.0.0.1:" + port));
        Config.get().setCoreAuthType(CoreAuthType.USERPASS);
        Config.get().setCoreAuth("user:pass");

        return new BitcoindClient(false);
    }

    private static Collection<BitcoindClient.ScanDate> getScanDates(Wallet wallet) throws Exception {
        BitcoindClient client = createClient(1);
        try {
            return client.getWalletDescriptors(List.of(wallet)).values();
        } finally {
            client.stop();
        }
    }

    private static Wallet wallet() throws Exception {
        DeterministicSeed seed = new DeterministicSeed("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about", "", 0, DeterministicSeed.Type.BIP39);
        Wallet wallet = new Wallet("wallet");
        wallet.setPolicyType(PolicyType.SINGLE_HD);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.setBirthDate(BIRTH_DATE);
        wallet.getKeystores().add(Keystore.fromSeed(seed, PolicyType.SINGLE_HD, ScriptType.P2WPKH.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE_HD, ScriptType.P2WPKH, wallet.getKeystores(), 1));

        return wallet;
    }
}
