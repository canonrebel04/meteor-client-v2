/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Swarm state other systems read (combat, friends, finders). Thread-safe; written from network threads.
 */
public final class SwarmShared {
    /** Lower-cased names of every swarm member (host + workers). Never attacked when members-are-friends is on. */
    public static final Set<String> ALLIES = ConcurrentHashMap.newKeySet();

    /** Shared player sightings from every bot (and the fleet relay), keyed by lower-cased player name. */
    public static final ConcurrentHashMap<String, Contact> CONTACTS = new ConcurrentHashMap<>();

    /** Player the host asked this bot to focus ({@code .swarm attack}); null = none. */
    public static volatile String focusTarget;

    /** Player this bot is escorting ({@code .swarm protect}); null = none. */
    public static volatile String protectTarget;

    /** Set by the Swarm module: whether ALLIES should be treated as friends. */
    public static volatile boolean alliesAreFriends = true;

    private SwarmShared() {}

    public static boolean isAlly(String name) {
        return alliesAreFriends && name != null && ALLIES.contains(name.toLowerCase(Locale.ROOT));
    }

    public static boolean isFocus(String name) {
        String f = focusTarget;
        return f != null && f.equalsIgnoreCase(name);
    }

    public static void clearRuntime() {
        ALLIES.clear();
        CONTACTS.clear();
        focusTarget = null;
        protectTarget = null;
    }

    public record Contact(String name, double x, double y, double z, String dimension, double health, String held,
                          String seenBy, long seenAt) {
        public JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("name", name);
            o.addProperty("x", x);
            o.addProperty("y", y);
            o.addProperty("z", z);
            if (dimension != null) o.addProperty("dim", dimension);
            if (health >= 0) o.addProperty("health", health);
            if (held != null && !held.isEmpty()) o.addProperty("held", held);
            o.addProperty("by", seenBy);
            o.addProperty("age", System.currentTimeMillis() - seenAt);
            return o;
        }

        public static Contact fromJson(JsonObject o, String fallbackBy, String fallbackDim) {
            long age = o.has("age") ? o.get("age").getAsLong() : 0;
            return new Contact(
                o.get("name").getAsString(),
                o.get("x").getAsDouble(), o.get("y").getAsDouble(), o.get("z").getAsDouble(),
                o.has("dim") ? o.get("dim").getAsString() : fallbackDim,
                o.has("health") ? o.get("health").getAsDouble() : -1,
                o.has("held") ? o.get("held").getAsString() : "",
                o.has("by") ? o.get("by").getAsString() : fallbackBy,
                System.currentTimeMillis() - age
            );
        }
    }

    public static void pruneContacts(long maxAgeMs) {
        long cutoff = System.currentTimeMillis() - maxAgeMs;
        CONTACTS.values().removeIf(c -> c.seenAt() < cutoff);
    }

    public static JsonArray contactsJson() {
        JsonArray arr = new JsonArray();
        for (Contact c : CONTACTS.values()) arr.add(c.toJson());
        return arr;
    }
}
