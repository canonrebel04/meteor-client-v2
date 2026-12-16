/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.gui.tabs.builtin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.WindowScreen;
import meteordevelopment.meteorclient.gui.tabs.Tab;
import meteordevelopment.meteorclient.gui.tabs.TabScreen;
import meteordevelopment.meteorclient.gui.tabs.WindowTabScreen;
import meteordevelopment.meteorclient.gui.widgets.WLabel;
import meteordevelopment.meteorclient.gui.widgets.containers.WHorizontalList;
import meteordevelopment.meteorclient.gui.widgets.containers.WSection;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.containers.WVerticalList;
import meteordevelopment.meteorclient.gui.widgets.input.WDoubleEdit;
import meteordevelopment.meteorclient.gui.widgets.input.WDropdown;
import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.gui.widgets.pressable.WCheckbox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WMinus;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.*;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmFormation;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmLink;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmSelector;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.*;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * "Swarm" tab: connect/discover/pair, live bot table with selection, one-click actions, formations,
 * queues, roles/groups, free-form commands and shared intel.
 */
public class SwarmTab extends Tab {
    /** GUI selection (bot names). Empty = everyone. Mirrored into the host's chat selection. */
    static final Set<String> SELECTED = new LinkedHashSet<>();

    private static final Color OK = new Color(110, 220, 110), WARN = new Color(235, 200, 80), BAD = new Color(235, 90, 90);

    public SwarmTab() {
        super("Swarm");
    }

    @Override
    public TabScreen createScreen(GuiTheme theme) {
        return new SwarmScreen(theme, this);
    }

    @Override
    public boolean isScreen(Screen screen) {
        return screen instanceof SwarmScreen;
    }

    private static Swarm swarm() {
        return Modules.get().get(Swarm.class);
    }

    /** Runs a {@code .swarm} subcommand against the GUI selection. */
    static void run(String sub) {
        Swarm swarm = swarm();
        if (mc.getConnection() == null) {
            ChatUtils.errorPrefix("Swarm", "Join a world first.");
            return;
        }
        try {
            if (swarm.isHost()) {
                String sel = SELECTED.isEmpty() ? "all" : SwarmSelector.ofNames(SELECTED);
                Commands.dispatch("swarm to " + sel + " " + sub);
            } else {
                Commands.dispatch("swarm " + sub);
            }
        } catch (Exception e) {
            ChatUtils.errorPrefix("Swarm", "%s", e.getMessage());
        }
    }

    private static class SwarmScreen extends WindowTabScreen {
        private WLabel statusLabel, targetLabel;
        private WVerticalList dynamic;
        private int ticks;

        // Inputs that survive refreshes
        private WTextBox joinBox, gotoBox, mineBox, cmdBox, roleBox, groupBox, queueBox, attackBox;
        private WDropdown<SwarmFormation> formation;
        private WDoubleEdit spacing;
        private boolean showToken;

        public SwarmScreen(GuiTheme theme, Tab tab) {
            super(theme, tab);
        }

        @Override
        public void initWidgets() {
            Swarm swarm = swarm();

            // Header -------------------------------------------------------------------------------
            statusLabel = add(theme.label("")).expandX().widget();
            WHorizontalList top = add(theme.horizontalList()).expandX().widget();
            WButton hostBtn = top.add(theme.button("Host")).expandX().widget();
            hostBtn.action = () -> {
                if (!swarm.isActive()) swarm.enable();
                swarm.startHost(swarm.port());
                reload();
            };
            WButton stop = top.add(theme.button("Stop")).expandX().widget();
            stop.action = () -> {
                swarm.close();
                reload();
            };
            WButton settingsBtn = top.add(theme.button("Settings")).expandX().widget();
            settingsBtn.action = () -> mc.gui.setScreen(theme.moduleScreen(swarm));

            // Connect --------------------------------------------------------------------------------
            WSection connect = add(theme.section("Connect", !swarm.isHost() && !swarm.isWorker())).expandX().widget();
            if (swarm.isHost()) {
                WHorizontalList linkRow = connect.add(theme.horizontalList()).expandX().widget();
                linkRow.add(theme.label("Join link: " + (showToken ? swarm.primaryLink().toString() : swarm.primaryLink().redacted())));
                WButton copy = linkRow.add(theme.button("Copy")).widget();
                copy.action = () -> {
                    mc.keyboardHandler.setClipboard(swarm.primaryLink().toString());
                    ChatUtils.infoPrefix("Swarm", "Join link copied. Paste it into a worker's Swarm tab or .swarm connect.");
                };
                WButton show = linkRow.add(theme.button(showToken ? "Hide" : "Show")).widget();
                show.action = () -> {
                    showToken = !showToken;
                    reload();
                };
                WButton regen = linkRow.add(theme.button("New token")).widget();
                regen.action = () -> {
                    swarm.regenerateToken();
                    reload();
                };
            }
            WHorizontalList joinRow = connect.add(theme.horizontalList()).expandX().widget();
            joinBox = joinRow.add(theme.textBox("", "swarm://host:port#token")).minWidth(320).expandX().widget();
            WButton join = joinRow.add(theme.button("Join")).widget();
            join.action = () -> {
                try {
                    SwarmLink link = SwarmLink.parse(joinBox.get());
                    if (link.token().isEmpty()) link = new SwarmLink(link.host(), link.port(), swarm.getToken());
                    if (!swarm.isActive()) swarm.enable();
                    swarm.startWorker(link);
                    reload();
                } catch (Exception e) {
                    ChatUtils.errorPrefix("Swarm", "Bad link: %s", e.getMessage());
                }
            };
            WHorizontalList discRow = connect.add(theme.horizontalList()).expandX().widget();
            WButton discover = discRow.add(theme.button("Discover (LAN + Tailscale)")).expandX().widget();
            discover.action = () -> SwarmDiscovery.scan(swarm.port(), swarm.discoveryPort(), 3000, true, () -> mc.execute(this::refresh));

            // Everything below is rebuilt every second.
            dynamic = add(theme.verticalList()).expandX().widget();

            // Controls (host) ------------------------------------------------------------------------
            if (swarm.isHost()) buildControls(swarm);

            refresh();
        }

        private void buildControls(Swarm swarm) {
            WSection c = add(theme.section("Commands")).expandX().widget();
            targetLabel = c.add(theme.label("")).expandX().widget();

            WHorizontalList r1 = c.add(theme.horizontalList()).expandX().widget();
            button(r1, "Stop", "stop");
            button(r1, "Come", "come");
            button(r1, "Follow me", "follow");
            button(r1, "Protect me", "protect");
            button(r1, "Scatter", "scatter");
            button(r1, "Infinity Miner", "infinity-miner");

            WHorizontalList r2 = c.add(theme.horizontalList()).expandX().widget();
            r2.add(theme.label("Goto"));
            gotoBox = r2.add(theme.textBox("", "x z  or  x y z")).minWidth(140).expandX().widget();
            WButton go = r2.add(theme.button("Go")).widget();
            go.action = () -> run("goto " + gotoBox.get().trim());
            r2.add(theme.label("Mine"));
            mineBox = r2.add(theme.textBox("", "diamond_ore")).minWidth(140).expandX().widget();
            WButton mine = r2.add(theme.button("Mine")).widget();
            mine.action = () -> run("mine " + mineBox.get().trim());

            WHorizontalList r3 = c.add(theme.horizontalList()).expandX().widget();
            r3.add(theme.label("Formation"));
            formation = r3.add(theme.dropdown(SwarmFormation.values(), SwarmFormation.Line)).widget();
            r3.add(theme.label("spacing"));
            spacing = r3.add(theme.doubleEdit(3, 1, 32, 1, 10, 1, true)).minWidth(60).widget();
            WButton apply = r3.add(theme.button("Apply")).widget();
            apply.action = () -> run(String.format(Locale.ROOT, "formation %s %.1f", formation.get().name().toLowerCase(Locale.ROOT), spacing.get()));
            WButton off = r3.add(theme.button("Off")).widget();
            off.action = () -> run("formation off");

            WHorizontalList r4 = c.add(theme.horizontalList()).expandX().widget();
            r4.add(theme.label("Attack"));
            attackBox = r4.add(theme.textBox("", "player")).minWidth(120).expandX().widget();
            WButton atk = r4.add(theme.button("Focus")).widget();
            atk.action = () -> run("attack " + attackBox.get().trim());
            WButton atkOff = r4.add(theme.button("Clear")).widget();
            atkOff.action = () -> run("attack off");
            button(r4, "Unprotect", "protect off");

            WHorizontalList r5 = c.add(theme.horizontalList()).expandX().widget();
            r5.add(theme.label("Queue"));
            queueBox = r5.add(theme.textBox("", "goto 100 200  /  mine iron_ore")).minWidth(220).expandX().widget();
            WButton q = r5.add(theme.button("Add")).widget();
            q.action = () -> run("queue add " + queueBox.get().trim());
            button(r5, "Skip", "queue skip");
            button(r5, "Clear", "queue clear");

            WHorizontalList r6 = c.add(theme.horizontalList()).expandX().widget();
            r6.add(theme.label("Role"));
            roleBox = r6.add(theme.textBox("", "miner")).minWidth(90).widget();
            WButton setRole = r6.add(theme.button("Set")).widget();
            setRole.action = () -> runAssign("role", roleBox.get());
            r6.add(theme.label("Group"));
            groupBox = r6.add(theme.textBox("", "alpha")).minWidth(90).widget();
            WButton setGroup = r6.add(theme.button("Set")).widget();
            setGroup.action = () -> runAssign("group", groupBox.get());
            WButton kick = r6.add(theme.button("Kick")).widget();
            kick.action = () -> runAssign("kick", null);

            WHorizontalList r7 = c.add(theme.horizontalList()).expandX().widget();
            r7.add(theme.label("Command"));
            cmdBox = r7.add(theme.textBox("", "#mine diamond_ore  |  .toggle kill-aura  |  hello chat  |  swarm sub")).minWidth(320).expandX().widget();
            WButton send = r7.add(theme.button("Send")).widget();
            send.action = () -> {
                String t = cmdBox.get().trim();
                if (t.isEmpty()) return;
                if (t.startsWith("#")) run("baritone " + t.substring(1));
                else if (t.startsWith(".")) run("meteor " + t.substring(1));
                else if (t.startsWith("swarm ")) run(t.substring(6));
                else run("exec " + t);
            };
        }

        private void runAssign(String what, String value) {
            Swarm swarm = swarm();
            if (!swarm.isHost()) return;
            String sel = SELECTED.isEmpty() ? "all" : SwarmSelector.ofNames(SELECTED);
            try {
                if (value == null) Commands.dispatch("swarm kick " + sel);
                else Commands.dispatch("swarm " + what + " " + sel + " " + (value.isBlank() ? "-" : value.trim().replace(' ', '_')));
            } catch (Exception e) {
                ChatUtils.errorPrefix("Swarm", "%s", e.getMessage());
            }
        }

        private void button(WHorizontalList row, String label, String sub) {
            WButton b = row.add(theme.button(label)).expandX().widget();
            b.action = () -> run(sub);
        }

        @Override
        public void tick() {
            super.tick();
            if (++ticks % 20 == 0) refresh();
        }

        /** Rebuilds only the live parts so text boxes keep their contents and focus. */
        private void refresh() {
            Swarm swarm = swarm();
            statusLabel.set(statusText(swarm));
            statusLabel.color = swarm.isHost() || (swarm.isWorker() && swarm.worker.hasConnection()) ? OK
                : swarm.isWorker() ? WARN : theme.textSecondaryColor();
            if (targetLabel != null) {
                int n = swarm.isHost() ? (SELECTED.isEmpty() ? swarm.host.workerCount() : SELECTED.size()) : 0;
                targetLabel.set("Target: " + (SELECTED.isEmpty() ? "all bots" : String.join(", ", SELECTED)) + " (" + n + ")");
            }

            dynamic.clear();
            buildDiscovery(swarm);
            if (swarm.isHost()) buildBots(swarm);
            if (swarm.isWorker()) buildWorker(swarm);
            buildIntel();
        }

        private String statusText(Swarm swarm) {
            if (!swarm.isActive()) return "Swarm module is off. Press Host, or paste a join link and press Join.";
            if (swarm.isHost()) return String.format("Hosting on port %d (%s) - %d bot(s) connected",
                swarm.host.port(), swarm.host.isBoundToAll() ? "LAN + Tailscale" : "localhost only", swarm.host.workerCount());
            if (swarm.isWorker()) {
                SwarmWorker w = swarm.worker;
                String extra = w.state == SwarmWorker.State.Waiting
                    ? " - retrying in " + Math.max(0, (w.nextRetryAt - System.currentTimeMillis()) / 1000) + "s" : "";
                return "Worker: " + w.state + " " + w.link.address() + (w.hostName.isEmpty() ? "" : " (" + w.hostName + ")")
                    + (w.stateDetail.isEmpty() || w.state == SwarmWorker.State.Connected ? "" : " - " + w.stateDetail) + extra;
            }
            return swarm.lastError.isEmpty() ? "Idle." : swarm.lastError;
        }

        private void buildDiscovery(Swarm swarm) {
            boolean anyFound = !SwarmDiscovery.RESULTS.isEmpty();
            boolean anySaved = !swarm.savedHosts.get().isEmpty();
            if (!anyFound && !anySaved && !SwarmDiscovery.scanning) return;

            WSection s = dynamic.add(theme.section("Hosts")).expandX().widget();
            WTable t = s.add(theme.table()).expandX().widget();
            if (SwarmDiscovery.scanning) {
                t.add(theme.label("Scanning..."));
                t.row();
            }
            for (SwarmDiscovery.Found f : SwarmDiscovery.RESULTS.values()) {
                t.add(theme.label(f.name()));
                t.add(theme.label(f.host() + ":" + f.port())).widget().color = theme.textSecondaryColor();
                t.add(theme.label(f.source() + (f.auth() ? ", token" : "")));
                WButton j = t.add(theme.button("Join")).expandCellX().right().widget();
                j.action = () -> {
                    if (!swarm.isActive()) swarm.enable();
                    swarm.startWorker(new SwarmLink(f.host(), f.port(), swarm.getToken()));
                    reload();
                };
                t.row();
            }
            for (String saved : swarm.savedHosts.get()) {
                SwarmLink link;
                try {
                    link = SwarmLink.parse(saved);
                } catch (Exception e) {
                    continue;
                }
                t.add(theme.label("saved"));
                t.add(theme.label(link.address())).widget().color = theme.textSecondaryColor();
                t.add(theme.label(link.token().isEmpty() ? "" : "token saved"));
                WHorizontalList btns = t.add(theme.horizontalList()).expandCellX().right().widget();
                WButton j = btns.add(theme.button("Join")).widget();
                final SwarmLink fl = link;
                j.action = () -> {
                    if (!swarm.isActive()) swarm.enable();
                    swarm.startWorker(fl);
                    reload();
                };
                WMinus rm = btns.add(theme.minus()).widget();
                rm.action = () -> {
                    List<String> l = new ArrayList<>(swarm.savedHosts.get());
                    l.remove(saved);
                    swarm.savedHosts.set(l);
                    refresh();
                };
                t.row();
            }
        }

        private void buildBots(Swarm swarm) {
            List<SwarmPeer> peers = swarm.host.getPeers();
            SELECTED.removeIf(n -> swarm.host.byName(n) == null);

            WSection s = dynamic.add(theme.section("Bots (" + peers.size() + ")")).expandX().widget();
            if (peers.isEmpty()) {
                s.add(theme.label("No bots yet. On each bot: Swarm tab > Discover > Join, or paste the join link.")).widget().color = theme.textSecondaryColor();
                return;
            }

            WHorizontalList selRow = s.add(theme.horizontalList()).expandX().widget();
            WButton all = selRow.add(theme.button("Select all")).widget();
            all.action = () -> {
                SELECTED.clear();
                for (SwarmPeer p : peers) SELECTED.add(p.name);
                syncSelection(swarm);
                refresh();
            };
            WButton none = selRow.add(theme.button("Clear selection")).widget();
            none.action = () -> {
                SELECTED.clear();
                syncSelection(swarm);
                refresh();
            };

            WTable t = s.add(theme.table()).expandX().widget();
            for (String h : new String[]{"", "Bot", "Role", "Group", "HP", "Food", "Where", "Doing", "Ping"}) {
                t.add(theme.label(h)).widget().color = theme.textSecondaryColor();
            }
            t.row();

            for (SwarmPeer p : peers) {
                WCheckbox cb = t.add(theme.checkbox(SELECTED.contains(p.name))).widget();
                cb.action = () -> {
                    if (cb.checked) SELECTED.add(p.name);
                    else SELECTED.remove(p.name);
                    syncSelection(swarm);
                    refresh();
                };
                WButton name = t.add(theme.button(p.name)).widget();
                name.tooltip = "Details & inventory";
                name.action = () -> mc.gui.setScreen(new BotScreen(theme, p.name));
                t.add(theme.label(p.role.isEmpty() ? "-" : p.role));
                t.add(theme.label(p.group.isEmpty() ? "-" : p.group));

                double hp = p.num("health", -1);
                WLabel hpL = t.add(theme.label(hp < 0 ? "?" : String.format("%.0f", hp))).widget();
                hpL.color = hp < 0 ? theme.textSecondaryColor() : hp <= 6 ? BAD : hp <= 12 ? WARN : OK;
                double food = p.num("food", -1);
                WLabel foodL = t.add(theme.label(food < 0 ? "?" : String.format("%.0f", food))).widget();
                foodL.color = food >= 0 && food <= 6 ? WARN : theme.textColor();

                double[] pos = p.pos();
                t.add(theme.label(pos == null ? "?" : String.format("%s %.0f %.0f %.0f", dimShort(p.str("dim", "")), pos[0], pos[1], pos[2])));
                t.add(theme.label(doing(p)));
                WLabel ping = t.add(theme.label(p.pingMs < 0 ? "-" : p.pingMs + "ms")).widget();
                ping.color = stale(p) ? BAD : theme.textSecondaryColor();
                t.row();
            }
        }

        private static boolean stale(SwarmPeer p) {
            return p.lastStatusAt > 0 && System.currentTimeMillis() - p.lastStatusAt > 5000;
        }

        private static String doing(SwarmPeer p) {
            if (p.status == null) return "connecting";
            StringBuilder sb = new StringBuilder();
            String combat = p.str("combat", "");
            if (p.status.has("target")) sb.append("fighting ").append(p.str("target", ""));
            else if (!p.str("protect", "").isEmpty()) sb.append("guarding ").append(p.str("protect", ""));
            else if (p.status.has("formation") && p.status.get("formation").getAsBoolean()) sb.append("formation");
            else if (!p.str("process", "").isEmpty() && p.busy()) sb.append(p.str("process", ""));
            else if (p.busy()) sb.append("pathing");
            else sb.append("idle");
            if (!combat.isEmpty() && !p.status.has("target")) sb.append(" [").append(combat.toLowerCase(Locale.ROOT)).append(']');
            int q = p.status.has("queue") ? p.status.getAsJsonArray("queue").size() : 0;
            if (q > 0) sb.append(" +").append(q).append(" queued");
            // Keep the table narrow so the window fits small screens; full details are in the bot screen.
            return sb.length() > 28 ? sb.substring(0, 25) + "..." : sb.toString();
        }

        private static void syncSelection(Swarm swarm) {
            if (swarm.isHost()) swarm.host.selection = SELECTED.isEmpty() ? "all" : SwarmSelector.ofNames(SELECTED);
        }

        private void buildWorker(Swarm swarm) {
            SwarmWorker w = swarm.worker;
            WSection s = dynamic.add(theme.section("This bot")).expandX().widget();
            WTable t = s.add(theme.table()).expandX().widget();
            row(t, "Host", w.hostName.isEmpty() ? w.link.address() : w.hostName + " @ " + w.link.address());
            row(t, "Role / group", (w.role.isEmpty() ? "-" : w.role) + " / " + (w.group.isEmpty() ? "-" : w.group));
            row(t, "Current task", w.currentTask.isEmpty() ? "-" : w.currentTask);
            row(t, "Queue", w.queueSnapshot().isEmpty() ? "empty" : String.join(" ; ", w.queueSnapshot()));
            row(t, "Formation", w.slot == null ? "off" : String.format("slot %.1f, %.1f", w.slot[0], w.slot[1]));
            row(t, "Guarding / focus", (SwarmShared.protectTarget == null ? "-" : SwarmShared.protectTarget) + " / " + (SwarmShared.focusTarget == null ? "-" : SwarmShared.focusTarget));
            WHorizontalList b = s.add(theme.horizontalList()).expandX().widget();
            WButton rc = b.add(theme.button("Reconnect")).expandX().widget();
            rc.action = () -> {
                swarm.startWorker(w.link);
                reload();
            };
            WButton st = b.add(theme.button("Stop tasks")).expandX().widget();
            st.action = () -> run("stop");
        }

        private void row(WTable t, String k, String v) {
            t.add(theme.label(k)).widget().color = theme.textSecondaryColor();
            t.add(theme.label(v)).expandCellX();
            t.row();
        }

        private void buildIntel() {
            SwarmShared.pruneContacts(30_000);
            if (SwarmShared.CONTACTS.isEmpty()) return;
            WSection s = dynamic.add(theme.section("Intel - players seen by the swarm")).expandX().widget();
            WTable t = s.add(theme.table()).expandX().widget();
            List<SwarmShared.Contact> list = new ArrayList<>(SwarmShared.CONTACTS.values());
            list.sort(Comparator.comparingLong(c -> -c.seenAt()));
            for (SwarmShared.Contact c : list) {
                t.add(theme.label(c.name()));
                t.add(theme.label(String.format("%.0f %.0f %.0f %s", c.x(), c.y(), c.z(), c.dimension() == null ? "" : dimShort(c.dimension()))));
                t.add(theme.label(c.health() >= 0 ? String.format("%.0f hp", c.health()) : ""));
                t.add(theme.label("by " + c.seenBy() + ", " + (System.currentTimeMillis() - c.seenAt()) / 1000 + "s")).widget().color = theme.textSecondaryColor();
                if (swarm().isHost()) {
                    WButton atk = t.add(theme.button("Attack")).widget();
                    atk.action = () -> run("attack " + c.name());
                    WButton go = t.add(theme.button("Go")).widget();
                    go.action = () -> run(String.format(Locale.ROOT, "goto %d %d %d", (int) c.x(), (int) c.y(), (int) c.z()));
                }
                t.row();
            }
        }
    }

    static String dimShort(String dim) {
        return switch (dim) {
            case "minecraft:overworld" -> "OW";
            case "minecraft:the_nether" -> "Nether";
            case "minecraft:the_end" -> "End";
            default -> dim.replace("minecraft:", "");
        };
    }

    /** Per-bot detail: full status, equipment and inventory grid, plus quick actions for just this bot. */
    private static class BotScreen extends WindowScreen {
        private final String bot;
        private int ticks;

        BotScreen(GuiTheme theme, String bot) {
            super(theme, "Swarm: " + bot);
            this.bot = bot;
        }

        @Override
        public void initWidgets() {
            Swarm swarm = swarm();
            SwarmPeer p = swarm.isHost() ? swarm.host.byName(bot) : null;
            if (p == null) {
                add(theme.label(bot + " is not connected."));
                return;
            }
            JsonObject s = p.status;

            WTable info = add(theme.table()).expandX().widget();
            kv(info, "Address", p.channel.remoteAddress() + "  (" + (p.pingMs < 0 ? "-" : p.pingMs + "ms") + ")");
            kv(info, "Server", p.str("server", "?") + "  " + p.str("dim", ""));
            double[] pos = p.pos();
            kv(info, "Position", pos == null ? "?" : String.format("%.1f %.1f %.1f", pos[0], pos[1], pos[2]));
            kv(info, "Health", String.format("%.1f/%.0f (+%.0f)  food %.0f  sat %.1f  xp %.0f",
                p.num("health", 0), p.num("maxHealth", 20), p.num("absorption", 0), p.num("food", 0), p.num("sat", 0), p.num("xp", 0)));
            kv(info, "Doing", p.str("process", "") + " " + p.str("goal", ""));
            kv(info, "Task", p.str("task", "-"));
            kv(info, "Last ack", p.lastAck.isEmpty() ? "-" : p.lastAck);
            kv(info, "FPS", String.format("%.0f", p.num("fps", 0)));
            if (s != null && s.has("modules")) {
                List<String> mods = new ArrayList<>();
                for (JsonElement e : s.getAsJsonArray("modules")) mods.add(e.getAsString());
                kv(info, "Modules", mods.size() > 12 ? String.join(", ", mods.subList(0, 12)) + " +" + (mods.size() - 12) : String.join(", ", mods));
            }

            if (s != null) {
                add(theme.horizontalSeparator("Equipment")).expandX();
                WHorizontalList eq = add(theme.horizontalList()).widget();
                for (JsonElement e : s.getAsJsonArray("armor")) eq.add(theme.item(stack(e)));
                eq.add(theme.item(stack(s.get("held"))));
                eq.add(theme.item(stack(s.get("offhand"))));
                eq.add(theme.label(String.format("  totems %.0f, free slots %.0f", p.num("totems", 0), p.num("freeSlots", 0))));

                add(theme.horizontalSeparator("Inventory")).expandX();
                WTable grid = add(theme.table()).widget();
                JsonArray inv = s.getAsJsonArray("inv");
                // Rows 1-3 = main inventory (slots 9-35), last row = hotbar (0-8), like the vanilla screen.
                int[] order = new int[36];
                for (int i = 0; i < 27; i++) order[i] = i + 9;
                for (int i = 0; i < 9; i++) order[27 + i] = i;
                for (int i = 0; i < 36; i++) {
                    JsonElement e = order[i] < inv.size() ? inv.get(order[i]) : null;
                    grid.add(theme.item(invStack(e)));
                    if (i % 9 == 8) grid.row();
                }
            }

            add(theme.horizontalSeparator("This bot only")).expandX();
            WHorizontalList b = add(theme.horizontalList()).expandX().widget();
            for (String[] a : new String[][]{{"Stop", "stop"}, {"Come", "come"}, {"Follow me", "follow"}, {"Protect me", "protect"}}) {
                WButton btn = b.add(theme.button(a[0])).expandX().widget();
                btn.action = () -> {
                    try {
                        Commands.dispatch("swarm to " + bot + " " + a[1]);
                    } catch (Exception ex) {
                        ChatUtils.errorPrefix("Swarm", "%s", ex.getMessage());
                    }
                };
            }
            WButton kick = b.add(theme.button("Kick")).expandX().widget();
            kick.action = () -> {
                try {
                    Commands.dispatch("swarm kick " + bot);
                } catch (Exception ex) {
                    ChatUtils.errorPrefix("Swarm", "%s", ex.getMessage());
                }
                onClose();
            };
        }

        private void kv(WTable t, String k, String v) {
            t.add(theme.label(k)).widget().color = theme.textSecondaryColor();
            t.add(theme.label(v)).expandCellX();
            t.row();
        }

        @Override
        public void tick() {
            super.tick();
            if (++ticks % 20 == 0) reload();
        }

        private static ItemStack stack(JsonElement e) {
            if (e == null || e.isJsonNull()) return ItemStack.EMPTY;
            JsonObject o = e.getAsJsonObject();
            return make(o.get("id").getAsString(), o.has("n") ? o.get("n").getAsInt() : 1);
        }

        private static ItemStack invStack(JsonElement e) {
            if (e == null || e.isJsonNull()) return ItemStack.EMPTY;
            JsonArray a = e.getAsJsonArray();
            return make(a.get(0).getAsString(), a.get(1).getAsInt());
        }

        private static ItemStack make(String id, int count) {
            Identifier ident = Identifier.tryParse(id);
            if (ident == null) return ItemStack.EMPTY;
            var item = BuiltInRegistries.ITEM.getValue(ident);
            if (item == null || item == Items.AIR) return ItemStack.EMPTY;
            return new ItemStack(item, count);
        }
    }
}
