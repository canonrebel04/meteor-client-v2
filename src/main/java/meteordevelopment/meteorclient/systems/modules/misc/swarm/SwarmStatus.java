/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.misc.swarm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import meteordevelopment.meteorclient.mixin.MinecraftAccessor;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.combat.CombatBrainModule;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.Map;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Builds the worker {@code status} frame (game thread). Roughly 1-3 KB, sent once per status interval.
 *
 * <pre>
 * {"t":"status","name":"Bot1","server":"localhost:25565","dim":"minecraft:overworld",
 *  "pos":{"x":..,"y":..,"z":..},"yaw":..,"health":20,"maxHealth":20,"absorption":0,"food":20,"sat":5,"xp":3,
 *  "pathing":true,"process":"Mine","goal":"GoalXZ{..}","task":"goto 100 200","queue":["swarm mine ..."],
 *  "formation":true,"combat":"FIGHTING","target":"Zombie","focus":null,"protect":"Host",
 *  "held":{"id":"minecraft:diamond_pickaxe","n":1,"dmg":0.12},"offhand":{...},
 *  "armor":[{"id":"minecraft:iron_helmet","n":1,"dmg":0.3},...], "totems":1,"freeSlots":12,
 *  "inv":[["minecraft:cobblestone",64],...]  (all 36 main slots, empty = null),
 *  "modules":["kill-aura",...], "fps":144, "players":[{"name":..,"x":..,"health":..,"held":..}]}
 * </pre>
 */
final class SwarmStatus {
    private SwarmStatus() {}

    static JsonObject build(SwarmWorker worker) {
        JsonObject o = new JsonObject();
        o.addProperty("t", "status");
        o.addProperty("name", mc.getUser().getName());
        o.addProperty("server", mc.getCurrentServer() != null ? mc.getCurrentServer().ip : "singleplayer");
        o.addProperty("dim", mc.level.dimension().identifier().toString());

        JsonObject pos = new JsonObject();
        pos.addProperty("x", round(mc.player.getX()));
        pos.addProperty("y", round(mc.player.getY()));
        pos.addProperty("z", round(mc.player.getZ()));
        o.add("pos", pos);
        o.addProperty("yaw", round(mc.player.getYRot()));
        o.addProperty("health", round(mc.player.getHealth()));
        o.addProperty("maxHealth", round(mc.player.getMaxHealth()));
        o.addProperty("absorption", round(mc.player.getAbsorptionAmount()));
        o.addProperty("food", mc.player.getFoodData().getFoodLevel());
        o.addProperty("sat", round(mc.player.getFoodData().getSaturationLevel()));
        o.addProperty("xp", mc.player.experienceLevel);
        o.addProperty("fps", MinecraftAccessor.meteor$getFps());

        o.addProperty("pathing", PathManagers.get().isPathing());
        o.addProperty("process", SwarmBaritone.process());
        o.addProperty("goal", SwarmBaritone.goal());
        o.addProperty("task", worker.currentTask);
        JsonArray q = new JsonArray();
        for (String s : worker.queueSnapshot()) q.add(s);
        o.add("queue", q);
        o.addProperty("formation", worker.slot != null);
        o.addProperty("role", worker.role);
        o.addProperty("group", worker.group);

        CombatBrainModule brain = Modules.get().get(CombatBrainModule.class);
        if (brain != null && brain.isActive()) {
            o.addProperty("combat", String.valueOf(brain.getState()));
            if (brain.getCurrentTarget() != null) o.addProperty("target", brain.getCurrentTarget().getName().getString());
        }
        if (SwarmShared.focusTarget != null) o.addProperty("focus", SwarmShared.focusTarget);
        if (SwarmShared.protectTarget != null) o.addProperty("protect", SwarmShared.protectTarget);

        // Equipment & inventory
        o.add("held", stack(mc.player.getMainHandItem()));
        o.add("offhand", stack(mc.player.getOffhandItem()));
        JsonArray armor = new JsonArray();
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            armor.add(stack(mc.player.getItemBySlot(slot)));
        }
        o.add("armor", armor);

        JsonArray inv = new JsonArray();
        int free = 0, totems = 0;
        Map<String, Integer> totals = new HashMap<>();
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            if (s.isEmpty()) {
                free++;
                inv.add((String) null);
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
            JsonArray e = new JsonArray();
            e.add(id);
            e.add(s.getCount());
            inv.add(e);
            totals.merge(id, s.getCount(), Integer::sum);
            if (s.is(Items.TOTEM_OF_UNDYING)) totems += s.getCount();
        }
        if (mc.player.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) totems++;
        o.add("inv", inv);
        o.addProperty("freeSlots", free);
        o.addProperty("totems", totems);

        JsonArray modules = new JsonArray();
        for (Module m : Modules.get().getActive()) modules.add(m.name);
        o.add("modules", modules);

        // Intel: nearby players (not swarm members)
        JsonArray players = new JsonArray();
        for (var entity : mc.level.entitiesForRendering()) {
            if (entity == mc.player || !(entity instanceof Player other)) continue;
            if (mc.player.distanceToSqr(other) > 128 * 128) continue;
            String name = other.getName().getString();
            JsonObject p = new JsonObject();
            p.addProperty("name", name);
            p.addProperty("x", round(other.getX()));
            p.addProperty("y", round(other.getY()));
            p.addProperty("z", round(other.getZ()));
            p.addProperty("health", round(other.getHealth()));
            p.addProperty("ally", SwarmShared.isAlly(name));
            ItemStack held = other.getMainHandItem();
            if (held != null && !held.isEmpty()) p.addProperty("held", BuiltInRegistries.ITEM.getKey(held.getItem()).toString());
            players.add(p);
        }
        o.add("players", players);
        return o;
    }

    private static JsonObject stack(ItemStack s) {
        if (s == null || s.isEmpty()) return null;
        JsonObject o = new JsonObject();
        o.addProperty("id", BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
        o.addProperty("n", s.getCount());
        if (s.isDamageableItem() && s.getMaxDamage() > 0) o.addProperty("dmg", round((double) s.getDamageValue() / s.getMaxDamage()));
        return o;
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
