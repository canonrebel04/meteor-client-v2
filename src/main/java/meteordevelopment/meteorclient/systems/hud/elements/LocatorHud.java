/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.hud.elements;

import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudElement;
import meteordevelopment.meteorclient.systems.hud.HudElementInfo;
import meteordevelopment.meteorclient.systems.hud.HudRenderer;
import meteordevelopment.meteorclient.systems.modules.combat.search.LocatorFeed;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public class LocatorHud extends HudElement {
    public static final HudElementInfo<LocatorHud> INFO = new HudElementInfo<>(Hud.GROUP, "locator", "Players revealed by the Locator Bar (exact / chunk / bearing).", LocatorHud::new);

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> maxRows = sgGeneral.add(new IntSetting.Builder()
        .name("max-rows")
        .description("Maximum players listed.")
        .defaultValue(8)
        .range(1, 32)
        .sliderRange(1, 16)
        .build()
    );

    private final Setting<Boolean> showHidden = sgGeneral.add(new BoolSetting.Builder()
        .name("show-hidden")
        .description("Also list players that recently vanished (crouching, pumpkin, logged out).")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> shadow = sgGeneral.add(new BoolSetting.Builder()
        .name("shadow")
        .description("Text shadow.")
        .defaultValue(true)
        .build()
    );

    private final Setting<SettingColor> nameColor = sgGeneral.add(new ColorSetting.Builder()
        .name("name-color")
        .description("Name colour.")
        .defaultValue(new SettingColor(255, 120, 120))
        .build()
    );

    private final Setting<SettingColor> textColor = sgGeneral.add(new ColorSetting.Builder()
        .name("text-color")
        .description("Detail colour.")
        .defaultValue(new SettingColor())
        .build()
    );

    public LocatorHud() {
        super(INFO);
    }

    @Override
    public void render(HudRenderer renderer) {
        List<String[]> rows = new ArrayList<>();
        if (isInEditor() || mc.player == null) {
            rows.add(new String[]{"Steve", "bearing 42.0° fix ~1200 -340 ±35"});
        } else {
            double px = mc.player.getX(), pz = mc.player.getZ();
            List<LocatorFeed.Track> tracks = LocatorFeed.get().tracks();
            tracks.sort(Comparator.comparingInt(t -> t.tier.ordinal()));
            for (LocatorFeed.Track t : tracks) {
                if (t.tier == LocatorFeed.Tier.HIDDEN && !showHidden.get()) continue;
                if (Friends.get().get(t.name) != null) continue;
                rows.add(new String[]{t.name, t.describe(px, pz)});
                if (rows.size() >= maxRows.get()) break;
            }
        }
        double scale = Hud.get().getTextScale();
        double y = this.y, w = 0;
        double h = renderer.textHeight(shadow.get(), scale);
        if (rows.isEmpty()) {
            setSize(renderer.textWidth("Locator: none", shadow.get(), scale), h);
            renderer.text("Locator: none", x, y, textColor.get(), shadow.get(), scale);
            return;
        }
        for (String[] r : rows) {
            double x2 = renderer.text(r[0] + " ", x, y, nameColor.get(), shadow.get(), scale);
            x2 = renderer.text(r[1], x2, y, textColor.get(), shadow.get(), scale);
            w = Math.max(w, x2 - x);
            y += h + 1;
        }
        setSize(w, y - this.y);
    }
}
