package com.sparrowwallet.sparrow.io;

import com.google.gson.*;
import com.sparrowwallet.drongo.BitcoinUnit;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.Mode;
import com.sparrowwallet.sparrow.Theme;
import com.sparrowwallet.sparrow.control.QRDensity;
import com.sparrowwallet.sparrow.control.QREncoding;
import com.sparrowwallet.sparrow.control.WebcamResolution;
import com.sparrowwallet.sparrow.net.*;
import com.sparrowwallet.sparrow.wallet.FeeRatesSelection;
import com.sparrowwallet.sparrow.wallet.OptimizationStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.lang.reflect.Type;
import java.util.*;

import static com.sparrowwallet.sparrow.AppServices.ENUMERATE_HW_PERIOD_SECS;
import static com.sparrowwallet.sparrow.net.PagedBatchRequestBuilder.DEFAULT_PAGE_SIZE;
import static com.sparrowwallet.sparrow.net.TcpTransport.DEFAULT_MAX_TIMEOUT;
import static com.sparrowwallet.sparrow.wallet.WalletUtxosEntry.DUST_ATTACK_THRESHOLD_SATS;
import static com.sparrowwallet.sparrow.wallet.WalletUtxosEntry.DUST_ATTACK_THRESHOLD_SP_SATS;

public class Config {
    private static final Logger log = LoggerFactory.getLogger(Config.class);

    public static final String CONFIG_FILENAME = "config";

    private Mode mode;
    private BitcoinUnit bitcoinUnit;
    private UnitFormat unitFormat;
    private Server blockExplorer;
    private FeeRatesSource feeRatesSource;
    private FeeRatesSelection feeRatesSelection;
    private OptimizationStrategy sendOptimizationStrategy;
    private Currency fiatCurrency;
    private ExchangeSource exchangeSource;
    private boolean loadRecentWallets = true;
    private boolean validateDerivationPaths = true;
    private boolean groupByAddress = true;
    private boolean includeMempoolOutputs = true;
    private boolean notifyNewTransactions = true;
    private boolean checkNewVersions = true;
    private Theme theme;
    private boolean openWalletsInNewWindows = false;
    private boolean chunkAddresses = true;
    private boolean hideEmptyUsedAddresses = false;
    private boolean hideAmounts = false;
    private boolean showTransactionHex = true;
    private boolean showLoadingLog = true;
    private boolean showAddressTransactionCount = false;
    private boolean showHistoricalFiatValues = false;
    private boolean showDeprecatedImportExport = false;
    private boolean signBsmsExports = false;
    private boolean preventSleep = false;
    private boolean verifyTransactions = true;
    private Boolean connectToBroadcast;
    private Boolean connectToResolve;
    private Boolean suggestSendToMany;
    private Boolean suggestChangeWalletsDir;
    private File walletsDir;
    private List<File> recentWalletFiles;
    private Integer keyDerivationPeriod;
    private long dustAttackThreshold = DUST_ATTACK_THRESHOLD_SATS;
    private long dustAttackThresholdSp = DUST_ATTACK_THRESHOLD_SP_SATS;
    private int enumerateHwPeriod = ENUMERATE_HW_PERIOD_SECS;
    private QRDensity qrDensity;
    private QRDensity qrDensityLevel;
    private QREncoding qrEncoding;
    private WebcamResolution webcamResolution;
    private boolean mirrorCapture = true;
    private boolean useZbar = true;
    private String webcamDevice;
    private String webcamDeviceId;
    private ServerType serverType;
    private Server publicElectrumServer;
    private Server coreServer;
    private List<Server> recentCoreServers;
    private CoreAuthType coreAuthType;
    private File coreDataDir;
    private String coreAuth;
    private boolean useLegacyCoreWallet;
    private boolean legacyServer;
    private Server electrumServer;
    private List<Server> recentElectrumServers;
    private File electrumServerCert;
    private boolean useProxy;
    private String proxyServer;
    private boolean autoSwitchProxy = true;
    private int maxServerTimeout = DEFAULT_MAX_TIMEOUT;
    private int maxPageSize = DEFAULT_PAGE_SIZE;
    private boolean usePayNym;
    private boolean mempoolFullRbf;
    private double minRelayFeeRate = Transaction.DEFAULT_MIN_RELAY_FEE;
    private Double appWidth;
    private Double appHeight;

    private static Config INSTANCE;

    private static Gson getGson() {
        GsonBuilder gsonBuilder = new GsonBuilder();
        gsonBuilder.registerTypeAdapter(File.class, new FileSerializer());
        gsonBuilder.registerTypeAdapter(File.class, new FileDeserializer());
        gsonBuilder.registerTypeAdapter(Server.class, new ServerSerializer());
        gsonBuilder.registerTypeAdapter(Server.class, new ServerDeserializer());
        return gsonBuilder.setPrettyPrinting().disableHtmlEscaping().create();
    }

    private static File getConfigFile() {
        File configDir = Storage.getConfigDir();
        return new File(configDir, CONFIG_FILENAME);
    }

    static Config load() {
        File configFile = getConfigFile();
        if(configFile.exists()) {
            try {
                Reader reader = new FileReader(configFile);
                Config config = getGson().fromJson(reader, Config.class);
                reader.close();

                if(config != null) {
                    config.recentCoreServers = getUniquelyAliased(config.recentCoreServers);
                    config.recentElectrumServers = getUniquelyAliased(config.recentElectrumServers);
                    config.coreServer = getWithoutAliasInUse(config.getRecentCoreServers(), config.coreServer);
                    config.electrumServer = getWithoutAliasInUse(config.getRecentElectrumServers(), config.electrumServer);
                    return config;
                }
            } catch(Exception e) {
                log.error("Error opening " + configFile.getAbsolutePath(), e);
                //Ignore and assume no config
            }
        }

        return new Config();
    }

    public static synchronized Config get() {
        if(INSTANCE == null) {
            INSTANCE = load();
        }

        return INSTANCE;
    }

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        this.mode = mode;
        flush();
    }

    public BitcoinUnit getBitcoinUnit() {
        return bitcoinUnit;
    }

    public void setBitcoinUnit(BitcoinUnit bitcoinUnit) {
        this.bitcoinUnit = bitcoinUnit;
        flush();
    }

    public UnitFormat getUnitFormat() {
        return unitFormat;
    }

    public void setUnitFormat(UnitFormat unitFormat) {
        this.unitFormat = unitFormat;
        flush();
    }

    public boolean isBlockExplorerDisabled() {
        return BlockExplorer.NONE.getServer().equals(blockExplorer);
    }

    public Server getBlockExplorer() {
        return blockExplorer;
    }

    public void setBlockExplorer(Server blockExplorer) {
        this.blockExplorer = blockExplorer;
        flush();
    }

    public FeeRatesSource getFeeRatesSource() {
        return feeRatesSource;
    }

    public void setFeeRatesSource(FeeRatesSource feeRatesSource) {
        this.feeRatesSource = feeRatesSource;
        flush();
    }

    public FeeRatesSelection getFeeRatesSelection() {
        return feeRatesSelection;
    }

    public void setFeeRatesSelection(FeeRatesSelection feeRatesSelection) {
        this.feeRatesSelection = feeRatesSelection;
        flush();
    }

    public OptimizationStrategy getSendOptimizationStrategy() {
        return sendOptimizationStrategy;
    }

    public void setSendOptimizationStrategy(OptimizationStrategy sendOptimizationStrategy) {
        this.sendOptimizationStrategy = sendOptimizationStrategy;
        flush();
    }

    public Currency getFiatCurrency() {
        return fiatCurrency;
    }

    public void setFiatCurrency(Currency fiatCurrency) {
        this.fiatCurrency = fiatCurrency;
        flush();
    }

    public boolean isFetchRates() {
        return getExchangeSource() != ExchangeSource.NONE;
    }

    public ExchangeSource getExchangeSource() {
        return exchangeSource;
    }

    public void setExchangeSource(ExchangeSource exchangeSource) {
        this.exchangeSource = exchangeSource;
        flush();
    }

    public boolean isLoadRecentWallets() {
        return loadRecentWallets;
    }

    public void setLoadRecentWallets(boolean loadRecentWallets) {
        this.loadRecentWallets = loadRecentWallets;
        flush();
    }

    public boolean isValidateDerivationPaths() {
        return validateDerivationPaths;
    }

    public void setValidateDerivationPaths(boolean validateDerivationPaths) {
        this.validateDerivationPaths = validateDerivationPaths;
        flush();
    }

    public boolean isGroupByAddress() {
        return groupByAddress;
    }

    public void setGroupByAddress(boolean groupByAddress) {
        this.groupByAddress = groupByAddress;
        flush();
    }

    public boolean isIncludeMempoolOutputs() {
        return includeMempoolOutputs;
    }

    public void setIncludeMempoolOutputs(boolean includeMempoolOutputs) {
        this.includeMempoolOutputs = includeMempoolOutputs;
        flush();
    }

    public boolean isNotifyNewTransactions() {
        return notifyNewTransactions;
    }

    public void setNotifyNewTransactions(boolean notifyNewTransactions) {
        this.notifyNewTransactions = notifyNewTransactions;
        flush();
    }

    public boolean isCheckNewVersions() {
        return checkNewVersions;
    }

    public void setCheckNewVersions(boolean checkNewVersions) {
        this.checkNewVersions = checkNewVersions;
        flush();
    }

    public Theme getTheme() {
        return theme;
    }

    public void setTheme(Theme theme) {
        this.theme = theme;
        flush();
    }

    public boolean isOpenWalletsInNewWindows() {
        return openWalletsInNewWindows;
    }

    public void setOpenWalletsInNewWindows(boolean openWalletsInNewWindows) {
        this.openWalletsInNewWindows = openWalletsInNewWindows;
        flush();
    }

    public boolean isChunkAddresses() {
        return chunkAddresses;
    }

    public void setChunkAddresses(boolean chunkAddresses) {
        this.chunkAddresses = chunkAddresses;
        flush();
    }

    public boolean isHideEmptyUsedAddresses() {
        return hideEmptyUsedAddresses;
    }

    public void setHideEmptyUsedAddresses(boolean hideEmptyUsedAddresses) {
        this.hideEmptyUsedAddresses = hideEmptyUsedAddresses;
        flush();
    }

    public boolean isHideAmounts() {
        return hideAmounts;
    }

    public void setHideAmounts(boolean hideAmounts) {
        this.hideAmounts = hideAmounts;
        flush();
    }

    public boolean isShowTransactionHex() {
        return showTransactionHex;
    }

    public void setShowTransactionHex(boolean showTransactionHex) {
        this.showTransactionHex = showTransactionHex;
        flush();
    }

    public boolean isShowLoadingLog() {
        return showLoadingLog;
    }

    public void setShowLoadingLog(boolean showLoadingLog) {
        this.showLoadingLog = showLoadingLog;
        flush();
    }

    public boolean isShowAddressTransactionCount() {
        return showAddressTransactionCount;
    }

    public void setShowAddressTransactionCount(boolean showAddressTransactionCount) {
        this.showAddressTransactionCount = showAddressTransactionCount;
        flush();
    }

    public boolean isShowHistoricalFiatValues() {
        return showHistoricalFiatValues;
    }

    public void setShowHistoricalFiatValues(boolean showHistoricalFiatValues) {
        this.showHistoricalFiatValues = showHistoricalFiatValues;
        flush();
    }

    public boolean isShowDeprecatedImportExport() {
        return showDeprecatedImportExport;
    }

    public void setShowDeprecatedImportExport(boolean showDeprecatedImportExport) {
        this.showDeprecatedImportExport = showDeprecatedImportExport;
        flush();
    }

    public boolean isSignBsmsExports() {
        return signBsmsExports;
    }

    public void setSignBsmsExports(boolean signBsmsExports) {
        this.signBsmsExports = signBsmsExports;
        flush();
    }

    public boolean isPreventSleep() {
        return preventSleep;
    }

    public void setPreventSleep(boolean preventSleep) {
        this.preventSleep = preventSleep;
        flush();
    }

    public boolean isVerifyTransactions() {
        return verifyTransactions;
    }

    public void setVerifyTransactions(boolean verifyTransactions) {
        this.verifyTransactions = verifyTransactions;
        flush();
    }

    public Boolean getConnectToBroadcast() {
        return connectToBroadcast;
    }

    public void setConnectToBroadcast(Boolean connectToBroadcast) {
        this.connectToBroadcast = connectToBroadcast;
        flush();
    }

    public Boolean getConnectToResolve() {
        return connectToResolve;
    }

    public void setConnectToResolve(Boolean connectToResolve) {
        this.connectToResolve = connectToResolve;
        flush();
    }

    public Boolean getSuggestSendToMany() {
        return suggestSendToMany;
    }

    public void setSuggestSendToMany(Boolean suggestSendToMany) {
        this.suggestSendToMany = suggestSendToMany;
        flush();
    }

    public Boolean getSuggestChangeWalletsDir() {
        return suggestChangeWalletsDir;
    }

    public void setSuggestChangeWalletsDir(Boolean suggestChangeWalletsDir) {
        this.suggestChangeWalletsDir = suggestChangeWalletsDir;
        flush();
    }

    public File getWalletsDir() {
        return walletsDir;
    }

    public void setWalletsDir(File walletsDir) {
        this.walletsDir = walletsDir;
        flush();
    }

    public List<File> getRecentWalletFiles() {
        return recentWalletFiles;
    }

    public void setRecentWalletFiles(List<File> recentWalletFiles) {
        this.recentWalletFiles = recentWalletFiles;
        flush();
    }

    public Integer getKeyDerivationPeriod() {
        return keyDerivationPeriod;
    }

    public void setKeyDerivationPeriod(Integer keyDerivationPeriod) {
        this.keyDerivationPeriod = keyDerivationPeriod;
        flush();
    }

    public long getDustAttackThreshold() {
        return dustAttackThreshold;
    }

    public long getDustAttackThresholdSp() {
        return dustAttackThresholdSp;
    }

    public int getEnumerateHwPeriod() {
        return enumerateHwPeriod;
    }

    public QRDensity getLegacyQrDensity() {
        return qrDensity;
    }

    public QRDensity getQrDensity() {
        return qrDensityLevel;
    }

    public void setQrDensity(QRDensity qrDensity) {
        this.qrDensityLevel = qrDensity;
        flush();
    }

    public QREncoding getQrEncoding() {
        return qrEncoding;
    }

    public void setQrEncoding(QREncoding qrEncoding) {
        this.qrEncoding = qrEncoding;
        flush();
    }

    public WebcamResolution getWebcamResolution() {
        return webcamResolution;
    }

    public void setWebcamResolution(WebcamResolution webcamResolution) {
        this.webcamResolution = webcamResolution;
        flush();
    }

    public boolean isMirrorCapture() {
        return mirrorCapture;
    }

    public void setMirrorCapture(boolean mirrorCapture) {
        this.mirrorCapture = mirrorCapture;
        flush();
    }

    public boolean isUseZbar() {
        return useZbar;
    }

    public String getWebcamDevice() {
        return webcamDevice;
    }

    public void setWebcamDevice(String webcamDevice) {
        this.webcamDevice = webcamDevice;
        flush();
    }

    public String getWebcamDeviceId() {
        return webcamDeviceId;
    }

    public void setWebcamDeviceId(String webcamDeviceId) {
        this.webcamDeviceId = webcamDeviceId;
        flush();
    }

    public ServerType getServerType() {
        return serverType;
    }

    public void setServerType(ServerType serverType) {
        this.serverType = serverType;
        flush();
    }

    public boolean hasServer() {
        return getServer() != null;
    }

    public Server getServer() {
        return getServerType() == ServerType.BITCOIN_CORE ? getCoreServer() : (getServerType() == ServerType.PUBLIC_ELECTRUM_SERVER ? getPublicElectrumServer() : getElectrumServer());
    }

    public String getServerDisplayName() {
        return getServer() == null ? "server" : getServer().getDisplayName();
    }

    public boolean requiresInternalTor() {
        if(isUseProxy()) {
            return false;
        }

        return requiresTor();
    }

    public boolean requiresTor() {
        if(!hasServer()) {
            return false;
        }

        return getServer().isOnionAddress();
    }

    public Server getPublicElectrumServer() {
        return publicElectrumServer;
    }

    public void setPublicElectrumServer(Server publicElectrumServer) {
        this.publicElectrumServer = publicElectrumServer;
        flush();
    }

    public Server getCoreServer() {
        return coreServer;
    }

    public void setCoreServer(Server coreServer) {
        this.coreServer = getWithoutAliasInUse(getRecentCoreServers(), coreServer);
        flush();
    }

    public List<Server> getRecentCoreServers() {
        return recentCoreServers == null ? new ArrayList<>() : recentCoreServers;
    }

    public boolean addRecentCoreServer(Server coreServer) {
        if(recentCoreServers == null) {
            recentCoreServers = new ArrayList<>();
        }

        int index = getRecentCoreServers().indexOf(coreServer);
        if(index < 0) {
            recentCoreServers.removeIf(server -> server.getHost().equals(coreServer.getHost()) && server.getAlias() == null);
            recentCoreServers.add(getWithoutAliasInUse(recentCoreServers, coreServer));
            flush();
            return true;
        }

        return false;
    }

    public void removeRecentCoreServer(Server server) {
        int index = getRecentCoreServers().indexOf(server);
        if(index >= 0) {
            recentCoreServers.remove(index);
            flush();
        }
    }

    public boolean setCoreServerAlias(Server server) {
        if(isAliasInUse(getRecentCoreServers(), server)) {
            return false;
        }

        int index = getRecentCoreServers().indexOf(server);
        if(index >= 0) {
            recentCoreServers.set(index, server);
            //The configured server takes the alias where it is this server, and where it is another is not left with an alias that is now this server's
            setCoreServer(server.equals(coreServer) ? server : coreServer);
        }

        return true;
    }

    public CoreAuthType getCoreAuthType() {
        return coreAuthType;
    }

    public void setCoreAuthType(CoreAuthType coreAuthType) {
        this.coreAuthType = coreAuthType;
        flush();
    }

    public File getCoreDataDir() {
        return coreDataDir;
    }

    public void setCoreDataDir(File coreDataDir) {
        this.coreDataDir = coreDataDir;
        flush();
    }

    public String getCoreAuth() {
        return coreAuth;
    }

    public void setCoreAuth(String coreAuth) {
        this.coreAuth = coreAuth;
        flush();
    }

    public boolean isUseLegacyCoreWallet() {
        return useLegacyCoreWallet;
    }

    public void setUseLegacyCoreWallet(boolean useLegacyCoreWallet) {
        this.useLegacyCoreWallet = useLegacyCoreWallet;
        flush();
    }

    public boolean isLegacyServer() {
        return legacyServer;
    }

    public void setLegacyServer(boolean legacyServer) {
        this.legacyServer = legacyServer;
        flush();
    }

    public Server getElectrumServer() {
        return electrumServer;
    }

    public void setElectrumServer(Server electrumServer) {
        this.electrumServer = getWithoutAliasInUse(getRecentElectrumServers(), electrumServer);
        flush();
    }

    public List<Server> getRecentElectrumServers() {
        return recentElectrumServers == null ? new ArrayList<>() : recentElectrumServers;
    }

    public boolean addRecentServer() {
        if(serverType == ServerType.BITCOIN_CORE && coreServer != null) {
            return addRecentCoreServer(coreServer);
        } else if(serverType == ServerType.ELECTRUM_SERVER && electrumServer != null) {
            return addRecentElectrumServer(electrumServer);
        }

        return false;
    }

    public boolean addRecentElectrumServer(Server electrumServer) {
        if(recentElectrumServers == null) {
            recentElectrumServers = new ArrayList<>();
        }

        int index = getRecentElectrumServers().indexOf(electrumServer);
        if(index < 0) {
            recentElectrumServers.removeIf(server -> server.getHost().equals(electrumServer.getHost()) && server.getAlias() == null);
            recentElectrumServers.add(getWithoutAliasInUse(recentElectrumServers, electrumServer));
            flush();

            return true;
        }

        return false;
    }

    public void removeRecentElectrumServer(Server server) {
        int index = getRecentElectrumServers().indexOf(server);
        if(index >= 0) {
            recentElectrumServers.remove(index);
            flush();
        }
    }

    public boolean setElectrumServerAlias(Server server) {
        if(isAliasInUse(getRecentElectrumServers(), server)) {
            return false;
        }

        int index = getRecentElectrumServers().indexOf(server);
        if(index >= 0) {
            recentElectrumServers.set(index, server);
            //The configured server takes the alias where it is this server, and where it is another is not left with an alias that is now this server's
            setElectrumServer(server.equals(electrumServer) ? server : electrumServer);
        }

        return true;
    }

    //A server is chosen by its alias, so an alias names one server only
    private static boolean isAliasInUse(List<Server> servers, Server server) {
        return server.getAlias() != null && servers.stream().anyMatch(other -> !other.equals(server) && server.getAlias().equals(other.getAlias()));
    }

    private static Server getWithoutAliasInUse(List<Server> servers, Server server) {
        return server != null && isAliasInUse(servers, server) ? new Server(server.getUrl()) : server;
    }

    //Where a config saved before aliases were unique has an alias on several servers, it stays with the first, which is the server it has been choosing
    private static List<Server> getUniquelyAliased(List<Server> servers) {
        if(servers == null) {
            return null;
        }

        List<Server> uniquelyAliased = new ArrayList<>();
        for(Server server : servers) {
            uniquelyAliased.add(getWithoutAliasInUse(uniquelyAliased, server));
        }

        return uniquelyAliased;
    }

    public File getElectrumServerCert() {
        return electrumServerCert;
    }

    public void setElectrumServerCert(File electrumServerCert) {
        this.electrumServerCert = electrumServerCert;
        flush();
    }

    public boolean isUseProxy() {
        return useProxy;
    }

    public void setUseProxy(boolean useProxy) {
        this.useProxy = useProxy;
        flush();
    }

    public String getProxyServer() {
        return proxyServer;
    }

    public void setProxyServer(String proxyServer) {
        this.proxyServer = proxyServer;
        flush();
    }

    public boolean isAutoSwitchProxy() {
        return autoSwitchProxy;
    }

    public void setAutoSwitchProxy(boolean autoSwitchProxy) {
        this.autoSwitchProxy = autoSwitchProxy;
        flush();
    }

    public int getMaxServerTimeout() {
        return maxServerTimeout;
    }

    public int getMaxPageSize() {
        return maxPageSize;
    }

    public boolean isUsePayNym() {
        return usePayNym;
    }

    public void setUsePayNym(boolean usePayNym) {
        this.usePayNym = usePayNym;
        flush();
    }

    public boolean isMempoolFullRbf() {
        return mempoolFullRbf;
    }

    public void setMempoolFullRbf(boolean mempoolFullRbf) {
        this.mempoolFullRbf = mempoolFullRbf;
        flush();
    }

    public double getMinRelayFeeRate() {
        return minRelayFeeRate;
    }

    public void setMinRelayFeeRate(double minRelayFeeRate) {
        this.minRelayFeeRate = minRelayFeeRate;
    }

    public Double getAppWidth() {
        return appWidth;
    }

    public void setAppWidth(Double appWidth) {
        this.appWidth = appWidth;
        flush();
    }

    public Double getAppHeight() {
        return appHeight;
    }

    public void setAppHeight(Double appHeight) {
        this.appHeight = appHeight;
        flush();
    }

    private synchronized void flush() {
        Gson gson = getGson();
        try {
            File configFile = getConfigFile();
            if(!configFile.exists()) {
                Storage.createOwnerOnlyFile(configFile);
            }

            Writer writer = new FileWriter(configFile);
            gson.toJson(this, writer);
            writer.flush();
            writer.close();
        } catch (IOException e) {
            //Ignore
        }
    }

    private static class FileSerializer implements JsonSerializer<File> {
        @Override
        public JsonElement serialize(File src, Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(src.getAbsolutePath());
        }
    }

    private static class FileDeserializer implements JsonDeserializer<File> {
        @Override
        public File deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            return new File(json.getAsJsonPrimitive().getAsString());
        }
    }

    private static class ServerSerializer implements JsonSerializer<Server> {
        @Override
        public JsonElement serialize(Server src, Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(src.toString());
        }
    }

    private static class ServerDeserializer implements JsonDeserializer<Server> {
        @Override
        public Server deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            return Server.fromString(json.getAsJsonPrimitive().getAsString());
        }
    }
}
