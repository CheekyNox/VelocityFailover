package pl.blixy.velocityFailover.command;

import com.velocitypowered.api.command.SimpleCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import pl.blixy.velocityFailover.VelocityFailover;
import pl.blixy.velocityFailover.server.ServerState;

import java.util.Map;

/** {@code /failoverstatus}: shows limbo availability, monitored server states, and waiting counts. */
public final class StatusCommand implements SimpleCommand {

    public static final String PERMISSION = "velocityfailover.status";

    private final VelocityFailover plugin;

    public StatusCommand(VelocityFailover plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        var snapshot = plugin.statusSnapshot();
        if (snapshot == null) {
            invocation.source().sendMessage(Component.text("[Failover] Plugin is not running.", NamedTextColor.RED));
            return;
        }

        NamedTextColor limboColor = snapshot.limboRegistered() ? NamedTextColor.GREEN : NamedTextColor.RED;
        invocation.source().sendMessage(Component.text("[Failover] Limbo: ", NamedTextColor.GRAY)
                .append(Component.text(snapshot.limbo() + (snapshot.limboRegistered() ? " (online)" : " (NOT FOUND)"), limboColor)));

        for (Map.Entry<String, ServerState> entry : snapshot.states().entrySet()) {
            String server = entry.getKey();
            ServerState state = entry.getValue();
            int waitingCount = snapshot.waitingCounts().getOrDefault(server, 0);
            NamedTextColor stateColor = switch (state) {
                case ONLINE -> NamedTextColor.GREEN;
                case RECOVERY -> NamedTextColor.YELLOW;
                case OFFLINE -> NamedTextColor.RED;
            };
            invocation.source().sendMessage(Component.text(" - " + server + ": ", NamedTextColor.GRAY)
                    .append(Component.text(state.name(), stateColor))
                    .append(Component.text(" (" + waitingCount + " waiting)", NamedTextColor.DARK_GRAY)));
        }
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }
}
