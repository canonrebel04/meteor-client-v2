/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.Blaze3D;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.GuiThemes;
import meteordevelopment.meteorclient.gui.tabs.Tabs;
import meteordevelopment.meteorclient.gui.tabs.builtin.SwarmTab;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WHorizontalList;
import meteordevelopment.meteorclient.gui.widgets.containers.WVerticalList;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friend;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmLink;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmProtocol;
import meteordevelopment.meteorclient.utils.PostInit;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

public class Swarm extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgHost = settings.createGroup("Host");
    private final SettingGroup sgWorker = settings.createGroup("Worker");

    public final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("What type of client to run.")
        .defaultValue(Mode.Host)
        .build()
    );

    private final Setting<Boolean> autoStart = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-start")
        .description("Start hosting / connecting as soon as the module is enabled (no need to press Start).")
        .defaultValue(true)
        .build()
    );

    private final Setting<String> ipAddress = sgGeneral.add(new StringSetting.Builder()
        .name("ip")
        .description("The IP address (or swarm:// link) of the host. Tailscale names and 100.x addresses work.")
        .defaultValue("localhost")
        .visible(() -> mode.get() == Mode.Worker)
        .build()
    );

    private final Setting<Integer> serverPort = sgGeneral.add(new IntSetting.Builder()
        .name("port")
        .description("The port used for connections.")
        .defaultValue(SwarmProtocol.DEFAULT_PORT)
        .range(1, 65535)
        .noSlider()
        .build()
    );

    private final Setting<String> token = sgGeneral.add(new StringSetting.Builder()
        .name("token")
        .description("Pairing token. Host: generated automatically if empty. Worker: must match the host's token.")
        .defaultValue("")
        .build()
    );

    private final Setting<Boolean> logCommands = sgGeneral.add(new BoolSetting.Builder()
        .name("log-commands")
        .description("Print commands received from the host in chat (worker) / echo worker errors (host).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> saveMembersToFriends = sgGeneral.add(new BoolSetting.Builder()
        .name("save-members-to-friends")
        .description("Add swarm members to Meteor Friends permanently. Off: members are allies only while the swarm session lasts.")
        .defaultValue(false)
        .onChanged(v -> {
            if (v && mc != null) mc.execute(() -> saveMembersAsFriends(new ArrayList<>(SwarmShared.ALLIES)));
        })
        .build()
    );

    private final Setting<Boolean> membersAreFriends = sgGeneral.add(new BoolSetting.Builder()
        .name("members-are-friends")
        .description("Never attack other swarm members (KillAura, CombatBrain, etc. treat them as friends).")
        .defaultValue(true)
        .onChanged(v -> SwarmShared.alliesAreFriends = v)
        .build()
    );

    // Host

    private final Setting<Boolean> lanAccess = sgHost.add(new BoolSetting.Builder()
        .name("allow-remote")
        .description("Listen on all interfaces (LAN + Tailscale). Off = only bots on this PC can join.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> requireToken = sgHost.add(new BoolSetting.Builder()
        .name("require-token")
        .description("Workers must prove they know the token. Strongly recommended when allow-remote is on.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> beacon = sgHost.add(new BoolSetting.Builder()
        .name("lan-beacon")
        .description("Announce this host on the LAN so workers can find it with Discover.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> discoveryPort = sgGeneral.add(new IntSetting.Builder()
        .name("discovery-port")
        .description("UDP port for LAN discovery beacons.")
        .defaultValue(SwarmProtocol.DEFAULT_DISCOVERY_PORT)
        .range(1, 65535)
        .noSlider()
        .build()
    );

    private final Setting<Boolean> shareIntel = sgHost.add(new BoolSetting.Builder()
        .name("share-intel")
        .description("Send merged player sightings from every bot back to all workers.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> includeSelf = sgHost.add(new BoolSetting.Builder()
        .name("include-self")
        .description("When a command targets a selector that includes the host (all, the host's name, its role or group), run exec / meteor / baritone on the host too.")
        .defaultValue(true)
        .build()
    );

    public final Setting<List<String>> assignments = sgHost.add(new StringListSetting.Builder()
        .name("assignments")
        .description("Saved roles/groups per bot (name=role/group). Edited with .swarm role / .swarm group.")
        .defaultValue(new ArrayList<>())
        .build()
    );

    // Worker

    private final Setting<Boolean> autoReconnect = sgWorker.add(new BoolSetting.Builder()
        .name("auto-reconnect")
        .description("Keep retrying (with backoff) when the host is unreachable or the link drops.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> allowRemoteExec = sgWorker.add(new BoolSetting.Builder()
        .name("allow-remote-exec")
        .description("Let the host send chat messages and run Meteor/Baritone commands on this client (exec, meteor, baritone). On by default; turn it off to make this client ignore remote exec.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Integer> statusInterval = sgWorker.add(new IntSetting.Builder()
        .name("status-interval")
        .description("Ticks between status reports to the host.")
        .defaultValue(20)
        .range(5, 200)
        .sliderRange(5, 100)
        .build()
    );

    private final Setting<Boolean> rememberHosts = sgWorker.add(new BoolSetting.Builder()
        .name("remember-hosts")
        .description("Save hosts you successfully joined (with their token) for one-click rejoin.")
        .defaultValue(true)
        .build()
    );

    public final Setting<List<String>> savedHosts = sgWorker.add(new StringListSetting.Builder()
        .name("saved-hosts")
        .description("Known hosts as swarm:// links.")
        .defaultValue(new ArrayList<>())
        .build()
    );

    public SwarmHost host;
    public SwarmWorker worker;
    public String lastError = "";

    /**
     * Host-side aggregated intel: worker name → latest legacy intel report (also fed by FleetIntelModule).
     */
    public final ConcurrentHashMap<String, JsonObject> intelReports = new ConcurrentHashMap<>();

    public Swarm() {
        super(Categories.Misc, "swarm", "Control multiple Meteor clients from one host: LAN/Tailscale discovery, token pairing, groups, formations, task queues and a control screen.");
    }

    // Lifecycle --------------------------------------------------------------------------------

    @Override
    public void onActivate() {
        SwarmShared.alliesAreFriends = membersAreFriends.get();
        if (autoStart.get() && host == null && worker == null) start();
    }

    @Override
    public void onDeactivate() {
        close();
    }

    /** Starts hosting or connecting according to the current mode. */
    public void start() {
        close();
        lastError = "";
        if (mode.get() == Mode.Host) startHost(serverPort.get());
        else startWorker(currentLink());
    }

    public boolean startHost(int port) {
        close();
        mode.set(Mode.Host);
        if (requireToken.get() && token.get().isBlank()) token.set(SwarmProtocol.newToken());
        try {
            host = new SwarmHost(this, lanAccess.get(), port, requireToken.get() ? token.get() : "", beacon.get(), discoveryPort.get());
            String where = lanAccess.get() ? "all interfaces" : "localhost only";
            info("Hosting on port (highlight)%d(default) (%s). Join link: (highlight)%s", host.port(), where, primaryLink().redacted());
            if (lanAccess.get() && !requireToken.get()) warning("Remote access without a token: anyone on your network can control your bots.");
            return true;
        } catch (IOException e) {
            lastError = "Couldn't host on port " + port + ": " + e.getMessage();
            error(lastError);
            host = null;
            return false;
        }
    }

    public void startWorker(SwarmLink link) {
        close();
        mode.set(Mode.Worker);
        ipAddress.set(link.host());
        serverPort.set(link.port());
        if (!link.token().isEmpty()) token.set(link.token());
        worker = new SwarmWorker(this, link, autoReconnect.get());
    }

    public SwarmLink currentLink() {
        String ip = ipAddress.get().trim();
        if (ip.contains("://") || ip.contains("#")) {
            SwarmLink l = SwarmLink.parse(ip);
            return new SwarmLink(l.host(), l.port(), l.token().isEmpty() ? token.get() : l.token());
        }
        return new SwarmLink(ip, serverPort.get(), token.get());
    }

    public void close() {
        try {
            if (host != null) {
                host.disconnect();
                host = null;
            }
            if (worker != null) {
                worker.disconnect();
                worker = null;
            }
        } catch (Exception e) {
            MeteorClient.LOG.warn("Error while closing swarm connections", e);
        }
    }

    @Override
    public void toggle() {
        close();
        super.toggle();
    }

    /** Join link for this host, preferring a Tailscale address, then LAN, then localhost. */
    public SwarmLink primaryLink() {
        List<String> addrs = SwarmDiscovery.localAddresses();
        String ip = (host != null && host.isBoundToAll() && !addrs.isEmpty()) ? addrs.getFirst() : "localhost";
        int port = host != null ? host.port() : serverPort.get();
        return new SwarmLink(ip, port, requireToken.get() ? token.get() : "");
    }

    public List<SwarmLink> allLinks() {
        List<SwarmLink> out = new ArrayList<>();
        int port = host != null ? host.port() : serverPort.get();
        String tok = requireToken.get() ? token.get() : "";
        if (host == null || host.isBoundToAll()) for (String ip : SwarmDiscovery.localAddresses()) out.add(new SwarmLink(ip, port, tok));
        out.add(new SwarmLink("localhost", port, tok));
        return out;
    }

    public String regenerateToken() {
        token.set(SwarmProtocol.newToken());
        if (host != null) startHost(host.port()); // existing workers must re-pair
        return token.get();
    }

    public String getToken() {
        return token.get();
    }

    // Persistence helpers ------------------------------------------------------------------------

    void rememberHost(SwarmLink link) {
        if (!rememberHosts.get()) return;
        mc.execute(() -> {
            List<String> list = new ArrayList<>(savedHosts.get());
            list.removeIf(s -> {
                try {
                    return SwarmLink.parse(s).address().equalsIgnoreCase(link.address());
                } catch (Exception e) {
                    return true;
                }
            });
            list.addFirst(link.toString());
            while (list.size() > 10) list.removeLast();
            savedHosts.set(list);
        });
    }

    public boolean isSavedHost(SwarmLink link) {
        for (String s : savedHosts.get()) {
            try {
                if (SwarmLink.parse(s).address().equalsIgnoreCase(link.address())) return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /** @return {role, group} saved for this bot name. */
    public String[] getAssignment(String name) {
        for (String s : assignments.get()) {
            int eq = s.indexOf('=');
            if (eq <= 0 || !s.substring(0, eq).equalsIgnoreCase(name)) continue;
            String[] rg = s.substring(eq + 1).split("/", -1);
            return new String[]{rg.length > 0 ? rg[0] : "", rg.length > 1 ? rg[1] : ""};
        }
        return new String[]{"", ""};
    }

    public void setAssignment(String name, String role, String group) {
        List<String> list = new ArrayList<>(assignments.get());
        list.removeIf(s -> s.toLowerCase(Locale.ROOT).startsWith(name.toLowerCase(Locale.ROOT) + "="));
        if (!role.isEmpty() || !group.isEmpty()) list.add(name + "=" + role + "/" + group);
        assignments.set(list);
    }

    public boolean includeSelf() {
        return includeSelf.get();
    }

    public boolean saveMembersToFriends() {
        return saveMembersToFriends.get();
    }

    /** Adds swarm members (except this client) to Meteor Friends when save-members-to-friends is on. Game thread. */
    public void saveMembersAsFriends(Iterable<String> names) {
        if (!saveMembersToFriends.get()) return;
        String me = mc.getUser() != null ? mc.getUser().getName() : "";
        Friends friends = Friends.get();
        for (String n : names) {
            if (n == null || n.isBlank() || n.equalsIgnoreCase(me)) continue;
            if (friends.get(n) == null) friends.add(new Friend(n));
        }
    }

    boolean echoErrors() {
        return logCommands.get();
    }

    public boolean logCommands() {
        return logCommands.get();
    }

    boolean shareIntel() {
        return shareIntel.get();
    }

    int statusInterval() {
        return statusInterval.get();
    }

    public boolean allowRemoteExec() {
        return allowRemoteExec.get();
    }

    public int discoveryPort() {
        return discoveryPort.get();
    }

    public int port() {
        return serverPort.get();
    }

    // GUI ----------------------------------------------------------------------------------------

    @Override
    public WWidget getWidget(GuiTheme theme) {
        WVerticalList list = theme.verticalList();

        WButton control = list.add(theme.button("Open Swarm Control")).expandX().widget();
        control.action = () -> {
            SwarmTab tab = (SwarmTab) Tabs.get(SwarmTab.class);
            if (tab != null) tab.openScreen(GuiThemes.get());
        };

        WHorizontalList b = list.add(theme.horizontalList()).expandX().widget();

        WButton start = b.add(theme.button("Start")).expandX().widget();
        start.action = () -> {
            if (!isActive()) enable();
            start();
        };

        WButton stop = b.add(theme.button("Stop")).expandX().widget();
        stop.action = this::close;

        WButton guide = list.add(theme.button("Guide")).expandX().widget();
        guide.action = () -> Blaze3D.openUri(URI.create("https://github.com/MeteorDevelopment/meteor-client/wiki/Swarm-Guide"));

        return list;
    }

    @Override
    public String getInfoString() {
        if (host != null) return "Host " + host.workerCount();
        if (worker != null) return "Worker " + worker.state;
        return mode.get().name();
    }

    // Queries used across the codebase -------------------------------------------------------

    public boolean isHost() {
        return mode.get() == Mode.Host && host != null && host.isRunning();
    }

    public boolean isWorker() {
        return mode.get() == Mode.Worker && worker != null && !worker.isStopped();
    }

    /** True when this client is a swarm worker with an authenticated connection. */
    public boolean isWorkerConnected() {
        return isWorker() && worker.hasConnection();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (isWorker()) worker.tick();
        if (isHost()) host.tick();
    }

    // Launch-time automation: -Dmeteor.swarm.host=6969  /  -Dmeteor.swarm.join=swarm://host:port#token

    @PostInit(dependencies = Modules.class)
    public static void launchArgs() {
        String hostPort = System.getProperty("meteor.swarm.host");
        String join = System.getProperty("meteor.swarm.join");
        if (hostPort == null && join == null) return;
        Swarm swarm = Modules.get().get(Swarm.class);
        if (swarm == null) return;
        try {
            if (hostPort != null) {
                String tok = System.getProperty("meteor.swarm.token");
                if (tok != null) swarm.token.set(tok);
                swarm.mode.set(Mode.Host);
                swarm.serverPort.set(Integer.parseInt(hostPort.trim()));
            } else {
                SwarmLink link = SwarmLink.parse(join);
                swarm.mode.set(Mode.Worker);
                swarm.ipAddress.set(link.host());
                swarm.serverPort.set(link.port());
                if (!link.token().isEmpty()) swarm.token.set(link.token());
            }
            if (!swarm.isActive()) swarm.enable(); // auto-start kicks in
            else swarm.start();
            MeteorClient.LOG.info("Swarm started from launch args ({}).", swarm.mode.get());
        } catch (Exception e) {
            MeteorClient.LOG.error("Bad swarm launch args", e);
        }
    }

    public void chatInfo(String msg, Object... args) {
        ChatUtils.infoPrefix("Swarm", msg, args);
    }

    public enum Mode {
        Host,
        Worker
    }
}
