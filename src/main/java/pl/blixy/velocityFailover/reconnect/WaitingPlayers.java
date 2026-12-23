package pl.blixy.velocityFailover.reconnect;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Who is parked on limbo and which server they are waiting to get back to. */
public final class WaitingPlayers {

    private final Map<UUID, String> waiting = new ConcurrentHashMap<>();

    /** False when the player is already waiting, so the same crash never queues them twice. */
    public boolean add(UUID player, String server) {
        return waiting.putIfAbsent(player, server) == null;
    }

    public void remove(UUID player) {
        waiting.remove(player);
    }

    public boolean isEmpty() {
        return waiting.isEmpty();
    }

    public boolean contains(UUID player) {
        return waiting.containsKey(player);
    }

    public Optional<String> serverOf(UUID player) {
        return Optional.ofNullable(waiting.get(player));
    }

    public List<UUID> waitingFor(String server) {
        return waiting.entrySet().stream()
                .filter(entry -> entry.getValue().equals(server))
                .map(Map.Entry::getKey)
                .toList();
    }

    public Set<UUID> all() {
        return Set.copyOf(waiting.keySet());
    }

    public Map<UUID, String> snapshot() {
        return Map.copyOf(waiting);
    }

    public Map<String, Integer> countsByServer() {
        Map<String, Integer> counts = new HashMap<>();
        for (String server : waiting.values()) {
            counts.merge(server, 1, Integer::sum);
        }
        return counts;
    }

    /** Drops players waiting for servers that are no longer monitored (e.g. after config reload). */
    public void retainServers(Set<String> monitoredServers) {
        waiting.entrySet().removeIf(entry -> !monitoredServers.contains(entry.getValue()));
    }
}
