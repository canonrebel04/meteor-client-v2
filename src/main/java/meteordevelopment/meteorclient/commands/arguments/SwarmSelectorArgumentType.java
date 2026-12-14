/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.commands.arguments;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.Swarm;
import meteordevelopment.meteorclient.systems.modules.misc.swarm.SwarmPeer;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** A swarm selector token: everything up to the next space (allows {@code role:x}, {@code a,b}, {@code !x}, {@code Bot*}). */
public class SwarmSelectorArgumentType implements ArgumentType<String> {
    private static final SwarmSelectorArgumentType INSTANCE = new SwarmSelectorArgumentType();

    public static SwarmSelectorArgumentType create() {
        return INSTANCE;
    }

    public static String get(CommandContext<?> context, String name) {
        return context.getArgument(name, String.class);
    }

    @Override
    public String parse(StringReader reader) {
        int start = reader.getCursor();
        while (reader.canRead() && reader.peek() != ' ') reader.skip();
        return reader.getString().substring(start, reader.getCursor());
    }

    @Override
    public <S> CompletableFuture<Suggestions> listSuggestions(CommandContext<S> context, SuggestionsBuilder builder) {
        Set<String> s = new LinkedHashSet<>();
        s.add("all");
        s.add("idle");
        s.add("busy");
        Swarm swarm = Modules.get().get(Swarm.class);
        if (swarm != null && swarm.isHost()) {
            for (SwarmPeer p : swarm.host.getPeers()) {
                s.add(p.name);
                if (!p.role.isEmpty()) s.add("role:" + p.role);
                if (!p.group.isEmpty()) s.add("group:" + p.group);
            }
        }
        String rem = builder.getRemaining().toLowerCase();
        for (String x : s) if (x.toLowerCase().startsWith(rem)) builder.suggest(x);
        return builder.buildFuture();
    }
}
