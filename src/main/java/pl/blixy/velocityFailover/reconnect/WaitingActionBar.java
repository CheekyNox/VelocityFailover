package pl.blixy.velocityFailover.reconnect;

import com.velocitypowered.api.proxy.ProxyServer;
import net.kyori.adventure.text.Component;
import pl.blixy.velocityFailover.config.FailoverConfig;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Shows the next spinner frame to everyone waiting on limbo; skips all work when nobody is waiting. */
public final class WaitingActionBar implements Runnable {

    private final ProxyServer proxy;
    private final FailoverConfig config;
    private final WaitingPlayers waiting;
    private int frame;

    public WaitingActionBar(ProxyServer proxy, FailoverConfig config, WaitingPlayers waiting) {
        this.proxy = proxy;
        this.config = config;
        this.waiting = waiting;
    }

    @Override
    public void run() {
        List<Component> frames = config.actionBar().frames();
        if (frames.isEmpty() || waiting.isEmpty()) {
            return;
        }

        Component template = frames.get(frame);
        frame = (frame + 1) % frames.size();
        for (Map.Entry<UUID, String> entry : waiting.snapshot().entrySet()) {
            Component message = FailoverConfig.withServer(template, config.displayName(entry.getValue()));
            proxy.getPlayer(entry.getKey()).filter(config::isLimbo).ifPresent(player -> player.sendActionBar(message));
        }
    }
}
