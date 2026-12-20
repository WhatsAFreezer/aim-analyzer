package freezer.aimmod.client.ui;

import freezer.aimmod.core.AimModels.*;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;

/**
 * Pure GuiGraphicsExtractor rendering primitives styled to feel authentically Minecraft 26.3:
 * dark-stone bevelled panels, crisp 1px borders, zero shader/pipeline conflicts with Sodium/Blur.
 */
public final class MinecraftDraw {
	// Authentic dark-stone palette
	public static final int BG_PANEL = 0xE6141816;
	public static final int BG_INNER = 0xF00E1210;
	public static final int BG_ROW = 0xB81B211E;
	public static final int BG_ROW_ACTIVE = 0xE625302B;
	public static final int BORDER_DARK = 0xFF0A0D0B;
	public static final int BORDER_LIGHT = 0xFF333E39;
	public static final int GRID_LINE = 0xFF212B27;
	public static final int AXIS_LINE = 0xFF3B4A44;

	public static final int TEXT_MAIN = 0xFFF2F3EF;
	public static final int TEXT_MUTED = 0xFF9AA7A0;
	public static final int COL_HIT = 0xFF2DD49B;
	public static final int COL_CRIT = 0xFFF5B038;
	public static final int COL_MISS = 0xFFF25F52;
	public static final int COL_AQUA = 0xFF5EEAD4;
	public static final int COL_ACCENT = 0xFFC84419;

	private MinecraftDraw() {}

	public static void drawPanel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
		g.fill(x, y, x + w, y + h, BG_PANEL);
		// Outer dark frame
		g.fill(x, y, x + w, y + 1, BORDER_LIGHT);
		g.fill(x, y, x + 1, y + h, BORDER_LIGHT);
		g.fill(x, y + h - 1, x + w, y + h, BORDER_DARK);
		g.fill(x + w - 1, y, x + w, y + h, BORDER_DARK);
	}

	public static void drawInnerBox(GuiGraphicsExtractor g, int x, int y, int w, int h) {
		g.fill(x, y, x + w, y + h, BG_INNER);
		g.fill(x, y, x + w, y + 1, BORDER_DARK);
		g.fill(x, y, x + 1, y + h, BORDER_DARK);
		g.fill(x, y + h - 1, x + w, y + h, BORDER_LIGHT);
		g.fill(x + w - 1, y, x + w, y + h, BORDER_LIGHT);
	}

	public static void drawHLine(GuiGraphicsExtractor g, int x0, int x1, int y, int color) {
		int a = Math.min(x0, x1);
		int b = Math.max(x0, x1);
		g.fill(a, y, b + 1, y + 1, color);
	}

	public static void drawVLine(GuiGraphicsExtractor g, int x, int y0, int y1, int color) {
		int a = Math.min(y0, y1);
		int b = Math.max(y0, y1);
		g.fill(x, a, x + 1, b + 1, color);
	}

	public static void drawLine(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int color) {
		int dx = Math.abs(x1 - x0);
		int dy = Math.abs(y1 - y0);
		int sx = x0 < x1 ? 1 : -1;
		int sy = y0 < y1 ? 1 : -1;
		int err = dx - dy;
		int cx = x0;
		int cy = y0;
		int steps = 0;
		while (steps++ < 1500) {
			g.fill(cx, cy, cx + 1, cy + 1, color);
			if (cx == x1 && cy == y1) break;
			int e2 = 2 * err;
			if (e2 > -dy) { err -= dy; cx += sx; }
			if (e2 < dx) { err += dx; cy += sy; }
		}
	}

	public static void drawThickLine(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int color) {
		drawLine(g, x0, y0, x1, y1, color);
		drawLine(g, x0 + 1, y0, x1 + 1, y1, color);
		drawLine(g, x0, y0 + 1, x1, y1 + 1, color);
	}

	public static void drawDashedLine(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int color, int dash) {
		double dist = Math.hypot(x1 - x0, y1 - y0);
		if (dist < 1) return;
		int n = Math.max(1, (int) dist);
		for (int i = 0; i <= n; i++) {
			if (((i / dash) & 1) == 0) {
				int px = (int) Math.round(x0 + (x1 - x0) * (i / dist));
				int py = (int) Math.round(y0 + (y1 - y0) * (i / dist));
				g.fill(px, py, px + 1, py + 1, color);
			}
		}
	}

	public static void drawCircleOutline(GuiGraphicsExtractor g, int cx, int cy, int r, int color) {
		int segs = Math.max(20, r * 2);
		for (int i = 0; i < segs; i++) {
			double a0 = (i * Math.PI * 2) / segs;
			double a1 = ((i + 1) * Math.PI * 2) / segs;
			drawLine(
					g,
					cx + (int) Math.round(Math.cos(a0) * r),
					cy + (int) Math.round(Math.sin(a0) * r),
					cx + (int) Math.round(Math.cos(a1) * r),
					cy + (int) Math.round(Math.sin(a1) * r),
					color
			);
		}
	}

	public static void drawFilledDot(GuiGraphicsExtractor g, int cx, int cy, int r, int color) {
		g.fill(cx - r, cy - r + 1, cx + r + 1, cy + r, color);
		g.fill(cx - r + 1, cy - r, cx + r, cy + r + 1, color);
	}

	public static void drawDiamond(GuiGraphicsExtractor g, int cx, int cy, int r, int color) {
		for (int dy = -r; dy <= r; dy++) {
			int span = r - Math.abs(dy);
			g.fill(cx - span, cy + dy, cx + span + 1, cy + dy + 1, color);
		}
	}

	public static int verdictColor(Verdict v) {
		if (v == null) return TEXT_MUTED;
		return switch (v) {
			case HIT -> COL_HIT;
			case CRIT -> COL_CRIT;
			case MISS -> COL_MISS;
		};
	}

	public static int gradeColor(String grade) {
		if (grade == null || grade.isEmpty()) return TEXT_MUTED;
		return switch (grade.charAt(0)) {
			case 'S' -> COL_CRIT;
			case 'A' -> COL_HIT;
			case 'B' -> COL_AQUA;
			case 'C' -> TEXT_MAIN;
			default -> COL_MISS;
		};
	}

	public static ItemStack stackForItemId(String id) {
		if (id != null && !id.isBlank()) {
			try {
				Identifier rl = Identifier.tryParse(id);
				if (rl != null) {
					Item item = BuiltInRegistries.ITEM.getValue(rl);
					if (item != null && item != Items.AIR) {
						return new ItemStack(item);
					}
				}
			} catch (Exception ignored) {}
		}
		return new ItemStack(Items.IRON_SWORD);
	}

	/**
	 * Renders the interactive Accuracy Timeline and returns hovered swing index (-1 if none).
	 */
	public static int drawTimeline(
			GuiGraphicsExtractor g, Font font,
			int x, int y, int w, int h,
			List<SwingRecord> swings, List<EngagementStats> engagements,
			int mouseX, int mouseY
	) {
		drawInnerBox(g, x, y, w, h);
		int padL = 28, padR = 10, padT = 16, padB = 8;
		int cdH = h < 85 ? 10 : 16;
		int cdBottom = y + h - padB;
		int plotBottom = cdBottom - cdH - 6;
		int plotH = Math.max(12, plotBottom - (y + padT));
		int spanX = Math.max(1, w - padL - padR);

		if (swings == null || swings.isEmpty()) {
			g.centeredText(font, "§7No swings recorded yet", x + w / 2, y + h / 2 - 4, TEXT_MUTED);
			return -1;
		}

		// Grid lines
		for (int v : new int[] { 0, 50, 100 }) {
			int gy = y + padT + Math.round((1 - v / 100f) * plotH);
			drawHLine(g, x + padL, x + w - padR, gy, GRID_LINE);
			g.text(font, v + "%", x + 3, gy - 4, TEXT_MUTED, false);
		}
		drawHLine(g, x + padL, x + w - padR, cdBottom - cdH, AXIS_LINE);

		int n = swings.size();
		int hoverIdx = -1;
		int bestDx = 12;

		// Fight backdrop bands
		int cur = 0;
		for (int ei = 0; ei < engagements.size(); ei++) {
			EngagementStats e = engagements.get(ei);
			int s0 = cur;
			int s1 = Math.min(n - 1, cur + e.swings - 1);
			cur = s1 + 1;
			int bx0 = x + padL + (n == 1 ? 0 : Math.round((s0 / (float) (n - 1)) * spanX)) - 2;
			int bx1 = x + padL + (n == 1 ? spanX : Math.round((s1 / (float) (n - 1)) * spanX)) + 2;
			if ((ei & 1) == 1) {
				g.fill(bx0, y + 3, Math.min(x + w - 2, bx1), cdBottom, 0x0FFFFFFF);
			}
			if (bx1 - bx0 > 36) {
				g.text(font, "F" + e.index, Math.max(x + padL + 2, bx0 + 3), y + 4, TEXT_MUTED, false);
			}
		}

		// Rolling 5-swing hit rate polyline + cooldown stems + markers
		int prevPx = -1, prevPy = -1;
		for (int i = 0; i < n; i++) {
			SwingRecord sw = swings.get(i);
			int px = x + padL + (n == 1 ? spanX / 2 : Math.round((i / (float) (n - 1)) * spanX));

			if (mouseX >= x + padL - 4 && mouseX <= x + w - padR + 4 && mouseY >= y && mouseY <= y + h) {
				int dx = Math.abs(mouseX - px);
				if (dx < bestDx) { bestDx = dx; hoverIdx = i; }
			}

			int barH = Math.max(1, Math.round((sw.cooldownPct / 100f) * (cdH - 2)));
			int barCol = sw.cooldownPct >= 85f ? 0x995EEAD4 : 0xCCF25F52;
			g.fill(px - 1, cdBottom - barH, px + 1, cdBottom, barCol);

			int wStart = Math.max(0, i - 4);
			int landed = 0;
			for (int k = wStart; k <= i; k++) {
				if (swings.get(k).verdict != Verdict.MISS) landed++;
			}
			float rate = landed / (float) (i - wStart + 1);
			int py = y + padT + Math.round((1 - rate) * plotH);
			if (prevPx >= 0) {
				drawLine(g, prevPx, prevPy, px, py, COL_AQUA);
			}
			prevPx = px;
			prevPy = py;
		}

		// Draw hover crosshair & verdict dots on top
		for (int i = 0; i < n; i++) {
			SwingRecord sw = swings.get(i);
			int px = x + padL + (n == 1 ? spanX / 2 : Math.round((i / (float) (n - 1)) * spanX));
			int my = sw.verdict == Verdict.MISS ? plotBottom - 4 : (sw.verdict == Verdict.CRIT ? y + padT + 3 : y + padT + Math.round(plotH * 0.42f));
			if (i == hoverIdx) {
				drawVLine(g, px, y + padT - 2, cdBottom, 0x88FFFFFF);
			}
			int r = (i == hoverIdx) ? 4 : 3;
			if (sw.verdict == Verdict.CRIT) drawDiamond(g, px, my, r, COL_CRIT);
			else if (sw.verdict == Verdict.HIT) drawFilledDot(g, px, my, r - 1, COL_HIT);
			else {
				drawCircleOutline(g, px, my, r, COL_MISS);
			}
		}

		return hoverIdx;
	}

	/** 6-Axis Aim Radar vs 85pt reference. */
	public static void drawRadar(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, float[] radar) {
		drawInnerBox(g, x, y, w, h);
		int cx = x + w / 2;
		int cy = y + h / 2 + 2;
		int r = Math.max(24, Math.min(w - 92, h - 48) / 2);
		String[] labels = { "Acc", "Prec", "Smooth", "Timing", "Crits", "Disc" };

		for (int ring : new int[] { 50, 100 }) {
			for (int i = 0; i < 6; i++) {
				double a0 = -Math.PI / 2 + (i * Math.PI * 2) / 6;
				double a1 = -Math.PI / 2 + (((i + 1) % 6) * Math.PI * 2) / 6;
				int d = (int) Math.round((ring / 100.0) * r);
				drawLine(g, cx + (int) Math.round(Math.cos(a0) * d), cy + (int) Math.round(Math.sin(a0) * d),
						cx + (int) Math.round(Math.cos(a1) * d), cy + (int) Math.round(Math.sin(a1) * d), GRID_LINE);
			}
		}

		// 85pt dashed reference
		for (int i = 0; i < 6; i++) {
			double a0 = -Math.PI / 2 + (i * Math.PI * 2) / 6;
			double a1 = -Math.PI / 2 + (((i + 1) % 6) * Math.PI * 2) / 6;
			int d = (int) Math.round(0.85 * r);
			drawDashedLine(g, cx + (int) Math.round(Math.cos(a0) * d), cy + (int) Math.round(Math.sin(a0) * d),
					cx + (int) Math.round(Math.cos(a1) * d), cy + (int) Math.round(Math.sin(a1) * d), 0xB0F5B038, 3);
		}

		// Spokes & labels
		for (int i = 0; i < 6; i++) {
			double a = -Math.PI / 2 + (i * Math.PI * 2) / 6;
			int sx = cx + (int) Math.round(Math.cos(a) * r);
			int sy = cy + (int) Math.round(Math.sin(a) * r);
			drawLine(g, cx, cy, sx, sy, GRID_LINE);

			float val = radar != null && i < radar.length ? radar[i] : 0;
			int lx = cx + (int) Math.round(Math.cos(a) * (r + 18));
			int ly = cy + (int) Math.round(Math.sin(a) * (r + 14)) - 4;
			String txt = labels[i] + " " + Math.round(val);
			int tw = font.width(txt);
			int tx = Math.cos(a) > 0.25 ? lx - 4 : (Math.cos(a) < -0.25 ? lx - tw + 4 : lx - tw / 2);
			tx = Math.max(x + 3, Math.min(x + w - tw - 3, tx));
			g.text(font, txt, tx, ly, val >= 80 ? COL_HIT : (val >= 60 ? COL_CRIT : COL_MISS), false);
		}

		// Player polygon
		if (radar != null && radar.length == 6) {
			for (int i = 0; i < 6; i++) {
				double a0 = -Math.PI / 2 + (i * Math.PI * 2) / 6;
				double a1 = -Math.PI / 2 + (((i + 1) % 6) * Math.PI * 2) / 6;
				double d0 = Math.max(0, Math.min(100, radar[i])) / 100.0 * r;
				double d1 = Math.max(0, Math.min(100, radar[(i + 1) % 6])) / 100.0 * r;
				int x0 = cx + (int) Math.round(Math.cos(a0) * d0);
				int y0 = cy + (int) Math.round(Math.sin(a0) * d0);
				int x1 = cx + (int) Math.round(Math.cos(a1) * d1);
				int y1 = cy + (int) Math.round(Math.sin(a1) * d1);
				drawThickLine(g, x0, y0, x1, y1, COL_AQUA);
				drawFilledDot(g, x0, y0, 2, radar[i] >= 80 ? COL_HIT : (radar[i] >= 60 ? COL_CRIT : COL_MISS));
			}
		}
	}

	/** 2D Angular Impact Reticle (deltaYaw° x deltaPitch°) plotting hits, crits, AND exact misses. Returns hovered swing index (-1 if none). */
	public static int drawAngularReticle(
			GuiGraphicsExtractor g, Font font,
			int x, int y, int w, int h,
			List<SwingRecord> swings,
			int mouseX, int mouseY
	) {
		drawInnerBox(g, x, y, w, h);
		int cx = x + w / 2;
		int cy = y + h / 2 + 2;
		int r = Math.max(24, Math.min(w, h) / 2 - 18);

		drawCircleOutline(g, cx, cy, r, AXIS_LINE);
		drawCircleOutline(g, cx, cy, (int) (r * 0.66), GRID_LINE);
		drawCircleOutline(g, cx, cy, (int) (r * 0.33), GRID_LINE);
		drawHLine(g, cx - r - 4, cx + r + 4, cy, AXIS_LINE);
		drawVLine(g, cx, cy - r - 4, cy + r + 4, AXIS_LINE);

		g.text(font, "±15°", x + 4, y + 4, TEXT_MUTED, false);
		g.text(font, "H", cx - 2, cy - r - 10, TEXT_MUTED, false);
		g.text(font, "L", cx - 2, cy + r + 4, TEXT_MUTED, false);
		g.text(font, "←", cx - r - 10, cy - 3, TEXT_MUTED, false);
		g.text(font, "→", cx + r + 5, cy - 3, TEXT_MUTED, false);

		float maxDeg = 15.0f;
		float sx = 0, sy = 0;
		int count = 0;
		boolean inside = mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
		int hoverIdx = -1;
		int hoverX = 0, hoverY = 0;
		int bestDistSq = 64; // 8px radius
		for (int i = 0; i < swings.size(); i++) {
			SwingRecord s = swings.get(i);
			if (!s.hasTarget) continue;
			float nx = Math.max(-1f, Math.min(1f, s.deltaYawDeg / maxDeg));
			float ny = Math.max(-1f, Math.min(1f, s.deltaPitchDeg / maxDeg));
			int px = cx + Math.round(nx * r);
			int py = cy + Math.round(ny * r);
			if (inside) {
				int dx = mouseX - px;
				int dy = mouseY - py;
				int dSq = dx * dx + dy * dy;
				if (dSq <= bestDistSq) {
					bestDistSq = dSq;
					hoverIdx = i;
					hoverX = px;
					hoverY = py;
				}
			}
			if (s.verdict == Verdict.CRIT) drawDiamond(g, px, py, 3, COL_CRIT);
			else if (s.verdict == Verdict.HIT) drawFilledDot(g, px, py, 2, COL_HIT);
			else drawCircleOutline(g, px, py, 3, COL_MISS);
			sx += nx;
			sy += ny;
			count++;
		}
		if (count > 0) {
			int mx = cx + Math.round((sx / count) * r);
			int my = cy + Math.round((sy / count) * r);
			drawCircleOutline(g, mx, my, 5, 0xFFFFFFFF);
		}
		if (hoverIdx >= 0) {
			drawCircleOutline(g, hoverX, hoverY, 5, 0xFFFFFFFF);
		}
		return hoverIdx;
	}

	/** Playable 2D Angular Aim Path with opponent hitbox silhouette & integrated velocity strip. */
	public static void drawAimPath(
			GuiGraphicsExtractor g, Font font,
			int x, int y, int w, int h,
			SwingRecord swing, int animLimit
	) {
		drawInnerBox(g, x, y, w, h);
		int splitY = y + Math.round(h * 0.72f);
		int cx = x + w / 2;
		int cy = y + (splitY - y) / 2;

		drawHLine(g, x + 2, x + w - 3, splitY, AXIS_LINE);
		drawHLine(g, x + 2, x + w - 3, cy, GRID_LINE);
		drawVLine(g, cx, y + 2, splitY - 1, GRID_LINE);

		if (swing == null || swing.trajectory == null || swing.trajectory.size() < 2) {
			g.centeredText(font, "§7No angular samples", cx, cy - 4, TEXT_MUTED);
			return;
		}

		List<TrajectoryPoint> pts = swing.trajectory;
		float maxAbs = 6.0f;
		for (TrajectoryPoint p : pts) {
			maxAbs = Math.max(maxAbs, Math.max(Math.abs(p.yawDeg), Math.abs(p.pitchDeg)));
		}
		if (swing.hasTarget) {
			maxAbs = Math.max(maxAbs, Math.abs(swing.deltaYawDeg) + swing.targetHalfWidthDeg);
			maxAbs = Math.max(maxAbs, Math.abs(swing.deltaPitchDeg) + swing.targetHalfHeightDeg);
		}
		float scale = Math.min(w - 24, splitY - y - 20) * 0.46f / maxAbs;

		// Opponent angular hitbox silhouette at click time (for post-fight review only!)
		if (swing.hasTarget) {
			int bx = cx - Math.round(swing.deltaYawDeg * scale);
			int by = cy - Math.round(swing.deltaPitchDeg * scale);
			int bw = Math.max(4, Math.round(swing.targetHalfWidthDeg * scale));
			int bh = Math.max(8, Math.round(swing.targetHalfHeightDeg * scale));
			int boxCol = swing.verdict == Verdict.MISS ? 0x55F25F52 : 0x552DD49B;
			g.fill(bx - bw, by - bh, bx + bw, by + bh, 0x1AFFFFFF);
			drawHLine(g, bx - bw, bx + bw, by - bh, boxCol);
			drawHLine(g, bx - bw, bx + bw, by + bh, boxCol);
			drawVLine(g, bx - bw, by - bh, by + bh, boxCol);
			drawVLine(g, bx + bw, by - bh, by + bh, boxCol);
		}

		int limit = animLimit < 0 ? pts.size() - 1 : Math.min(pts.size() - 1, animLimit);
		float maxSpeed = 30.0f;
		float[] speeds = new float[pts.size()];
		for (int i = 1; i < pts.size(); i++) {
			float dt = Math.max(1.0f, pts.get(i).tMs - pts.get(i - 1).tMs);
			float dist = (float) Math.hypot(pts.get(i).yawDeg - pts.get(i - 1).yawDeg, pts.get(i).pitchDeg - pts.get(i - 1).pitchDeg);
			speeds[i] = dist / (dt / 1000.0f);
			maxSpeed = Math.max(maxSpeed, speeds[i]);
		}

		for (int i = 1; i <= limit; i++) {
			TrajectoryPoint p0 = pts.get(i - 1);
			TrajectoryPoint p1 = pts.get(i);
			int x0 = cx + Math.round(p0.yawDeg * scale);
			int y0 = cy + Math.round(p0.pitchDeg * scale);
			int x1 = cx + Math.round(p1.yawDeg * scale);
			int y1 = cy + Math.round(p1.pitchDeg * scale);
			int col = p1.tMs <= 0 ? COL_AQUA : COL_CRIT;
			drawThickLine(g, x0, y0, x1, y1, col);
		}

		// Click origin crosshair
		drawFilledDot(g, cx, cy, 3, COL_ACCENT);
		g.fill(cx - 1, cy - 1, cx + 2, cy + 2, 0xFFFFFFFF);

		// Integrated speed strip
		int vx0 = x + 6, vx1 = x + w - 6;
		int vyBottom = y + h - 4;
		int vH = Math.max(12, vyBottom - (splitY + 12));
		float tMin = pts.getFirst().tMs;
		float tMax = Math.max(tMin + 1f, pts.getLast().tMs);
		g.text(font, "°/s", vx0, splitY + 3, TEXT_MUTED, false);
		g.text(font, "§bPre §6Post", vx1 - font.width("Pre Post"), splitY + 3, TEXT_MUTED, false);

		int zeroX = vx0 + Math.round(((0 - tMin) / (tMax - tMin)) * (vx1 - vx0));
		if (zeroX >= vx0 && zeroX <= vx1) {
			drawDashedLine(g, zeroX, splitY + 2, zeroX, vyBottom, 0x77FFFFFF, 2);
		}

		for (int i = 1; i < pts.size(); i++) {
			int px0 = vx0 + Math.round(((pts.get(i - 1).tMs - tMin) / (tMax - tMin)) * (vx1 - vx0));
			int py0 = vyBottom - Math.round((speeds[i - 1] / maxSpeed) * vH);
			int px1 = vx0 + Math.round(((pts.get(i).tMs - tMin) / (tMax - tMin)) * (vx1 - vx0));
			int py1 = vyBottom - Math.round((speeds[i] / maxSpeed) * vH);
			drawLine(g, px0, py0, px1, py1, COL_AQUA);
		}

		if (animLimit >= 0 && limit < pts.size()) {
			TrajectoryPoint ap = pts.get(limit);
			int ax = cx + Math.round(ap.yawDeg * scale);
			int ay = cy + Math.round(ap.pitchDeg * scale);
			drawFilledDot(g, ax, ay, 4, 0xFFFFFFFF);
			int svx = vx0 + Math.round(((ap.tMs - tMin) / (tMax - tMin)) * (vx1 - vx0));
			drawVLine(g, svx, splitY + 2, vyBottom, 0xCCFFFFFF);
		}
	}

	/** Compact 5-bucket reach/spacing histogram showing hit rate by distance. */
	public static void drawReachHistogram(
			GuiGraphicsExtractor g, Font font,
			int x, int y, int w, int h,
			List<SpacingBucket> buckets, String sweetSpot
	) {
		drawInnerBox(g, x, y, w, h);
		g.text(font, "Reach", x + 6, y + 6, TEXT_MAIN, true);
		String badge = (sweetSpot == null || "n/a".equals(sweetSpot)) ? "n/a" : sweetSpot;
		g.text(font, badge, x + w - 6 - font.width(badge), y + 6, COL_HIT, false);

		if (buckets == null || buckets.isEmpty()) {
			g.centeredText(font, "§7No data", x + w / 2, y + h / 2, TEXT_MUTED);
			return;
		}

		int rowY = y + 20;
		int rowStep = Math.max(15, (h - 24) / Math.max(1, buckets.size()));
		for (SpacingBucket b : buckets) {
			if (rowY > y + h - 12) break;
			g.text(font, b.label, x + 6, rowY, TEXT_MUTED, false);
			int barX = x + 58;
			int barW = Math.max(24, w - 98);
			g.fill(barX, rowY + 1, barX + barW, rowY + 8, 0xFF1F2724);
			if (b.swings > 0) {
				int fillW = Math.max(1, Math.round((b.hitRatePct / 100f) * barW));
				int col = b.hitRatePct >= 75f ? COL_HIT : (b.hitRatePct >= 50f ? COL_CRIT : COL_MISS);
				g.fill(barX, rowY + 1, barX + fillW, rowY + 8, col);
			}
			String right = b.swings > 0 ? String.format("%.0f%%", b.hitRatePct) : "-";
			g.text(font, right, x + w - 6 - font.width(right), rowY, b.swings > 0 ? TEXT_MAIN : TEXT_MUTED, false);
			rowY += rowStep;
		}
	}

	/** Compact weapon-category breakdown using real Minecraft item icons. */
	public static void drawWeaponBreakdown(
			GuiGraphicsExtractor g, Font font,
			int x, int y, int w, int h,
			List<WeaponStats> weapons
	) {
		drawInnerBox(g, x, y, w, h);
		g.text(font, "Weapons", x + 6, y + 6, TEXT_MAIN, true);
		if (weapons == null || weapons.isEmpty()) {
			g.centeredText(font, "§7No swings", x + w / 2, y + h / 2, TEXT_MUTED);
			return;
		}

		int rowY = y + 20;
		for (int i = 0; i < Math.min(4, weapons.size()); i++) {
			WeaponStats ws = weapons.get(i);
			if (rowY > y + h - 18) break;
			g.item(stackForItemId(ws.sampleItemId), x + 5, rowY - 2);
			g.text(font, ws.category, x + 24, rowY + 1, TEXT_MAIN, false);
			String stats = String.format("%.0f%% · %dsw", ws.hitRatePct, ws.swings);
			g.text(font, stats, x + w - 6 - font.width(stats), rowY + 1, ws.hitRatePct >= 70f ? COL_HIT : TEXT_MUTED, false);
			String sub = String.format("CD %.0f%% · %.1f°", ws.avgCooldownPct, ws.avgErrorDeg);
			g.text(font, sub, x + 24, rowY + 10, TEXT_MUTED, false);
			rowY += 22;
		}
	}
}
