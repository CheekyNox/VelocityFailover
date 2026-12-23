package pl.blixy.velocityFailover;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import org.slf4j.Logger;
import pl.blixy.velocityFailover.command.ReloadCommand;
import pl.blixy.velocityFailover.command.StatusCommand;
import pl.blixy.velocityFailover.config.ConfigLoader;
import pl.blixy.velocityFailover.config.FailoverConfig;
import pl.blixy.velocityFailover.listener.FailoverListener;
import pl.blixy.velocityFailover.music.NbsSong;
import pl.blixy.velocityFailover.music.WaitingMusic;
import pl.blixy.velocityFailover.reconnect.Failover;
import pl.blixy.velocityFailover.reconnect.WaitingActionBar;
import pl.blixy.velocityFailover.reconnect.WaitingPlayers;
import pl.blixy.velocityFailover.reconnect.WaitingTitles;
import pl.blixy.velocityFailover.server.RecoveryMonitor;
import pl.blixy.velocityFailover.server.ServerState;
import pl.blixy.velocityFailover.server.ServerStates;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Keeps players on the network through a backend crash: a shutdown kick parks them on limbo, the
 * server is pinged until it answers, then they are moved back one at a time. {@code /failoverreload}
 * loads the new config first and only swaps runtime state if loading succeeds, preserving waiting players
 * and offline server tracking.
 */
@Plugin(id = "velocityfailover", name = "VelocityFailover", version = BuildConstants.VERSION, url = "blixy.pl", authors = "blixy77")
public final class VelocityFailover {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final List<ScheduledTask> tasks = new ArrayList<>();
    private final WaitingPlayers waiting = new WaitingPlayers();
    private FailoverConfig activeConfig;
    private ServerStates activeStates;
    private Failover activeFailover;
    private FailoverListener listener;

    @Inject
    public VelocityFailover(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onInitialize(ProxyInitializeEvent event) {
        FailoverConfig config = loadConfig();
        if (config != null) {
            start(config, Map.of());
        }
        CommandManager commands = proxy.getCommandManager();
        commands.register(commands.metaBuilder("failoverreload").plugin(this).build(), new ReloadCommand(this));
        commands.register(commands.metaBuilder("failoverstatus").plugin(this).build(), new StatusCommand(this));
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        stop();
    }

    public synchronized boolean reload() {
        FailoverConfig nextConfig = loadConfig();
        if (nextConfig == null) {
            return false;
        }

        Map<String, ServerState> previousStates = activeStates != null ? activeStates.snapshot() : Map.of();
        stop();
        waiting.retainServers(nextConfig.servers());
        start(nextConfig, previousStates);
        logger.info("[Failover] Configuration reloaded.");
        return true;
    }

    public synchronized StatusSnapshot statusSnapshot() {
        if (activeConfig == null || activeStates == null) {
            return null;
        }
        return new StatusSnapshot(
                activeConfig.limbo(),
                proxy.getServer(activeConfig.limbo()).isPresent(),
                activeStates.snapshot(),
                waiting.countsByServer());
    }

    public record StatusSnapshot(String limbo, boolean limboRegistered, Map<String, ServerState> states,
                                 Map<String, Integer> waitingCounts) {}

    private FailoverConfig loadConfig() {
        try {
            return ConfigLoader.load(dataDirectory);
        } catch (IOException | RuntimeException e) {
            logger.error("[Failover] Failed to load config!", e);
            return null;
        }
    }

    private void start(FailoverConfig config, Map<String, ServerState> previousStates) {
        if (config.servers().isEmpty()) {
            logger.warn("[Failover] No monitored servers configured. Plugin disabled.");
            activeConfig = null;
            activeStates = null;
            return;
        }

        if (proxy.getServer(config.limbo()).isEmpty()) {
            logger.warn("[Failover] Limbo server '{}' is not registered in velocity.toml!", config.limbo());
        }

        logger.info("[Failover] Monitoring {} servers, limbo: {}", config.servers().size(), config.limbo());
        activeConfig = config;
        activeStates = new ServerStates(config.servers(), config.recovery().pingsToReady(), logger, previousStates);
        activeFailover = new Failover(this, proxy, logger, config, activeStates, waiting);

        listener = new FailoverListener(proxy, config, activeStates, waiting, activeFailover);
        proxy.getEventManager().register(this, listener);
        tasks.add(proxy.getScheduler().buildTask(this, new RecoveryMonitor(proxy, config, activeStates, activeFailover))
                .repeat(config.recovery().pingInterval())
                .schedule());
        tasks.add(proxy.getScheduler().buildTask(this, new WaitingActionBar(proxy, config, waiting))
                .repeat(config.actionBar().interval())
                .schedule());
        tasks.add(proxy.getScheduler().buildTask(this, new WaitingTitles(proxy, config, waiting, activeStates))
                .repeat(config.titleAnimation().interval())
                .schedule());
        scheduleMusic(config);
    }

    private void scheduleMusic(FailoverConfig config) {
        FailoverConfig.Music music = config.music();
        if (music.file().isEmpty() || music.volume() <= 0.0f) {
            return;
        }

        Path baseDir = dataDirectory.toAbsolutePath().normalize();
        Path songPath = baseDir.resolve(music.file()).normalize();
        if (!songPath.startsWith(baseDir)) {
            logger.warn("[Failover] Ignoring music file outside plugin directory: {}", music.file());
            return;
        }
        if (!java.nio.file.Files.isRegularFile(songPath)) {
            logger.warn("[Failover] Music file not found: {}", songPath);
            return;
        }

        try {
            NbsSong song = NbsSong.load(songPath);
            logger.info("[Failover] Loaded NBS music '{}' ({} ticks, {} ms/tick)",
                    song.name().isBlank() ? music.file() : song.name(), song.length(), song.tickInterval().toMillis());
            tasks.add(proxy.getScheduler().buildTask(this,
                            new WaitingMusic(proxy, config, waiting, activeStates, song,
                                    music.source(), music.volume(), music.loop(), music.fadeOut()))
                    .repeat(song.tickInterval())
                    .schedule());
        } catch (IOException | RuntimeException e) {
            logger.error("[Failover] Failed to load NBS music '{}'", songPath, e);
        }
    }

    private void stop() {
        tasks.forEach(ScheduledTask::cancel);
        tasks.clear();
        if (activeFailover != null) {
            activeFailover.shutdown();
            activeFailover = null;
        }
        // Only the failover listener: unregistering everything of the plugin would drop the shutdown handler too.
        if (listener != null) {
            proxy.getEventManager().unregisterListener(this, listener);
            listener = null;
        }
    }
}
