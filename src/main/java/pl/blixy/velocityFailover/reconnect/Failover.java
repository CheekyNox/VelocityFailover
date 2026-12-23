package pl.blixy.velocityFailover.reconnect;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import net.kyori.adventure.sound.Sound;
import org.slf4j.Logger;
import pl.blixy.velocityFailover.VelocityFailover;
import pl.blixy.velocityFailover.config.FailoverConfig;
import pl.blixy.velocityFailover.server.ServerState;
import pl.blixy.velocityFailover.server.ServerStates;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What happens around a crash: once a server is down, the players still on it are swept to limbo; once
 * it is back, they are returned one at a time after the grace period. All scheduled tasks are tracked
 * so reloads, shutdowns, and mid-recovery crashes never leave stale tasks running.
 */
public final class Failover {

    /** How long the kick that flagged the crash gets to redirect players itself before the sweep looks for stragglers. */
    private static final Duration REDIRECT_SETTLE = Duration.ofMillis(500);

    private final VelocityFailover plugin;
    private final ProxyServer proxy;
    private final Logger logger;
    private final FailoverConfig config;
    private final ServerStates states;
    private final WaitingPlayers waiting;
    private final Map<String, ScheduledTask> pendingSweeps = new ConcurrentHashMap<>();
    private final Map<String, ScheduledTask> pendingTransfers = new ConcurrentHashMap<>();
    private volatile boolean stopped;

    public Failover(VelocityFailover plugin, ProxyServer proxy, Logger logger, FailoverConfig config, ServerStates states, WaitingPlayers waiting) {
        this.plugin = plugin;
        this.proxy = proxy;
        this.logger = logger;
        this.config = config;
        this.states = states;
        this.waiting = waiting;
    }

    public void serverDown(String server) {
        if (stopped) {
            return;
        }
        long expectedGeneration = states.generation(server);
        ScheduledTask task = proxy.getScheduler().buildTask(plugin, () -> {
            pendingSweeps.remove(server);
            sweep(server, expectedGeneration);
        }).delay(REDIRECT_SETTLE).schedule();
        cancelAndReplace(pendingSweeps, server, task);
    }

    /** The grace period lets the server load its plugins before the first player arrives. */
    public void serverRecovering(String server) {
        if (stopped) {
            return;
        }
        long expectedGeneration = states.generation(server);
        Duration gracePeriod = config.recovery().gracePeriod();
        Duration connectingDelay = config.titleAnimation().connectingDelay();
        Duration delay = gracePeriod.compareTo(connectingDelay) >= 0 ? gracePeriod : connectingDelay;
        config.sounds().connecting().ifPresent(sound -> waiting.waitingFor(server).forEach(uuid ->
                proxy.getPlayer(uuid).filter(config::isLimbo)
                        .ifPresent(player -> player.playSound(sound, Sound.Emitter.self()))));
        ScheduledTask task = proxy.getScheduler().buildTask(plugin, () -> startTransfer(server, expectedGeneration))
                .delay(delay)
                .schedule();
        cancelAndReplace(pendingTransfers, server, task);
    }

    public void serverDroppedDuringRecovery(String server) {
        ScheduledTask task = pendingTransfers.remove(server);
        if (task != null) {
            task.cancel();
        }
    }

    public void shutdown() {
        stopped = true;
        pendingSweeps.values().forEach(ScheduledTask::cancel);
        pendingSweeps.clear();
        pendingTransfers.values().forEach(ScheduledTask::cancel);
        pendingTransfers.clear();
    }

    private void sweep(String name, long expectedGeneration) {
        if (stopped || states.state(name) != ServerState.OFFLINE || states.generation(name) != expectedGeneration) {
            return;
        }

        RegisteredServer server = proxy.getServer(name).orElse(null);
        RegisteredServer limbo = proxy.getServer(config.limbo()).orElse(null);
        if (server == null) {
            return;
        }
        if (limbo == null) {
            logger.error("[Failover] CRITICAL: Limbo server '{}' not found! Cannot redirect players.", config.limbo());
            return;
        }

        for (Player player : server.getPlayersConnected()) {
            UUID uuid = player.getUniqueId();
            if (!waiting.add(uuid, name)) {
                continue;
            }

            player.createConnectionRequest(limbo).connect().whenComplete((result, error) -> {
                if (error != null || result == null || !result.isSuccessful()) {
                    waiting.remove(uuid);
                    String reason = error != null ? error.getMessage() : (result != null ? result.getStatus().name() : "unknown");
                    logger.warn("[Failover] Failed to move player {} to limbo: {}", player.getUsername(), reason);
                    return;
                }
                player.sendMessage(FailoverConfig.withServer(config.messages().sentToLimbo(), config.displayName(name)));
                if (!config.sounds().repeatWaiting()) {
                    config.sounds().waiting().ifPresent(sound -> player.playSound(sound, Sound.Emitter.self()));
                }
            });
        }
    }

    private void startTransfer(String name, long expectedGeneration) {
        pendingTransfers.remove(name);
        if (stopped || states.state(name) != ServerState.RECOVERY || states.generation(name) != expectedGeneration) {
            logger.info("[Failover] Server {} no longer in expected RECOVERY cycle, aborting transfer", name);
            return;
        }

        RegisteredServer server = proxy.getServer(name).orElse(null);
        if (server == null) {
            states.markOnline(name, expectedGeneration);
            return;
        }

        List<UUID> players = waiting.waitingFor(name);
        if (players.isEmpty()) {
            logger.info("[Failover] No players to transfer back to {}", name);
            states.markOnline(name, expectedGeneration);
            return;
        }

        logger.info("[Failover] Starting gradual transfer of {} players to {}", players.size(), name);
        TransferTask transferTask = new TransferTask(
                proxy, logger, config, states, waiting, server, expectedGeneration, players,
                () -> pendingTransfers.remove(name));
        ScheduledTask scheduled = proxy.getScheduler().buildTask(plugin, transferTask)
                .repeat(config.recovery().transferInterval())
                .schedule();
        cancelAndReplace(pendingTransfers, name, scheduled);
    }

    private static void cancelAndReplace(Map<String, ScheduledTask> map, String server, ScheduledTask next) {
        ScheduledTask previous = map.put(server, next);
        if (previous != null && previous != next) {
            previous.cancel();
        }
    }
}
