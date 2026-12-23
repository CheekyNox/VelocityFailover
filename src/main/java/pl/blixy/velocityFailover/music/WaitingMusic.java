package pl.blixy.velocityFailover.music;

import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.sound.Sound;
import pl.blixy.velocityFailover.config.FailoverConfig;
import pl.blixy.velocityFailover.reconnect.WaitingPlayers;
import pl.blixy.velocityFailover.server.ServerState;
import pl.blixy.velocityFailover.server.ServerStates;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plays a loaded {@link NbsSong} to players currently waiting on limbo, with an independent tick cursor
 * per player. Smoothly fades volume out once their server enters {@link ServerState#RECOVERY} so the
 * track never cuts off abruptly during reconnect.
 */
public final class WaitingMusic implements Runnable {

    private final ProxyServer proxy;
    private final FailoverConfig config;
    private final WaitingPlayers waiting;
    private final ServerStates states;
    private final NbsSong song;
    private final Sound.Source source;
    private final float masterVolume;
    private final boolean loop;
    private final float fadeStep;
    private final Map<UUID, Integer> cursors = new ConcurrentHashMap<>();
    private final Map<UUID, Float> gains = new ConcurrentHashMap<>();

    public WaitingMusic(ProxyServer proxy, FailoverConfig config, WaitingPlayers waiting, ServerStates states,
                        NbsSong song, Sound.Source source, float masterVolume, boolean loop, Duration fadeOut) {
        this.proxy = proxy;
        this.config = config;
        this.waiting = waiting;
        this.states = states;
        this.song = song;
        this.source = source;
        this.masterVolume = masterVolume;
        this.loop = loop;
        long fadeMs = fadeOut.toMillis();
        this.fadeStep = fadeMs <= 0 ? 1.0f : Math.min(1.0f, (float) song.tickInterval().toMillis() / fadeMs);
    }

    @Override
    public void run() {
        if (waiting.isEmpty() || masterVolume <= 0.0f) {
            cursors.clear();
            gains.clear();
            return;
        }

        Map<UUID, String> snapshot = waiting.snapshot();
        cursors.keySet().retainAll(snapshot.keySet());
        gains.keySet().retainAll(snapshot.keySet());

        for (Map.Entry<UUID, String> entry : snapshot.entrySet()) {
            UUID uuid = entry.getKey();
            String server = entry.getValue();
            proxy.getPlayer(uuid).filter(config::isLimbo).ifPresent(player -> {
                boolean recovering = states.state(server) == ServerState.RECOVERY;
                float gain = gains.compute(uuid, (_, current) -> {
                    float value = current != null ? current : 1.0f;
                    return recovering ? Math.max(0.0f, value - fadeStep) : Math.min(1.0f, value + fadeStep);
                });

                if (gain <= 0.001f) {
                    return;
                }

                int tick = cursors.getOrDefault(uuid, 0);
                if (tick > song.length()) {
                    if (!loop) {
                        return;
                    }
                    tick = song.loopStartTick();
                }

                float effectiveVolume = masterVolume * gain;
                List<NbsSong.Note> notes = song.notesAt(tick);
                for (NbsSong.Note note : notes) {
                    player.playSound(note.toSound(source, effectiveVolume), Sound.Emitter.self());
                }

                cursors.put(uuid, tick + 1);
            });
        }
    }
}
