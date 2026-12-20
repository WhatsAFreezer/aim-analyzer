package freezer.aimmod.client.ui;

import freezer.aimmod.client.AimSessionController;
import freezer.aimmod.core.AimCoach;
import freezer.aimmod.core.AimModels.*;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;

/**
 * Compact, movable corner HUD rendered through Fabric's official HudElementRegistry.
 * Automatically respects F1 hide-GUI, F3 debug overlay, and Blur/Sodium/ImmediatelyFast.
 */
public final class AimHudOverlay {
	public static final int HUD_WIDTH = 164;
	public static final int HUD_HEIGHT = 24;
	public static final int HUD_HEIGHT_WITH_DRILL = 36;

	public static int currentHeight(AimConfig cfg) {
		return (cfg != null && cfg.showDrillOnHud && cfg.activeDrill != CoachDrill.NONE)
				? HUD_HEIGHT_WITH_DRILL
				: HUD_HEIGHT;
	}

	private AimHudOverlay() {}

	public static void extract(GuiGraphicsExtractor g, DeltaTracker deltaTracker) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.player == null || mc.player.isSpectator() || mc.getDebugOverlay().showDebugScreen()) {
			return;
		}
		if (mc.gui.screen() instanceof HudPositionScreen) {
			return; // Drawn interactively by HudPositionScreen.
		}

		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();
		if (!cfg.hudEnabled) return;

		int h = currentHeight(cfg);
		int sw = mc.getWindow().getGuiScaledWidth();
		int sh = mc.getWindow().getGuiScaledHeight();
		int clampedX = Math.max(2, Math.min(Math.max(2, sw - HUD_WIDTH - 2), cfg.hudX));
		int clampedY = Math.max(2, Math.min(Math.max(2, sh - h - 2), cfg.hudY));
		renderAt(g, mc.font, clampedX, clampedY, cfg.hudOpacity, mc);
	}

	public static void renderAt(GuiGraphicsExtractor g, Font font, int x, int y, float opacity, Minecraft mc) {
		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();
		SessionRecord sess = ctrl.getCurrentSession();
		SessionSummary sum = (sess != null && sess.summary != null) ? sess.summary : new SessionSummary();
		int alpha = Math.max(40, Math.min(255, Math.round(opacity * 255))) << 24;
		int h = currentHeight(cfg);

		// Subtle bevelled dark-stone plate
		g.fill(x, y, x + HUD_WIDTH, y + h, alpha | 0x141816);
		g.fill(x, y, x + HUD_WIDTH, y + 1, alpha | 0x333E39);
		g.fill(x, y + h - 1, x + HUD_WIDTH, y + h, alpha | 0x0A0D0B);

		// Real weapon icon
		ItemStack icon = mc.player != null && !mc.player.getMainHandItem().isEmpty()
				? mc.player.getMainHandItem()
				: MinecraftDraw.stackForItemId("minecraft:netherite_sword");
		g.item(icon, x + 4, y + 4);

		String grade = sum.aimGrade == null ? "-" : sum.aimGrade;
		int gCol = MinecraftDraw.gradeColor(grade);
		g.text(font, grade, x + 24, y + 8, gCol, true);

		String stats = String.format(java.util.Locale.ROOT, "%.0f%%  ·  %dx max", sum.hitRatePct, sum.longestCombo);
		g.text(font, stats, x + 42, y + 8, MinecraftDraw.TEXT_MAIN, true);

		boolean inSpec = mc.gameMode != null
				&& (mc.gameMode.getPlayerMode() == GameType.SPECTATOR
				|| mc.gameMode.getPlayerMode() == GameType.CREATIVE);
		long nowMs = System.currentTimeMillis();
		MatchState ms = ctrl.getMatchGate().effectiveState(
				mc.level != null, inSpec, cfg, nowMs
		);
		int stCol;
		String stTxt;
		if (ms == MatchState.IN_MATCH) {
			if (Boolean.TRUE.equals(ctrl.getMatchGate().getManualOverride())) {
				stTxt = "FORCED";
				stCol = MinecraftDraw.COL_HIT;
			} else if (cfg.matchGateMode == MatchGateMode.ALWAYS_IN_WORLD) {
				stTxt = "REC";
				stCol = MinecraftDraw.COL_HIT;
			} else if (ctrl.getMatchGate().isActivelyTrading(cfg, nowMs)) {
				stTxt = "FIGHT";
				stCol = MinecraftDraw.COL_HIT;
			} else {
				stTxt = "ARMED";
				stCol = MinecraftDraw.COL_AQUA;
			}
		} else {
			stTxt = ms == MatchState.MANUAL_PAUSED ? "PAUSE" : "IDLE";
			stCol = MinecraftDraw.TEXT_MUTED;
		}
		int tw = font.width(stTxt);
		g.text(font, stTxt, x + HUD_WIDTH - tw - 6, y + 8, stCol, false);

		// Optional compact active Coach drill ticker strip with drill short name!
		if (cfg.showDrillOnHud && cfg.activeDrill != CoachDrill.NONE) {
			AimCoach.DrillProgress dp = ctrl.getDrillProgress();
			g.fill(x + 4, y + 23, x + HUD_WIDTH - 4, y + 24, alpha | 0x28322E);
			String goalTxt = dp.completed
					? (dp.drill.shortLabel() + " DONE!")
					: String.format(java.util.Locale.ROOT, "%s %d/%d", dp.drill.shortLabel(), dp.current, dp.target);
			g.text(font, goalTxt, x + 6, y + 26, dp.completed ? MinecraftDraw.COL_HIT : MinecraftDraw.COL_AQUA, false);
			int barX = x + Math.max(72, 12 + font.width(goalTxt));
			int barW = Math.max(20, x + HUD_WIDTH - 6 - barX);
			int barY = y + 28;
			g.fill(barX, barY, barX + barW, barY + 4, alpha | 0x1E2623);
			float pct = dp.target > 0 ? Math.min(1f, dp.current / (float) dp.target) : 0f;
			int fillW = Math.round(pct * barW);
			if (fillW > 0) {
				g.fill(barX, barY, barX + fillW, barY + 4, alpha | ((dp.completed ? MinecraftDraw.COL_HIT : MinecraftDraw.COL_AQUA) & 0x00FFFFFF));
			}
		}
	}
}
