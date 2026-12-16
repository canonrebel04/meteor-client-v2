/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.commands.commands;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.Locale;
import meteordevelopment.meteorclient.commands.Command;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.combat.CombatBrainModule;
import meteordevelopment.meteorclient.systems.modules.combat.CombatMode;
import meteordevelopment.meteorclient.systems.modules.combat.tactics.MeleeTiming;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;

public class CombatBrainCommand extends Command {
    public CombatBrainCommand() {
        super("combat-brain", "Manages the CombatBrain AI system.", "cb", "combatmode");
    }

    private int searchStatus() {
        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
        if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
        for (String line : cb.searchSummary()) info(line);
        return SINGLE_SUCCESS;
    }

    private int setSearch(boolean on) {
        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
        if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
        cb.setSearchEnabled(on);
        info("Search when idle: %s%s", on ? "(highlight)on(default)" : "off",
            on && !cb.isActive() ? " (Combat Brain itself is off; toggle it with .combat-brain)" : "");
        return SINGLE_SUCCESS;
    }

    @Override
    public void build(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        var presets = literal("preset").executes(_ -> {
            info("Presets: sword, crystal, mace. Stop Combat Brain before applying a preset.");
            return SINGLE_SUCCESS;
        });
        for (CombatKitPreset preset : CombatKitPreset.values()) {
            String name = preset.name().toLowerCase(Locale.ROOT);
            presets.then(literal(name).executes(_ -> applyPreset(preset, name)));
        }
        builder.then(presets);

        // .combat-brain search [on|off|toggle|status|clear|delay <ticks>] - search-when-idle control
        builder.then(literal("search")
            .executes(_ -> searchStatus())
            .then(literal("status").executes(_ -> searchStatus()))
            .then(literal("on").executes(_ -> setSearch(true)))
            .then(literal("off").executes(_ -> setSearch(false)))
            .then(literal("toggle").executes(_ -> {
                CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                return cb == null ? SINGLE_SUCCESS : setSearch(!cb.isSearchEnabled());
            }))
            .then(literal("clear").executes(_ -> {
                meteordevelopment.meteorclient.systems.modules.combat.search.SearchIntel.get().clear();
                info("Cleared search intel.");
                return SINGLE_SUCCESS;
            }))
            .then(literal("delay").then(argument("ticks", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 6000))
                .executes(ctx -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
                    int t = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "ticks");
                    cb.setSearchStartDelay(t);
                    info("Search start delay set to %d ticks.", t);
                    return SINGLE_SUCCESS;
                })))
        );

        // .combat-brain threat - current threat and the observed-damage part of it
        builder.then(literal("threat").executes(_ -> {
            CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
            if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
            info(cb.threatSummary());
            return SINGLE_SUCCESS;
        }));

        builder
            // .combat-brain - toggle module
            .executes(context -> {
                CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                cb.toggle();
                cb.sendToggledMsg();
                return SINGLE_SUCCESS;
            })

            // .combat-brain why - last matchup verdict and reasons (P1)
            .then(literal("why")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
                    info(cb.explainVerdict());
                    return SINGLE_SUCCESS;
                })
            )

            // .combat-brain stash - set the regear stash to the container under the crosshair (C60)
            .then(literal("log")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
                    for (String line : cb.fightLog(15)) info(line);
                    return SINGLE_SUCCESS;
                })
            )

            .then(literal("learning")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
                    info(cb.learningSummary());
                    return SINGLE_SUCCESS;
                })
            )

            .then(literal("stash")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
                    if (cb.setStashHere()) info("Regear stash set.");
                    else error("Look at a chest, barrel or shulker box first.");
                    return SINGLE_SUCCESS;
                })
            )

            // .combat-brain regear - regear from the stash now
            .then(literal("regear")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
                    if (cb.regearNow()) info("Regearing from the stash.");
                    else error("No stash set: look at it and run .combat-brain stash.");
                    return SINGLE_SUCCESS;
                })
            )

            // .combat-brain mode [name|follow|flee|both|none]
            .then(literal("mode")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    var mode = cb != null ? cb.getCombatMode() : null;
                    info("Current Combat Mode: (highlight)" + (mode != null ? mode.name() : "N/A") + "(default)");
                    info("CombatMode is evaluated dynamically each tick based on reach, gear, health, and environment.");
                    return SINGLE_SUCCESS;
                })
                .then(literal("auto")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
                        cb.setForcedMode(null);
                        info("Combat mode set to (highlight)auto(default) (mode loop resumes).");
                        return SINGLE_SUCCESS;
                    })
                )
                .then(argument("modeName", StringArgumentType.word())
                    .executes(context -> {
                        String requested = StringArgumentType.getString(context, "modeName");
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        if (cb == null) { error("CombatBrain module not found."); return SINGLE_SUCCESS; }
                        CombatMode mode = null;
                        for (CombatMode m : CombatMode.values()) {
                            if (m.name().equalsIgnoreCase(requested)) { mode = m; break; }
                        }
                        if (mode == null) {
                            error("Unknown mode: " + requested + ". Valid: auto, " + java.util.Arrays.toString(CombatMode.values()));
                            return SINGLE_SUCCESS;
                        }
                        cb.setForcedMode(mode);
                        info("Forced combat mode: (highlight)" + mode.name() + "(default). Use `.combat-brain mode auto` to resume the loop.");
                        return SINGLE_SUCCESS;
                    })
                )
                .then(literal("follow")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        cb.info("(highlight)Follow mode(highlight) set: tracking nearest target.");
                        cb.info("Engaging hostiles within range.");
                        return SINGLE_SUCCESS;
                    })
                )
                .then(literal("flee")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        cb.info("(highlight)Flee mode(highlight) set: retreating from threats.");
                        if (!cb.isActive()) cb.toggle();
                        return SINGLE_SUCCESS;
                    })
                )
                .then(literal("both")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        cb.info("(highlight)Both mode(highlight) set: follow when safe, flee when threatened.");
                        if (!cb.isActive()) cb.toggle();
                        return SINGLE_SUCCESS;
                    })
                )
                .then(literal("none")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        cb.info("(highlight)None mode(highlight): combat brain passive.");
                        if (cb.isActive()) cb.toggle();
                        return SINGLE_SUCCESS;
                    })
                )
            )

            // .combat-brain rules
            .then(literal("grid")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (cb == null || cb.getTerrainGrid() == null) {
                        error("CombatBrain / terrain grid not available. Enable CombatBrain first.");
                        return SINGLE_SUCCESS;
                    }
                    info("Terrain grid (2D feet-level):");
                    for (String line : cb.getTerrainGrid().getGridString().split("\n")) info(line);
                    info("Cover count: (highlight)" + cb.getTerrainGrid().getCoverCount()
                        + "(default)  inOpen=" + cb.getTerrainGrid().isPlayerInOpen());
                    return SINGLE_SUCCESS;
                })
            )

            .then(literal("rules")
                .executes(context -> {
                    info("(highlight)Automator Rules Status:(default)");
                    info("ModuleAutomator rule engine evaluates combat triggers each tick.");
                    info("Active managed modules: KillAura, ArrowDodge, AutoArmor, AutoWeapon, AutoTotem, CrystalAura, Jesus, BedAura, Surround.");
                    return SINGLE_SUCCESS;
                })
            )

            // .combat-brain range <value>
            .then(literal("range")
                .then(argument("value", DoubleArgumentType.doubleArg(1, 16))
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        double value = context.getArgument("value", Double.class);
                        @SuppressWarnings("unchecked")
                        meteordevelopment.meteorclient.settings.Setting<Double> setting =
                            (meteordevelopment.meteorclient.settings.Setting<Double>)
                            (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-range");
                        setting.set(value);
                        info("Target range set to (highlight)" + value + "(default).");
                        return SINGLE_SUCCESS;
                    })
                )
            )

            // .combat-brain follow <player|players|entity|entities> [name]
            .then(literal("follow")
                .then(literal("player")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        @SuppressWarnings("unchecked")
                        meteordevelopment.meteorclient.settings.Setting<Boolean> setting =
                            (meteordevelopment.meteorclient.settings.Setting<Boolean>)
                            (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-players");
                        setting.set(true);
                        if (!cb.isActive()) cb.toggle();
                        info("Following nearest player.");
                        return SINGLE_SUCCESS;
                    })
                    .then(argument("name", StringArgumentType.string())
                        .executes(context -> {
                            String name = context.getArgument("name", String.class);
                            CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                            @SuppressWarnings("unchecked")
                            meteordevelopment.meteorclient.settings.Setting<Boolean> setting =
                                (meteordevelopment.meteorclient.settings.Setting<Boolean>)
                                (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-players");
                            setting.set(true);
                            if (!cb.isActive()) cb.toggle();
                            info("Following player (highlight)" + name + "(default).");
                            return SINGLE_SUCCESS;
                        })
                    )
                )
                .then(literal("players")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        @SuppressWarnings("unchecked")
                        meteordevelopment.meteorclient.settings.Setting<Boolean> setting =
                            (meteordevelopment.meteorclient.settings.Setting<Boolean>)
                            (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-players");
                        setting.set(true);
                        if (!cb.isActive()) cb.toggle();
                        info("Following all players.");
                        return SINGLE_SUCCESS;
                    })
                    .then(argument("name", StringArgumentType.string())
                        .executes(context -> {
                            String name = context.getArgument("name", String.class);
                            CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                            @SuppressWarnings("unchecked")
                            meteordevelopment.meteorclient.settings.Setting<Boolean> setting =
                                (meteordevelopment.meteorclient.settings.Setting<Boolean>)
                                (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-players");
                            setting.set(true);
                            if (!cb.isActive()) cb.toggle();
                            info("Following all players, tracking (highlight)" + name + "(default).");
                            return SINGLE_SUCCESS;
                        })
                    )
                )
                .then(literal("entity")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        @SuppressWarnings("unchecked")
                        meteordevelopment.meteorclient.settings.Setting<Boolean> setting =
                            (meteordevelopment.meteorclient.settings.Setting<Boolean>)
                            (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-players");
                        setting.set(false);
                        if (!cb.isActive()) cb.toggle();
                        info("Following nearest hostile entity.");
                        return SINGLE_SUCCESS;
                    })
                    .then(argument("name", StringArgumentType.string())
                        .executes(context -> {
                            String name = context.getArgument("name", String.class);
                            CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                            @SuppressWarnings("unchecked")
                            meteordevelopment.meteorclient.settings.Setting<Boolean> setting =
                                (meteordevelopment.meteorclient.settings.Setting<Boolean>)
                                (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-players");
                            setting.set(false);
                            if (!cb.isActive()) cb.toggle();
                            info("Following entity (highlight)" + name + "(default).");
                            return SINGLE_SUCCESS;
                        })
                    )
                )
                .then(literal("entities")
                    .executes(context -> {
                        CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                        @SuppressWarnings("unchecked")
                        meteordevelopment.meteorclient.settings.Setting<Boolean> setting =
                            (meteordevelopment.meteorclient.settings.Setting<Boolean>)
                            (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-players");
                        setting.set(false);
                        if (!cb.isActive()) cb.toggle();
                        info("Following all hostile entities.");
                        return SINGLE_SUCCESS;
                    })
                    .then(argument("name", StringArgumentType.string())
                        .executes(context -> {
                            String name = context.getArgument("name", String.class);
                            CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                            @SuppressWarnings("unchecked")
                            meteordevelopment.meteorclient.settings.Setting<Boolean> setting =
                                (meteordevelopment.meteorclient.settings.Setting<Boolean>)
                                (meteordevelopment.meteorclient.settings.Setting<?>) cb.settings.get("target-players");
                            setting.set(false);
                            if (!cb.isActive()) cb.toggle();
                            info("Following all hostile entities, tracking (highlight)" + name + "(default).");
                            return SINGLE_SUCCESS;
                        })
                    )
                )
            )

            // .combat-brain flee
            .then(literal("flee")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (!cb.isActive()) cb.toggle();
                    info("(highlight)Flee mode(highlight) activated. Retreating from all threats.");
                    return SINGLE_SUCCESS;
                })
            )

            // .combat-brain stop
            .then(literal("stop")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    if (cb.isActive()) {
                        cb.toggle();
                        info("CombatBrain stopped and disabled.");
                    } else {
                        warning("CombatBrain is already disabled.");
                    }
                    return SINGLE_SUCCESS;
                })
            )

            // .combat-brain analyze
            .then(literal("analyze")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    info("CombatBrain Status:");
                    info(" Module (highlight)" + (cb.isActive() ? "active" : "inactive"));
                    info(" State: (highlight)" + cb.getInfoString());
                    return SINGLE_SUCCESS;
                })
            )

            // .combat-brain settings
            .then(literal("settings")
                .executes(context -> {
                    CombatBrainModule cb = Modules.get().get(CombatBrainModule.class);
                    info("(highlight)CombatBrain Settings:(default)");
                    info(" target-range: (highlight)" + cb.settings.get("target-range").get());
                    info(" target-players: (highlight)" + cb.settings.get("target-players").get());
                    info(" target-friendly: (highlight)" + cb.settings.get("target-friendly").get());
                    info(" auto-modules: (highlight)" + cb.settings.get("auto-modules").get());
                    info(" engage-threshold: (highlight)" + cb.settings.get("engage-threshold").get());
                    info(" flee-threshold: (highlight)" + cb.settings.get("flee-threshold").get());
                    info(" flee-distance: (highlight)" + cb.settings.get("flee-distance").get());
                    info(" follow-distance: (highlight)" + cb.settings.get("follow-distance").get());
                    info(" criticals: (highlight)" + cb.settings.get("criticals").get());
                    info(" crystal: (highlight)" + cb.settings.get("crystal").get());
                    info(" analyze-gear: (highlight)" + cb.settings.get("analyze-gear").get());
                    info(" viability-check: (highlight)" + cb.settings.get("viability-check").get());
                    return SINGLE_SUCCESS;
                })
            );
    }

    private int applyPreset(CombatKitPreset preset, String name) {
        var server = mc.getSingleplayerServer();
        if (server == null || server.isPublished()) {
            error("Combat presets require a private singleplayer world.");
            return 0;
        }
        CombatBrainModule brain = Modules.get().get(CombatBrainModule.class);
        if (brain == null || brain.isActive()) {
            error("Stop Combat Brain before applying a preset.");
            return 0;
        }
        Setting<MeleeTiming.Tap> tap = brain.settings.get("knockback-tap", MeleeTiming.Tap.class);
        Setting<Boolean> legacyTap = brain.settings.get("w-tap-sprint-reset", Boolean.class);
        Setting<Boolean> explosiveOffense = brain.settings.get("explosive-offense", Boolean.class);
        Setting<Boolean> crystal = brain.settings.get("crystal", Boolean.class);
        Setting<Boolean> maceLaunch = brain.settings.get("mace-launch", Boolean.class);
        Setting<Boolean> weaponArbiter = brain.settings.get("weapon-arbiter", Boolean.class);
        if (tap == null || legacyTap == null || explosiveOffense == null || crystal == null
            || maceLaunch == null || weaponArbiter == null) {
            error("Combat Brain preset settings unavailable.");
            return 0;
        }
        tap.set(preset.tap);
        legacyTap.set(false);
        explosiveOffense.set(preset.explosives);
        crystal.set(preset.explosives);
        maceLaunch.set(preset.maceLaunch);
        weaponArbiter.set(true);
        info("Applied %s preset. Combat Brain is still off.", name);
        return SINGLE_SUCCESS;
    }
}
