package pl.blixy.velocityFailover.command;

import com.velocitypowered.api.command.SimpleCommand;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import pl.blixy.velocityFailover.VelocityFailover;

/** {@code /failoverreload}: re-reads config.yml and restarts the failover with it. */
public final class ReloadCommand implements SimpleCommand {

    public static final String PERMISSION = "velocityfailover.reload";

    private static final Component RELOADED = MiniMessage.miniMessage().deserialize("<green>[Failover] Configuration reloaded successfully.");
    private static final Component FAILED = MiniMessage.miniMessage().deserialize("<red>[Failover] Failed to reload configuration. Check console for details.");

    private final VelocityFailover plugin;

    public ReloadCommand(VelocityFailover plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        boolean ok = plugin.reload();
        invocation.source().sendMessage(ok ? RELOADED : FAILED);
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission(PERMISSION);
    }
}
