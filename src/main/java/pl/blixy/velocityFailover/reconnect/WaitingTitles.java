package pl.blixy.velocityFailover.reconnect;

import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.title.Title;
import pl.blixy.velocityFailover.config.FailoverConfig;
import pl.blixy.velocityFailover.server.ServerState;
import pl.blixy.velocityFailover.server.ServerStates;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps an animated title visible while players wait, switching frames when their server starts recovering.
 * Tracks frame progress per player so every player starts animations at frame 0 and resets on phase change.
 */
public final class WaitingTitles implements Runnable {

    private final ProxyServer proxy;
    private final FailoverConfig config;
    private final WaitingPlayers waiting;
    private final ServerStates states;
    private final Map<UUID, FrameCursor> cursors = new ConcurrentHashMap<>();

    public WaitingTitles(ProxyServer proxy, FailoverConfig config, WaitingPlayers waiting, ServerStates states) {
        this.proxy = proxy;
        this.config = config;
        this.waiting = waiting;
        this.states = states;
    }

    @Override
    public void run() {
        if (waiting.isEmpty()) {
            cursors.clear();
            return;
        }

        List<Title> waitingFrames = config.titleAnimation().waitingFrames();
        List<Title> connectingFrames = config.titleAnimation().connectingFrames();
        Map<UUID, String> snapshot = waiting.snapshot();

        // Drop cursors for players who are no longer waiting.
        cursors.keySet().retainAll(snapshot.keySet());

        for (Map.Entry<UUID, String> entry : snapshot.entrySet()) {
            UUID uuid = entry.getKey();
            String server = entry.getValue();
            proxy.getPlayer(uuid).filter(config::isLimbo).ifPresent(player -> {
                boolean connecting = states.state(server) == ServerState.RECOVERY;
                List<Title> frames = connecting ? connectingFrames : waitingFrames;
                if (frames.isEmpty()) {
                    player.resetTitle();
                    cursors.remove(uuid);
                    return;
                }

                FrameCursor cursor = cursors.compute(uuid, (_, current) -> {
                    if (current == null || current.connecting != connecting) {
                        return new FrameCursor(connecting, 0);
                    }
                    return new FrameCursor(connecting, (current.index + 1) % frames.size());
                });

                player.showTitle(FailoverConfig.withServer(frames.get(cursor.index % frames.size()), config.displayName(server)));
                if (!connecting && config.sounds().repeatWaiting()) {
                    config.sounds().waiting().ifPresent(sound -> player.playSound(sound, Sound.Emitter.self()));
                }
            });
        }
    }

    private record FrameCursor(boolean connecting, int index) {}
}
