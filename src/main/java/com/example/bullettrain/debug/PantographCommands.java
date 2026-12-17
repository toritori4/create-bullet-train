package com.example.bullettrain.debug;

import com.example.bullettrain.bridge.cee.CeeCircuitBridge;
import com.example.bullettrain.control.Phase0aOrchestrator;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Registers pantograph control &amp; verification commands under {@code /btdebug panto ...}:
 * <ul>
 *   <li>{@code /btdebug panto raise}</li>
 *   <li>{@code /btdebug panto lower}</li>
 *   <li>{@code /btdebug panto toggle}</li>
 *   <li>{@code /btdebug panto auto_lower <true|false>}</li>
 *   <li>{@code /btdebug panto status}</li>
 * </ul>
 */
public final class PantographCommands {
    private final Phase0aOrchestrator orchestrator;

    public PantographCommands(Phase0aOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    public void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(
                Commands.literal("btdebug")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("panto")
                                .then(Commands.literal("raise")
                                        .executes(ctx -> {
                                            int n = orchestrator.setConsistPantoCommandAll(CeeCircuitBridge.ConsistPantoCommand.AUTO_RAISE);
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Panto] Set command=AUTO_RAISE for " + n + " consist(s)."),
                                                    true
                                            );
                                            return Math.max(1, n);
                                        }))
                                .then(Commands.literal("lower")
                                        .executes(ctx -> {
                                            int n = orchestrator.setConsistPantoCommandAll(CeeCircuitBridge.ConsistPantoCommand.FORCE_LOWER);
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Panto] Set command=FORCE_LOWER for " + n + " consist(s)."),
                                                    true
                                            );
                                            return Math.max(1, n);
                                        }))
                                .then(Commands.literal("toggle")
                                        .executes(ctx -> {
                                            String summary = orchestrator.toggleConsistPantoCommandAll();
                                            ctx.getSource().sendSuccess(
                                                    () -> Component.literal("[Panto] Toggled: " + summary),
                                                    true
                                            );
                                            return 1;
                                        }))
                                .then(Commands.literal("auto_lower")
                                        .then(Commands.argument("enabled", BoolArgumentType.bool())
                                                .executes(ctx -> {
                                                    boolean enabled = BoolArgumentType.getBool(ctx, "enabled");
                                                    orchestrator.ceeBridge().setAutoLowerOverride(enabled);
                                                    ctx.getSource().sendSuccess(
                                                            () -> Component.literal("[Panto] Non-electrified auto_lower set to " + enabled),
                                                            true
                                                    );
                                                    return 1;
                                                })))
                                .then(Commands.literal("status")
                                        .executes(ctx -> {
                                            String status = orchestrator.formatPantographStatusSummary();
                                            ctx.getSource().sendSuccess(() -> Component.literal(status), false);
                                            return 1;
                                        })))
        );
    }
}
