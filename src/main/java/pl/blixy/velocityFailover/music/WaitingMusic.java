package pl.blixy.velocityFailover.music;

import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.sound.Sound;
import pl.blixy.velocityFailover.config.FailoverConfig;
import pl.blixy.velocityFailover.reconnect.WaitingPlayers;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plays a loaded {@link NbsSong} to players currently waiting on limbo, with an independent tick cursor
 * per player so everyone hears the track from the start and stops immediately on reconnect or disconnect.
 */
public final class WaitingMusic implements Runnable {

    private final ProxyServer proxy;
    private final FailoverConfig config;
    private final WaitingPlayers waiting;
    private final NbsSong song;
    private final Sound.Source source;
    private final float masterVolume;
    private final boolean loop;
    private final Map<UUID, Integer> cursors = new ConcurrentHashMap<>();

    public WaitingMusic(ProxyServer proxy, FailoverConfig config, WaitingPlayers waiting,
                        NbsSong song, Sound.Source source, float masterVolume, boolean loop) {
        this.proxy = proxy;
        this.config = config;
        this.waiting = waiting;
        this.song = song;
        this.source = source;
        this.masterVolume = masterVolume;
        this.loop = loop;
    }

    @Override
    public void run() {
        if (waiting.isEmpty() || masterVolume <= 0.0f) {
            cursors.clear();
            return;
        }

        Map<UUID, String> snapshot = waiting.snapshot();
        cursors.keySet().retainAll(snapshot.keySet());

        for (UUID uuid : snapshot.keySet()) {
            proxy.getPlayer(uuid).filter(config::isLimbo).ifPresent(player -> {
                int tick = cursors.getOrDefault(uuid, 0);
                if (tick > song.length()) {
                    if (!loop) {
                        return;
                    }
                    tick = song.loopStartTick();
                }

                List<NbsSong.Note> notes = song.notesAt(tick);
                for (NbsSong.Note note : notes) {
                    player.playSound(note.toSound(source, masterVolume), Sound.Emitter.self());
                }

                cursors.put(uuid, tick + 1);
            });
        }
    }
}
