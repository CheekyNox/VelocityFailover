package pl.blixy.velocityFailover.server;

import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import pl.blixy.velocityFailover.config.FailoverConfig;
import pl.blixy.velocityFailover.reconnect.Failover;

import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;

/** Pings servers that are offline or recovering, skipping any server that already has a ping in flight. */
public final class RecoveryMonitor implements Runnable {

    private final ProxyServer proxy;
    private final FailoverConfig config;
    private final ServerStates states;
    private final Failover failover;

    public RecoveryMonitor(ProxyServer proxy, FailoverConfig config, ServerStates states, Failover failover) {
        this.proxy = proxy;
        this.config = config;
        this.states = states;
        this.failover = failover;
    }

    @Override
    public void run() {
        for (String name : states.needingPing()) {
            OptionalLong generation = states.tryBeginPing(name);
            if (generation.isEmpty()) {
                continue;
            }
            long expectedGeneration = generation.getAsLong();

            RegisteredServer server = proxy.getServer(name).orElse(null);
            if (server == null) {
                handleOutcome(name, states.recordPing(name, expectedGeneration, false));
                continue;
            }

            try {
                server.ping()
                        .orTimeout(config.recovery().pingTimeout().toMillis(), TimeUnit.MILLISECONDS)
                        .whenComplete((_, error) ->
                                handleOutcome(name, states.recordPing(name, expectedGeneration, error == null)));
            } catch (RuntimeException e) {
                handleOutcome(name, states.recordPing(name, expectedGeneration, false));
            }
        }
    }

    private void handleOutcome(String name, ServerStates.PingOutcome outcome) {
        switch (outcome) {
            case ENTERED_RECOVERY -> failover.serverRecovering(name);
            case BACK_OFFLINE -> failover.serverDroppedDuringRecovery(name);
            case UNCHANGED -> {}
        }
    }
}
