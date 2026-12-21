package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.sparrow.TestHome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class ConfigTest {
    @TempDir
    private static Path tempHome;
    private static TestHome testHome;

    @BeforeAll
    public static void setUpAll() {
        testHome = TestHome.use(tempHome);
    }

    @AfterAll
    public static void tearDownAll() {
        testHome.restore();
    }

    @BeforeEach
    public void setUp() throws IOException {
        Files.deleteIfExists(new File(Storage.getConfigDir(), Config.CONFIG_FILENAME).toPath());
    }

    @Test
    public void coreServerAliasNamesOneServer() {
        Config config = Config.load();
        Server first = new Server("http://first.local:8332");
        Server second = new Server("http://second.local:8332");
        config.addRecentCoreServer(first);
        config.addRecentCoreServer(second);

        Assertions.assertTrue(config.setCoreServerAlias(new Server(first.getUrl(), "Home node")));
        Assertions.assertFalse(config.setCoreServerAlias(new Server(second.getUrl(), "Home node")));
        Assertions.assertEquals(List.of("http://first.local:8332|Home node", "http://second.local:8332"), getServers(config.getRecentCoreServers()));

        Assertions.assertTrue(config.setCoreServerAlias(new Server(second.getUrl(), "New node")));
        Assertions.assertTrue(config.setCoreServerAlias(new Server(first.getUrl(), "Home node")));
        Assertions.assertEquals(List.of("http://first.local:8332|Home node", "http://second.local:8332|New node"), getServers(config.getRecentCoreServers()));

        Assertions.assertTrue(config.setCoreServerAlias(new Server(first.getUrl())));
        Assertions.assertTrue(config.setCoreServerAlias(new Server(second.getUrl(), "Home node")));
        Assertions.assertEquals(List.of("http://first.local:8332", "http://second.local:8332|Home node"), getServers(config.getRecentCoreServers()));
        Assertions.assertEquals(getServers(config.getRecentCoreServers()), getServers(Config.load().getRecentCoreServers()));
    }

    @Test
    public void electrumServerAliasNamesOneServer() {
        Config config = Config.load();
        Server first = new Server("tcp://first.local:50001");
        Server second = new Server("ssl://second.local:50002");
        config.addRecentElectrumServer(first);
        config.addRecentElectrumServer(second);

        Assertions.assertTrue(config.setElectrumServerAlias(new Server(first.getUrl(), "Home server")));
        Assertions.assertFalse(config.setElectrumServerAlias(new Server(second.getUrl(), "Home server")));
        Assertions.assertEquals(List.of("tcp://first.local:50001|Home server", "ssl://second.local:50002"), getServers(config.getRecentElectrumServers()));

        Assertions.assertTrue(config.setElectrumServerAlias(new Server(first.getUrl())));
        Assertions.assertTrue(config.setElectrumServerAlias(new Server(second.getUrl(), "Home server")));
        Assertions.assertEquals(List.of("tcp://first.local:50001", "ssl://second.local:50002|Home server"), getServers(config.getRecentElectrumServers()));
    }

    @Test
    public void recentServerIsAddedWithoutAnAliasInUse() {
        Config config = Config.load();
        config.addRecentCoreServer(new Server("http://third.local:8332", "Office node"));
        config.addRecentCoreServer(new Server("http://fourth.local:8332", "Office node"));
        config.addRecentElectrumServer(new Server("tcp://third.local:50001", "Office server"));
        config.addRecentElectrumServer(new Server("tcp://fourth.local:50001", "Office server"));

        Assertions.assertEquals(List.of("http://third.local:8332|Office node", "http://fourth.local:8332"), getServers(config.getRecentCoreServers()));
        Assertions.assertEquals(List.of("tcp://third.local:50001|Office server", "tcp://fourth.local:50001"), getServers(config.getRecentElectrumServers()));
    }

    @Test
    public void loadKeepsAnAliasOnTheFirstServerOnly() throws IOException {
        Files.writeString(new File(Storage.getConfigDir(), Config.CONFIG_FILENAME).toPath(), """
                {
                  "recentCoreServers": ["http://first.local:8332|Home node", "http://second.local:8332|Home node", "http://third.local:8333|Other node", "http://fourth.local"],
                  "recentElectrumServers": ["tcp://first.local:50001|Home server", "ssl://second.local:50002|Home server", "tcp://third.local:50001"]
                }
                """);

        Config config = Config.load();
        Assertions.assertEquals(List.of("http://first.local:8332|Home node", "http://second.local:8332", "http://third.local:8333|Other node", "http://fourth.local"),
                getServers(config.getRecentCoreServers()));
        Assertions.assertEquals(List.of("tcp://first.local:50001|Home server", "ssl://second.local:50002", "tcp://third.local:50001"),
                getServers(config.getRecentElectrumServers()));
    }

    @Test
    public void configuredServerIsSetWithoutAnAliasInUse() {
        Config config = Config.load();
        config.addRecentCoreServer(new Server("http://first.local:8332", "Home node"));
        config.addRecentCoreServer(new Server("http://second.local:8332"));
        config.addRecentElectrumServer(new Server("tcp://first.local:50001", "Home server"));
        config.addRecentElectrumServer(new Server("tcp://second.local:50001"));

        config.setCoreServer(new Server("http://second.local:8332", "Home node"));
        config.setElectrumServer(new Server("tcp://second.local:50001", "Home server"));
        Assertions.assertEquals("http://second.local:8332", config.getCoreServer().toString());
        Assertions.assertEquals("tcp://second.local:50001", config.getElectrumServer().toString());
        Assertions.assertEquals("http://second.local:8332", Config.load().getCoreServer().toString());

        config.setCoreServer(new Server("http://first.local:8332", "Home node"));
        config.setElectrumServer(new Server("tcp://first.local:50001", "Home server"));
        Assertions.assertEquals("http://first.local:8332|Home node", config.getCoreServer().toString());
        Assertions.assertEquals("tcp://first.local:50001|Home server", config.getElectrumServer().toString());

        config.setCoreServer(new Server("http://third.local:8332", "Other node"));
        config.setElectrumServer(null);
        Assertions.assertEquals("http://third.local:8332|Other node", config.getCoreServer().toString());
        Assertions.assertNull(config.getElectrumServer());
    }

    @Test
    public void configuredServerLosesAnAliasSetOnAnotherServer() {
        Config config = Config.load();
        config.addRecentCoreServer(new Server("http://first.local:8332"));
        config.addRecentElectrumServer(new Server("tcp://first.local:50001"));
        config.setCoreServer(new Server("http://second.local:8332", "Home node"));
        config.setElectrumServer(new Server("tcp://second.local:50001", "Home server"));

        Assertions.assertTrue(config.setCoreServerAlias(new Server("http://first.local:8332", "Home node")));
        Assertions.assertTrue(config.setElectrumServerAlias(new Server("tcp://first.local:50001", "Home server")));
        Assertions.assertEquals("http://second.local:8332", config.getCoreServer().toString());
        Assertions.assertEquals("tcp://second.local:50001", config.getElectrumServer().toString());

        config.addRecentCoreServer(new Server("http://second.local:8332", "Home node"));
        Assertions.assertEquals(List.of("http://first.local:8332|Home node", "http://second.local:8332"), getServers(config.getRecentCoreServers()));
    }

    @Test
    public void configuredServerTakesItsNewAlias() {
        Config config = Config.load();
        config.addRecentCoreServer(new Server("http://first.local:8332", "Home node"));
        config.addRecentElectrumServer(new Server("tcp://first.local:50001", "Home server"));
        config.setCoreServer(new Server("http://first.local:8332", "Home node"));
        config.setElectrumServer(new Server("tcp://first.local:50001", "Home server"));

        Assertions.assertTrue(config.setCoreServerAlias(new Server("http://first.local:8332", "New node")));
        Assertions.assertTrue(config.setElectrumServerAlias(new Server("tcp://first.local:50001", "New server")));
        Assertions.assertEquals("http://first.local:8332|New node", config.getCoreServer().toString());
        Assertions.assertEquals("tcp://first.local:50001|New server", config.getElectrumServer().toString());
        Assertions.assertEquals("http://first.local:8332|New node", Config.load().getCoreServer().toString());

        Assertions.assertTrue(config.setCoreServerAlias(new Server("http://first.local:8332")));
        Assertions.assertTrue(config.setElectrumServerAlias(new Server("tcp://first.local:50001")));
        Assertions.assertEquals("http://first.local:8332", config.getCoreServer().toString());
        Assertions.assertEquals("tcp://first.local:50001", config.getElectrumServer().toString());
    }

    @Test
    public void loadSetsTheConfiguredServerWithoutAnAliasInUse() throws IOException {
        Files.writeString(new File(Storage.getConfigDir(), Config.CONFIG_FILENAME).toPath(), """
                {
                  "coreServer": "http://second.local:8332|Home node",
                  "recentCoreServers": ["http://first.local:8332|Home node", "http://second.local:8332|Home node"],
                  "electrumServer": "tcp://first.local:50001|Home server",
                  "recentElectrumServers": ["tcp://first.local:50001|Home server", "ssl://second.local:50002|Home server"]
                }
                """);

        Config config = Config.load();
        Assertions.assertEquals("http://second.local:8332", config.getCoreServer().toString());
        Assertions.assertEquals("tcp://first.local:50001|Home server", config.getElectrumServer().toString());
    }

    @Test
    public void aliasContainingTheSeparatorIsLoadedAsEntered() throws IOException {
        for(String alias : List.of("home|backup", "home|", "|backup", "|", "home||backup")) {
            Files.deleteIfExists(new File(Storage.getConfigDir(), Config.CONFIG_FILENAME).toPath());
            Config config = Config.load();
            config.setProxyServer("127.0.0.1:9050");
            config.addRecentCoreServer(new Server("http://first.local:8332"));
            config.addRecentElectrumServer(new Server("tcp://first.local:50001"));
            config.setCoreServer(new Server("http://first.local:8332"));
            config.setElectrumServer(new Server("tcp://first.local:50001"));
            Assertions.assertTrue(config.setCoreServerAlias(new Server("http://first.local:8332", alias)));
            Assertions.assertTrue(config.setElectrumServerAlias(new Server("tcp://first.local:50001", alias)));

            Config loaded = Config.load();
            Assertions.assertEquals("127.0.0.1:9050", loaded.getProxyServer(), "The other settings must be loaded with an alias of " + alias);
            Assertions.assertEquals(alias, loaded.getCoreServer().getAlias());
            Assertions.assertEquals(alias, loaded.getElectrumServer().getAlias());
            Assertions.assertEquals("http://first.local:8332", loaded.getCoreServer().getUrl());
            Assertions.assertEquals("tcp://first.local:50001", loaded.getElectrumServer().getUrl());
            Assertions.assertEquals(List.of("http://first.local:8332|" + alias), getServers(loaded.getRecentCoreServers()));
            Assertions.assertEquals(List.of("tcp://first.local:50001|" + alias), getServers(loaded.getRecentElectrumServers()));
        }
    }

    @Test
    public void emptyAliasIsLoadedAsNone() throws IOException {
        Files.writeString(new File(Storage.getConfigDir(), Config.CONFIG_FILENAME).toPath(), """
                {
                  "coreServer": "http://first.local:8332|",
                  "electrumServer": "tcp://first.local:50001"
                }
                """);

        Config config = Config.load();
        Assertions.assertEquals("http://first.local:8332", config.getCoreServer().toString());
        Assertions.assertEquals("tcp://first.local:50001", config.getElectrumServer().toString());
    }

    private static List<String> getServers(List<Server> servers) {
        return servers.stream().map(Server::toString).toList();
    }
}
