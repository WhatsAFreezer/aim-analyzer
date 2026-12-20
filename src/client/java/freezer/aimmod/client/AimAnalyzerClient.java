package freezer.aimmod.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import freezer.aimmod.client.ui.AimAnalyzerScreen;
import freezer.aimmod.client.ui.AimHudOverlay;
import freezer.aimmod.core.AimModels.MatchGateMode;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.resources.Identifier;
import java.util.Locale;

public class AimAnalyzerClient implements ClientModInitializer {
	public static final String MOD_ID = "aim-analyzer";

	private static KeyMapping openKey;
	private static KeyMapping toggleGateKey;

	@Override
	public void onInitializeClient() {
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
		openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.aim-analyzer.open",
				InputConstants.KEY_K,
				category
		));
		toggleGateKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.aim-analyzer.toggle_gate",
				InputConstants.KEY_F8,
				category
		));

		// Official Fabric HUD layer (compatible with Sodium, ImmediatelyFast, Blur, EvergreenHUD).
		HudElementRegistry.addLast(
				Identifier.fromNamespaceAndPath(MOD_ID, "hud"),
				AimHudOverlay::extract
		);

		// Official system chat, action-bar overlay & title events (compatible with Chatting, immune to player chat trolls).
		ClientReceiveMessageEvents.GAME.register((message, overlay) ->
				AimSessionController.get().onServerMessage(message, overlay)
		);
		ClientReceiveMessageEvents.TITLE.register(message ->
				AimSessionController.get().onServerMessage(message)
		);
		ClientReceiveMessageEvents.SUBTITLE.register(message ->
				AimSessionController.get().onServerMessage(message)
		);

		// Clean shutdown flush of debounced sessions and async I/O executor.
		ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> AimSessionController.get().shutdown());

		// End-of-tick swing completion + keybind handling.
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			AimSessionController ctrl = AimSessionController.get();
			ctrl.onEndClientTick(mc);

			while (openKey.consumeClick()) {
				mc.gui.setScreen(new AimAnalyzerScreen());
			}
			while (toggleGateKey.consumeClick()) {
				Boolean ov = ctrl.toggleF8Override();
				String msg = ov == null ? "§7Aim Analyzer: §fAuto"
						: (ov ? "§7Aim Analyzer: §aForce ON" : "§7Aim Analyzer: §cPaused");
				if (mc.player != null) {
					mc.player.sendOverlayMessage(Component.literal(msg));
				}
			}
		});

		// Client slash command /aim
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
				ClientCommands.literal("aim")
						.executes(ctx -> {
							Minecraft mc = Minecraft.getInstance();
							mc.execute(() -> mc.gui.setScreen(new AimAnalyzerScreen()));
							return 1;
						})
						.then(ClientCommands.literal("hud").executes(ctx -> {
							boolean on = AimSessionController.get().toggleHud();
							ctx.getSource().sendFeedback(Component.literal(
									"§7Aim Analyzer HUD: " + (on ? "§aON" : "§cOFF")
							));
							return 1;
						}))
						.then(ClientCommands.literal("reset").executes(ctx -> {
							AimSessionController.get().startNewSession(null);
							ctx.getSource().sendFeedback(Component.literal("§aStarted new Aim Analyzer session."));
							return 1;
						}))
						.then(ClientCommands.literal("demo").executes(ctx -> {
							AimSessionController.get().generateDemoSession();
							Minecraft mc = Minecraft.getInstance();
							mc.execute(() -> mc.gui.setScreen(new AimAnalyzerScreen()));
							return 1;
						}))
						.then(ClientCommands.literal("coach").executes(ctx -> {
							Minecraft mc = Minecraft.getInstance();
							mc.execute(() -> mc.gui.setScreen(new AimAnalyzerScreen(AimAnalyzerScreen.Tab.COACH)));
							return 1;
						}))
						.then(ClientCommands.literal("calibrate").executes(ctx -> {
							Minecraft mc = Minecraft.getInstance();
							mc.execute(() -> mc.gui.setScreen(AimAnalyzerScreen.openCalibration()));
							return 1;
						}))
						.then(ClientCommands.literal("applysens")
								.then(ClientCommands.argument("pct", IntegerArgumentType.integer(5, 200)).executes(ctx -> {
									int pct = IntegerArgumentType.getInteger(ctx, "pct");
									Minecraft mc = Minecraft.getInstance();
									boolean ok = AimSessionController.get().applySensitivityPct(mc, pct);
									ctx.getSource().sendFeedback(Component.literal(
											ok ? ("§aApplied sensitivity: " + pct + "% (backup saved)") : "§cCould not apply sensitivity."
									));
									return ok ? 1 : 0;
								})))
						.then(ClientCommands.literal("copy").executes(ctx -> {
							Minecraft mc = Minecraft.getInstance();
							AimSessionController ctrl = AimSessionController.get();
							boolean ok = ctrl.copyDiscordSummaryToClipboard(mc, ctrl.getCurrentSession());
							ctx.getSource().sendFeedback(Component.literal(
									ok ? "§aCopied match summary to clipboard." : "§cNo session to copy."
							));
							return ok ? 1 : 0;
						}))
						.then(ClientCommands.literal("mode")
								.executes(ctx -> {
									MatchGateMode mode = AimSessionController.get().cycleMatchGateMode();
									ctx.getSource().sendFeedback(Component.literal("§7Match gate mode: §b" + mode.label()));
									return 1;
								})
								.then(ClientCommands.argument("value", StringArgumentType.word())
										.suggests((ctx, builder) -> {
											builder.suggest("auto");
											builder.suggest("strict");
											builder.suggest("always");
											return builder.buildFuture();
										})
										.executes(ctx -> {
											String val = StringArgumentType.getString(ctx, "value").toLowerCase(Locale.ROOT);
											MatchGateMode mode = switch (val) {
												case "auto", "smart" -> MatchGateMode.SMART_AUTO;
												case "strict", "log" -> MatchGateMode.LOG_STRICT;
												case "always", "on" -> MatchGateMode.ALWAYS_IN_WORLD;
												default -> null;
											};
											if (mode == null) {
												ctx.getSource().sendFeedback(Component.literal("§cUnknown mode. Use: auto, strict, or always."));
												return 0;
											}
											AimSessionController.get().setMatchGateMode(mode);
											ctx.getSource().sendFeedback(Component.literal("§7Match gate mode: §b" + mode.label()));
											return 1;
										})))
		));
	}
}
