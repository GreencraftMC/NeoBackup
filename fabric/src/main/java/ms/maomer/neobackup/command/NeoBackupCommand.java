package ms.maomer.neobackup.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import ms.maomer.neobackup.NeoBackup;
import ms.maomer.neobackup.backup.BackupScheduler;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.RejectedExecutionException;

public class NeoBackupCommand {
    private static final Logger LOGGER = LogManager.getLogger("NeoBackup");

    private NeoBackupCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("neobackup")
            .requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
            .then(Commands.literal("backup")
                .executes(NeoBackupCommand::forceBackup)
            )
            .then(Commands.literal("reload")
                .executes(NeoBackupCommand::reloadConfig)
            )
        );
    }

    private static int forceBackup(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        source.sendSuccess(() -> Component.literal("[NeoBackup] ").withStyle(ChatFormatting.GOLD)
            .append(Component.literal("Starting backup...").withStyle(ChatFormatting.YELLOW)), true);

        BackupScheduler scheduler = NeoBackup.getInstance().getScheduler();
        if (scheduler == null) {
            source.sendSuccess(() -> Component.literal("[NeoBackup] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal("Scheduler not initialized").withStyle(ChatFormatting.RED)), true);
            return 0;
        }

        scheduler.forceBackup().whenComplete((v, t) -> {
            try {
                source.getServer().executeIfPossible(() -> {
                    if (t == null) {
                        source.sendSuccess(() -> Component.literal("[NeoBackup] ").withStyle(ChatFormatting.GOLD)
                            .append(Component.literal("Backup completed!").withStyle(ChatFormatting.GREEN)), true);
                    } else {
                        String message = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                        source.sendSuccess(() -> Component.literal("[NeoBackup] ").withStyle(ChatFormatting.GOLD)
                            .append(Component.literal("Backup failed: " + message).withStyle(ChatFormatting.RED)), true);
                    }
                });
            } catch (RejectedExecutionException e) {
                LOGGER.warn("[NeoBackup] Server stopped before backup result could be reported");
            }
        });

        return Command.SINGLE_SUCCESS;
    }

    private static int reloadConfig(CommandContext<CommandSourceStack> context) {
        CommandSourceStack source = context.getSource();
        BackupScheduler scheduler = NeoBackup.getInstance().getScheduler();
        if (scheduler == null) {
            source.sendFailure(Component.literal("[NeoBackup] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal("Scheduler not initialized").withStyle(ChatFormatting.RED)));
            return 0;
        }

        source.sendSuccess(() -> Component.literal("[NeoBackup] ").withStyle(ChatFormatting.GOLD)
            .append(Component.literal("Reloading config...").withStyle(ChatFormatting.YELLOW)), true);

        try {
            scheduler.reload();
            source.sendSuccess(() -> Component.literal("[NeoBackup] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal("Config reloaded!").withStyle(ChatFormatting.GREEN)), true);
            return Command.SINGLE_SUCCESS;
        } catch (Exception e) {
            LOGGER.error("[NeoBackup] Failed to reload config: " + e.getMessage(), e);
            String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            source.sendFailure(Component.literal("[NeoBackup] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal("Config reload failed: " + message).withStyle(ChatFormatting.RED)));
            return 0;
        }
    }
}
