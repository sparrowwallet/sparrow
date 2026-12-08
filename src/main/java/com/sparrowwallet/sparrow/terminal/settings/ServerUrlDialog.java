package com.sparrowwallet.sparrow.terminal.settings;

import com.google.common.net.HostAndPort;
import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.gui2.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Server;
import com.sparrowwallet.sparrow.net.Protocol;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

public abstract class ServerUrlDialog extends ServerProxyDialog {
    private ComboBox<ServerItem> host;
    private TextBox port;
    private TextBox alias;

    public ServerUrlDialog(String title) {
        super(title);
    }

    protected void addUrlComponents(Panel mainPanel, List<Server> recentServers, Server configuredServer) {
        mainPanel.addComponent(new Label("URL"));
        host = new ComboBox<>();
        host.setPreferredSize(new TerminalSize(30,1));
        host.setReadOnly(false);
        mainPanel.addComponent(host, GridLayout.createLayoutData(GridLayout.Alignment.BEGINNING, GridLayout.Alignment.CENTER, true, false));
        port = new TextBox(new TerminalSize(6,1)).setValidationPattern(Pattern.compile("[0-9]*"));
        mainPanel.addComponent(port);

        mainPanel.addComponent(new Label("Alias (optional)"));
        alias = new TextBox(new TerminalSize(30,1));
        mainPanel.addComponent(alias);
        mainPanel.addComponent(new EmptySpace(TerminalSize.ONE));

        if(configuredServer != null) {
            HostAndPort hostAndPort = configuredServer.getHostAndPort();
            recentServers.stream().map(ServerItem::new).forEach(host::addItem);
            host.setSelectedItem(new ServerItem(configuredServer));
            if(host.getItemCount() == 0) {
                host.addItem(new ServerItem(configuredServer));
            }
            if(hostAndPort.hasPort()) {
                port.setText(Integer.toString(hostAndPort.getPort()));
            }

            if(configuredServer.getAlias() != null) {
                alias.setText(configuredServer.getAlias());
            }
        }

        host.addListener((selectedIndex, previousSelection, changedByUserInteraction) -> {
            Optional<Server> optServer = recentServers.stream().filter(server -> server.equals(host.getSelectedItem().getServer())).findFirst();
            if(optServer.isPresent()) {
                Server server = optServer.get();
                setProtocol(server.getProtocol(), server.getHost());
                port.setText(server.getHostAndPort().hasPort() ? Integer.toString(server.getHostAndPort().getPort()) : "");
                alias.setText(server.getAlias() == null ? "" : server.getAlias());
            }
            setServerConfig();
        });
        port.setTextChangeListener((newText, changedByUserInteraction) -> {
            setServerConfig();
        });
        alias.setTextChangeListener((newText, changedByUserInteraction) -> {
            Server currentServer = getCurrentServer();
            //An alias that is another server's is not set, and the alias as it was before the last character was entered is not left in its place
            if(currentServer != null && host.getSelectedItem() != null && currentServer.equals(host.getSelectedItem().getServer()) && !setServerAlias(currentServer)) {
                setServerAlias(new Server(currentServer.getUrl()));
            }
            setServerConfig();
        });
    }

    @Override
    protected void onDone() {
        setServerConfig();
        showAliasInUse();
        super.onDone();
    }

    @Override
    protected void onTest() {
        setServerConfig();
        showAliasInUse();
        super.onTest();
    }

    //The server is configured without an alias entered for it that is another server's
    private void showAliasInUse() {
        Server currentServer = getCurrentServer();
        if(currentServer != null && currentServer.getAlias() != null && currentServer.equals(Config.get().getServer()) && Config.get().getServer().getAlias() == null) {
            AppServices.showErrorDialog("Alias already in use", "Another server has the alias " + currentServer.getAlias() + ". This server has been saved without an alias.");
        }
    }

    protected abstract void setServerConfig();

    protected abstract boolean setServerAlias(Server server);

    protected abstract Protocol getProtocol();

    protected abstract void setProtocol(Protocol protocol, String host);

    protected Server getCurrentServer() {
        String hostAsString = getHost(host.getText());
        Integer portAsInteger = getPort(port.getText());
        if(hostAsString != null && portAsInteger != null && isValidPort(portAsInteger)) {
            return new Server(getProtocol().toUrlString(hostAsString, portAsInteger), getAlias());
        } else if(hostAsString != null && !port.getText().isBlank()) {
            //An invalid port leaves the server as it was, rather than connecting to the default port as an empty one does
            return null;
        } else if(hostAsString != null) {
            return new Server(getProtocol().toUrlString(hostAsString), getAlias());
        }

        return null;
    }

    protected String getServerHost() {
        return getHost(host.getText());
    }

    protected Integer getServerPort() {
        return getPort(port.getText());
    }

    private String getAlias() {
        return alias.getText().isEmpty() ? null : alias.getText();
    }

    protected static class ServerItem {
        private final Server server;

        public ServerItem(Server server) {
            this.server = server;
        }

        public Server getServer() {
            return server;
        }

        @Override
        public String toString() {
            return server.getHost();
        }
    }
}
