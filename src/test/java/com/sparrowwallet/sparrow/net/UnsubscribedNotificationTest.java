package com.sparrowwallet.sparrow.net;

import com.google.common.net.HostAndPort;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.protocol.BlockHeader;
import com.sparrowwallet.sparrow.TestHome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * A server can send a notification on any connection, including one that has not subscribed to anything yet and one made only to test the server,
 * which never will. What it announces there is not passed on, while a connection that has subscribed is notified as before.
 */
public class UnsubscribedNotificationTest {
    private static final String GENESIS_HEADER_HEX = "0100000000000000000000000000000000000000000000000000000000000000000000003ba3edfd7a7b12b27ac72c3e67768f617fc81bc3888a51323a9fb8aa4b1e5e4a29ab5f49ffff001d1dac2b7c";
    private static final int SUBSCRIBED_HEIGHT = 1;
    private static final int ANNOUNCED_HEIGHT = 2;
    private static final Pattern ID_PATTERN = Pattern.compile("\"id\"\\s*:\\s*(\\d+)");

    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    private ElectrumServerRpc previousElectrumServerRpc;
    private CloseableTransport previousTransport;
    private long previousTipReceivedAt;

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
        previousElectrumServerRpc = ElectrumServer.electrumServerRpc;
        previousTransport = ElectrumServer.transport;
        previousTipReceivedAt = ElectrumServer.lastTipReceivedAt;
        ElectrumServer.electrumServerRpc = new SimpleElectrumServerRpc();
        ElectrumServer.tipReachedCheckpoints = false;
        ElectrumServer.retrievedBlockHeaders.clear();
    }

    @AfterEach
    public void tearDown() {
        ElectrumServer.electrumServerRpc = previousElectrumServerRpc;
        ElectrumServer.transport = previousTransport;
        ElectrumServer.lastTipReceivedAt = previousTipReceivedAt;
        ElectrumServer.tipReachedCheckpoints = false;
        ElectrumServer.retrievedBlockHeaders.clear();
    }

    @Test
    public void aConnectionThatHasNotSubscribedIgnoresAnAnnouncedTip() throws Exception {
        assertNull(getHeaderAfterAnnouncement(false));
    }

    @Test
    public void aConnectionThatHasSubscribedReceivesAnAnnouncedTip() throws Exception {
        assertEquals(GENESIS_HEADER_HEX, getHeaderAfterAnnouncement(true));
    }

    /**
     * Returns the header recorded for the height the server announces a tip at, which it does after the block headers subscription where there is one.
     * The new block event is posted through Platform.runLater, and no test here starts the JavaFX toolkit, so the header recorded ahead of that call
     * is what shows the announcement was passed on.
     */
    private String getHeaderAfterAnnouncement(boolean subscribe) throws Exception {
        try(ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            TcpTransport transport = new TcpTransport(HostAndPort.fromParts("127.0.0.1", serverSocket.getLocalPort()));
            transport.connect();
            ElectrumServer.transport = transport;

            Thread server = new Thread(() -> respondThenAnnounce(serverSocket, subscribe ? 2 : 1));
            server.setDaemon(true);
            server.start();

            Thread reader = new Thread(() -> {
                try {
                    transport.readInputLoop();
                } catch(ServerException e) {
                    //Expected once the transport is closed
                }
            });
            reader.setDaemon(true);
            reader.start();

            try {
                return assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
                    if(subscribe) {
                        assertEquals(SUBSCRIBED_HEIGHT, new ElectrumServer().subscribeBlockHeaders().height);
                    }
                    //The announcement precedes the response to this request, so it has been handled once the response is returned
                    transport.pass("{\"jsonrpc\":\"2.0\",\"method\":\"server.ping\",\"id\":100}");
                    BlockHeader announced = ElectrumServer.retrievedBlockHeaders.get(ANNOUNCED_HEIGHT);
                    return announced == null ? null : Utils.bytesToHex(announced.bitcoinSerialize());
                });
            } finally {
                transport.close();
            }
        }
    }

    /**
     * Answers each request in turn, and announces a new tip ahead of the response to the last of them.
     */
    private static void respondThenAnnounce(ServerSocket serverSocket, int requests) {
        try(Socket socket = serverSocket.accept()) {
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
            for(int i = 1; i <= requests; i++) {
                String request = in.readLine();
                Matcher id = ID_PATTERN.matcher(request);
                if(!id.find()) {
                    throw new IllegalStateException("Request without an id: " + request);
                }
                if(i == requests) {
                    out.println("{\"jsonrpc\":\"2.0\",\"method\":\"blockchain.headers.subscribe\",\"params\":[" + tip(ANNOUNCED_HEIGHT) + "]}");
                }
                String result = request.contains("blockchain.headers.subscribe") ? tip(SUBSCRIBED_HEIGHT) : "null";
                out.println("{\"jsonrpc\":\"2.0\",\"id\":" + id.group(1) + ",\"result\":" + result + "}");
            }
            in.readLine();
        } catch(Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String tip(int height) {
        return "{\"height\":" + height + ",\"hex\":\"" + GENESIS_HEADER_HEX + "\"}";
    }
}
