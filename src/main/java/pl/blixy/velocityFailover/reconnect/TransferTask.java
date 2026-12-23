package pl.blixy.velocityFailover.reconnect;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import pl.blixy.velocityFailover.config.FailoverConfig;
import pl.blixy.velocityFailover.server.ServerState;
import pl.blixy.velocityFailover.server.ServerStates;

import java.util.Collection;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Moves one waiting player per run back to a recovered server, so a fresh server is never hit by the
 * whole limbo at once. Skips departed players without wasting a tick, retries transient failures, and
 * marks the server online only once every player transfer has completed.
 */
final class TransferTask implements Consumer<ScheduledTask> {

    private static final int MAX_ATTEMPTS = 3;

    private final ProxyServer proxy;
    private final Logger logger;
    private final FailoverConfig config;
    private final ServerStates states;
    private final WaitingPlayers waiting;
    private final RegisteredServer server;
    private final long expectedGeneration;
    private final Deque<UUID> queue;
    private final Map<UUID, Integer> attempts = new ConcurrentHashMap<>();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final Runnable onFinish;

    TransferTask(ProxyServer proxy, Logger logger, FailoverConfig config, ServerStates states, WaitingPlayers waiting,
                 RegisteredServer server, long expectedGeneration, Collection<UUID> players, Runnable onFinish) {
        this.proxy = proxy;
        this.logger = logger;
        this.config = config;
        this.states = states;
        this.waiting = waiting;
        this.server = server;
        this.expectedGeneration = expectedGeneration;
        this.queue = new ConcurrentLinkedDeque<>(players);
        this.onFinish = onFinish;
    }

    @Override
    public void accept(ScheduledTask task) {
        String name = server.getServerInfo().getName();
        if (states.state(name) != ServerState.RECOVERY || states.generation(name) != expectedGeneration) {
            logger.warn("[Failover] Server {} left expected RECOVERY cycle during transfer, cancelling", name);
            cancel(task);
            return;
        }

        Player next = pollNextLimboPlayer();
        if (next == null) {
            if (inFlight.get() == 0 && queue.isEmpty()) {
                cancel(task);
                states.markOnline(name, expectedGeneration);
            }
            return;
        }

        UUID uuid = next.getUniqueId();
        int attempt = attempts.merge(uuid, 1, Integer::sum);
        inFlight.incrementAndGet();

        next.createConnectionRequest(server).connect().whenComplete((result, error) -> {
            try {
                boolean success = error == null && result != null && result.isSuccessful();
                if (success) {
                    waiting.remove(uuid);
                    attempts.remove(uuid);
                    next.sendActionBar(Component.empty());
                    next.resetTitle();
                    next.sendMessage(FailoverConfig.withServer(config.messages().reconnecting(), config.displayName(name)));
                    return;
                }

                String reason = error != null ? error.getMessage() : (result != null ? result.getStatus().name() : "unknown");
                logger.warn("[Failover] Failed to transfer {} to {} (attempt {}/{}): {}",
                        next.getUsername(), name, attempt, MAX_ATTEMPTS, reason);

                boolean canRetry = attempt < MAX_ATTEMPTS
                        && next.isActive()
                        && config.isLimbo(next)
                        && states.state(name) == ServerState.RECOVERY
                        && states.generation(name) == expectedGeneration;
                if (canRetry) {
                    queue.addLast(uuid);
                } else {
                    waiting.remove(uuid);
                    attempts.remove(uuid);
                    next.sendActionBar(Component.empty());
                    next.resetTitle();
                }
            } finally {
                inFlight.decrementAndGet();
            }
        });
    }

    private Player pollNextLimboPlayer() {
        while (true) {
            UUID uuid = queue.pollFirst();
            if (uuid == null) {
                return null;
            }
            Player player = proxy.getPlayer(uuid).orElse(null);
            if (player != null && config.isLimbo(player)) {
                return player;
            }
            // Gone, or already somewhere else on their own: nothing to bring back.
            waiting.remove(uuid);
            attempts.remove(uuid);
        }
    }

    private void cancel(ScheduledTask task) {
        task.cancel();
        onFinish.run();
    }
}
