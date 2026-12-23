package pl.blixy.velocityFailover.listener;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import pl.blixy.velocityFailover.config.FailoverConfig;
import pl.blixy.velocityFailover.reconnect.Failover;
import pl.blixy.velocityFailover.reconnect.WaitingPlayers;
import pl.blixy.velocityFailover.server.ServerStates;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The proxy events the failover runs on: a shutdown kick flags the server and parks the player on limbo,
 * a join to a flagged server is refused (with per-player cooldown), and a player who leaves or wanders off
 * limbo stops waiting.
 */
public final class FailoverListener {

    /** Ahead of hub and fallback plugins, so the crash is noticed before anyone else routes the player. */
    private static final short EARLY = 100;

    /** Behind default-priority fallback plugins, so our limbo redirect is not overwritten on a real crash. */
    private static final short LATE = -100;

    private final ProxyServer proxy;
    private final FailoverConfig config;
    private final ServerStates states;
    private final WaitingPlayers waiting;
    private final Failover failover;
    private final List<String> lowerKeywords;
    private final Map<UUID, Long> lastBlockedNotice = new ConcurrentHashMap<>();

    public FailoverListener(ProxyServer proxy, FailoverConfig config, ServerStates states, WaitingPlayers waiting, Failover failover) {
        this.proxy = proxy;
        this.config = config;
        this.states = states;
        this.waiting = waiting;
        this.failover = failover;
        this.lowerKeywords = config.shutdownKeywords().stream()
                .map(keyword -> keyword.toLowerCase(Locale.ROOT))
                .toList();
    }

    @Subscribe(priority = EARLY)
    public void onKickDetect(KickedFromServerEvent event) {
        String server = event.getServer().getServerInfo().getName();
        if (!states.isMonitored(server) || !isShutdown(event)) {
            return;
        }

        if (states.markOffline(server)) {
            failover.serverDown(server);
        }
    }

    @Subscribe(priority = LATE)
    public void onKickRedirect(KickedFromServerEvent event) {
        String server = event.getServer().getServerInfo().getName();
        if (!states.isMonitored(server) || !isShutdown(event)) {
            return;
        }

        RegisteredServer limbo = proxy.getServer(config.limbo()).orElse(null);
        if (limbo == null) {
            return;
        }

        UUID uuid = event.getPlayer().getUniqueId();
        boolean added = waiting.add(uuid, server);
        event.setResult(KickedFromServerEvent.RedirectPlayer.create(
                limbo, FailoverConfig.withServer(config.messages().sentToLimbo(), config.displayName(server))));
        if (added && !config.sounds().repeatWaiting()) {
            config.sounds().waiting().ifPresent(sound -> event.getPlayer().playSound(sound, Sound.Emitter.self()));
        }
    }

    @Subscribe(priority = EARLY)
    public void onPreConnect(ServerPreConnectEvent event) {
        String server = event.getResult().getServer().map(target -> target.getServerInfo().getName()).orElse(null);
        if (server == null || !states.isMonitored(server) || states.isAvailable(server)) {
            return;
        }

        UUID uuid = event.getPlayer().getUniqueId();
        // The transfer back to the server the player is waiting for is the one connection a flagged server takes.
        if (waiting.serverOf(uuid).filter(server::equals).isPresent()) {
            return;
        }

        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        if (shouldNotifyBlocked(uuid)) {
            config.messages().connectionBlocked().send(event.getPlayer(), config.displayName(server));
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        waiting.remove(uuid);
        lastBlockedNotice.remove(uuid);
    }

    /** A waiting player who ends up anywhere but limbo or their own server has moved on and is no longer brought back. */
    @Subscribe
    public void onServerConnected(ServerConnectedEvent event) {
        UUID player = event.getPlayer().getUniqueId();
        String server = event.getServer().getServerInfo().getName();
        if (server.equals(config.limbo())) {
            return;
        }

        waiting.serverOf(player).filter(expected -> !expected.equals(server)).ifPresent(_ -> waiting.remove(player));
    }

    private boolean isShutdown(KickedFromServerEvent event) {
        String reason = event.getServerKickReason().map(PlainTextComponentSerializer.plainText()::serialize).orElse(null);
        if (reason == null || reason.isBlank()) {
            return false;
        }
        String lower = reason.toLowerCase(Locale.ROOT);
        return lowerKeywords.stream().anyMatch(lower::contains);
    }

    private boolean shouldNotifyBlocked(UUID uuid) {
        long cooldownMs = config.messages().blockedCooldown().toMillis();
        if (cooldownMs <= 0) {
            return true;
        }
        long now = System.currentTimeMillis();
        Long previous = lastBlockedNotice.get(uuid);
        if (previous != null && now - previous < cooldownMs) {
            return false;
        }
        lastBlockedNotice.put(uuid, now);
        return true;
    }
}
