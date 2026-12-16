/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.commands.commands;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import meteordevelopment.meteorclient.commands.Command;
import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.commands.arguments.ModuleArgumentType;
import meteordevelopment.meteorclient.commands.arguments.PlayerArgumentType;
import meteordevelopment.meteorclient.commands.arguments.SwarmSelectorArgumentType;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.*;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmFormation;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmLink;
import meteordevelopment.meteorclient.systems.modules.world.InfinityMiner;
import meteordevelopment.meteorclient.utils.misc.text.MeteorClickEvent;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * {@code .swarm} - host-side these forward to the selected workers, worker-side they execute.
 *
 * <p>Legacy (unchanged syntax): connections, disconnect, exec, follow, goto, infinity-miner, intel, join, mine,
 * scatter, stop, toggle. New: host, connect, link, token, discover, reconnect, list/status, inv, select, to, role,
 * group, kick, come, formation, slot, queue, protect, attack, meteor, baritone.
 */
public class SwarmCommand extends Command {
    private static final SimpleCommandExceptionType SWARM_NOT_ACTIVE = new SimpleCommandExceptionType(Component.literal("The swarm module must be active to use this command."));
    private static final SimpleCommandExceptionType NOT_HOST = new SimpleCommandExceptionType(Component.literal("This command must be used by the swarm host."));
    private static final SimpleCommandExceptionType REMOTE_EXEC_OFF = new SimpleCommandExceptionType(Component.literal("allow-remote-exec is off on this worker."));

    private @Nullable SwarmLink pendingConnection;

    public SwarmCommand() {
        super("swarm", "Control swarm workers: connect, select, move, mine, fight, formations and task queues.");
    }

    @FunctionalInterface
    private interface WorkerAction {
        void run(CommandContext<ClientSuggestionProvider> ctx) throws CommandSyntaxException;
    }

    private static Swarm swarm() throws CommandSyntaxException {
        Swarm swarm = Modules.get().get(Swarm.class);
        if (!swarm.isActive()) throw SWARM_NOT_ACTIVE.create();
        return swarm;
    }

    /**
     * True while the host re-runs a forwarded command on itself (include-self). In that mode the host behaves
     * like a worker: it executes the action instead of forwarding, so nothing is sent twice or loops.
     */
    private static boolean selfExecuting;

    /** Host: forward the typed line to the selection (+ run it on the host if selected). Worker: run locally. */
    private com.mojang.brigadier.Command<ClientSuggestionProvider> fwd(WorkerAction action) {
        return fwd(action, false);
    }

    /** {@code selfOk}: the host may run this action on itself when include-self is on and the selection includes it. */
    private com.mojang.brigadier.Command<ClientSuggestionProvider> fwd(WorkerAction action, boolean selfOk) {
        return ctx -> {
            Swarm swarm = swarm();
            if (selfExecuting) {
                action.run(ctx);
            } else if (swarm.isHost()) {
                forward(swarm, ctx.getInput(), selfOk);
            } else if (swarm.isWorker()) action.run(ctx);
            else throw SWARM_NOT_ACTIVE.create();
            return SINGLE_SUCCESS;
        };
    }

    private void forward(Swarm swarm, String line) {
        forward(swarm, line, false);
    }

    private void forward(Swarm swarm, String line, boolean selfOk) {
        int n = swarm.host.sendToSelected(line);
        boolean self = selfOk && !selfExecuting && swarm.includeSelf() && swarm.host.selectionIncludesSelf();
        if (self) runOnSelf(line);
        if (n == 0 && !self) warning("No connected bots match selection '%s'.", swarm.host.effectiveSelection());
    }

    /** Runs a forwarded {@code swarm ...} line locally on the host, once, in worker mode. */
    private void runOnSelf(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith(".")) trimmed = trimmed.substring(1);
        selfExecuting = true;
        try {
            Commands.dispatch(trimmed);
            if (Modules.get().get(Swarm.class).logCommands()) info("Host (self): (highlight)%s", trimmed);
        } catch (CommandSyntaxException e) {
            warning("Host (self): %s", e.getMessage());
        } catch (Exception e) {
            warning("Host (self) failed: %s", e.toString());
        } finally {
            selfExecuting = false;
        }
    }

    private static Swarm host() throws CommandSyntaxException {
        Swarm swarm = swarm();
        if (!swarm.isHost()) throw NOT_HOST.create();
        return swarm;
    }

    @Override
    public void build(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        buildConnection(builder);
        buildTargeting(builder);
        buildActions(builder);
        buildActions2(builder);
        buildInfo(builder);
    }

    // Connecting ---------------------------------------------------------------------------------

    private void buildConnection(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        builder.then(literal("gui").executes(_ -> {
            // Open after the chat screen has closed, otherwise closing chat would replace our screen.
            meteordevelopment.meteorclient.utils.network.MeteorExecutor.execute(() -> mc.execute(() -> {
                meteordevelopment.meteorclient.gui.tabs.Tab tab = meteordevelopment.meteorclient.gui.tabs.Tabs.get(meteordevelopment.meteorclient.gui.tabs.builtin.SwarmTab.class);
                if (tab != null) tab.openScreen(meteordevelopment.meteorclient.gui.GuiThemes.get());
            }));
            return SINGLE_SUCCESS;
        }));

        builder.then(literal("disconnect").executes(_ -> {
            swarm().close();
            info("Swarm stopped.");
            return SINGLE_SUCCESS;
        }));

        builder.then(literal("host")
            .executes(_ -> startHost(Modules.get().get(Swarm.class).port()))
            .then(argument("port", IntegerArgumentType.integer(1, 65535)).executes(ctx -> startHost(IntegerArgumentType.getInteger(ctx, "port")))));

        builder.then(literal("join")
            .then(argument("ip", StringArgumentType.string())
                .then(argument("port", IntegerArgumentType.integer(0, 65535))
                    .executes(ctx -> askJoin(new SwarmLink(StringArgumentType.getString(ctx, "ip"), IntegerArgumentType.getInteger(ctx, "port"), Modules.get().get(Swarm.class).getToken())))
                    .then(argument("token", StringArgumentType.string())
                        .executes(ctx -> askJoin(new SwarmLink(StringArgumentType.getString(ctx, "ip"), IntegerArgumentType.getInteger(ctx, "port"), StringArgumentType.getString(ctx, "token")))))))
            .then(literal("confirm").executes(_ -> {
                if (pendingConnection == null) {
                    error("No pending swarm connections.");
                    return SINGLE_SUCCESS;
                }
                join(pendingConnection);
                pendingConnection = null;
                return SINGLE_SUCCESS;
            }))
        );

        builder.then(literal("connect").then(argument("link", StringArgumentType.greedyString()).executes(ctx -> {
            SwarmLink link;
            try {
                link = SwarmLink.parse(StringArgumentType.getString(ctx, "link"));
            } catch (Exception e) {
                error("Bad link: %s (expected swarm://host:port#token)", e.getMessage());
                return SINGLE_SUCCESS;
            }
            if (link.token().isEmpty()) link = new SwarmLink(link.host(), link.port(), Modules.get().get(Swarm.class).getToken());
            if (Modules.get().get(Swarm.class).isSavedHost(link)) join(link);
            else askJoin(link);
            return SINGLE_SUCCESS;
        })));

        builder.then(literal("reconnect").executes(_ -> {
            Swarm swarm = Modules.get().get(Swarm.class);
            if (!swarm.isActive()) swarm.enable();
            swarm.start();
            return SINGLE_SUCCESS;
        }));

        builder.then(literal("link").executes(_ -> {
            Swarm swarm = host();
            List<SwarmLink> links = swarm.allLinks();
            info("Join links (click to copy; first one was copied to your clipboard):");
            for (SwarmLink l : links) {
                info(Component.literal("  " + l.redacted()).setStyle(Style.EMPTY.applyFormats(ChatFormatting.AQUA, ChatFormatting.UNDERLINE)
                    .withClickEvent(new net.minecraft.network.chat.ClickEvent.CopyToClipboard(l.toString()))));
            }
            mc.keyboardHandler.setClipboard(links.getFirst().toString());
            info("On the worker: (highlight).swarm connect <link>(default), or paste it in Swarm Control.");
            return SINGLE_SUCCESS;
        }));

        builder.then(literal("token")
            .executes(_ -> {
                Swarm swarm = Modules.get().get(Swarm.class);
                info("Token: (highlight)%s", swarm.getToken().isEmpty() ? "(none)" : swarm.getToken());
                return SINGLE_SUCCESS;
            })
            .then(literal("regen").executes(_ -> {
                String t = Modules.get().get(Swarm.class).regenerateToken();
                info("New token: (highlight)%s(default). Workers must re-pair.", t);
                return SINGLE_SUCCESS;
            })));

        builder.then(literal("discover").executes(_ -> {
            Swarm swarm = Modules.get().get(Swarm.class);
            info("Scanning LAN, localhost and Tailscale for swarm hosts...");
            SwarmDiscovery.scan(swarm.port(), swarm.discoveryPort(), 3000, true, () -> mc.execute(this::printDiscovery));
            return SINGLE_SUCCESS;
        }));
    }

    private int startHost(int port) {
        Swarm swarm = Modules.get().get(Swarm.class);
        if (!swarm.isActive()) swarm.enable();
        swarm.startHost(port);
        return SINGLE_SUCCESS;
    }

    private int askJoin(SwarmLink link) {
        pendingConnection = link;
        info("Are you sure you want to connect to '%s'? The host will be able to control this client.", link.redacted());
        info(Component.literal("Click here to confirm").setStyle(Style.EMPTY
            .applyFormats(ChatFormatting.UNDERLINE, ChatFormatting.GREEN)
            .withClickEvent(new MeteorClickEvent(".swarm join confirm"))
        ));
        return SINGLE_SUCCESS;
    }

    private void join(SwarmLink link) {
        Swarm swarm = Modules.get().get(Swarm.class);
        if (!swarm.isActive()) swarm.enable();
        swarm.startWorker(link);
        info("Connecting to (highlight)%s(default)...", link.address());
    }

    private void printDiscovery() {
        if (SwarmDiscovery.RESULTS.isEmpty()) {
            warning("No hosts found.%s", SwarmDiscovery.lastError.isEmpty() ? "" : " (" + SwarmDiscovery.lastError + ")");
            return;
        }
        for (SwarmDiscovery.Found f : SwarmDiscovery.RESULTS.values()) {
            info(Component.literal(String.format("  %s @ %s:%d [%s]%s ", f.name(), f.host(), f.port(), f.source(), f.auth() ? " token" : ""))
                .append(Component.literal("[join]").setStyle(Style.EMPTY.applyFormats(ChatFormatting.GREEN, ChatFormatting.UNDERLINE)
                    .withClickEvent(new MeteorClickEvent(".swarm connect " + new SwarmLink(f.host(), f.port(), "").toString())))));
        }
    }

    // Targeting ----------------------------------------------------------------------------------

    private void buildTargeting(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        builder.then(literal("select")
            .executes(_ -> {
                Swarm swarm = host();
                info("Selection: (highlight)%s(default) -> %d bot(s).", swarm.host.selection, swarm.host.selected().size());
                return SINGLE_SUCCESS;
            })
            .then(argument("selector", SwarmSelectorArgumentType.create()).executes(ctx -> {
                Swarm swarm = host();
                swarm.host.selection = SwarmSelectorArgumentType.get(ctx, "selector");
                List<SwarmPeer> sel = swarm.host.selected();
                info("Selected %d bot(s): %s", sel.size(), String.join(", ", sel.stream().map(p -> p.name).toList()));
                return SINGLE_SUCCESS;
            })));

        builder.then(literal("to").then(argument("selector", SwarmSelectorArgumentType.create())
            .then(argument("command", StringArgumentType.greedyString()).executes(ctx -> {
                Swarm swarm = host();
                String sel = SwarmSelectorArgumentType.get(ctx, "selector");
                String cmd = StringArgumentType.getString(ctx, "command");
                if (cmd.startsWith("to ")) {
                    error("Nested 'to' is not supported.");
                    return SINGLE_SUCCESS;
                }
                CommandSyntaxException[] err = new CommandSyntaxException[1];
                swarm.host.withSelection(sel, () -> {
                    try {
                        Commands.dispatch("swarm " + cmd);
                    } catch (CommandSyntaxException e) {
                        err[0] = e;
                    }
                });
                if (err[0] != null) throw err[0];
                return SINGLE_SUCCESS;
            }))));

        builder.then(literal("role").then(argument("selector", SwarmSelectorArgumentType.create())
            .then(argument("role", StringArgumentType.word()).executes(ctx -> assign(ctx, true)))));
        builder.then(literal("group").then(argument("selector", SwarmSelectorArgumentType.create())
            .then(argument("group", StringArgumentType.word()).executes(ctx -> assign(ctx, false)))));

        builder.then(literal("kick").then(argument("selector", SwarmSelectorArgumentType.create()).executes(ctx -> {
            Swarm swarm = host();
            List<SwarmPeer> peers = swarm.host.matching(SwarmSelectorArgumentType.get(ctx, "selector"));
            for (SwarmPeer p : peers) swarm.host.kick(p);
            info("Kicked %d bot(s).", peers.size());
            return SINGLE_SUCCESS;
        })));
    }

    private int assign(CommandContext<ClientSuggestionProvider> ctx, boolean role) throws CommandSyntaxException {
        Swarm swarm = host();
        String value = StringArgumentType.getString(ctx, role ? "role" : "group");
        if (value.equals("-") || value.equalsIgnoreCase("none")) value = "";
        List<SwarmPeer> peers = swarm.host.matching(SwarmSelectorArgumentType.get(ctx, "selector"));
        for (SwarmPeer p : peers) {
            if (role) p.role = value;
            else p.group = value;
            swarm.setAssignment(p.name, p.role, p.group);
            swarm.host.assign(p);
        }
        // The host can carry a role/group too, so selectors like role:miner can include it (include-self).
        String me = mc.player.getName().getString();
        boolean self = SwarmSelectorArgumentType.get(ctx, "selector") != null
            && meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmSelector.matches(SwarmSelectorArgumentType.get(ctx, "selector"), hostTarget(swarm, me));
        if (self) {
            String[] rg = swarm.getAssignment(me);
            swarm.setAssignment(me, role ? value : rg[0], role ? rg[1] : value);
        }
        info("Set %s of %d bot(s)%s to '%s'.", role ? "role" : "group", peers.size(), self ? " + host" : "", value);
        return SINGLE_SUCCESS;
    }

    private static meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmSelector.Target hostTarget(Swarm swarm, String me) {
        String[] rg = swarm.getAssignment(me);
        return new meteordevelopment.meteorclient.systems.modules.misc.swarm.net.SwarmSelector.Target() {
            @Override public String name() { return me; }
            @Override public String role() { return rg[0]; }
            @Override public String group() { return rg[1]; }
            @Override public boolean busy() { return false; }
        };
    }

    // Actions (host forwards, worker executes) ---------------------------------------------------------

    private void buildActions(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        builder.then(literal("follow").executes(ctx -> {
                Swarm swarm = swarm();
                if (swarm.isHost()) forward(swarm, ctx.getInput() + " " + mc.player.getName().getString());
                else if (swarm.isWorker()) error("The follow host command must be used by the host.");
                return SINGLE_SUCCESS;
            }).then(argument("player", PlayerArgumentType.create()).executes(fwd(ctx -> {
                Player playerEntity = PlayerArgumentType.get(ctx);
                if (playerEntity != null) followPlayer(playerEntity.getName().getString());
            })))
        );

        builder.then(literal("goto")
            .then(argument("x", IntegerArgumentType.integer())
                .then(argument("z", IntegerArgumentType.integer()).executes(fwd(ctx -> {
                    clearMotion();
                    PathManagers.get().moveTo(new BlockPos(IntegerArgumentType.getInteger(ctx, "x"), 0, IntegerArgumentType.getInteger(ctx, "z")), true);
                })))
                .then(argument("y", IntegerArgumentType.integer())
                    .then(argument("z", IntegerArgumentType.integer()).executes(fwd(ctx -> {
                        clearMotion();
                        PathManagers.get().moveTo(new BlockPos(IntegerArgumentType.getInteger(ctx, "x"), IntegerArgumentType.getInteger(ctx, "y"), IntegerArgumentType.getInteger(ctx, "z")), false);
                    })))))
        );

        builder.then(literal("come").executes(_ -> {
            Swarm swarm = host();
            BlockPos p = mc.player.blockPosition();
            forward(swarm, String.format("swarm goto %d %d %d", p.getX(), p.getY(), p.getZ()));
            return SINGLE_SUCCESS;
        }));

        builder.then(literal("infinity-miner").executes(fwd(_ -> runInfinityMiner()))
            .then(argument("target", BlockStateArgument.block(REGISTRY_ACCESS)).executes(fwd(ctx -> {
                    Modules.get().get(InfinityMiner.class).targetBlocks.set(List.of(ctx.getArgument("target", BlockInput.class).getState().getBlock()));
                    runInfinityMiner();
                }))
                .then(argument("repair", BlockStateArgument.block(REGISTRY_ACCESS)).executes(fwd(ctx -> {
                    Modules.get().get(InfinityMiner.class).targetBlocks.set(List.of(ctx.getArgument("target", BlockInput.class).getState().getBlock()));
                    Modules.get().get(InfinityMiner.class).repairBlocks.set(List.of(ctx.getArgument("repair", BlockInput.class).getState().getBlock()));
                    runInfinityMiner();
                }))))
            .then(literal("logout").then(argument("logout", BoolArgumentType.bool()).executes(fwd(ctx ->
                Modules.get().get(InfinityMiner.class).logOut.set(BoolArgumentType.getBool(ctx, "logout"))))))
            .then(literal("walkhome").then(argument("walkhome", BoolArgumentType.bool()).executes(fwd(ctx ->
                Modules.get().get(InfinityMiner.class).walkHome.set(BoolArgumentType.getBool(ctx, "walkhome")))))));

        builder.then(literal("mine")
            .then(argument("block", BlockStateArgument.block(REGISTRY_ACCESS)).executes(fwd(ctx -> {
                clearMotion();
                Modules.get().get(Swarm.class).worker.target = ctx.getArgument("block", BlockInput.class).getState().getBlock();
            }))));

        builder.then(literal("toggle")
            .then(argument("module", ModuleArgumentType.create())
                .executes(fwd(ctx -> ModuleArgumentType.get(ctx).toggle()))
                .then(literal("on").executes(fwd(ctx -> {
                    Module m = ModuleArgumentType.get(ctx);
                    m.enable();
                })))
                .then(literal("off").executes(fwd(ctx -> {
                    Module m = ModuleArgumentType.get(ctx);
                    m.disable();
                })))));

        builder.then(literal("scatter").executes(fwd(_ -> scatter(100)))
            .then(argument("radius", IntegerArgumentType.integer()).executes(fwd(ctx -> scatter(IntegerArgumentType.getInteger(ctx, "radius"))))));

        builder.then(literal("stop").executes(ctx -> {
            Swarm swarm = swarm();
            if (swarm.isHost()) {
                if (swarm.host.selected().size() == swarm.host.workerCount()) swarm.host.formation = null;
                forward(swarm, ctx.getInput());
                return SINGLE_SUCCESS;
            }
            return fwd(stopAction()).run(ctx);
        }));
    }

    private WorkerAction stopAction() {
        return (_ -> {
            clearMotion();
            SwarmShared.protectTarget = null;
            SwarmShared.focusTarget = null;
            Swarm swarm = Modules.get().get(Swarm.class);
            swarm.worker.queue.clear();
            swarm.worker.currentTask = "";
            InfinityMiner im = Modules.get().get(InfinityMiner.class);
            if (im.isActive()) im.disable();
        });
    }

    private void buildActions2(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {

        builder.then(literal("exec").then(argument("command", StringArgumentType.greedyString()).executes(fwd(ctx -> {
            requireRemoteExec();
            ChatUtils.sendPlayerMsg(StringArgumentType.getString(ctx, "command"));
        }, true))));

        builder.then(literal("meteor").then(argument("command", StringArgumentType.greedyString()).executes(fwd(ctx -> {
            requireRemoteExec();
            String cmd = StringArgumentType.getString(ctx, "command");
            if (cmd.startsWith(".")) cmd = cmd.substring(1);
            Commands.dispatch(cmd);
        }, true))));

        builder.then(literal("baritone").then(argument("command", StringArgumentType.greedyString()).executes(fwd(ctx -> {
            requireRemoteExec();
            String cmd = StringArgumentType.getString(ctx, "command");
            if (cmd.startsWith("#")) cmd = cmd.substring(1);
            if (!SwarmActions.baritone(cmd)) throw new SimpleCommandExceptionType(Component.literal("Baritone rejected: " + cmd)).create();
        }, true))));

        builder.then(literal("protect")
            .executes(ctx -> {
                Swarm swarm = swarm();
                if (swarm.isHost()) forward(swarm, ctx.getInput() + " " + mc.player.getName().getString());
                else error("Use .swarm protect <player> on a worker.");
                return SINGLE_SUCCESS;
            })
            .then(literal("off").executes(fwd(_ -> {
                SwarmShared.protectTarget = null;
                PathManagers.get().stop();
            })))
            .then(argument("player", StringArgumentType.word()).executes(fwd(ctx -> {
                String name = StringArgumentType.getString(ctx, "player");
                clearMotion();
                SwarmShared.protectTarget = name;
                SwarmActions.enableCombat();
                followPlayer(name);
            }))));

        builder.then(literal("attack")
            .then(literal("off").executes(fwd(_ -> SwarmShared.focusTarget = null)))
            .then(argument("player", StringArgumentType.word()).executes(fwd(ctx -> {
                String name = StringArgumentType.getString(ctx, "player");
                if (SwarmShared.isAlly(name)) throw new SimpleCommandExceptionType(Component.literal(name + " is a swarm member.")).create();
                SwarmShared.focusTarget = name;
                SwarmActions.enableCombat();
            }))));

        builder.then(literal("formation")
            .then(literal("off").executes(ctx -> {
                Swarm swarm = host();
                swarm.host.formation = null;
                forward(swarm, "swarm slot off");
                return SINGLE_SUCCESS;
            }))
            .then(argument("type", StringArgumentType.word()).suggests((c, b) -> {
                    for (SwarmFormation f : SwarmFormation.values()) b.suggest(f.name().toLowerCase(Locale.ROOT));
                    return b.buildFuture();
                })
                .executes(ctx -> formation(ctx, 3, true))
                .then(argument("spacing", DoubleArgumentType.doubleArg(1, 32))
                    .executes(ctx -> formation(ctx, DoubleArgumentType.getDouble(ctx, "spacing"), true))
                    .then(literal("fixed").executes(ctx -> formation(ctx, DoubleArgumentType.getDouble(ctx, "spacing"), false))))));

        // Internal: host -> worker formation slot.
        builder.then(literal("slot")
            .then(literal("off").executes(fwd(_ -> Modules.get().get(Swarm.class).worker.clearFormation())))
            .then(argument("right", DoubleArgumentType.doubleArg()).then(argument("forward", DoubleArgumentType.doubleArg())
                .then(argument("rotate", BoolArgumentType.bool()).executes(fwd(ctx -> {
                    SwarmWorker w = Modules.get().get(Swarm.class).worker;
                    PathManagers.get().stop();
                    w.slotRotate = BoolArgumentType.getBool(ctx, "rotate");
                    w.slot = new double[]{DoubleArgumentType.getDouble(ctx, "right"), DoubleArgumentType.getDouble(ctx, "forward")};
                }))))));

        builder.then(literal("queue")
            .then(literal("add").then(argument("command", StringArgumentType.greedyString()).executes(fwd(ctx -> {
                String cmd = StringArgumentType.getString(ctx, "command").trim();
                if (cmd.startsWith(".")) cmd = cmd.substring(1);
                if (!cmd.startsWith("swarm ")) cmd = "swarm " + cmd;
                SwarmWorker w = Modules.get().get(Swarm.class).worker;
                w.queue.addLast(cmd);
                w.report("queued '" + cmd.substring(6) + "' (" + w.queue.size() + " in queue)");
            }))))
            .then(literal("clear").executes(fwd(_ -> Modules.get().get(Swarm.class).worker.queue.clear())))
            .then(literal("skip").executes(fwd(_ -> {
                PathManagers.get().stop();
                Modules.get().get(Swarm.class).worker.clearFormation();
            })))
            .then(literal("list").executes(ctx -> {
                Swarm swarm = swarm();
                if (swarm.isHost()) {
                    for (SwarmPeer p : swarm.host.selected()) {
                        JsonArray q = p.status != null && p.status.has("queue") ? p.status.getAsJsonArray("queue") : new JsonArray();
                        info("(highlight)%s(default): %s", p.name, q.isEmpty() ? "empty" : q.toString());
                    }
                } else if (swarm.isWorker()) {
                    info("Queue: %s", swarm.worker.queueSnapshot());
                }
                return SINGLE_SUCCESS;
            })));
    }

    private void requireRemoteExec() throws CommandSyntaxException {
        if (selfExecuting) return; // the host running a command on itself is not remote exec
        if (!Modules.get().get(Swarm.class).allowRemoteExec()) throw REMOTE_EXEC_OFF.create();
    }

    private int formation(CommandContext<ClientSuggestionProvider> ctx, double spacing, boolean rotate) throws CommandSyntaxException {
        Swarm swarm = host();
        SwarmFormation f = SwarmFormation.byName(StringArgumentType.getString(ctx, "type"));
        if (f == null) {
            error("Unknown formation. Options: line, column, wedge, circle, grid.");
            return SINGLE_SUCCESS;
        }
        List<SwarmPeer> peers = swarm.host.selected();
        if (peers.isEmpty()) {
            warning("No connected bots match selection '%s'.", swarm.host.effectiveSelection());
            return SINGLE_SUCCESS;
        }
        swarm.host.formation = f;
        swarm.host.formationSpacing = spacing;
        swarm.host.formationRotate = rotate;
        for (int i = 0; i < peers.size(); i++) {
            double[] s = f.slot(i, peers.size(), spacing);
            peers.get(i).sendCommand(String.format(Locale.ROOT, "swarm slot %.2f %.2f %b", s[0], s[1], rotate));
        }
        info("Formation (highlight)%s(default) with %d bot(s), spacing %.1f%s.", f.name().toLowerCase(Locale.ROOT), peers.size(), spacing, rotate ? "" : ", fixed orientation");
        return SINGLE_SUCCESS;
    }

    // Info -----------------------------------------------------------------------------------------

    private void buildInfo(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        builder.then(literal("connections").executes(_ -> listBots()));
        builder.then(literal("list").executes(_ -> listBots()));
        builder.then(literal("status").executes(_ -> listBots()));

        builder.then(literal("inv").then(argument("bot", SwarmSelectorArgumentType.create()).executes(ctx -> {
            Swarm swarm = host();
            for (SwarmPeer p : swarm.host.matching(SwarmSelectorArgumentType.get(ctx, "bot"))) printInventory(p);
            return SINGLE_SUCCESS;
        })));

        builder.then(literal("intel").executes(_ -> {
            Swarm swarm = swarm();
            if (swarm.isHost() && !swarm.intelReports.isEmpty()) {
                int playerCount = 0;
                for (var entry : swarm.intelReports.entrySet()) {
                    JsonObject report = entry.getValue();
                    info("Worker %s:", entry.getKey());
                    if (report.has("pos")) {
                        var pos = report.getAsJsonObject("pos");
                        info("  at %.0f %.0f %.0f (%s)", pos.get("x").getAsDouble(), pos.get("y").getAsDouble(), pos.get("z").getAsDouble(),
                            report.has("dimension") ? report.get("dimension").getAsString() : "?");
                    }
                    if (report.has("health") && report.has("food")) {
                        info("  health %.1f, food %d", report.get("health").getAsDouble(), report.get("food").getAsInt());
                    }
                    if (report.has("players")) {
                        for (JsonElement element : report.getAsJsonArray("players")) {
                            JsonObject p = element.getAsJsonObject();
                            if (p.has("ally") && p.get("ally").getAsBoolean()) continue;
                            playerCount++;
                            StringBuilder sb = new StringBuilder("  PLAYER ").append(p.get("name").getAsString())
                                .append(" @ ").append(String.format("%.0f %.0f %.0f", p.get("x").getAsDouble(), p.get("y").getAsDouble(), p.get("z").getAsDouble()));
                            if (p.has("health")) sb.append(String.format(" [%.0f hp]", p.get("health").getAsDouble()));
                            if (p.has("held")) sb.append(" holding ").append(p.get("held").getAsString());
                            info(sb.toString());
                        }
                    }
                }
                info("%d reports, %d player sightings.", swarm.intelReports.size(), playerCount);
            } else if (!SwarmShared.CONTACTS.isEmpty()) {
                for (SwarmShared.Contact c : SwarmShared.CONTACTS.values()) {
                    info("  %s @ %.0f %.0f %.0f (seen by %s, %ds ago)", c.name(), c.x(), c.y(), c.z(), c.seenBy(), (System.currentTimeMillis() - c.seenAt()) / 1000);
                }
            } else {
                info("No intel yet (workers report every second).");
            }
            return SINGLE_SUCCESS;
        }));
    }

    private int listBots() throws CommandSyntaxException {
        Swarm swarm = swarm();
        if (swarm.isHost()) {
            List<SwarmPeer> peers = swarm.host.getPeers();
            if (peers.isEmpty()) {
                warning("No active connections");
                return SINGLE_SUCCESS;
            }
            ChatUtils.info("--- Swarm (highlight)%d(default) bot(s), selection (highlight)%s(default) ---", peers.size(), swarm.host.selection);
            for (SwarmPeer p : peers) {
                double[] pos = p.pos();
                String where = pos == null ? "?" : String.format("%.0f %.0f %.0f", pos[0], pos[1], pos[2]);
                String tags = (p.role.isEmpty() ? "" : " role:" + p.role) + (p.group.isEmpty() ? "" : " group:" + p.group);
                ChatUtils.info("(highlight)%s(default)%s - %.0f hp, %.0f food, %s @ %s, %s%s, %dms",
                    p.name, tags, p.num("health", 0), p.num("food", 0), shortDim(p.str("dim", "?")), where,
                    p.busy() ? "busy" : "idle", p.str("task", "").isEmpty() ? "" : " (" + p.str("task", "") + ")", p.pingMs);
            }
        } else if (swarm.isWorker()) {
            info("Worker (highlight)%s(default) -> %s (%s)", swarm.worker.state, swarm.worker.getConnection(), swarm.worker.stateDetail);
        } else {
            info("Swarm is enabled but not running. Use .swarm host or .swarm connect <link>.");
        }
        return SINGLE_SUCCESS;
    }

    private void printInventory(SwarmPeer p) {
        JsonObject s = p.status;
        if (s == null) {
            warning("%s has not reported yet.", p.name);
            return;
        }
        info("(highlight)%s(default): held %s, offhand %s, totems %d, free slots %d",
            p.name, item(s.get("held")), item(s.get("offhand")), (int) p.num("totems", 0), (int) p.num("freeSlots", 0));
        StringBuilder armor = new StringBuilder();
        for (JsonElement e : s.getAsJsonArray("armor")) armor.append(item(e)).append(' ');
        info("  armor: %s", armor.toString().trim());
        java.util.Map<String, Integer> totals = new java.util.TreeMap<>();
        for (JsonElement e : s.getAsJsonArray("inv")) {
            if (e == null || e.isJsonNull()) continue;
            JsonArray a = e.getAsJsonArray();
            totals.merge(a.get(0).getAsString().replace("minecraft:", ""), a.get(1).getAsInt(), Integer::sum);
        }
        StringBuilder sb = new StringBuilder();
        totals.forEach((k, v) -> sb.append(k).append(" x").append(v).append(", "));
        info("  items: %s", sb.isEmpty() ? "none" : sb.substring(0, sb.length() - 2));
    }

    private static String item(JsonElement e) {
        if (e == null || e.isJsonNull()) return "-";
        JsonObject o = e.getAsJsonObject();
        String id = o.get("id").getAsString().replace("minecraft:", "");
        if (o.has("dmg")) return String.format("%s(%.0f%%)", id, 100 - o.get("dmg").getAsDouble() * 100);
        return o.get("n").getAsInt() > 1 ? id + " x" + o.get("n").getAsInt() : id;
    }

    private static String shortDim(String dim) {
        return dim.replace("minecraft:", "");
    }

    // Worker-side helpers -------------------------------------------------------------------------------

    private static void clearMotion() {
        Swarm swarm = Modules.get().get(Swarm.class);
        if (swarm.worker != null) swarm.worker.clearFormation();
        PathManagers.get().stop();
    }

    private static void followPlayer(String name) {
        PathManagers.get().follow(entity -> entity.getName().getString().equalsIgnoreCase(name));
    }

    private void runInfinityMiner() {
        InfinityMiner infinityMiner = Modules.get().get(InfinityMiner.class);
        infinityMiner.disable();
        infinityMiner.enable();
    }

    private void scatter(int radius) {
        Random random = new Random();

        double a = random.nextDouble() * 2 * Math.PI;
        double r = radius * Math.sqrt(random.nextDouble());
        double x = mc.player.getX() + r * Math.cos(a);
        double z = mc.player.getZ() + r * Math.sin(a);

        clearMotion();
        PathManagers.get().moveTo(new BlockPos((int) x, 0, (int) z), true);
    }
}
