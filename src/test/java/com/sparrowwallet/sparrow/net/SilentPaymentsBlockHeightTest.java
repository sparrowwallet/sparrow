package com.sparrowwallet.sparrow.net;

import com.github.arteam.simplejsonrpc.client.Transport;
import com.google.common.net.HostAndPort;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyDerivation;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.BlockHeader;
import com.sparrowwallet.drongo.protocol.HeaderChainState;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.silentpayments.SilentPaymentScanAddress;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.ChainTip;
import com.sparrowwallet.sparrow.TestHome;
import com.sparrowwallet.sparrow.event.BlockHeadersSyncedEvent;
import com.sparrowwallet.sparrow.event.NewBlockEvent;
import com.sparrowwallet.sparrow.event.WalletBlockHeightChangedEvent;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.PersistenceType;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.io.db.DbPersistence;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The block height a silent payments wallet stores is where its next scan starts, so it has to keep up with the chain while going no further than the
 * blocks a scan has covered. The chain here is mined on regtest, the only network whose proof of work a test can meet, except where only the last
 * pinned header of mainnet is needed.
 */
public class SilentPaymentsBlockHeightTest {
    private static final String TEST_XPUB = "xpub6BosfCnifzxcFwrSzQiqu2DBVTshkCXacvNsWGYJVVhhawA7d4R5WSWGFNbi8Aw6ZRc1brxMyWMzG3DSSSSoekkudhUd9yLb6qx39T9nMdj";
    private static final int UNVERIFIED_HEIGHT = 5000;

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private ElectrumServerRpc previousElectrumServerRpc;
    private CloseableTransport previousTransport;
    private ServerCapability previousServerCapability;
    private ServerType previousServerType;

    private List<BlockHeader> chain;
    private FakeElectrumServerRpc server;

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
        Network.set(Network.REGTEST);
        deleteHeaders();
        ElectrumServer.headerStore = null;
        previousElectrumServerRpc = ElectrumServer.electrumServerRpc;
        previousTransport = ElectrumServer.transport;
        previousServerCapability = ElectrumServer.serverCapability;
        previousServerType = Config.get().getServerType();
        Config.get().setServerType(ServerType.ELECTRUM_SERVER);

        chain = mineChain(14);
        server = new FakeElectrumServerRpc(chain);
        ElectrumServer.electrumServerRpc = server;
        connect();
    }

    @AfterEach
    public void tearDown() throws Exception {
        ElectrumServer.closeActiveConnection();
        ElectrumServer.electrumServerRpc = previousElectrumServerRpc;
        ElectrumServer.transport = previousTransport;
        ElectrumServer.serverCapability = previousServerCapability;
        ElectrumServer.headerStore = null;
        Config.get().setServerType(previousServerType);
        AppServices.setAnnouncedTip(null);
        deleteHeaders();
        Network.set(null);
    }

    /**
     * The path that must keep working. A new block is announced before the headers sync has added it, which must not leave the wallet a block behind.
     */
    @Test
    public void storesTheTipAfterAScanAndEachNewBlock() throws Exception {
        syncHeaders(11);
        Wallet wallet = silentPaymentsWallet();
        WalletForm walletForm = new WalletForm(null, wallet);
        subscribe(walletForm);

        assertTrue(finishScan(walletForm, 11));
        assertEquals(11, wallet.getStoredBlockHeight());

        for(int height = 12; height <= 14; height++) {
            assertTrue(newBlock(walletForm, height));
            assertEquals(height, wallet.getStoredBlockHeight());
            syncHeaders(height);
            assertFalse(headersSynced(walletForm));
            assertEquals(height, wallet.getStoredBlockHeight());
        }
    }

    /**
     * The headers of a long absence can take longer to fetch than the scan does. The wallet stores the height they had reached, and the tip once they
     * have been verified to it.
     */
    @Test
    public void storesTheTipOnceTheHeadersReachItAfterAScan() throws Exception {
        syncHeaders(10);
        Wallet wallet = silentPaymentsWallet();
        wallet.setStoredBlockHeight(8);
        WalletForm walletForm = new WalletForm(null, wallet);
        subscribe(walletForm);

        AppServices.setAnnouncedTip(new ChainTip(14, chain.get(13)));
        assertTrue(finishScan(walletForm, 14));
        assertEquals(10, wallet.getStoredBlockHeight());

        syncHeaders(14);
        assertTrue(headersSynced(walletForm));
        assertEquals(14, wallet.getStoredBlockHeight());
        assertFalse(headersSynced(walletForm));
    }

    /**
     * The confirmations shown are counted to the current block height, so each change in it is still notified while the stored height stays where it is.
     */
    @Test
    public void doesNotStoreAHeightBeyondTheVerifiedHeaders() throws Exception {
        syncHeaders(12);
        Wallet wallet = silentPaymentsWallet();
        wallet.setStoredBlockHeight(12);
        WalletForm walletForm = new WalletForm(null, wallet);
        subscribe(walletForm);

        assertTrue(finishScan(walletForm, UNVERIFIED_HEIGHT));
        assertEquals(12, wallet.getStoredBlockHeight());
        assertTrue(newBlock(walletForm, UNVERIFIED_HEIGHT + 1));
        assertEquals(12, wallet.getStoredBlockHeight());

        //Set back to the verified tip, which is the height already stored
        assertTrue(newBlock(walletForm, 12));
        assertEquals(12, wallet.getStoredBlockHeight());
        assertFalse(newBlock(walletForm, 12));

        assertTrue(newBlock(walletForm, 13));
        assertEquals(13, wallet.getStoredBlockHeight());
    }

    /**
     * Before the headers have been loaded, only those to the last pinned header are known to be verified. A wallet with no stored height takes that one,
     * since it needs a height once scanned, and a wallet already past it is left as it is.
     */
    @Test
    public void storesTheLastPinnedHeightUntilTheHeadersAreLoaded() throws Exception {
        Network.set(Network.MAINNET);
        int pinnedHeight = Network.MAINNET.getHeaderCheckpoints().getMaxHeight();

        Wallet newWallet = silentPaymentsWallet();
        WalletForm newForm = new WalletForm(null, newWallet);
        subscribe(newForm);
        assertTrue(finishScan(newForm, pinnedHeight + 500));
        assertEquals(pinnedHeight, newWallet.getStoredBlockHeight());

        Wallet wallet = silentPaymentsWallet();
        wallet.setStoredBlockHeight(pinnedHeight + 400);
        WalletForm walletForm = new WalletForm(null, wallet);
        subscribe(walletForm);
        assertTrue(finishScan(walletForm, pinnedHeight + 500));
        assertEquals(pinnedHeight + 400, wallet.getStoredBlockHeight());

        //A server still catching up to the last pinned header has scanned no further than its own tip
        assertTrue(finishScan(walletForm, pinnedHeight - 500));
        assertEquals(pinnedHeight - 500, wallet.getStoredBlockHeight());
    }

    @Test
    public void storesTheHeightScannedToWhereHeadersAreNotVerified() throws Exception {
        syncHeaders(12);
        ElectrumServer.serverCapability.withMerkleProofs(false);
        Wallet wallet = silentPaymentsWallet();
        WalletForm walletForm = new WalletForm(null, wallet);
        subscribe(walletForm);

        assertTrue(finishScan(walletForm, UNVERIFIED_HEIGHT));
        assertEquals(UNVERIFIED_HEIGHT, wallet.getStoredBlockHeight());
        assertTrue(newBlock(walletForm, UNVERIFIED_HEIGHT + 1));
        assertEquals(UNVERIFIED_HEIGHT + 1, wallet.getStoredBlockHeight());
    }

    /**
     * Only a silent payments wallet scans from its stored height.
     */
    @Test
    public void storesEachNewBlockForAWalletWithoutSilentPayments() throws Exception {
        Network.set(Network.MAINNET);
        int height = Network.MAINNET.getHeaderCheckpoints().getMaxHeight() + 500;
        ElectrumServer.closeActiveConnection();
        Wallet wallet = hdWallet();
        WalletForm walletForm = new WalletForm(null, wallet);

        assertTrue(newBlock(walletForm, height));
        assertEquals(height, wallet.getStoredBlockHeight());
        assertFalse(newBlock(walletForm, height));
        assertFalse(headersSynced(walletForm));
    }

    /**
     * A block can arrive while the connection is being made again, before the wallet has scanned the blocks it missed. The wallet must still ask for
     * those, both on that connection and once it has been opened again from its file.
     */
    @Test
    public void scansTheBlocksMissedWhileDisconnected() throws Exception {
        Network.set(Network.MAINNET);
        int scannedHeight = Network.MAINNET.getHeaderCheckpoints().getMaxHeight() + 1;
        int paymentHeight = scannedHeight + 50;
        int tipHeight = scannedHeight + 300;

        DbPersistence persistence = (DbPersistence)PersistenceType.DB.getInstance();
        Storage storage = new Storage(persistence, tempHome.resolve("Missed." + PersistenceType.DB.getExtension()).toFile());
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        Wallet wallet = silentPaymentsWallet();
        wallet.setName("Missed");
        storage.saveWallet(wallet);

        try {
            WalletForm walletForm = new WalletForm(storage, wallet);
            subscribe(walletForm);
            assertTrue(finishScan(walletForm, scannedHeight));
            assertEquals(scannedHeight, wallet.getStoredBlockHeight());
            persistence.walletBlockHeightChanged(new WalletBlockHeightChangedEvent(wallet, wallet.getStoredBlockHeight()));

            //Without the headers being verified, only the missing subscription says that the blocks up to the new one have not been scanned
            ElectrumServer.closeActiveConnection();
            connect();
            ElectrumServer.serverCapability.withMerkleProofs(false);
            assertFalse(newBlock(walletForm, tipHeight));
            assertEquals(scannedHeight, wallet.getStoredBlockHeight());
            persistence.walletBlockHeightChanged(new WalletBlockHeightChangedEvent(wallet, wallet.getStoredBlockHeight()));
            persistence.updateWallet(storage, wallet);

            subscribe(walletForm);
            assertTrue(server.scanStart <= paymentHeight);
            assertTrue(finishScan(walletForm, tipHeight));
            assertEquals(tipHeight, wallet.getStoredBlockHeight());
        } finally {
            storage.closeAndWait();
        }

        ElectrumServer.closeActiveConnection();
        connect();
        Storage reopened = new Storage(PersistenceType.DB, storage.getWalletFile());
        try {
            Wallet loaded = reopened.loadUnencryptedWallet().getWallet();
            assertEquals(scannedHeight, loaded.getStoredBlockHeight());
            subscribe(new WalletForm(reopened, loaded));
            assertTrue(server.scanStart <= paymentHeight);
        } finally {
            reopened.closeAndWait();
        }
    }

    private static void connect() {
        ServerFeatures features = new ServerFeatures();
        features.silent_payments = List.of(0);
        ElectrumServer.serverCapability = new ServerCapability(false, false, false).withServerFeatures(features);
        //The fake answers without the transport, but getTransport() would otherwise build one from the configured server
        ElectrumServer.transport = new TcpTransport(HostAndPort.fromParts("localhost", 1));
    }

    private void syncHeaders(int height) throws ServerException {
        server.tipHeight = height;
        new ElectrumServer().syncHeaders(new ChainTip(height, chain.get(height - 1)));
    }

    /**
     * Subscribes as the start of a scan does, which is otherwise run by a JavaFX service.
     */
    private static void subscribe(WalletForm walletForm) throws Exception {
        Wallet wallet = walletForm.getWallet();
        ElectrumServer.holdSilentPaymentSubscription(wallet, wallet.getSilentPaymentScanAddress(), wallet.getNeededScanStart());
        Field held = WalletForm.class.getDeclaredField("spSubscriptionHeld");
        held.setAccessible(true);
        held.setBoolean(walletForm, true);
    }

    private static boolean finishScan(WalletForm walletForm, int height) throws Exception {
        Method updateWallets = WalletForm.class.getDeclaredMethod("updateWallets", Integer.class, Wallet.class);
        updateWallets.setAccessible(true);
        try {
            updateWallets.invoke(walletForm, height, walletForm.getWallet().copy());
            return false;
        } catch(InvocationTargetException e) {
            assertEquals("Toolkit not initialized", e.getCause().getMessage());
            return true;
        }
    }

    private static boolean newBlock(WalletForm walletForm, int height) {
        return notifies(() -> walletForm.newBlock(new NewBlockEvent(height, null)));
    }

    private static boolean headersSynced(WalletForm walletForm) {
        return notifies(() -> walletForm.blockHeadersSynced(new BlockHeadersSyncedEvent()));
    }

    /**
     * Returns whether the call notified a change, which is posted through Platform.runLater. No test here starts the JavaFX toolkit, so reaching that call
     * is observable as its refusal.
     */
    private static boolean notifies(Runnable call) {
        try {
            call.run();
            return false;
        } catch(IllegalStateException e) {
            assertEquals("Toolkit not initialized", e.getMessage());
            return true;
        }
    }

    private static void deleteHeaders() {
        File[] files = Storage.getHeadersDir().listFiles();
        if(files != null) {
            for(File file : files) {
                assertTrue(file.delete());
            }
        }
    }

    private static List<BlockHeader> mineChain(int count) {
        List<BlockHeader> chain = new ArrayList<>();
        BlockHeader previous = Network.REGTEST.getGenesisHeader();
        for(int i = 0; i < count; i++) {
            previous = mineHeader(previous, 1600000000L + i);
            chain.add(previous);
        }

        return chain;
    }

    private static BlockHeader mineHeader(BlockHeader previous, long time) {
        for(long nonce = 0; nonce < 1000; nonce++) {
            BlockHeader header = new BlockHeader(1, previous.getHash(), Sha256Hash.ZERO_HASH, null, time, 0x207fffffL, nonce);
            if(header.verifyProofOfWork()) {
                return header;
            }
        }

        throw new IllegalStateException("Could not mine a regtest header at time " + time);
    }

    private static Wallet silentPaymentsWallet() {
        ECKey scanKey = ECKey.fromPrivate(Utils.hexToBytes("a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"));
        ECKey spendKey = ECKey.fromPrivate(Utils.hexToBytes("b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3"));
        Keystore keystore = new Keystore("Keystore 1");
        keystore.setSilentPaymentScanAddress(new SilentPaymentScanAddress(scanKey, ECKey.fromPublicOnly(spendKey)));
        keystore.setKeyDerivation(new KeyDerivation("00000000", "m/352'/0'/0'"));

        return wallet(PolicyType.SINGLE_SP, ScriptType.P2TR, keystore);
    }

    private static Wallet hdWallet() {
        Keystore keystore = new Keystore("Keystore 1");
        keystore.setKeyDerivation(new KeyDerivation("00000000", "m/84'/0'/0'"));
        keystore.setExtendedPublicKey(ExtendedKey.fromDescriptor(TEST_XPUB));

        return wallet(PolicyType.SINGLE_HD, ScriptType.P2WPKH, keystore);
    }

    private static Wallet wallet(PolicyType policyType, ScriptType scriptType, Keystore keystore) {
        Wallet wallet = new Wallet();
        wallet.setPolicyType(policyType);
        wallet.setScriptType(scriptType);
        wallet.getKeystores().add(keystore);
        wallet.setDefaultPolicy(Policy.getPolicy(policyType, scriptType, wallet.getKeystores(), 1));
        assertTrue(wallet.isValid());

        return wallet;
    }

    /**
     * Serves the headers of a chain, and records where each silent payments scan was asked to start.
     */
    private static class FakeElectrumServerRpc extends SimpleElectrumServerRpc {
        private final List<BlockHeader> chain;
        private int tipHeight;
        private int scanStart;

        private FakeElectrumServerRpc(List<BlockHeader> chain) {
            this.chain = chain;
        }

        @Override
        public SilentPaymentsSubscription subscribeSilentPayments(Transport transport, Wallet wallet, String scanPrivateKey, String spendPublicKey, Object start, int[] labels) {
            scanStart = (Integer)start;
            return new SilentPaymentsSubscription(wallet.getSilentPaymentScanAddress().getAddress(), new Integer[0], scanStart);
        }

        @Override
        public BlockHeaders getBlockHeadersChunk(Transport transport, int startHeight, int count) {
            List<BlockHeader> headers = chain.subList(startHeight - 1, Math.min(tipHeight, startHeight - 1 + count));
            BlockHeaders blockHeaders = new BlockHeaders();
            blockHeaders.count = headers.size();
            blockHeaders.max = HeaderChainState.RETARGET_INTERVAL;
            blockHeaders.hex = headers.stream().map(header -> Utils.bytesToHex(header.bitcoinSerialize())).collect(Collectors.joining());

            return blockHeaders;
        }
    }
}
