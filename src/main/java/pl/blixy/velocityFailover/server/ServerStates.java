package pl.blixy.velocityFailover.server;

import org.slf4j.Logger;

import java.util.HashSet;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Where every monitored server is in the crash-and-recovery cycle. Each server has its own lock, so a
 * kick and a ping answer for the same server never race, and a generation counter prevents stale pings
 * or transfers from acting on a newer cycle.
 */
public final class ServerStates {

    public enum PingOutcome {
        UNCHANGED,
        ENTERED_RECOVERY,
        BACK_OFFLINE
    }

    private final Map<String, Tracker> servers;
    private final int pingsToReady;
    private final Logger logger;

    public ServerStates(Set<String> names, int pingsToReady, Logger logger) {
        this(names, pingsToReady, logger, Map.of());
    }

    public ServerStates(Set<String> names, int pingsToReady, Logger logger, Map<String, ServerState> previousStates) {
        this.servers = names.stream().collect(Collectors.toUnmodifiableMap(
                Function.identity(),
                name -> {
                    Tracker tracker = new Tracker();
                    ServerState previous = previousStates.get(name);
                    if (previous == ServerState.OFFLINE || previous == ServerState.RECOVERY) {
                        // Re-verify recovering servers from OFFLINE after reload so transfer tasks rebuild cleanly.
                        tracker.state = ServerState.OFFLINE;
                    }
                    return tracker;
                }));
        this.pingsToReady = Math.max(1, pingsToReady);
        this.logger = logger;
    }

    public boolean isMonitored(String name) {
        return servers.containsKey(name);
    }

    /** An unmonitored server is always available. */
    public boolean isAvailable(String name) {
        return state(name) == ServerState.ONLINE;
    }

    public ServerState state(String name) {
        Tracker tracker = servers.get(name);
        if (tracker == null) {
            return ServerState.ONLINE;
        }
        synchronized (tracker) {
            return tracker.state;
        }
    }

    public long generation(String name) {
        Tracker tracker = servers.get(name);
        if (tracker == null) {
            return 0L;
        }
        synchronized (tracker) {
            return tracker.generation;
        }
    }

    public Set<String> offline() {
        Set<String> offline = new HashSet<>();
        for (Map.Entry<String, Tracker> entry : servers.entrySet()) {
            Tracker tracker = entry.getValue();
            synchronized (tracker) {
                if (tracker.state == ServerState.OFFLINE) {
                    offline.add(entry.getKey());
                }
            }
        }
        return offline;
    }

    /** Servers in {@link ServerState#OFFLINE} or {@link ServerState#RECOVERY} that should be actively pinged. */
    public Set<String> needingPing() {
        Set<String> result = new HashSet<>();
        for (Map.Entry<String, Tracker> entry : servers.entrySet()) {
            Tracker tracker = entry.getValue();
            synchronized (tracker) {
                if (tracker.state == ServerState.OFFLINE || tracker.state == ServerState.RECOVERY) {
                    result.add(entry.getKey());
                }
            }
        }
        return result;
    }

    /** Sorted snapshot of every monitored server and its current state. */
    public Map<String, ServerState> snapshot() {
        Map<String, ServerState> result = new TreeMap<>();
        for (Map.Entry<String, Tracker> entry : servers.entrySet()) {
            Tracker tracker = entry.getValue();
            synchronized (tracker) {
                result.put(entry.getKey(), tracker.state);
            }
        }
        return result;
    }

    /** True when the server was online until now, so its players still need sweeping; a repeated kick changes nothing. */
    public boolean markOffline(String name) {
        Tracker tracker = servers.get(name);
        if (tracker == null) {
            return false;
        }

        synchronized (tracker) {
            ServerState previous = tracker.state;
            if (previous == ServerState.OFFLINE) {
                return false;
            }

            tracker.state = ServerState.OFFLINE;
            tracker.successfulPings = 0;
            tracker.generation++;
            logger.warn("[Failover] Server {} marked OFFLINE (was {})", name, previous);
            return previous == ServerState.ONLINE;
        }
    }

    /**
     * Marks a ping as in-flight for a server in OFFLINE or RECOVERY.
     * Returns the current generation if the ping should proceed, or empty if the server is online or already being pinged.
     */
    public OptionalLong tryBeginPing(String name) {
        Tracker tracker = servers.get(name);
        if (tracker == null) {
            return OptionalLong.empty();
        }

        synchronized (tracker) {
            if (tracker.state == ServerState.ONLINE || tracker.pingInFlight) {
                return OptionalLong.empty();
            }
            tracker.pingInFlight = true;
            return OptionalLong.of(tracker.generation);
        }
    }

    /** Records the outcome of a ping that started at {@code expectedGeneration}. */
    public PingOutcome recordPing(String name, long expectedGeneration, boolean success) {
        Tracker tracker = servers.get(name);
        if (tracker == null) {
            return PingOutcome.UNCHANGED;
        }

        synchronized (tracker) {
            tracker.pingInFlight = false;
            if (tracker.generation != expectedGeneration) {
                return PingOutcome.UNCHANGED;
            }

            if (!success) {
                tracker.successfulPings = 0;
                if (tracker.state == ServerState.RECOVERY) {
                    tracker.state = ServerState.OFFLINE;
                    tracker.generation++;
                    logger.warn("[Failover] Server {} failed ping during RECOVERY, back to OFFLINE", name);
                    return PingOutcome.BACK_OFFLINE;
                }
                return PingOutcome.UNCHANGED;
            }

            if (tracker.state != ServerState.OFFLINE || ++tracker.successfulPings < pingsToReady) {
                return PingOutcome.UNCHANGED;
            }

            tracker.state = ServerState.RECOVERY;
            tracker.generation++;
            logger.info("[Failover] Server {} entering RECOVERY ({} successful pings)", name, tracker.successfulPings);
            return PingOutcome.ENTERED_RECOVERY;
        }
    }

    /** Clears an in-flight flag without changing state (e.g. if ping submission failed unexpectedly). */
    public void cancelPing(String name) {
        Tracker tracker = servers.get(name);
        if (tracker == null) {
            return;
        }
        synchronized (tracker) {
            tracker.pingInFlight = false;
        }
    }

    /** Marks a server online only if it is still on {@code expectedGeneration}. */
    public boolean markOnline(String name, long expectedGeneration) {
        Tracker tracker = servers.get(name);
        if (tracker == null) {
            return false;
        }

        synchronized (tracker) {
            if (tracker.generation != expectedGeneration) {
                return false;
            }
            tracker.state = ServerState.ONLINE;
            tracker.successfulPings = 0;
            tracker.generation++;
            logger.info("[Failover] Server {} is now ONLINE", name);
            return true;
        }
    }

    public void markOnline(String name) {
        Tracker tracker = servers.get(name);
        if (tracker == null) {
            return;
        }

        synchronized (tracker) {
            tracker.state = ServerState.ONLINE;
            tracker.successfulPings = 0;
            tracker.generation++;
            logger.info("[Failover] Server {} is now ONLINE", name);
        }
    }

    private static final class Tracker {
        private ServerState state = ServerState.ONLINE;
        private int successfulPings;
        private boolean pingInFlight;
        private long generation;
    }
}
