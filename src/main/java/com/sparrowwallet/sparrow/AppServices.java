package com.sparrowwallet.sparrow;

import com.google.common.eventbus.Subscribe;
import com.google.common.net.HostAndPort;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.OsType;
import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.EncryptionType;
import com.sparrowwallet.drongo.crypto.InvalidPasswordException;
import com.sparrowwallet.drongo.crypto.Key;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.control.DialogImage;
import com.sparrowwallet.sparrow.control.WalletPasswordDialog;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.net.Auth47;
import com.sparrowwallet.drongo.protocol.BlockHeader;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.psbt.PSBT;
import com.sparrowwallet.drongo.silentpayments.InvalidSilentPaymentException;
import com.sparrowwallet.drongo.uri.BitcoinURI;
import com.sparrowwallet.sparrow.control.TrayManager;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.*;
import com.sparrowwallet.sparrow.net.*;
import io.reactivex.rxjavafx.schedulers.JavaFxScheduler;
import io.reactivex.subjects.PublishSubject;
import javafx.application.Application;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.concurrent.ScheduledService;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import javafx.event.EventHandler;
import javafx.concurrent.Worker;
import javafx.fxml.FXMLLoader;
import javafx.scene.AccessibleRole;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.TraversalDirection;
import javafx.scene.control.*;
import javafx.scene.control.Dialog;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.text.Font;
import javafx.stage.FileChooser;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;
import org.controlsfx.glyphfont.Glyph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.awt.desktop.OpenFilesHandler;
import java.awt.desktop.OpenURIHandler;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.net.*;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.sparrowwallet.sparrow.AppController.CONNECTION_FAILED_PREFIX;
import static com.sparrowwallet.sparrow.control.DownloadVerifierDialog.*;

public class AppServices {
    private static final Logger log = LoggerFactory.getLogger(AppServices.class);

    private static final int SERVER_PING_PERIOD_SECS = 60;
    private static final int PUBLIC_SERVER_RETRY_PERIOD_SECS = 3;
    private static final int PRIVATE_SERVER_RETRY_PERIOD_SECS = 15;
    public static final int ENUMERATE_HW_PERIOD_SECS = 30;
    public static final int RATES_PERIOD_SECS = 5 * 60;
    private static final int VERSION_CHECK_PERIOD_HOURS = 24;
    private static final int CONNECTION_DELAY_SECS = 2;
    private static final int RATES_DELAY_SECS_DEFAULT = 2;
    private static final int RATES_DELAY_SECS_WINDOWS = 5;
    public static final ExchangeSource DEFAULT_EXCHANGE_SOURCE = ExchangeSource.COINGECKO;
    public static final Currency DEFAULT_FIAT_CURRENCY = Currency.getInstance("USD");
    private static final String TOR_DEFAULT_PROXY_CIRCUIT_ID = "default";

    public static final List<Integer> TARGET_BLOCKS_RANGE = List.of(1, 2, 3, 4, 5, 10, 25, 50);
    private static final List<Double> LONG_FEE_RATES_RANGE = List.of(1d, 2d, 4d, 8d, 16d, 32d, 64d, 128d, 256d, 512d, 1024d, 2048d, 4096d, 8192d);
    public static final double FALLBACK_FEE_RATE = 20000d / 1000;
    public static final double TESTNET_FALLBACK_FEE_RATE = 1000d / 1000;
    private static final EventHandler<javafx.scene.input.KeyEvent> FORWARD_UNUSED_ESCAPE = event -> {
        if(event.getCode() == KeyCode.ESCAPE && event.getTarget() instanceof Node node && node.getParent() != null && isEscapeUnused(node)) {
            event.consume();
            node.getParent().fireEvent(event);
        }
    };
    private static final ChangeListener<Boolean> NOT_FOCUS_TRAVERSABLE = (observable, wasTraversable, traversable) -> {
        if(traversable) {
            ((Node)((ReadOnlyProperty<?>)observable).getBean()).setFocusTraversable(false);
        }
    };

    private static AppServices INSTANCE;

    private final InteractionServices interactionServices;

    private static HttpClientService httpClientService;

    private final Application application;

    private final Map<Window, List<WalletTabData>> walletWindows = new LinkedHashMap<>();

    private TrayManager trayManager;

    private final PublishSubject<NewBlockEvent> newBlockSubject = PublishSubject.create();

    private static Image windowIcon;

    private static final BooleanProperty onlineProperty = new SimpleBooleanProperty(false);

    private ExchangeSource.RatesService ratesService;

    private ExchangeSource.HistoricalRatesService historicalRatesService;

    private ElectrumServer.ConnectionService connectionService;

    private ElectrumServer.FeeRatesService feeRatesService;

    private Hwi.ScheduledEnumerateService deviceEnumerateService;

    private VersionCheckService versionCheckService;

    private TorService torService;

    private ScheduledService<Void> preventSleepService;

    private static volatile ChainTip announcedTip;

    private static volatile boolean systemDarkTheme;

    private static final Map<Integer, BlockSummary> blockSummaries = new ConcurrentHashMap<>();

    private static Map<Integer, Double> targetBlockFeeRates;

    private static Double nextBlockMedianFeeRate;

    private static final TreeMap<Date, Set<MempoolRateSize>> mempoolHistogram = new TreeMap<>();

    private static Double minimumRelayFeeRate;

    private static Double serverMinimumRelayFeeRate;

    private static CurrencyRate fiatCurrencyExchangeRate;

    private static List<Device> devices;

    private static final List<File> argFiles = new ArrayList<>();

    private static final List<URI> argUris = new ArrayList<>();

    private static final Map<Sha256Hash, BitcoinURI> payjoinURIs = new HashMap<>();

    private final ChangeListener<Boolean> onlineServicesListener = new ChangeListener<>() {
        @Override
        public void changed(ObservableValue<? extends Boolean> observable, Boolean oldValue, Boolean online) {
            if(online) {
                if(Config.get().requiresInternalTor() && !isTorRunning()) {
                    if(torService.getState() == Worker.State.SCHEDULED) {
                        torService.cancel();
                        torService.reset();
                    }

                    if(torService.getState() != Worker.State.RUNNING) {
                        torService.start();
                    }
                } else {
                    restartServices();
                }
            } else {
                connectionService.cancel();
                ratesService.cancel();
                versionCheckService.cancel();

                if(httpClientService != null) {
                    HttpClientService.ShutdownService shutdownService = new HttpClientService.ShutdownService(httpClientService);
                    shutdownService.start();
                }
            }
        }
    };

    private static final OpenURIHandler openURIHandler = event -> {
        openURI(event.getURI());
    };

    private static final OpenFilesHandler openFilesHandler = event -> {
        openFiles(event.getFiles(), null);
    };

    private AppServices(Application application, InteractionServices interactionServices) {
        this.application = application;
        this.interactionServices = interactionServices;

        newBlockSubject.buffer(4, TimeUnit.SECONDS)
                .filter(newBlockEvents -> !newBlockEvents.isEmpty())
                .observeOn(JavaFxScheduler.platform())
                .subscribe(this::fetchBlockSummaries, exception -> log.error("Error fetching block summaries", exception));

        EventManager.get().register(this);
    }

    public void start() {
        Config config = Config.get();
        connectionService = createConnectionService();
        registerHeaderSyncService();
        feeRatesService = createFeeRatesService();
        ratesService = createRatesService(config.getExchangeSource(), config.getFiatCurrency());
        versionCheckService = createVersionCheckService();
        torService = createTorService();
        preventSleepService = createPreventSleepService();

        onlineProperty.addListener(onlineServicesListener);
        minimumRelayFeeRate = getConfiguredMinimumRelayFeeRate(config);

        if(config.getMode() == Mode.ONLINE) {
            if(config.requiresInternalTor()) {
                torService.start();
            } else {
                restartServices();
            }
        } else {
            EventManager.get().post(new DisconnectionEvent());
        }

        addURIHandlers();
    }

    private void restartServices() {
        Config config = Config.get();
        if(config.hasServer()) {
            restartService(connectionService);
        }

        if(config.isFetchRates()) {
            restartService(ratesService);
        }

        if(config.isCheckNewVersions() && Network.get() == Network.MAINNET && Interface.get() == Interface.DESKTOP) {
            restartService(versionCheckService);
        }

        if(config.isPreventSleep()) {
            restartService(preventSleepService);
        }
    }

    private void restartService(ScheduledService<?> service) {
        if(service.isRunning()) {
            service.cancel();
        }

        if(service.getState() == Worker.State.CANCELLED || service.getState() == Worker.State.FAILED) {
            service.reset();
        }

        if(!service.isRunning()) {
            service.start();
        }
    }

    public void stop() {
        if(connectionService != null) {
            connectionService.cancel();
        }

        if(ratesService != null) {
            ratesService.cancel();
        }

        if(versionCheckService != null) {
            versionCheckService.cancel();
        }

        if(httpClientService != null) {
            HttpClientService.ShutdownService shutdownService = new HttpClientService.ShutdownService(httpClientService);
            shutdownService.start();
        }

        if(Tor.getDefault() != null) {
            Tor.getDefault().close();
        }
    }

    private ElectrumServer.ConnectionService createConnectionService() {
        ElectrumServer.ConnectionService connectionService = new ElectrumServer.ConnectionService();
        //Delay startup on first connection to Bitcoin Core to allow any unencrypted wallets to open first
        connectionService.setDelay(Config.get().getServerType() == ServerType.BITCOIN_CORE ? Duration.seconds(CONNECTION_DELAY_SECS) : Duration.ZERO);
        connectionService.setPeriod(Duration.seconds(SERVER_PING_PERIOD_SECS));
        connectionService.setRestartOnFailure(true);
        EventManager.get().register(connectionService);

        connectionService.setOnRunning(workerStateEvent -> {
            connectionService.setDelay(Duration.ZERO);
            if(!ElectrumServer.isConnected()) {
                EventManager.get().post(new ConnectionStartEvent(Config.get().getServerDisplayName()));
            }
        });
        connectionService.setOnSucceeded(successEvent -> {
            connectionService.setPeriod(Duration.seconds(SERVER_PING_PERIOD_SECS));
            connectionService.setRestartOnFailure(true);

            onlineProperty.removeListener(onlineServicesListener);
            onlineProperty.setValue(true);
            onlineProperty.addListener(onlineServicesListener);

            FeeRatesUpdatedEvent event = connectionService.getValue();
            if(event != null) {
                EventManager.get().post(event);
            }
        });
        connectionService.setOnFailed(failEvent -> {
            //Close connection here to create a new transport next time we try
            connectionService.closeConnection();

            if(failEvent.getSource().getException() instanceof ServerConfigException) {
                connectionService.setRestartOnFailure(false);
            }

            if(failEvent.getSource().getException() instanceof TlsServerException tlsServerException && failEvent.getSource().getException().getCause() != null) {
                connectionService.setRestartOnFailure(false);
                if(tlsServerException.isCertificatePathFailure()) {
                    File crtFile = Config.get().getElectrumServerCert();
                    if(crtFile != null && Config.get().getServerType() == ServerType.ELECTRUM_SERVER) {
                        AppServices.showErrorDialog("SSL Handshake Failed", "The configured server certificate at " + crtFile.getAbsolutePath() + " did not match the certificate provided by the server at " + tlsServerException.getServer().getHost() + "." +
                                "\n\nThis may be simply due to a certificate renewal, or it may indicate a man-in-the-middle attack." +
                                "\n\nChange the configured server certificate if you would like to proceed.");
                    } else {
                        crtFile = Storage.getCertificateFile(tlsServerException.getServer().getHost());
                        if(crtFile == null) {
                            crtFile = Storage.getCaCertificateFile(tlsServerException.getServer().getHost());
                        }
                        if(crtFile != null) {
                            Date expiredAt = TcpOverTlsTransport.getExpiredAt(crtFile);
                            String problem = expiredAt != null ? "The saved certificate for the server at " + tlsServerException.getServer().getHost() + " expired at " + expiredAt + ", and the certificate the server provided could not be verified."
                                    : "The certificate provided by the server at " + tlsServerException.getServer().getHost() + " appears to have changed.";
                            Optional<ButtonType> optButton = AppServices.showErrorDialog("SSL Handshake Failed", problem +
                                    "\n\nThis may be simply due to a certificate renewal, or it may indicate a man-in-the-middle attack." +
                                    "\n\nDo you still want to proceed?", ButtonType.NO, ButtonType.YES);
                            if(optButton.isPresent() && optButton.get() == ButtonType.YES) {
                                if(crtFile.delete()) {
                                    Platform.runLater(() -> restartService(connectionService));
                                    return;
                                } else {
                                    AppServices.showErrorDialog("Could not delete certificate", "The certificate file at " + crtFile.getAbsolutePath() + " could not be deleted.\n\nPlease delete this file manually.");
                                }
                            }
                        }
                    }
                } else if(tlsServerException.getCause().getCause() instanceof UnknownCertificateExpiredException expiredException) {
                    Optional<ButtonType> optButton = AppServices.showErrorDialog("SSL Handshake Failed", "The certificate provided by the server at " + tlsServerException.getServer().getHost() + " has expired. "
                            + tlsServerException.getMessage() + "." +
                            "\n\nDo you still want to proceed?", ButtonType.NO, ButtonType.YES);
                    if(optButton.isPresent() && optButton.get() == ButtonType.YES) {
                        Storage.saveCertificate(tlsServerException.getServer().getHost(), expiredException.getCertificate());
                        Platform.runLater(() -> restartService(connectionService));
                        return;
                    }
                }
            }

            if(failEvent.getSource().getException() instanceof ProxyServerException && Config.get().isUseProxy() && Config.get().isAutoSwitchProxy() && Config.get().requiresTor()) {
                Config.get().setUseProxy(false);
                //These are started again once Tor is running
                ratesService.cancel();
                versionCheckService.cancel();
                Platform.runLater(() -> restartService(torService));
                return;
            }

            onlineProperty.removeListener(onlineServicesListener);
            onlineProperty.setValue(false);
            onlineProperty.addListener(onlineServicesListener);

            log.debug("Connection failed", failEvent.getSource().getException());
            if(Config.get().getServerType() == ServerType.PUBLIC_ELECTRUM_SERVER) {
                boolean changed = changePublicServer();
                connectionService.setPeriod(changed ? Duration.seconds(PUBLIC_SERVER_RETRY_PERIOD_SECS) : Duration.seconds(PRIVATE_SERVER_RETRY_PERIOD_SECS));
                EventManager.get().post(new ConnectionFailedEvent(failEvent.getSource().getException()));
                if(!changed) {
                    Platform.runLater(() -> EventManager.get().post(new StatusEvent(CONNECTION_FAILED_PREFIX + "No public servers available that can serve the open wallets, retrying later...")));
                }
            } else {
                connectionService.setPeriod(Duration.seconds(PRIVATE_SERVER_RETRY_PERIOD_SECS));
                EventManager.get().post(new ConnectionFailedEvent(failEvent.getSource().getException()));
            }
        });

        return connectionService;
    }

    private ElectrumServer.FeeRatesService createFeeRatesService() {
        ElectrumServer.FeeRatesService feeRatesService = new ElectrumServer.FeeRatesService();
        feeRatesService.setOnSucceeded(workerStateEvent -> {
            EventManager.get().post(feeRatesService.getValue());
        });

        return feeRatesService;
    }

    /**
     * The header sync service is driven entirely by the events it subscribes to - started by an announced tip, cancelled on disconnection - so nothing
     * here holds it or restarts it. Registering it with the event bus is what keeps it reachable for the life of the session.
     */
    private void registerHeaderSyncService() {
        ElectrumServer.HeaderSyncService headerSyncService = new ElectrumServer.HeaderSyncService();
        headerSyncService.setPeriod(Duration.seconds(ElectrumServer.HeaderSyncService.RETRY_PERIOD_SECS));
        headerSyncService.setRestartOnFailure(true);
        EventManager.get().register(headerSyncService);

        //The service is started by the tip it is told about, so a successful run has nothing left to do until the next one
        headerSyncService.setOnSucceeded(successEvent -> {
            headerSyncService.cancel();
            EventManager.get().post(new BlockHeadersSyncedEvent());
        });
        headerSyncService.setOnFailed(failEvent -> {
            log.warn("Failed to sync block headers, retrying in " + ElectrumServer.HeaderSyncService.RETRY_PERIOD_SECS + "s", failEvent.getSource().getException());
        });
    }

    private ExchangeSource.RatesService createRatesService(ExchangeSource exchangeSource, Currency currency) {
        ExchangeSource.RatesService ratesService = new ExchangeSource.RatesService(
                exchangeSource == null ? DEFAULT_EXCHANGE_SOURCE : exchangeSource,
                currency == null ? DEFAULT_FIAT_CURRENCY : currency);
        //Delay startup on first run, Windows requires a longer delay
        ratesService.setDelay(OsType.getCurrent() == OsType.WINDOWS ? Duration.seconds(RATES_DELAY_SECS_WINDOWS) : Duration.seconds(RATES_DELAY_SECS_DEFAULT));
        ratesService.setPeriod(Duration.seconds(RATES_PERIOD_SECS));
        ratesService.setRestartOnFailure(true);

        ratesService.setOnSucceeded(successEvent -> {
            ExchangeRatesUpdatedEvent event = ratesService.getValue();
            EventManager.get().post(event);

            //The daily rates are kept up to date for as long as the current rate is being retrieved, so that those a source provides for a limited period only are held from when it is selected
            if(event.getBtcRate() != null && (historicalRatesService == null || !historicalRatesService.isRunning())) {
                ExchangeSource.HistoricalRatesService historicalRatesService = new ExchangeSource.HistoricalRatesService(ratesService.getExchangeSource(), event.getCurrency());
                historicalRatesService.setOnSucceeded(_ -> {
                    if(historicalRatesService.getValue()) {
                        EventManager.get().post(new HistoricalRatesUpdatedEvent(ratesService.getExchangeSource(), event.getCurrency()));
                    }
                });
                this.historicalRatesService = historicalRatesService;
                historicalRatesService.start();
            }
        });

        return ratesService;
    }

    private VersionCheckService createVersionCheckService() {
        VersionCheckService versionCheckService = new VersionCheckService();
        versionCheckService.setDelay(Duration.seconds(10));
        versionCheckService.setPeriod(Duration.hours(VERSION_CHECK_PERIOD_HOURS));
        versionCheckService.setRestartOnFailure(true);

        versionCheckService.setOnSucceeded(successEvent -> {
            VersionUpdatedEvent event = versionCheckService.getValue();
            if(event != null) {
                EventManager.get().post(event);
            }
        });

        return versionCheckService;
    }

    private Hwi.ScheduledEnumerateService createDeviceEnumerateService() {
        Hwi.ScheduledEnumerateService enumerateService = new Hwi.ScheduledEnumerateService(null);
        enumerateService.setPeriod(Duration.seconds(Config.get().getEnumerateHwPeriod()));
        enumerateService.setOnSucceeded(workerStateEvent -> {
            List<Device> devices = enumerateService.getValue();

            //Null devices are returned if the app is currently prompting for a pin (the enumerate would clear the pin screen) or another device operation is in progress
            if(devices != null) {
                //If another instance of HWI is currently accessing the usb interface, HWI returns empty device models. Ignore this run if that happens
                List<Device> validDevices = devices.stream().filter(device -> device.getModel() != null).collect(Collectors.toList());
                if(validDevices.size() == devices.size()) {
                    Platform.runLater(() -> EventManager.get().post(new UsbDeviceEvent(devices)));
                }
            }
        });

        return enumerateService;
    }

    private TorService createTorService() {
        TorService torService = new TorService();
        torService.setPeriod(Duration.hours(1000));
        torService.setRestartOnFailure(true);

        torService.setOnRunning(workerStateEvent -> {
            EventManager.get().post(new TorBootStatusEvent());
        });
        torService.setOnSucceeded(workerStateEvent -> {
            Tor.setDefault(torService.getValue());
            torService.cancel();
            if(onlineProperty.get() || Config.get().getMode() == Mode.ONLINE) {
                restartServices();
            }
            EventManager.get().post(new TorReadyStatusEvent());
        });
        torService.setOnFailed(workerStateEvent -> {
            EventManager.get().post(new TorFailedStatusEvent(workerStateEvent.getSource().getException()));
        });

        return torService;
    }

    private ScheduledService<Void> createPreventSleepService() {
        ScheduledService<Void> preventSleepService = new ScheduledService<Void>() {
            @Override
            protected Task<Void> createTask() {
                return new Task<>() {
                    protected Void call() {
                        try {
                            Robot robot = new Robot();
                            robot.keyRelease(KeyEvent.VK_F16);
                        } catch(Exception e) {
                            log.debug("Error preventing sleep", e);
                        }

                        return null;
                    }
                };
            }
        };

        preventSleepService.setPeriod(Duration.minutes(1));
        return preventSleepService;
    }

    public void setPreventSleep(boolean preventSleep) {
        if(preventSleepService != null) {
            if(preventSleep) {
                restartService(preventSleepService);
            } else {
                preventSleepService.cancel();
            }
        }
    }

    private void fetchFeeRates() {
        if(feeRatesService != null && !feeRatesService.isRunning() && Config.get().getMode() != Mode.OFFLINE) {
            feeRatesService = createFeeRatesService();
            feeRatesService.start();
        }
    }

    private void fetchBlockSummaries(List<NewBlockEvent> newBlockEvents) {
        if(isConnected()) {
            ElectrumServer.BlockSummaryService blockSummaryService = new ElectrumServer.BlockSummaryService(newBlockEvents);
            blockSummaryService.setOnSucceeded(_ -> {
                EventManager.get().post(blockSummaryService.getValue());
            });
            blockSummaryService.setOnFailed(failedState -> {
                log.error("Error fetching block summaries", failedState.getSource().getException());
            });
            blockSummaryService.start();
        }
    }

    public static boolean isTorRunning() {
        return Tor.getDefault() != null;
    }

    //Until internal Tor is running there is no proxy for requests that must use it, and these would otherwise be made directly
    //Requests that are only made while connected to the server need no check, as the connection is not started until internal Tor is running
    public static boolean isWaitingForTor() {
        return Config.get().requiresInternalTor() && !isTorRunning();
    }

    public static boolean isTorStarting() {
        return get().torService != null && get().torService.getState() == Worker.State.RUNNING;
    }

    public static boolean isUsingProxy() {
        return isTorRunning() || Config.get().isUseProxy();
    }

    public static Proxy getProxy() {
        return getProxy(TOR_DEFAULT_PROXY_CIRCUIT_ID);
    }

    public static Proxy getProxy(String proxyCircuitId) {
        Config config = Config.get();
        Proxy proxy = null;
        if(config.isUseProxy() && config.getProxyServer() != null) {
            HostAndPort proxyHostAndPort = HostAndPort.fromString(config.getProxyServer());
            InetSocketAddress proxyAddress = new InetSocketAddress(proxyHostAndPort.getHost(), proxyHostAndPort.getPortOrDefault(ProxyTcpOverTlsTransport.DEFAULT_PROXY_PORT));
            proxy = new Proxy(Proxy.Type.SOCKS, proxyAddress);
        } else if(AppServices.isTorRunning()) {
            proxy = Tor.getDefault().getProxy();
        }

        //Setting new proxy authentication credentials will force a new Tor circuit to be created
        if(proxy != null) {
            Authenticator.setDefault(new Authenticator() {
                public PasswordAuthentication getPasswordAuthentication() {
                    return (new PasswordAuthentication("user", proxyCircuitId.toCharArray()));
                }
            });
        }

        return proxy;
    }

    public static void initialize(Application application) {
        INSTANCE = new AppServices(application, new DefaultInteractionServices());
    }

    public static void initialize(Application application, InteractionServices interactionServices) {
        INSTANCE = new AppServices(application, interactionServices);
    }

    public static AppServices get() {
        return INSTANCE;
    }

    public static InteractionServices getInteractionServices() {
        return get().interactionServices;
    }

    public static HttpClientService getHttpClientService() {
        HostAndPort torProxy = getTorProxy();
        if(httpClientService == null) {
            httpClientService = new HttpClientService(torProxy);
        } else {
            if(!Objects.equals(httpClientService.getTorProxy(), torProxy)) {
                httpClientService.setTorProxy(getTorProxy());
            }
        }

        return httpClientService;
    }

    public static HostAndPort getTorProxy() {
        return AppServices.isTorRunning() ?
                Tor.getDefault().getProxyHostAndPort() :
                (Config.get().getProxyServer() == null || Config.get().getProxyServer().isEmpty() || !Config.get().isUseProxy() ? null : HostAndPort.fromString(Config.get().getProxyServer()));
    }

    public static AppController newAppWindow(Stage stage) {
        try {
            FXMLLoader appLoader = new FXMLLoader(AppServices.class.getResource("app.fxml"));
            Parent root = appLoader.load();
            AppController appController = appLoader.getController();

            Scene scene = new Scene(root);
            scene.getStylesheets().add(AppServices.class.getResource("app.css").toExternalForm());

            stage.setTitle("Sparrow");
            stage.setMinWidth(750);
            stage.setMinHeight(708);
            stage.setScene(scene);
            stage.getIcons().add(getWindowIcon());

            appController.initializeView();
            stage.show();
            return appController;
        } catch(IOException e) {
            log.error("Could not load app FXML", e);
            throw new IllegalStateException(e);
        }
    }

    public static void runAfterDelay(long delay, Runnable runnable) {
        if(delay <= 0) {
            if(Platform.isFxApplicationThread()) {
                runnable.run();
            } else {
                Platform.runLater(runnable);
            }
        } else {
            ScheduledService<Void> delayService = new ScheduledService<>() {
                @Override
                protected Task<Void> createTask() {
                    return new Task<>() {
                        @Override
                        protected Void call() {
                            return null;
                        }
                    };
                }
            };
            delayService.setOnSucceeded(_ -> {
                delayService.cancel();
                runnable.run();
            });
            delayService.setDelay(Duration.millis(delay));
            delayService.start();
        }
    }

    private static Image getWindowIcon() {
        if(windowIcon == null) {
            windowIcon = new Image(SparrowWallet.class.getResourceAsStream("/image/sparrow-icon.png"));
        }

        return windowIcon;
    }

    public static boolean isReducedWindowHeight() {
        Window activeWindow = getActiveWindow();
        return (activeWindow != null && activeWindow.getHeight() < getReducedWindowHeight());
    }

    public static boolean isReducedWindowHeight(Node node) {
        return (node.getScene() != null && node.getScene().getWindow().getHeight() < getReducedWindowHeight());
    }

    private static double getReducedWindowHeight() {
        return OsType.getCurrent() != OsType.MACOS ? 802d : 768d;  //Check for menu bar of ~34px
    }

    public Application getApplication() {
        return application;
    }

    public void minimizeStage(Stage stage) {
        if(trayManager == null) {
            trayManager = new TrayManager();
        }

        trayManager.addStage(stage);
        stage.hide();
    }

    public static void onEscapePressed(Scene scene, Runnable runnable) {
        scene.setOnKeyPressed(event -> {
            if(event.getCode() == KeyCode.ESCAPE) {
                runnable.run();
            }
        });
    }

    //Text areas holding keys, addresses, scripts or messages to sign never need a typed tab character, so Tab moves focus on rather than trapping keyboard users
    public static void moveFocusOnTab(Node node) {
        node.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if(event.getCode() == KeyCode.TAB && !event.isShortcutDown() && !event.isControlDown() && !event.isAltDown()) {
                node.requestFocusTraversal(event.isShiftDown() ? TraversalDirection.PREVIOUS : TraversalDirection.NEXT);
                event.consume();
            }
        });
    }

    //Menu buttons consume Escape even when their menu is closed, and tables consume it even when no cell is being edited, so Escape on a
    //split button or in a table such as the search results did not close its dialog. Like a combo box, these pass Escape on to their parent.
    public static void forwardUnusedEscape() {
        Window.getWindows().addListener((ListChangeListener<Window>)change -> {
            while(change.next()) {
                for(Window window : change.getAddedSubList()) {
                    window.removeEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, FORWARD_UNUSED_ESCAPE);
                    window.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, FORWARD_UNUSED_ESCAPE);
                }
            }
        });
    }

    private static boolean isEscapeUnused(Node node) {
        return switch(node) {
            case MenuButton menuButton -> !menuButton.isShowing();
            case TableView<?> tableView -> tableView.getEditingCell() == null;
            case TreeTableView<?> treeTableView -> treeTableView.getEditingCell() == null;
            default -> false;
        };
    }

    //Charts make every data point a Tab stop while a screen reader is on, including points created before it started.
    //The charts here are read as a one-line summary, so their points are kept out of the Tab order.
    public static void keepChartPointsOutOfTabOrder(ObservableList<Node> plotChildren) {
        plotChildren.addListener((ListChangeListener<Node>)change -> {
            while(change.next()) {
                for(Node node : change.getAddedSubList()) {
                    node.focusTraversableProperty().removeListener(NOT_FOCUS_TRAVERSABLE);
                    node.focusTraversableProperty().addListener(NOT_FOCUS_TRAVERSABLE);
                    node.setFocusTraversable(false);
                }
            }
        });
    }

    public Map<Wallet, Storage> getOpenWallets() {
        Map<Wallet, Storage> openWallets = new LinkedHashMap<>();
        for(List<WalletTabData> walletTabDataList : walletWindows.values()) {
            for(WalletTabData walletTabData : walletTabDataList) {
                openWallets.put(walletTabData.getWallet(), walletTabData.getStorage());
            }
        }

        return openWallets;
    }

    public static void verifySilentPaymentScripts(Wallet signingWallet, PSBT psbt) throws InvalidSilentPaymentException {
        if(signingWallet != null) {
            signingWallet.verifySilentPaymentScripts(psbt);
        } else if(psbt != null && psbt.hasSilentPaymentOutputs()) {
            //A PSBT has no signing wallet until it is finalized, so its outputs are proven against the open wallet providing all of its inputs.
            //Without one there are no input keys to prove against, but such a PSBT cannot be signed here, and extraction proves its outputs against the final transaction
            Optional<Wallet> optInputWallet = get().getOpenWallets().keySet().stream()
                    .filter(wallet -> wallet.getSigningNodes(psbt).size() == psbt.getPsbtInputs().size()).findFirst();
            if(optInputWallet.isPresent()) {
                optInputWallet.get().verifySilentPaymentScripts(psbt);
            }
        }
    }

    public Wallet getWallet(String walletId) {
        return getOpenWallets().entrySet().stream().filter(entry -> entry.getValue().getWalletId(entry.getKey()).equals(walletId)).map(Map.Entry::getKey).findFirst().orElse(null);
    }

    public WalletTransaction getCreatedTransaction(Set<BlockTransactionHashIndex> utxos) {
        for(List<WalletTabData> walletTabDataList : walletWindows.values()) {
            for(WalletTabData walletTabData : walletTabDataList) {
                if(walletTabData.getWalletForm().getCreatedWalletTransaction() != null && utxos.equals(walletTabData.getWalletForm().getCreatedWalletTransaction().getSelectedUtxos().keySet())) {
                    return walletTabData.getWalletForm().getCreatedWalletTransaction();
                }
            }
        }

        return null;
    }

    public Window getWindowForWallet(String walletId) {
        Optional<Window> optWindow = walletWindows.entrySet().stream().filter(entry -> entry.getValue().stream().anyMatch(walletTabData -> walletTabData.getWalletForm().getWalletId().equals(walletId))).map(Map.Entry::getKey).findFirst();
        return optWindow.orElse(null);
    }

    public Window getWindowForPSBT(PSBT psbt) {
        Optional<Window> optWindow = walletWindows.entrySet().stream().filter(entry -> entry.getValue().stream().anyMatch(walletTabData -> walletTabData.getWallet().canSign(psbt))).map(Map.Entry::getKey).findFirst();
        return optWindow.orElse(null);
    }

    public double getWalletWindowMaxX() {
        return walletWindows.keySet().stream().mapToDouble(Window::getX).max().orElse(0d);
    }

    public static boolean isConnecting() {
        return get().connectionService != null && get().connectionService.isConnecting();
    }

    public static boolean isConnected() {
        return onlineProperty.get() && get().connectionService != null && get().connectionService.isConnected();
    }

    public static boolean cancelConnection() {
        if(get().connectionService != null && get().connectionService.isRunning()) {
            onlineProperty.set(false);
            get().connectionService.cancel();
            return true;
        }

        return false;
    }

    public static BooleanProperty onlineProperty() {
        return onlineProperty;
    }

    public static Integer getCurrentBlockHeight() {
        ChainTip tip = announcedTip;
        return tip == null ? null : tip.height();
    }

    public static BlockHeader getLatestBlockHeader() {
        ChainTip tip = announcedTip;
        return tip == null ? null : tip.header();
    }

    /**
     * The chain tip as the connected server last announced it, whose height and header are written together. A reader needing both must take them from
     * one of these, since the two accessors above read the tip separately and can straddle a new block, pairing a new height with the previous header.
     */
    public static ChainTip getAnnouncedTip() {
        return announcedTip;
    }

    public static void setAnnouncedTip(ChainTip announcedTip) {
        AppServices.announcedTip = announcedTip;
    }

    public static Map<Integer, BlockSummary> getBlockSummaries() {
        return blockSummaries;
    }

    public static Double getDefaultFeeRate() {
        int defaultTarget = TARGET_BLOCKS_RANGE.get((TARGET_BLOCKS_RANGE.size() / 2) - 1);
        return getTargetBlockFeeRates() == null ? getFallbackFeeRate() : getTargetBlockFeeRates().get(defaultTarget);
    }

    public static Double getMinimumFeeRate() {
        Optional<Double> optMinFeeRate = getTargetBlockFeeRates().values().stream().min(Double::compareTo);
        Double minRate = optMinFeeRate.orElse(getFallbackFeeRate());
        return Math.max(minRate, Transaction.DUST_RELAY_TX_FEE);
    }

    public static List<Double> getLongFeeRatesRange() {
        if(minimumRelayFeeRate == null || minimumRelayFeeRate >= Transaction.DEFAULT_MIN_RELAY_FEE) {
            return LONG_FEE_RATES_RANGE;
        } else {
            List<Double> longFeeRatesRange = new ArrayList<>();
            longFeeRatesRange.add(minimumRelayFeeRate);
            longFeeRatesRange.addAll(LONG_FEE_RATES_RANGE);
            return longFeeRatesRange;
        }
    }

    public static List<Double> getFeeRatesRange() {
        if(minimumRelayFeeRate == null || minimumRelayFeeRate >= Transaction.DEFAULT_MIN_RELAY_FEE) {
            return LONG_FEE_RATES_RANGE.subList(0, LONG_FEE_RATES_RANGE.size() - 3);
        } else {
            List<Double> longFeeRatesRange = getLongFeeRatesRange();
            return longFeeRatesRange.subList(0, longFeeRatesRange.size() - 4);
        }
    }

    public static Double getNextBlockMedianFeeRate() {
        return nextBlockMedianFeeRate == null ? getDefaultFeeRate() : nextBlockMedianFeeRate;
    }

    public static double getFallbackFeeRate() {
        return Network.get() == Network.MAINNET ? FALLBACK_FEE_RATE : TESTNET_FALLBACK_FEE_RATE;
    }

    public static Map<Integer, Double> getTargetBlockFeeRates() {
        return targetBlockFeeRates;
    }

    public static TreeMap<Date, Set<MempoolRateSize>> getMempoolHistogram() {
        return mempoolHistogram;
    }

    private void addMempoolRateSizes(Set<MempoolRateSize> rateSizes) {
        if(rateSizes.isEmpty()) {
            return;
        }

        LocalDateTime dateMinute = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES);
        if(mempoolHistogram.isEmpty()) {
            mempoolHistogram.put(Date.from(dateMinute.minusMinutes(1).atZone(ZoneId.systemDefault()).toInstant()), rateSizes);
        }

        mempoolHistogram.put(Date.from(dateMinute.atZone(ZoneId.systemDefault()).toInstant()), rateSizes);

        Date yesterday = Date.from(LocalDateTime.now().minusDays(1).atZone(ZoneId.systemDefault()).toInstant());
        mempoolHistogram.keySet().removeIf(date -> date.before(yesterday));

        ZonedDateTime twoHoursAgo = LocalDateTime.now().minusHours(2).atZone(ZoneId.systemDefault());
        mempoolHistogram.keySet().removeIf(date -> {
            ZonedDateTime dateTime = date.toInstant().atZone(ZoneId.systemDefault());
            return dateTime.isBefore(twoHoursAgo) && (dateTime.getMinute() % 10 != 0);
        });
    }

    public static Double getConfiguredMinimumRelayFeeRate(Config config) {
        return config.getMinRelayFeeRate() >= 0d && config.getMinRelayFeeRate() < Transaction.DEFAULT_MIN_RELAY_FEE ? config.getMinRelayFeeRate() : null;
    }

    public static Double getMinimumRelayFeeRate() {
        return minimumRelayFeeRate == null ? Transaction.DEFAULT_MIN_RELAY_FEE : minimumRelayFeeRate;
    }

    public static Double getServerMinimumRelayFeeRate() {
        return serverMinimumRelayFeeRate;
    }

    public static CurrencyRate getFiatCurrencyExchangeRate() {
        return fiatCurrencyExchangeRate;
    }

    public static List<Device> getDevices() {
        return devices == null ? new ArrayList<>() : devices;
    }

    public static BitcoinURI getPayjoinURI(PSBT psbt) {
        return psbt == null ? null : payjoinURIs.get(psbt.getTransaction().calculateTxId(false));
    }

    public static void addPayjoinURI(PSBT psbt, BitcoinURI bitcoinURI) {
        if(bitcoinURI.getPayjoinUrl() == null || bitcoinURI.getAddress() == null) {
            throw new IllegalArgumentException("Not a valid payjoin URI");
        }
        payjoinURIs.put(psbt.getTransaction().calculateTxId(false), bitcoinURI);
    }

    public static void clearPayjoinURI(PSBT psbt) {
        if(psbt != null) {
            payjoinURIs.remove(psbt.getTransaction().calculateTxId(false));
        }
    }

    public static void clearTransactionHistoryCache(Wallet wallet) {
        ElectrumServer.clearRetrievedScriptHashes(wallet);

        if(wallet.getPolicyType() == PolicyType.SINGLE_SP && wallet.isValid()) {
            ElectrumServer.releaseSilentPaymentSubscription(wallet.getSilentPaymentScanAddress());
        }

        for(Wallet childWallet : wallet.getChildWallets()) {
            if(childWallet.isNested()) {
                AppServices.clearTransactionHistoryCache(childWallet);
            }
        }
    }

    public static boolean isWalletFile(File file) {
        return Storage.isWalletFile(file);
    }

    public boolean changePublicServer() {
        List<PolicyType> policyTypes = getOpenWallets().keySet().stream().map(Wallet::getPolicyType).filter(Objects::nonNull).collect(Collectors.toList());
        return changePublicServer(policyTypes.isEmpty() ? List.of(PolicyType.SINGLE_HD) : policyTypes);
    }

    private boolean changePublicServer(List<PolicyType> policyTypes) {
        Config config = Config.get();
        List<Server> otherServers = PublicElectrumServer.getServers().stream().filter(pes -> pes.supportsAllPolicyTypes(policyTypes))
                .map(PublicElectrumServer::getServer).filter(server -> !server.equals(config.getPublicElectrumServer())).collect(Collectors.toList());
        if(!otherServers.isEmpty()) {
            config.setPublicElectrumServer(otherServers.get(ThreadLocalRandom.current().nextInt(otherServers.size())));
            return true;
        }
        return false;
    }

    public static Optional<ButtonType> showWarningDialog(String title, String content, ButtonType... buttons) {
        return showAlertDialog(title, content, Alert.AlertType.WARNING, buttons);
    }

    /**
     * Warns, without blocking the connection, that the configured Bitcoin Core node is neither on this computer or local network nor an onion address.
     * Returns whether the warning was shown, so that each settings view can show it once.
     */
    public static boolean showRemoteCoreServerWarning(Config config) {
        Server coreServer = config.getCoreServer();
        if(config.getServerType() == ServerType.BITCOIN_CORE && isRemoteNode(coreServer)) {
            //A host that is not an IP literal is not resolved here, so it can only be reported as unconfirmed
            String location = IpAddressMatcher.isIpLiteral(coreServer.getHost()) ? " is not on" : " could not be confirmed to be on";
            StringBuilder warning = new StringBuilder("Bitcoin Core at " + coreServer.getHostAndPort() + location + " this computer or your local network.\n");
            if(isUsingProxy()) {
                String proxy = config.isUseProxy() ? "configured proxy" : "internal Tor proxy";
                warning.append("\nConnections to Bitcoin Core are made directly, and the " + proxy + " is only used for onion addresses. ");
                warning.append("Your IP address will be visible to the node.\n");
            }
            if(coreServer.getProtocol() == Protocol.HTTP) {
                warning.append("\nThe RPC credentials and wallet descriptors sent to it are unencrypted, and can be read by anyone on the network path.\n");
            } else if(Storage.getCertificateFile(coreServer.getHost()) == null) {
                warning.append("\nThe certificate presented by the node on the first connection will be trusted and required on all connections thereafter.\n");
            }
            warning.append("\nConnecting to the Bitcoin Core RPC interface over an untrusted network is not recommended by either Sparrow or Bitcoin Core. ");
            warning.append("Consider using a node on this computer or your local network, connecting over a Tor onion address, or tunnelling to it over a VPN or SSH.");

            showWarningDialog("Remote Bitcoin Core node", warning.toString());
            return true;
        }

        return false;
    }

    private static boolean isRemoteNode(Server coreServer) {
        if(coreServer == null || coreServer.isOnionAddress()) {
            return false;
        }

        String host = coreServer.getHost();
        if(IpAddressMatcher.isLocalNetworkName(host)) {
            return false;
        }

        if(!IpAddressMatcher.isIpLiteral(host)) {
            //Resolving a hostname here would block the user interface thread, and an unresolved host cannot be shown to be local
            return true;
        }

        try {
            return !IpAddressMatcher.isLocalNetworkAddress(host);
        } catch(IllegalArgumentException e) {
            return true;
        }
    }

    public static Optional<ButtonType> showErrorDialog(String title, String content, ButtonType... buttons) {
        return showAlertDialog(title, content == null ? "See log file (Help menu)" : content, Alert.AlertType.ERROR, buttons);
    }

    public static Optional<ButtonType> showSuccessDialog(String title, String content, ButtonType... buttons) {
        Glyph successGlyph = new Glyph(FontAwesome5.FONT_NAME, FontAwesome5.Glyph.CHECK_CIRCLE);
        successGlyph.getStyleClass().add("success");
        successGlyph.setFontSize(50);

        return showAlertDialog(title, content, Alert.AlertType.INFORMATION, successGlyph, buttons);
    }

    public static Optional<ButtonType> showAlertDialog(String title, String content, Alert.AlertType alertType, ButtonType... buttons) {
        return showAlertDialog(title, content, alertType, null, buttons);
    }

    public static Optional<ButtonType> showAlertDialog(String title, String content, Alert.AlertType alertType, Node graphic, ButtonType... buttons) {
        return getInteractionServices().showAlert(title, content, alertType, graphic, buttons);
    }

    public static void monitorSystemTheme() {
        try {
            Platform.Preferences preferences = Platform.getPreferences();
            systemDarkTheme = preferences.getColorScheme() == ColorScheme.DARK;
            preferences.colorSchemeProperty().addListener((observable, oldValue, colorScheme) -> {
                systemDarkTheme = colorScheme == ColorScheme.DARK;
                if(Config.get().getTheme() == null || Config.get().getTheme() == Theme.SYSTEM) {
                    EventManager.get().post(new ThemeChangedEvent(getActiveTheme()));
                }
            });
        } catch(Exception e) {
            log.warn("Could not read the system color scheme", e);
        }
    }

    public static Theme getActiveTheme() {
        Theme theme = Config.get().getTheme();
        if(theme == null || theme == Theme.SYSTEM) {
            return systemDarkTheme ? Theme.DARK : Theme.LIGHT;
        }

        return theme;
    }

    public static boolean isDarkTheme() {
        return getActiveTheme() == Theme.DARK;
    }

    public static void setStageIcon(Window window) {
        Stage stage = (Stage)window;
        stage.getIcons().add(getWindowIcon());

        if(stage.getScene() != null) {
            String darkCss = AppServices.class.getResource("darktheme.css").toExternalForm();
            if(isDarkTheme() && !stage.getScene().getStylesheets().contains(darkCss)) {
                stage.getScene().getStylesheets().add(darkCss);
            }
            if(Config.get().isChunkAddresses()) {
                stage.getScene().getRoot().getStyleClass().add("chunk-addresses");
            }
            //macOS has no accessibility role for DIALOG and exposes it as an unknown element around the whole dialog
            if(OsType.getCurrent() == OsType.MACOS && stage.getScene().getRoot().getAccessibleRole() == AccessibleRole.DIALOG) {
                stage.getScene().getRoot().setAccessibleRole(AccessibleRole.PARENT);
            }
            //The icon an alert style puts in the dialog header is otherwise read as an unnamed image
            if(stage.getScene().getRoot() instanceof DialogPane dialogPane) {
                Consumer<Node> nameAlertIcon = graphic -> {
                    if(graphic instanceof ImageView && graphic.getAccessibleText() == null) {
                        Stream.of("warning", "error", "information", "confirmation").filter(dialogPane.getStyleClass()::contains).findFirst()
                                .ifPresent(kind -> graphic.setAccessibleText(Character.toUpperCase(kind.charAt(0)) + kind.substring(1)));
                    }
                };
                dialogPane.graphicProperty().addListener((_, _, graphic) -> nameAlertIcon.accept(graphic));
                nameAlertIcon.accept(dialogPane.getGraphic());
            }
        }
    }

    public static Window getActiveWindow() {
        return Stage.getWindows().stream().filter(Window::isFocused).findFirst().orElse(get().walletWindows.keySet().iterator().hasNext() ? get().walletWindows.keySet().iterator().next() : (Stage.getWindows().iterator().hasNext() ? Stage.getWindows().iterator().next() : null));
    }

    public static void setInitialFileName(FileChooser fileChooser, String fileName, String... otherExtensions) {
        fileChooser.setInitialFileName(fileName);

        //The macOS save panel removes the extension from the initial file name, and only restores it from a matching extension filter
        int dot = fileName.lastIndexOf('.');
        if(OsType.getCurrent() == OsType.MACOS && dot > 0 && dot < fileName.length() - 1) {
            Stream.concat(Stream.of(fileName.substring(dot + 1)), Stream.of(otherExtensions)).forEach(extension ->
                    fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(extension.toUpperCase(Locale.ROOT) + " files", "*." + extension)));
        }
    }

    public static void moveToActiveWindowScreen(Dialog<?> dialog) {
        Window activeWindow = getActiveWindow();
        if(activeWindow != null) {
            moveToWindowScreen(activeWindow, dialog);
        }
    }

    public static void moveToActiveWindowScreen(Window newWindow, double newWindowWidth, double newWindowHeight) {
        Window activeWindow = getActiveWindow();
        if(activeWindow != null) {
            moveToWindowScreen(activeWindow, newWindow, newWindowWidth, newWindowHeight);
        }
    }

    public static void moveToWindowScreen(Window currentWindow, Dialog<?> dialog) {
        Window newWindow = dialog.getDialogPane().getScene().getWindow();
        DialogPane dialogPane = dialog.getDialogPane();
        double dialogWidth = dialogPane.getPrefWidth() > 0.0 ? dialogPane.getPrefWidth() : (dialogPane.getWidth() > 0.0 ? dialogPane.getWidth() : 360);
        double dialogHeight = dialogPane.getPrefHeight() > 0.0 ? dialogPane.getPrefHeight() : (dialogPane.getHeight() > 0.0 ? dialogPane.getHeight() : 200);
        moveToWindowScreen(currentWindow, newWindow, dialogWidth, dialogHeight);
    }

    public static void moveToWindowScreen(Window currentWindow, Window newWindow, double newWindowWidth, double newWindowHeight) {
        Screen currentScreen = Screen.getScreens().stream().filter(screen -> screen.getVisualBounds().contains(currentWindow.getX(), currentWindow.getY())).findFirst().orElse(null);
        if(currentScreen != null
                && ((!Double.isNaN(newWindow.getX()) && !Double.isNaN(newWindow.getY())) || !Screen.getPrimary().getVisualBounds().contains(currentWindow.getX(), currentWindow.getY()))
                && !currentScreen.getVisualBounds().contains(newWindow.getX(), newWindow.getY())) {
            double x = currentWindow.getX() + (currentWindow.getWidth() / 2) - (newWindowWidth / 2);
            double y = currentWindow.getY() + (currentWindow.getHeight() / 2.2) - (newWindowHeight / 2);
            newWindow.setX(x);
            newWindow.setY(y);
        }
    }

    public static void openBlockExplorer(String txid) {
        if(Config.get().isBlockExplorerDisabled()) {
            return;
        }

        Server blockExplorer = Config.get().getBlockExplorer() == null ? BlockExplorer.MEMPOOL_SPACE.getServer() : Config.get().getBlockExplorer();
        String url = blockExplorer.getUrl();
        if(url.contains("{0}")) {
            url = url.replace("{0}", txid);
        } else {
            if(Network.get() != Network.MAINNET) {
                url += "/" + Network.get().getName();
            }
            url += "/tx/" + txid;
        }
        AppServices.get().getApplication().getHostServices().showDocument(url);
    }

    static void parseFileUriArguments(List<String> fileUriArguments) {
        for(String fileUri : fileUriArguments) {
            try {
                File file = new File(fileUri.replace("~", System.getProperty("user.home")));
                if(file.exists()) {
                    argFiles.add(file);
                    continue;
                }
                URI uri = new URI(fileUri);
                argUris.add(uri);
            } catch(URISyntaxException e) {
                log.warn("Could not parse " + fileUri + " as a valid file or URI");
            } catch(Exception e) {
                //ignore
            }
        }
    }

    public static void openFileUriArgumentsAfterWalletLoading(Window window) {
        if(!argFiles.isEmpty() || !argUris.isEmpty()) {
            Service<Void> service = new Service<>() {
                @Override
                protected Task<Void> createTask() {
                    return new Task<>() {
                        @Override
                        protected Void call() {
                            Platform.runLater(() -> openFileUriArguments(window));
                            return null;
                        }
                    };
                }
            };
            service.setExecutor(Storage.LoadWalletService.getSingleThreadedExecutor());
            service.start();
        }
    }

    public static void openFileUriArguments(Window window) {
        openFiles(argFiles, window);
        argFiles.clear();

        for(URI argUri : argUris) {
            openURI(argUri);
        }
        argUris.clear();
    }

    private static void openFiles(List<File> files, Window window) {
        final List<File> openFiles = new ArrayList<>(files);
        Platform.runLater(() -> {
            Window openWindow = window;
            if(openWindow == null) {
                openWindow = getActiveWindow();
            }

            if(openWindow instanceof Stage) {
                ((Stage)openWindow).setIconified(false);
                ((Stage)openWindow).setAlwaysOnTop(true);
                ((Stage)openWindow).setAlwaysOnTop(false);
            }

            for(File file : openFiles) {
                if(isWalletFile(file)) {
                    EventManager.get().post(new RequestWalletOpenEvent(openWindow, file));
                } else if(isVerifyDownloadFile(file)) {
                    EventManager.get().post(new RequestVerifyDownloadEvent(openWindow, file));
                } else {
                    EventManager.get().post(new RequestTransactionOpenEvent(openWindow, file));
                }
            }
        });
    }

    private static void openURI(URI uri) {
        Platform.runLater(() -> {
            if("bitcoin".equals(uri.getScheme())) {
                openBitcoinUri(uri);
            } else if(("auth47").equals(uri.getScheme())) {
                openAuth47Uri(uri);
            } else if(("lightning").equals(uri.getScheme())) {
                openLnurlAuthUri(uri);
            }
        });
    }

    public static void addURIHandlers() {
        try {
            if(Desktop.isDesktopSupported()) {
                if(Desktop.getDesktop().isSupported(Desktop.Action.APP_OPEN_FILE)) {
                    Desktop.getDesktop().setOpenFileHandler(openFilesHandler);
                }
                if(Desktop.getDesktop().isSupported(Desktop.Action.APP_OPEN_URI)) {
                    Desktop.getDesktop().setOpenURIHandler(openURIHandler);
                }
            }
        } catch(Exception e) {
            log.error("Could not add URI handler", e);
        }
    }

    private static void openBitcoinUri(URI uri) {
        try {
            BitcoinURI bitcoinURI = new BitcoinURI(uri.toString());
            List<PolicyType> policyTypes = Arrays.asList(PolicyType.values());
            List<ScriptType> scriptTypes = Arrays.asList(ScriptType.ADDRESSABLE_TYPES);
            Wallet wallet = selectWallet(policyTypes, scriptTypes, true, false, "pay from", false);

            if(wallet != null) {
                final Wallet sendingWallet = wallet;
                EventManager.get().post(new SendActionEvent(sendingWallet, new ArrayList<>(sendingWallet.getSpendableUtxos().keySet()), true));
                Platform.runLater(() -> EventManager.get().post(new SendPaymentsEvent(sendingWallet, List.of(bitcoinURI.toPayment(sendingWallet)), bitcoinURI)));
            }
        } catch(Exception e) {
            showErrorDialog("Not a valid bitcoin URI", e.getMessage());
        }
    }

    private static void openAuth47Uri(URI uri) {
        if(isWaitingForTor()) {
            showErrorDialog("Tor Not Running", "Authentication must be done over Tor, which is not yet running. Try again once Sparrow is connected.");
            return;
        }

        try {
            Auth47 auth47 = new Auth47(uri);
            List<ScriptType> scriptTypes = PaymentCode.SEGWIT_SCRIPT_TYPES;
            Wallet wallet = selectWallet(List.of(PolicyType.SINGLE_HD), scriptTypes, false, true, auth47.getLoginMessage(), true);

            if(wallet != null) {
                try {
                    auth47.sendResponse(wallet);
                    EventManager.get().post(new StatusEvent("Successfully authenticated to " + auth47.getCallback().getHost()));
                } catch(Exception e) {
                    log.error("Error authenticating auth47 URI", e);
                    showErrorDialog("Error authenticating", "Failed to authenticate.\n\n" + e.getMessage());
                }
            }
        } catch(Exception e) {
            log.error("Not a valid auth47 URI", e);
            showErrorDialog("Not a valid auth47 URI", e.getMessage());
        }
    }

    private static void openLnurlAuthUri(URI uri) {
        if(isWaitingForTor()) {
            showErrorDialog("Tor Not Running", "Authentication must be done over Tor, which is not yet running. Try again once Sparrow is connected.");
            return;
        }

        try {
            LnurlAuth lnurlAuth = new LnurlAuth(uri);
            List<ScriptType> scriptTypes = ScriptType.getAddressableScriptTypes(PolicyType.SINGLE_HD);
            Wallet wallet = selectWallet(List.of(PolicyType.SINGLE_HD), scriptTypes, true, true, lnurlAuth.getLoginMessage(), true);

            if(wallet != null) {
                if(wallet.isEncrypted()) {
                    Storage storage = AppServices.get().getOpenWallets().get(wallet);
                    Wallet copy = wallet.copy();
                    WalletPasswordDialog dlg = new WalletPasswordDialog(copy.getMasterName(), WalletPasswordDialog.PasswordRequirement.LOAD);
                    dlg.initOwner(getActiveWindow());
                    Optional<SecureString> password = dlg.showAndWait();
                    if(password.isPresent()) {
                        Storage.KeyDerivationService keyDerivationService = new Storage.KeyDerivationService(storage, password.get(), true);
                        keyDerivationService.setOnSucceeded(workerStateEvent -> {
                            EventManager.get().post(new StorageEvent(storage.getWalletId(wallet), TimedEvent.Action.END, "Done"));
                            ECKey encryptionFullKey = keyDerivationService.getValue();
                            Key key = new Key(encryptionFullKey.getPrivKeyBytes(), storage.getKeyDeriver().getSalt(), EncryptionType.Deriver.ARGON2);
                            copy.decrypt(key);
                            try {
                                lnurlAuth.sendResponse(copy);
                                EventManager.get().post(new StatusEvent("Successfully authenticated to " + lnurlAuth.getDomain()));
                            } catch(Exception e) {
                                showErrorDialog("Error authenticating", "Failed to authenticate.\n\n" + e.getMessage());
                            } finally {
                                key.clear();
                                password.get().clear();
                            }
                        });
                        keyDerivationService.setOnFailed(workerStateEvent -> {
                            EventManager.get().post(new StorageEvent(storage.getWalletId(wallet), TimedEvent.Action.END, "Failed"));
                            if(keyDerivationService.getException() instanceof InvalidPasswordException) {
                                Optional<ButtonType> optResponse = showErrorDialog("Invalid Password", "The wallet password was invalid. Try again?", ButtonType.CANCEL, ButtonType.OK);
                                if(optResponse.isPresent() && optResponse.get().equals(ButtonType.OK)) {
                                    Platform.runLater(() -> openLnurlAuthUri(uri));
                                }
                            } else {
                                log.error("Error deriving wallet key", keyDerivationService.getException());
                            }
                        });
                        EventManager.get().post(new StorageEvent(storage.getWalletId(wallet), TimedEvent.Action.START, "Decrypting wallet..."));
                        keyDerivationService.start();
                    }
                } else {
                    try {
                        lnurlAuth.sendResponse(wallet);
                        EventManager.get().post(new StatusEvent("Successfully authenticated to " + lnurlAuth.getDomain()));
                    } catch(LnurlAuth.LnurlAuthException e) {
                        showErrorDialog("Error authenticating", "Failed to authenticate.\n\n" + e.getMessage());
                    } catch(Exception e) {
                        log.error("Failed to authenticate using LNURL-auth", e);
                        showErrorDialog("Error authenticating", "Failed to authenticate.\n\n" + e.getMessage());
                    }
                }
            }
        } catch(Exception e) {
            log.error("Not a valid LNURL-auth URI", e);
            showErrorDialog("Not a valid LNURL-auth URI", e.getMessage());
        }
    }

    private static Wallet selectWallet(List<PolicyType> policyTypes, List<ScriptType> scriptTypes, boolean taprootAllowed, boolean privateKeysRequired, String actionDescription, boolean alwaysAsk) {
        Wallet wallet = null;
        List<Wallet> eligibleWallets = get().getOpenWallets().keySet().stream().filter(w -> w.isValid() && policyTypes.contains(w.getPolicyType()) && scriptTypes.contains(w.getScriptType())
                && (!privateKeysRequired || w.getKeystores().stream().allMatch(Keystore::hasPrivateKey))).collect(Collectors.toList());
        Set<Wallet> lockedWallets = get().walletWindows.values().stream().flatMap(List::stream).filter(walletTabData -> walletTabData.getWalletForm().isLocked())
                .map(WalletTabData::getWallet).collect(Collectors.toSet());
        List<Wallet> wallets = eligibleWallets.stream().filter(w -> !lockedWallets.contains(w)).collect(Collectors.toList());
        if(eligibleWallets.isEmpty()) {
            boolean taprootOpen = get().getOpenWallets().keySet().stream().anyMatch(w -> w.getScriptType() == ScriptType.P2TR);
            showErrorDialog("No wallet available", "Open a" + (taprootOpen && !taprootAllowed ? " non-Taproot" : "") + (privateKeysRequired ? " software" : "") + " wallet to " + actionDescription + ".");
        } else if(wallets.isEmpty()) {
            showErrorDialog("Wallet locked", "Unlock a wallet to " + actionDescription + ".");
        } else if(wallets.size() == 1 && !alwaysAsk) {
            wallet = wallets.iterator().next();
        } else {
            ChoiceDialog<Wallet> walletChoiceDialog = new ChoiceDialog<>(wallets.iterator().next(), wallets);
            walletChoiceDialog.initOwner(getActiveWindow());
            walletChoiceDialog.setTitle("Choose Wallet");
            walletChoiceDialog.setHeaderText("Choose a wallet to " + actionDescription);
            walletChoiceDialog.getDialogPane().setGraphic(new DialogImage(DialogImage.Type.SPARROW));
            setStageIcon(walletChoiceDialog.getDialogPane().getScene().getWindow());
            moveToActiveWindowScreen(walletChoiceDialog);
            Optional<Wallet> optWallet = walletChoiceDialog.showAndWait();
            if(optWallet.isPresent()) {
                wallet = optWallet.get();
            }
        }

        return wallet;
    }

    public static boolean disallowAnyInvalidDerivationPaths(Wallet wallet) {
        Optional<ScriptType> optInvalidScriptType = wallet.getKeystores().stream()
                .filter(keystore -> keystore.getKeyDerivation() != null)
                .map(keystore -> wallet.getOtherScriptTypeMatchingDerivation(keystore.getKeyDerivation().getDerivationPath()))
                .filter(Optional::isPresent).map(Optional::get).findFirst();
        if(optInvalidScriptType.isPresent()) {
            ScriptType invalidScriptType = optInvalidScriptType.get();
            boolean includePolicyType = !wallet.getScriptType().getAllowedPolicyTypes().getFirst().equals(invalidScriptType.getAllowedPolicyTypes().getFirst());
            Optional<ButtonType> optType = AppServices.showWarningDialog("Invalid derivation path", "This wallet is using the derivation path for " +
                    invalidScriptType.getDescription(includePolicyType) + ", instead of the derivation path for its defined script type of " + wallet.getScriptType().getDescription(includePolicyType) +
                    ". \n\nDisable derivation path validation to import this wallet?", ButtonType.NO, ButtonType.YES);
            if(optType.isPresent()) {
                if(optType.get() == ButtonType.YES) {
                    Config.get().setValidateDerivationPaths(false);
                    System.setProperty(Wallet.ALLOW_DERIVATIONS_MATCHING_OTHER_SCRIPT_TYPES_PROPERTY, Boolean.toString(true));
                    System.setProperty(Wallet.ALLOW_DERIVATIONS_MATCHING_OTHER_NETWORKS_PROPERTY, Boolean.toString(true));
                } else {
                    return true;
                }
            }
        }

        return false;
    }

    public static final List<Network> WHIRLPOOL_NETWORKS = List.of(Network.MAINNET, Network.TESTNET);

    public static boolean isWhirlpoolCompatible(Wallet wallet) {
        return WHIRLPOOL_NETWORKS.contains(Network.get())
                && wallet.getPolicyType() == PolicyType.SINGLE_HD
                && wallet.getScriptType() != ScriptType.P2TR    //Taproot not yet supported
                && wallet.getKeystores().size() == 1
                && wallet.getKeystores().get(0).hasSeed()
                && wallet.getKeystores().get(0).getSeed().getType() == DeterministicSeed.Type.BIP39
                && wallet.getStandardAccountType() != null
                && StandardAccount.isMixableAccount(wallet.getStandardAccountType());
    }

    public static boolean isWhirlpoolPostmixCompatible(Wallet wallet) {
        return WHIRLPOOL_NETWORKS.contains(Network.get())
                && wallet.getPolicyType() == PolicyType.SINGLE_HD
                && wallet.getScriptType() != ScriptType.P2TR    //Taproot not yet supported
                && wallet.getKeystores().size() == 1
                && wallet.getKeystores().getFirst().getWalletModel() != WalletModel.BITBOX_02; //BitBox02 does not support high account numbers
    }

    public static List<Wallet> addWhirlpoolWallets(Wallet decryptedWallet, String walletId, Storage storage) {
        List<Wallet> childWallets = new ArrayList<>();
        for(StandardAccount whirlpoolAccount : StandardAccount.WHIRLPOOL_ACCOUNTS) {
            if(decryptedWallet.getChildWallet(whirlpoolAccount) == null) {
                Wallet childWallet = decryptedWallet.addChildWallet(whirlpoolAccount);
                childWallets.add(childWallet);
                EventManager.get().post(new ChildWalletsAddedEvent(storage, decryptedWallet, childWallet));
            }
        }

        return childWallets;
    }

    public static Font getMonospaceFont() {
        return Font.font("Fragment Mono Regular", 13);
    }

    public static boolean isOnWayland() {
        if(OsType.getCurrent() != OsType.UNIX) {
            return false;
        }

        String waylandDisplay = System.getenv("WAYLAND_DISPLAY");
        return waylandDisplay != null && !waylandDisplay.isEmpty();
    }

    @Subscribe
    public void newConnection(ConnectionEvent event) {
        setAnnouncedTip(new ChainTip(event.getBlockHeight(), event.getBlockHeader()));
        System.setProperty(Network.BLOCK_HEIGHT_PROPERTY, Integer.toString(event.getBlockHeight()));
        if(getConfiguredMinimumRelayFeeRate(Config.get()) == null) {
            minimumRelayFeeRate = event.getMinimumRelayFeeRate() == null ? Transaction.DEFAULT_MIN_RELAY_FEE : event.getMinimumRelayFeeRate();
        }
        serverMinimumRelayFeeRate = event.getMinimumRelayFeeRate();
        Config.get().addRecentServer();

        FeeRatesSource feeRatesSource = Config.get().getFeeRatesSource();
        feeRatesSource = (feeRatesSource == null ? FeeRatesSource.MEMPOOL_SPACE : feeRatesSource);
        if(feeRatesSource.supportsNetwork(Network.get()) && feeRatesSource.isExternal()) {
            fetchFeeRates();
        }

        if(!blockSummaries.containsKey(getCurrentBlockHeight())) {
            fetchBlockSummaries(Collections.emptyList());
        }
    }

    @Subscribe
    public void usbDevicesFound(UsbDeviceEvent event) {
        devices = Collections.unmodifiableList(event.getDevices());
    }

    @Subscribe
    public void newBlock(NewBlockEvent event) {
        setAnnouncedTip(new ChainTip(event.getHeight(), event.getBlockHeader()));
        System.setProperty(Network.BLOCK_HEIGHT_PROPERTY, Integer.toString(event.getHeight()));
        String status = "Updating to new block height " + event.getHeight();
        EventManager.get().post(new StatusEvent(status));
        newBlockSubject.onNext(event);
    }

    @Subscribe
    public void blockSummary(BlockSummaryEvent event) {
        blockSummaries.putAll(event.getBlockSummaryMap());
        Integer currentBlockHeight = getCurrentBlockHeight();
        if(currentBlockHeight != null) {
            blockSummaries.keySet().removeIf(height -> currentBlockHeight - height > 5);
        }
        nextBlockMedianFeeRate = event.getNextBlockMedianFeeRate();
    }

    @Subscribe
    public void feesUpdated(FeeRatesUpdatedEvent event) {
        targetBlockFeeRates = event.getTargetBlockFeeRates();
        nextBlockMedianFeeRate = event.getNextBlockMedianFeeRate();
    }

    @Subscribe
    public void walletPasswordChangeFailed(WalletPasswordChangeFailedEvent event) {
        //Removing a password writes the wallet first, so its changes are saved under the password the file keeps
        String consequence = event.isPasswordRemoved() ? "The wallet file still has its previous password, and changes to the wallet continue to be saved with it."
                : "The wallet file keeps its previous password, and changes to the wallet cannot be saved until the password has been changed.";
        String content = event.getException().getMessage() + "\n\n" + consequence;
        Platform.runLater(() -> showErrorDialog("Error saving " + event.getWallet().getMasterName(), content));
    }

    @Subscribe
    public void walletAccountsSkipped(WalletAccountsSkippedEvent event) {
        String accountNames = String.join(", ", event.getAccountNames());
        String content = "Sparrow was closed before the following accounts were completely saved, and they could not be opened: " + accountNames + ".\n\n" +
                "To restore an account, add it again with Add Account in the Settings tab. " +
                "If its gap limit had been increased, increase it again in the Advanced settings to show all of its funds. " +
                "Its labels are not restored, but may be in a previous copy of the wallet in the backups folder.";
        Platform.runLater(() -> showErrorDialog("Accounts not opened in " + event.getMasterWallet().getName(), content));
    }

    @Subscribe
    public void nestedWalletsSkipped(NestedWalletsSkippedEvent event) {
        String content = "Some of the payment code contacts in the wallet file could not be opened, as this wallet does not have the keys for them.\n\n" +
                "Any funds received from these contacts are not shown. The contacts remain in the original wallet file.";
        Platform.runLater(() -> showErrorDialog("Payment code contacts not opened", content));
    }

    @Subscribe
    public void mempoolRateSizes(MempoolRateSizesUpdatedEvent event) {
        if(event.getMempoolRateSizes() != null) {
            addMempoolRateSizes(event.getMempoolRateSizes());
        }
    }

    @Subscribe
    public void feeRateSourceChanged(FeeRatesSourceChangedEvent event) {
        //Perform once-off fee rates retrieval to immediately change displayed rates
        fetchFeeRates();
        fetchBlockSummaries(Collections.emptyList());
    }

    @Subscribe
    public void fiatCurrencySelected(FiatCurrencySelectedEvent event) {
        if(ratesService != null) {
            ratesService.cancel();

            if(Config.get().getMode() != Mode.OFFLINE && event.getExchangeSource() != ExchangeSource.NONE) {
                ratesService = createRatesService(event.getExchangeSource(), event.getCurrency());
                if(!isWaitingForTor()) {
                    ratesService.start();
                }
            }
        }
    }

    @Subscribe
    public void exchangeRatesUpdated(ExchangeRatesUpdatedEvent event) {
        fiatCurrencyExchangeRate = event.getCurrencyRate();
    }

    @Subscribe
    public void versionCheckStatus(VersionCheckStatusEvent event) {
        versionCheckService.cancel();

        if(Config.get().getMode() != Mode.OFFLINE && event.isEnabled() && Network.get() == Network.MAINNET) {
            versionCheckService = createVersionCheckService();
            if(!isWaitingForTor()) {
                versionCheckService.start();
            }
        }
    }

    @Subscribe
    public void openWallets(OpenWalletsEvent event) {
        if(event.getWalletTabDataList().isEmpty()) {
            List<WalletTabData> closedTabData = walletWindows.remove(event.getWindow());
            if(closedTabData != null && !closedTabData.isEmpty()) {
                EventManager.get().post(new WalletTabsClosedEvent(closedTabData));
            }
        } else {
            walletWindows.put(event.getWindow(), event.getWalletTabDataList());
        }

        List<WalletTabData> allWallets = walletWindows.values().stream().flatMap(Collection::stream).collect(Collectors.toList());

        Platform.runLater(() -> {
            if(!Window.getWindows().isEmpty()) {
                List<File> walletFiles = allWallets.stream().filter(walletTabData -> walletTabData.getWallet().getMasterWallet() == null).map(walletTabData -> walletTabData.getStorage().getWalletFile()).filter(File::exists).collect(Collectors.toList());
                Config.get().setRecentWalletFiles(Config.get().isLoadRecentWallets() ? walletFiles : Collections.emptyList());
            }
        });

        boolean usbWallet = false;
        for(WalletTabData walletTabData : allWallets) {
            Wallet wallet = walletTabData.getWallet();
            Storage storage = walletTabData.getStorage();

            if(Interface.get() == Interface.DESKTOP && (!storage.getWalletFile().exists() || wallet.containsSource(KeystoreSource.HW_USB) || CardApi.isReaderAvailable())) {
                usbWallet = true;

                if(deviceEnumerateService == null) {
                    deviceEnumerateService = createDeviceEnumerateService();
                }

                if(deviceEnumerateService.getState() == Worker.State.CANCELLED) {
                    deviceEnumerateService.reset();
                }

                if(!deviceEnumerateService.isRunning()) {
                    deviceEnumerateService.start();
                }

                break;
            }
        }

        if(!usbWallet && deviceEnumerateService != null && deviceEnumerateService.isRunning()) {
            deviceEnumerateService.cancel();
            EventManager.get().post(new UsbDeviceEvent(Collections.emptyList()));
        }
    }

    @Subscribe
    public void requestConnect(RequestConnectEvent event) {
        if(Config.get().hasServer()) {
            onlineProperty.set(true);
        }
    }

    @Subscribe
    public void requestDisconnect(RequestDisconnectEvent event) {
        onlineProperty.set(false);
        //Ensure services don't try to reconnect later
        Platform.runLater(() -> {
            connectionService.cancel();
            ratesService.cancel();
            versionCheckService.cancel();
        });
    }

    @Subscribe
    public void walletAddressesChanged(WalletAddressesChangedEvent event) {
        restartBwt(event.getWallet());
    }

    @Subscribe
    public void walletOpening(WalletOpeningEvent event) {
        if(Config.get().getServerType() == ServerType.BITCOIN_CORE) {
            Platform.runLater(() -> restartBwt(event.getWallet()));
        }
    }

    @Subscribe
    public void childWalletsAdded(ChildWalletsAddedEvent event) {
        if(event.getChildWallets().stream().anyMatch(Wallet::isNested)) {
            restartBwt(event.getWallet());
        }
    }

    @Subscribe
    public void walletHistoryChanged(WalletHistoryChangedEvent event) {
        if(Config.get().getServerType() == ServerType.BITCOIN_CORE && event.getNestedHistoryChangedNodes().stream().anyMatch(node -> node.getTransactionOutputs().isEmpty())) {
            Platform.runLater(() -> restartBwt(event.getWallet()));
        }
    }

    private void restartBwt(Wallet wallet) {
        if(Config.get().getServerType() == ServerType.BITCOIN_CORE && connectionService != null && connectionService.isConnectionRunning() && wallet.isValid()) {
            connectionService.cancel();
        }
    }

    @Subscribe
    public void bwtShutdown(BwtShutdownEvent event) {
        if(onlineProperty().get() && !connectionService.isRunning()) {
            connectionService.reset();
            connectionService.start();
        }
    }

    @Subscribe
    public void walletHistoryFailed(WalletHistoryFailedEvent event) {
        if(Config.get().getServerType() == ServerType.PUBLIC_ELECTRUM_SERVER && isConnected()) {
            String currentName = Config.get().getServerDisplayName();
            onlineProperty.set(false);
            boolean changed = changePublicServer();
            if(changed) {
                log.warn("Failed to fetch wallet history from " + currentName + ", reconnecting to another server...");
            } else {
                log.warn("Failed to fetch wallet history from " + currentName + ", retrying later");
                connectionService.setDelay(Duration.seconds(PRIVATE_SERVER_RETRY_PERIOD_SECS));
                EventManager.get().post(new StatusEvent("Wallet load failed: No other public servers available that can serve the open wallets, retrying later..."));
            }
            onlineProperty.set(true);
        }
    }

    @Subscribe
    public void transactionProofsFailed(TransactionProofsFailedEvent event) {
        showProofsDialog(event, "Transaction Verification Failed", describeProofs(event.getReferences())
                + (event.getReferences().size() == 1 ? " but the proof of inclusion it supplied does not match that block." : " but the proofs of inclusion it supplied do not match those blocks.")
                + " This means the server is either faulty or dishonest, and what it reported may not have been confirmed at all.");
    }

    @Subscribe
    public void transactionProofsRefused(TransactionProofsRefusedEvent event) {
        showProofsDialog(event, "Transaction Verification Refused", describeProofs(event.getReferences())
                + (event.getReferences().size() == 1 ? " which then declined to prove it at that height." : " which then declined to prove them at those heights.")
                + " A server contradicting itself in this way may be faulty or overloaded, and what it reported cannot be taken as confirmed.");
    }

    @Subscribe
    public void unsignedTransactions(UnsignedTransactionsEvent event) {
        String firstId = event.getTxids().iterator().next().toString().substring(0, 8) + "..";
        String content = (event.getTxids().size() == 1 ? "Transaction " + firstId + " was" : event.getTxids().size() + " transactions, the first being " + firstId + ", were")
                + " reported by the connected server as spending from " + event.getWallet().getFullName() + " but " + (event.getTxids().size() == 1 ? "is" : "are")
                + " not validly signed, and " + (event.getTxids().size() == 1 ? "has" : "have") + " not been added to the wallet."
                + " This means the server is either faulty or dishonest.\n\nConsider switching servers.";
        Platform.runLater(() -> showErrorDialog("Invalid Transaction", content));
    }

    private void showProofsDialog(TransactionProofsEvent event, String title, String content) {
        Platform.runLater(() -> {
            if(event.getWallet() == null) {
                //Reached outside any wallet, so there is no history holding it and nothing to refresh: it is shown at the height the server reported,
                //marked as unproven, and switching servers is the only thing that puts the question to anyone else
                showErrorDialog(title, content + " It is shown at that height marked unverified.\n\nConsider switching servers.");
            } else {
                ButtonType refreshButton = new ButtonType("Refresh Wallet", ButtonBar.ButtonData.OK_DONE);
                Optional<ButtonType> optType = showErrorDialog(title, content + (event.getReferences().size() == 1 ? " It is" : " They are")
                        + " shown as unconfirmed until verified.\n\nConsider switching servers, and refreshing the wallet afterwards.",
                        ButtonType.CANCEL, refreshButton);
                if(optType.isPresent() && optType.get() == refreshButton) {
                    EventManager.get().post(new RequestWalletRefreshEvent(event.getWallet()));
                }
            }
        });
    }

    private static String describeProofs(Set<BlockTransactionHash> references) {
        BlockTransactionHash first = references.iterator().next();
        String firstId = first.getHashAsString().substring(0, 8) + "..";
        if(references.size() == 1) {
            return "Transaction " + firstId + " was reported as confirmed in block " + first.getHeight() + " by the connected server,";
        }

        return references.size() + " transactions, the first being " + firstId + " in block " + first.getHeight()
                + ", were reported as confirmed by the connected server,";
    }

    @Subscribe
    public void silentPaymentsUnsubscribe(SilentPaymentsUnsubscribeEvent event) {
        if(isConnected()) {
            ElectrumServer.SilentPaymentsUnsubscribeService unsubscribeService = new ElectrumServer.SilentPaymentsUnsubscribeService(event.getScanAddress());
            unsubscribeService.setOnFailed(workerStateEvent -> {
                log.warn("Failed to unsubscribe silent payments for " + event.getScanAddress().getAddress(), workerStateEvent.getSource().getException());
            });
            unsubscribeService.start();
        }
    }
}
