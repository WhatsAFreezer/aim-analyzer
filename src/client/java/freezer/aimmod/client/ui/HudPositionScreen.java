package freezer.aimmod.client.ui;

import com.mojang.blaze3d.platform.InputConstants;
import freezer.aimmod.client.AimSessionController;
import freezer.aimmod.core.AimModels.AimConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Transparent drag-and-drop screen to place the compact Aim Analyzer HUD anywhere on screen.
 */
public class HudPositionScreen extends Screen {
	private final Screen parent;
	private boolean dragging;
	private int dragOffX;
	private int dragOffY;

	public HudPositionScreen(Screen parent) {
		super(Component.literal("Edit HUD Position"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		int cx = this.width / 2;
		AimConfig cfg = AimSessionController.get().getConfig();
		addRenderableWidget(Button.builder(Component.literal("Reset"), btn -> {
			AimConfig c = AimSessionController.get().getConfig();
			c.hudX = 8;
			c.hudY = 8;
			AimSessionController.get().saveConfig();
		}).bounds(cx - 122, this.height - 34, 70, 20).build());

		addRenderableWidget(Button.builder(
				Component.literal("Opacity: " + Math.round(cfg.hudOpacity * 100f) + "%"),
				btn -> {
					AimConfig c = AimSessionController.get().getConfig();
					float next = c.hudOpacity < 0.55f ? 0.65f : (c.hudOpacity < 0.75f ? 0.85f : (c.hudOpacity < 0.95f ? 1.0f : 0.45f));
					c.hudOpacity = next;
					btn.setMessage(Component.literal("Opacity: " + Math.round(next * 100f) + "%"));
					AimSessionController.get().saveConfig();
				}
		).bounds(cx - 48, this.height - 34, 96, 20).build());

		addRenderableWidget(Button.builder(Component.literal("Done"), btn -> {
			onClose();
		}).bounds(cx + 52, this.height - 34, 70, 20).build());
	}

	@Override
	public void onClose() {
		AimSessionController.get().saveConfig();
		if (this.minecraft != null) this.minecraft.gui.setScreen(parent);
	}

	private int clampedX(AimConfig cfg) {
		return Math.max(2, Math.min(Math.max(2, this.width - AimHudOverlay.HUD_WIDTH - 2), cfg.hudX));
	}

	private int clampedY(AimConfig cfg, int h) {
		// Leave clearance above bottom buttons so HUD plate can never get trapped behind Reset/Done.
		return Math.max(2, Math.min(Math.max(2, this.height - h - 42), cfg.hudY));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		g.fill(0, 0, this.width, this.height, 0x66000000);
		AimConfig cfg = AimSessionController.get().getConfig();
		// Crisp 1px guide outline (does not tint the translucent HUD)
		int h = AimHudOverlay.currentHeight(cfg);
		int x = clampedX(cfg);
		int y = clampedY(cfg, h);
		g.fill(x - 1, y - 1, x + AimHudOverlay.HUD_WIDTH + 1, y, 0xFF5EEAD4);
		g.fill(x - 1, y + h, x + AimHudOverlay.HUD_WIDTH + 1, y + h + 1, 0xFF5EEAD4);
		g.fill(x - 1, y, x, y + h, 0xFF5EEAD4);
		g.fill(x + AimHudOverlay.HUD_WIDTH, y, x + AimHudOverlay.HUD_WIDTH + 1, y + h, 0xFF5EEAD4);
		AimHudOverlay.renderAt(g, this.font, x, y, cfg.hudOpacity, this.minecraft);

		if (!cfg.hudEnabled) {
			g.centeredText(this.font, "§eHUD is currently OFF — enable in Settings or /aim hud", this.width / 2, 12, MinecraftDraw.COL_CRIT);
		}
		g.centeredText(this.font, "Drag the HUD plate to reposition it", this.width / 2, this.height - 52, MinecraftDraw.TEXT_MAIN);
		super.extractRenderState(g, mouseX, mouseY, a);
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		AimConfig cfg = AimSessionController.get().getConfig();
		double mx = event.x(), my = event.y();
		int h = AimHudOverlay.currentHeight(cfg);
		int x = clampedX(cfg);
		int y = clampedY(cfg, h);
		if (event.button() == InputConstants.MOUSE_BUTTON_LEFT
				&& mx >= x && mx <= x + AimHudOverlay.HUD_WIDTH
				&& my >= y && my <= y + h) {
			dragging = true;
			dragOffX = (int) mx - x;
			dragOffY = (int) my - y;
			return true;
		}
		return false;
	}

	@Override
	public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
		if (dragging) {
			AimConfig cfg = AimSessionController.get().getConfig();
			int h = AimHudOverlay.currentHeight(cfg);
			cfg.hudX = Math.max(2, Math.min(Math.max(2, this.width - AimHudOverlay.HUD_WIDTH - 2), (int) event.x() - dragOffX));
			cfg.hudY = Math.max(2, Math.min(Math.max(2, this.height - h - 42), (int) event.y() - dragOffY));
			return true;
		}
		return super.mouseDragged(event, dx, dy);
	}

	@Override
	public boolean mouseReleased(MouseButtonEvent event) {
		if (dragging) {
			dragging = false;
			AimSessionController.get().saveConfig();
			return true;
		}
		return super.mouseReleased(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
