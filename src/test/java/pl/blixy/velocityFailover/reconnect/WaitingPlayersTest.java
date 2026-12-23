package pl.blixy.velocityFailover.reconnect;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaitingPlayersTest {

    @Test
    void tracksCountsSnapshotAndRetainsMonitoredServers() {
        WaitingPlayers waiting = new WaitingPlayers();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();

        assertTrue(waiting.isEmpty());
        assertTrue(waiting.add(a, "lobby1"));
        assertFalse(waiting.add(a, "lobby2"));
        assertTrue(waiting.add(b, "lobby1"));
        assertTrue(waiting.add(c, "spawn1"));

        assertFalse(waiting.isEmpty());
        assertEquals(Map.of("lobby1", 2, "spawn1", 1), waiting.countsByServer());
        assertEquals(3, waiting.snapshot().size());

        waiting.retainServers(Set.of("lobby1"));
        assertEquals(Map.of("lobby1", 2), waiting.countsByServer());
        assertFalse(waiting.contains(c));
    }
}
