/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PearlLandingAlertTest {
    @Test
    void alertsOnceWhileLoaded() {
        var alert = new PearlLandingAlert();
        var id = new UUID(0, 1);
        assertTrue(alert.shouldAlert(id, true, true, 20, 12.25));
        alert.retainVisible(Set.of(id));
        assertFalse(alert.shouldAlert(id, true, true, 5, 1));
        alert.retainVisible(Set.of());
        assertTrue(alert.shouldAlert(id, true, true, 5, 1));
    }

    @Test
    void ignoresUnverifiedAndDistantLandings() {
        var alert = new PearlLandingAlert();
        var id = new UUID(0, 1);
        assertFalse(alert.shouldAlert(id, false, true, 4, 1));
        assertFalse(alert.shouldAlert(id, true, false, 4, 1));
        assertFalse(alert.shouldAlert(id, true, true, 21, 1));
        assertFalse(alert.shouldAlert(id, true, true, 4, 12.26));
        assertTrue(alert.shouldAlert(id, true, true, 4, 1));
    }
}
