/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

final class PearlLandingAlert {
    private final Set<UUID> announced = new HashSet<>();

    boolean shouldAlert(UUID id, boolean hostilePlayer, boolean blockImpact, int eta, double distanceSquared) {
        return hostilePlayer && blockImpact && eta > 0 && eta <= 20 && distanceSquared <= 12.25 && announced.add(id);
    }

    void retainVisible(Set<UUID> visible) {
        announced.retainAll(visible);
    }
}
