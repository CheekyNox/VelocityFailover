package pl.blixy.velocityFailover.server;

import org.junit.jupiter.api.Test;
import org.slf4j.helpers.NOPLogger;

import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerStatesTest {

    @Test
    void transitionsOfflineToRecoveryAndBackOfflineOnFailedPing() {
        ServerStates states = new ServerStates(Set.of("lobby1"), 2, NOPLogger.NOP_LOGGER);

        assertTrue(states.markOffline("lobby1"));
        assertFalse(states.markOffline("lobby1"));
        assertEquals(ServerState.OFFLINE, states.state("lobby1"));
        assertEquals(Set.of("lobby1"), states.needingPing());

        long gen1 = states.tryBeginPing("lobby1").orElseThrow();
        assertEquals(ServerStates.PingOutcome.UNCHANGED, states.recordPing("lobby1", gen1, true));
        assertEquals(ServerState.OFFLINE, states.state("lobby1"));

        long gen2 = states.tryBeginPing("lobby1").orElseThrow();
        assertEquals(ServerStates.PingOutcome.ENTERED_RECOVERY, states.recordPing("lobby1", gen2, true));
        assertEquals(ServerState.RECOVERY, states.state("lobby1"));
        assertEquals(Set.of("lobby1"), states.needingPing());

        long recoveryGen = states.tryBeginPing("lobby1").orElseThrow();
        assertEquals(ServerStates.PingOutcome.BACK_OFFLINE, states.recordPing("lobby1", recoveryGen, false));
        assertEquals(ServerState.OFFLINE, states.state("lobby1"));
    }

    @Test
    void preventsOverlappingPingsAndIgnoresStaleGenerations() {
        ServerStates states = new ServerStates(Set.of("lobby1"), 1, NOPLogger.NOP_LOGGER);
        assertTrue(states.markOffline("lobby1"));

        OptionalLong first = states.tryBeginPing("lobby1");
        assertTrue(first.isPresent());
        assertTrue(states.tryBeginPing("lobby1").isEmpty());

        long staleGen = first.getAsLong();
        assertTrue(states.markOnline("lobby1", staleGen));
        assertEquals(ServerState.ONLINE, states.state("lobby1"));

        // Late ping result from the previous cycle must not mutate the new ONLINE state.
        assertEquals(ServerStates.PingOutcome.UNCHANGED, states.recordPing("lobby1", staleGen, false));
        assertEquals(ServerState.ONLINE, states.state("lobby1"));
    }

    @Test
    void preservesOfflineAndRecoveryServersAsOfflineAcrossReload() {
        ServerStates states = new ServerStates(
                Set.of("lobby1", "lobby2", "lobby3"),
                2,
                NOPLogger.NOP_LOGGER,
                Map.of(
                        "lobby1", ServerState.OFFLINE,
                        "lobby2", ServerState.RECOVERY,
                        "lobby3", ServerState.ONLINE));

        assertEquals(ServerState.OFFLINE, states.state("lobby1"));
        assertEquals(ServerState.OFFLINE, states.state("lobby2"));
        assertEquals(ServerState.ONLINE, states.state("lobby3"));
    }
}
