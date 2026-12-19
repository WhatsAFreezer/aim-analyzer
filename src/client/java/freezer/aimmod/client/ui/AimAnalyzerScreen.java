package freezer.aimmod.client.ui;

import freezer.aimmod.client.AimSessionController;
import freezer.aimmod.core.AimCalibration;
import freezer.aimmod.core.AimCoach;
import freezer.aimmod.core.AimMath;
import freezer.aimmod.core.AimModels.*;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Native 5-tab Minecraft 26.3 Aim Analyzer screen with integrated PvP Coach & Sessions Manager.
 * Uses pure vanilla Screen + GuiGraphicsExtractor + real rendered item icons.
 */
public class AimAnalyzerScreen extends Screen {
	public enum Tab {
		OVERVIEW("Overview"),
		COACH("Coach"),
		VISUALS("Visuals"),
		SWINGS("Swings"),
		SETTINGS("Settings");

		final String label;
		Tab(String label) { this.label = label; }
	}

	private enum SwingFilter {
		ALL("All"), MISS("Miss"), HIT("Hit"), CRIT("Crit");
		final String label;
		SwingFilter(String label) { this.label = label; }
	}

	private Tab activeTab = Tab.OVERVIEW;
	private SwingFilter swingFilter = SwingFilter.ALL;
	private int selectedSwingIdx = 0;
	private int swingScroll = 0;
	private int hoveredTimelineIdx = -1;
	private MissReason hoveredMissReason;
	private int hoveredReticleIdx = -1;
	private int hoveredFightIdx = -1;
	private int hoveredHabitIdx = -1;
	private List<AimCoach.HabitDiagnosis> cachedHabits = List.of();
	private final int[] habitCardY = new int[4];
	private int habitCardX, habitCardW, habitCardH;
	private long animStartMs = -1L;
	private long copiedUntilMs = -1L;
	private AimCoach.NextAction liveNextAction;
	private AimCalibration.CalibrationReport liveCalReport;
	private Button overviewActionBtn;

	// Sessions Manager inline view
	private boolean sessionsViewOpen;
	private boolean calibrationViewOpen;
	private boolean advancedSettingsOpen;
	private boolean hoveredOverviewFooter;
	private int hoveredSensRowIdx = -1;
	private int sensBoardX, sensBoardY, sensBoardW;
	private List<AimCalibration.SensBucket> cachedSensBoard = List.of();
	private String sessionFilterText = "";
	private int sessionScroll = 0;
	private EditBox filterBox;
	private EditBox renameBox;
	private int sessListX, sessListY, sessListW, sessListH;

	// Layout rects computed in init()
	private int px, py, pw, ph;
	private int tlX, tlY, tlW, tlH;
	private int listX, listY, listW, listH;
	private int pathX, pathY, pathW, pathH;
	private boolean showSessionSwitcher;
	private final List<Button> tabButtons = new ArrayList<>();

	public AimAnalyzerScreen() {
		this(Tab.OVERVIEW);
	}

	public AimAnalyzerScreen(Tab initialTab) {
		super(Component.literal("Aim Analyzer"));
		this.activeTab = initialTab != null ? initialTab : Tab.OVERVIEW;
	}

	public static AimAnalyzerScreen openCalibration() {
		AimAnalyzerScreen scr = new AimAnalyzerScreen(Tab.COACH);
		scr.calibrationViewOpen = true;
		return scr;
	}

	@Override
	protected void init() {
		clearWidgets();
		tabButtons.clear();

		pw = Math.min(this.width - 24, 560);
		ph = Math.min(this.height - 20, 326);
		px = (this.width - pw) / 2;
		py = (this.height - ph) / 2;

		// Top bar: 5 compact tabs + right actions
		filterBox = null;
		renameBox = null;
		int tx = px + 70;
		int[] tabWidths = { 52, 38, 44, 42, 48 };
		Tab[] allTabs = Tab.values();
		for (int i = 0; i < allTabs.length; i++) {
			Tab t = allTabs[i];
			int bw = tabWidths[i];
			Button b = Button.builder(Component.literal(t.label), btn -> {
				activeTab = t;
				sessionsViewOpen = false;
				calibrationViewOpen = false;
				if (t != Tab.SETTINGS) advancedSettingsOpen = false;
				animStartMs = -1L;
				rebuildWidgets();
			}).bounds(tx, py + 6, bw, 18).build();
			b.active = (sessionsViewOpen || calibrationViewOpen || t != activeTab);
			tabButtons.add(b);
			addRenderableWidget(b);
			tx += bw + 2;
		}

		// Always expose [1/N] Sessions button even at narrower GUI scales (e.g. 1080p Scale 4 = 456px)!
		showSessionSwitcher = pw >= 490;
		if (showSessionSwitcher) {
			AimSessionController ctrl = AimSessionController.get();
			List<SessionRecord> sessions = ctrl.getSessions();
			int curIdx = sessions.indexOf(ctrl.getCurrentSession());
			String countLabel = sessions.isEmpty() ? "0/0" : ((curIdx >= 0 ? curIdx + 1 : 1) + "/" + sessions.size());

			Button prevBtn = Button.builder(Component.literal("<"), btn -> {
				int idx = ctrl.getSessions().indexOf(ctrl.getCurrentSession());
				if (idx > 0) {
					ctrl.selectSession(idx - 1);
					selectedSwingIdx = 0;
					swingScroll = 0;
					animStartMs = -1L;
					rebuildWidgets();
				}
			}).bounds(px + pw - 178, py + 6, 16, 18).build();
			prevBtn.active = curIdx > 0;
			addRenderableWidget(prevBtn);

			addRenderableWidget(Button.builder(
					Component.literal(sessionsViewOpen ? "§b" + countLabel : countLabel),
					btn -> {
						sessionsViewOpen = !sessionsViewOpen;
						rebuildWidgets();
					}
			).bounds(px + pw - 160, py + 6, 40, 18).build());

			Button nextBtn = Button.builder(Component.literal(">"), btn -> {
				int idx = ctrl.getSessions().indexOf(ctrl.getCurrentSession());
				if (idx >= 0 && idx < ctrl.getSessions().size() - 1) {
					ctrl.selectSession(idx + 1);
					selectedSwingIdx = 0;
					swingScroll = 0;
					animStartMs = -1L;
					rebuildWidgets();
				}
			}).bounds(px + pw - 118, py + 6, 16, 18).build();
			nextBtn.active = curIdx >= 0 && curIdx < sessions.size() - 1;
			addRenderableWidget(nextBtn);
		} else {
			AimSessionController ctrl = AimSessionController.get();
			List<SessionRecord> sessions = ctrl.getSessions();
			int curIdx = sessions.indexOf(ctrl.getCurrentSession());
			String countLabel = sessions.isEmpty() ? "0/0" : ((curIdx >= 0 ? curIdx + 1 : 1) + "/" + sessions.size());
			addRenderableWidget(Button.builder(
					Component.literal(sessionsViewOpen ? "§b" + countLabel : countLabel),
					btn -> {
						sessionsViewOpen = !sessionsViewOpen;
						rebuildWidgets();
					}
			).bounds(px + pw - 134, py + 6, 36, 18).build());
		}

		// Demo + New
		addRenderableWidget(Button.builder(Component.literal("Demo"), btn -> {
			AimSessionController.get().generateDemoSession();
			sessionsViewOpen = false;
			selectedSwingIdx = 0;
			swingScroll = 0;
			rebuildWidgets();
		}).bounds(px + pw - 96, py + 6, 44, 18).build());

		addRenderableWidget(Button.builder(Component.literal("New"), btn -> {
			AimSessionController.get().startNewSession(null);
			sessionsViewOpen = false;
			selectedSwingIdx = 0;
			swingScroll = 0;
			rebuildWidgets();
		}).bounds(px + pw - 48, py + 6, 40, 18).build());

		if (sessionsViewOpen) {
			buildSessionsWidgets();
			return;
		}

		if (activeTab == Tab.OVERVIEW) {
			tlX = px + 10;
			tlY = py + 146;
			tlW = pw - 196;
			tlH = ph - 158;
			buildOverviewWidgets();
		} else if (activeTab == Tab.COACH) {
			buildCoachWidgets();
		} else if (activeTab == Tab.SWINGS) {
			int fx = px + 10;
			for (SwingFilter f : SwingFilter.values()) {
				SwingFilter cap = f;
				Button fb = Button.builder(Component.literal(f.label), btn -> {
					swingFilter = cap;
					swingScroll = 0;
					selectedSwingIdx = 0;
					rebuildWidgets();
				}).bounds(fx, py + 32, 34, 16).build();
				fb.active = (f != swingFilter);
				addRenderableWidget(fb);
				fx += 36;
			}
			listX = px + 10;
			listY = py + 52;
			listW = Math.max(108, Math.min(148, pw / 3 - 8));
			listH = ph - 62;
			int remW = pw - listW - 38;
			pathX = listX + listW + 10;
			pathY = py + 52;
			pathW = Math.max(120, Math.min(216, (remW * 58) / 100));
			pathH = ph - 62;

			// Slow-mo replay button
			addRenderableWidget(Button.builder(Component.literal("Play 0.25x"), btn -> {
				animStartMs = System.currentTimeMillis();
			}).bounds(pathX, py + 32, 66, 16).build());
		} else if (activeTab == Tab.SETTINGS) {
			buildSettingsWidgets();
		}
	}

	@Override
	public void tick() {
		super.tick();
		if (copiedUntilMs > 0L && System.currentTimeMillis() >= copiedUntilMs) {
			copiedUntilMs = -1L;
			if (sessionsViewOpen || activeTab == Tab.COACH) {
				rebuildWidgets();
			}
		}
	}

	private void buildOverviewWidgets() {
		AimSessionController ctrl = AimSessionController.get();
		SessionRecord rec = ctrl.getCurrentSession();
		AimCalibration.SettingsSnapshot snap = ctrl.captureSettingsSnapshot(this.minecraft);
		liveCalReport = AimCalibration.analyze(snap, ctrl.getConfig().mouseDpi, rec, ctrl.getSessions());
		liveNextAction = AimCoach.computeNextAction(rec, ctrl.getSessions(), snap, liveCalReport, ctrl.getConfig().activeDrill);

		overviewActionBtn = Button.builder(Component.literal(liveNextAction.buttonLabel), btn -> {
			if (liveNextAction != null) executeNextAction(liveNextAction, liveCalReport);
		}).bounds(px + pw - 114, py + 41, 98, 20).build();
		addRenderableWidget(overviewActionBtn);
	}

	private void executeNextAction(AimCoach.NextAction na, AimCalibration.CalibrationReport cal) {
		AimSessionController ctrl = AimSessionController.get();
		switch (na.type) {
			case PLAY_DEMO -> {
				ctrl.generateDemoSession();
				selectedSwingIdx = 0;
				swingScroll = 0;
				playClickSound();
				rebuildWidgets();
			}
			case APPLY_SENS -> {
				if (na.targetSensPct != null) {
					ctrl.applySensitivityPct(this.minecraft, na.targetSensPct);
					playClickSound();
					rebuildWidgets();
				}
			}
			case FIX_BOB_VIEW -> {
				ctrl.applySettingFix(this.minecraft, "BOB_VIEW", cal);
				playClickSound();
				rebuildWidgets();
			}
			case FIX_DAMAGE_TILT -> {
				ctrl.applySettingFix(this.minecraft, "DAMAGE_TILT", cal);
				playClickSound();
				rebuildWidgets();
			}
			case FIX_FOV_EFFECT -> {
				ctrl.applySettingFix(this.minecraft, "FOV_EFFECT", cal);
				playClickSound();
				rebuildWidgets();
			}
			case ACTIVATE_DRILL -> {
				if (na.targetDrill != null) {
					ctrl.setActiveDrill(na.targetDrill);
				}
				activeTab = Tab.COACH;
				calibrationViewOpen = false;
				playClickSound();
				rebuildWidgets();
			}
			case INSPECT_MISSES -> {
				SessionRecord rec = ctrl.getCurrentSession();
				MissReason mr = na.targetMissReason != null ? na.targetMissReason : MissReason.TARGET_STRAFE;
				inspectSwing(findMissIndex(rec, mr), SwingFilter.MISS);
			}
			case OPEN_CALIBRATE -> {
				activeTab = Tab.COACH;
				calibrationViewOpen = true;
				playClickSound();
				rebuildWidgets();
			}
		}
	}

	private void buildCoachWidgets() {
		if (calibrationViewOpen) {
			buildCalibrationWidgets();
			return;
		}
		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();
		int rx = px + 284;
		int rw = pw - 294;

		// Drill controls row inside Active Drill box (y = py + 36, h = 104)
		int by = py + 116;
		int cyW = Math.max(76, (rw - 16) * 40 / 100);
		int rstW = Math.max(42, (rw - 16) * 22 / 100);
		int hudW = Math.max(56, rw - 24 - cyW - rstW);
		addRenderableWidget(Button.builder(Component.literal("Cycle Drill"), btn -> {
			ctrl.cycleActiveDrill();
			rebuildWidgets();
		}).bounds(rx + 8, by, cyW, 16).build());
		addRenderableWidget(Button.builder(Component.literal("Reset"), btn -> {
			ctrl.resetDrillProgress();
		}).bounds(rx + 12 + cyW, by, rstW, 16).build());
		addRenderableWidget(Button.builder(
				Component.literal("HUD: " + (cfg.showDrillOnHud ? "§aON" : "§7OFF")),
				btn -> {
					cfg.showDrillOnHud = !cfg.showDrillOnHud;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(rx + 16 + cyW + rstW, by, hudW, 16).build());

		// Calibration Lab launch button inside Style & Efficiency box
		addRenderableWidget(Button.builder(
				Component.literal("Calibration Lab (Auto-Tune) →"),
				btn -> {
					calibrationViewOpen = true;
					rebuildWidgets();
				}
		).bounds(rx + 8, py + 260, rw - 16, 18).build());

		// Copy Discord + Debrief toggle row inside Style & Efficiency box (y = py + 146, h = 168)
		int sy = py + 284;
		int halfW = (rw - 22) / 2;
		boolean copied = System.currentTimeMillis() < copiedUntilMs;
		addRenderableWidget(Button.builder(
				Component.literal(copied ? "§aCopied!" : "Copy Discord"),
				btn -> {
					if (ctrl.copyDiscordSummaryToClipboard(this.minecraft, ctrl.getCurrentSession())) {
						copiedUntilMs = System.currentTimeMillis() + 2000L;
						rebuildWidgets();
					}
				}
		).bounds(rx + 8, sy, halfW, 18).build());

		addRenderableWidget(Button.builder(
				Component.literal("Debrief: " + (cfg.postMatchDebrief ? "§aON" : "§7OFF")),
				btn -> {
					cfg.postMatchDebrief = !cfg.postMatchDebrief;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(rx + 14 + halfW, sy, halfW, 18).build());
	}

	private void buildCalibrationWidgets() {
		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();
		AimCalibration.SettingsSnapshot snap = ctrl.captureSettingsSnapshot(this.minecraft);
		AimCalibration.CalibrationReport report = AimCalibration.analyze(snap, ctrl.getConfig().mouseDpi, ctrl.getCurrentSession(), ctrl.getSessions());
		liveCalReport = report;

		// Top bar: <- Coach + Revert Backup
		addRenderableWidget(Button.builder(Component.literal("← Coach"), btn -> {
			calibrationViewOpen = false;
			rebuildWidgets();
		}).bounds(px + 10, py + 34, 58, 16).build());

		Button revertBtn = Button.builder(Component.literal("Revert Backup"), btn -> {
			if (ctrl.revertSettingsBackup(this.minecraft)) {
				playClickSound();
				rebuildWidgets();
			}
		}).bounds(px + pw - 96, py + 34, 86, 16).build();
		revertBtn.active = cfg.calibration.hasBackup;
		addRenderableWidget(revertBtn);

		int fixableSafe = 0;
		for (AimCalibration.SettingAudit aud : report.audits) {
			if (!"SENS".equals(aud.key) && !"OK".equals(aud.status)) fixableSafe++;
		}
		if (fixableSafe >= 2) {
			int fixCount = fixableSafe;
			addRenderableWidget(Button.builder(Component.literal("§aFix All (" + fixCount + ")"), btn -> {
				AimCalibration.CalibrationReport active = liveCalReport != null ? liveCalReport : report;
				if (ctrl.applyAllSafePvpFixes(this.minecraft, active) > 0) {
					playClickSound();
					rebuildWidgets();
				}
			}).bounds(px + pw - 170, py + 34, 70, 16).build());
		}

		// Left-top box: Guided Apply + Auto-Step PSA Run controls
		int lx = px + 10;
		int lw = 266;
		String applyLabel = report.guidedSuggestedSensPct != null
				? ("Apply " + report.guidedSuggestedSensPct + "% Sens (Guided)")
				: "Sens Balanced / Need More Data";
		Button applyGuidedBtn = Button.builder(Component.literal(applyLabel), btn -> {
			if (report.guidedSuggestedSensPct != null
					&& ctrl.applySensitivityPct(this.minecraft, report.guidedSuggestedSensPct)) {
				playClickSound();
				rebuildWidgets();
			}
		}).bounds(lx + 8, py + 94, lw - 16, 16).build();
		applyGuidedBtn.active = report.guidedSuggestedSensPct != null;
		addRenderableWidget(applyGuidedBtn);

		boolean running = cfg.calibration.runActive;
		addRenderableWidget(Button.builder(
				Component.literal(running ? "§cStop Run" : "Start Auto-Step"),
				btn -> {
					if (cfg.calibration.runActive) {
						ctrl.stopCalibrationRun();
					} else {
						ctrl.startCalibrationRun(this.minecraft);
					}
					playClickSound();
					rebuildWidgets();
				}
		).bounds(lx + 8, py + 154, 136, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Step: " + cfg.calibration.matchesPerStep + (cfg.calibration.matchesPerStep == 1 ? " match" : " matches")),
				btn -> {
					ctrl.cycleCalibrationMatchesPerStep();
					rebuildWidgets();
				}
		).bounds(lx + 148, py + 154, lw - 156, 16).build());

		// Right column: 4 PvP Settings Audit cards with 1-click Apply
		int rx = px + 284;
		int rw = pw - 294;
		for (int i = 0; i < Math.min(4, report.audits.size()); i++) {
			AimCalibration.SettingAudit aud = report.audits.get(i);
			int cy = py + 74 + i * 54;
			if (!"OK".equals(aud.status)) {
				String key = aud.key;
				addRenderableWidget(Button.builder(Component.literal("Apply"), btn -> {
					AimCalibration.CalibrationReport active = liveCalReport != null ? liveCalReport : report;
					if (ctrl.applySettingFix(this.minecraft, key, active)) {
						playClickSound();
						rebuildWidgets();
					}
				}).bounds(rx + rw - 52, cy + 6, 44, 16).build());
			}
		}
	}

	private void buildSessionsWidgets() {
		AimSessionController ctrl = AimSessionController.get();
		SessionRecord cur = ctrl.getCurrentSession();

		sessListX = px + 12;
		sessListY = py + 60;
		sessListW = Math.max(180, pw / 2 - 4);
		sessListH = ph - 72;

		filterBox = new EditBox(this.font, px + 48, py + 36, Math.min(200, pw - 126), 18, Component.literal("Filter"));
		filterBox.setMaxLength(32);
		filterBox.setValue(sessionFilterText);
		filterBox.setResponder(text -> {
			sessionFilterText = text;
			sessionScroll = 0;
		});
		addRenderableWidget(filterBox);

		addRenderableWidget(Button.builder(Component.literal("Close"), btn -> {
			sessionsViewOpen = false;
			rebuildWidgets();
		}).bounds(px + pw - 62, py + 36, 50, 18).build());

		int dx = sessListX + sessListW + 10;
		int dw = px + pw - 12 - dx;
		int renW = Math.max(80, dw - 62);
		renameBox = new EditBox(this.font, dx + 8, py + 144, renW, 18, Component.literal("Rename"));
		renameBox.setMaxLength(36);
		renameBox.setValue(cur != null && cur.name != null ? cur.name : "");
		addRenderableWidget(renameBox);

		addRenderableWidget(Button.builder(Component.literal("Save"), btn -> {
			if (cur != null && renameBox != null) {
				ctrl.renameSession(cur, renameBox.getValue());
				rebuildWidgets();
			}
		}).bounds(dx + 12 + renW, py + 144, 42, 18).build());

		int bw = (dw - 20) / 2;
		boolean copied = System.currentTimeMillis() < copiedUntilMs;
		addRenderableWidget(Button.builder(Component.literal(copied ? "§aCopied!" : "Copy"), btn -> {
			if (ctrl.copyDiscordSummaryToClipboard(this.minecraft, cur)) {
				copiedUntilMs = System.currentTimeMillis() + 2000L;
				rebuildWidgets();
			}
		}).bounds(dx + 8, py + 170, bw, 18).build());

		addRenderableWidget(Button.builder(Component.literal("§cDelete"), btn -> {
			if (cur != null) {
				ctrl.deleteSession(cur);
				selectedSwingIdx = 0;
				swingScroll = 0;
				rebuildWidgets();
			}
		}).bounds(dx + 12 + bw, py + 170, bw, 18).build());

		addRenderableWidget(Button.builder(Component.literal("Overview"), btn -> {
			sessionsViewOpen = false;
			activeTab = Tab.OVERVIEW;
			rebuildWidgets();
		}).bounds(dx + 8, py + 196, bw, 18).build());

		addRenderableWidget(Button.builder(Component.literal("Coach"), btn -> {
			sessionsViewOpen = false;
			activeTab = Tab.COACH;
			rebuildWidgets();
		}).bounds(dx + 12 + bw, py + 196, bw, 18).build());
	}

	private List<SessionRecord> filteredSessions() {
		List<SessionRecord> all = AimSessionController.get().getSessions();
		String q = sessionFilterText == null ? "" : sessionFilterText.trim().toLowerCase(Locale.ROOT);
		if (q.isEmpty()) return all;
		List<SessionRecord> out = new ArrayList<>();
		for (SessionRecord s : all) {
			boolean match = (s.name != null && s.name.toLowerCase(Locale.ROOT).contains(q))
					|| (s.kitName != null && s.kitName.toLowerCase(Locale.ROOT).contains(q))
					|| (s.opponentName != null && s.opponentName.toLowerCase(Locale.ROOT).contains(q))
					|| (s.serverHost != null && s.serverHost.toLowerCase(Locale.ROOT).contains(q));
			if (match) out.add(s);
		}
		return out;
	}

	private void buildSettingsWidgets() {
		if (!advancedSettingsOpen) {
			buildSimpleSettingsWidgets();
			return;
		}
		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();
		int lx = px + 12;
		int btnW = 164;

		addRenderableWidget(Button.builder(Component.literal("← Simple"), btn -> {
			advancedSettingsOpen = false;
			rebuildWidgets();
		}).bounds(lx, py + 36, 80, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("HUD: " + (cfg.hudEnabled ? "§aON" : "§cOFF")),
				btn -> {
					cfg.hudEnabled = !cfg.hudEnabled;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx + 84, py + 36, 80, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Gate: " + cfg.matchGateMode.label()),
				btn -> {
					cfg.matchGateMode = cfg.matchGateMode.next();
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 56, btnW, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Auto-arm hit: " + (cfg.autoArmOnHit ? "§aON" : "§7OFF")),
				btn -> {
					cfg.autoArmOnHit = !cfg.autoArmOnHit;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 76, btnW, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Hurt confirm: " + (cfg.requireServerHurtConfirm ? "§aON" : "§7OFF")),
				btn -> {
					cfg.requireServerHurtConfirm = !cfg.requireServerHurtConfirm;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 96, btnW, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Scoreboard: " + (cfg.useScoreboardDetection ? "§aON" : "§7OFF")),
				btn -> {
					cfg.useScoreboardDetection = !cfg.useScoreboardDetection;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 116, btnW, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Lobby items: " + (cfg.ignoreLobbyItems ? "§aIgnore" : "§7Allow")),
				btn -> {
					cfg.ignoreLobbyItems = !cfg.ignoreLobbyItems;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 136, btnW, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Incoming hit: " + (cfg.armOnIncomingDamage ? "§aON" : "§7OFF")),
				btn -> {
					cfg.armOnIncomingDamage = !cfg.armOnIncomingDamage;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 156, btnW, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("PvE: " + (cfg.allowPvEMobs ? "§aON" : "§7OFF")),
				btn -> {
					cfg.allowPvEMobs = !cfg.allowPvEMobs;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 176, 80, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Split: " + (cfg.autoSplitMatches ? "§aON" : "§7OFF")),
				btn -> {
					cfg.autoSplitMatches = !cfg.autoSplitMatches;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx + 84, py + 176, 80, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("Spec/Cre: " + (cfg.pauseInSpectatorOrCreative ? "§aON" : "§7OFF")),
				btn -> {
					cfg.pauseInSpectatorOrCreative = !cfg.pauseInSpectatorOrCreative;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 196, 80, 16).build());

		addRenderableWidget(Button.builder(
				Component.literal("TP/Die: " + (cfg.disarmOnTeleportOrDeath ? "§aON" : "§7OFF")),
				btn -> {
					cfg.disarmOnTeleportOrDeath = !cfg.disarmOnTeleportOrDeath;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx + 84, py + 196, 80, 16).build());

		// Mouse DPI controls
		addRenderableWidget(Button.builder(Component.literal("-"), btn -> {
			cfg.mouseDpi = Math.max(100, cfg.mouseDpi - 50);
			ctrl.saveConfig();
		}).bounds(lx, py + 216, 22, 16).build());
		addRenderableWidget(Button.builder(Component.literal("+"), btn -> {
			cfg.mouseDpi = Math.min(16000, cfg.mouseDpi + 50);
			ctrl.saveConfig();
		}).bounds(lx + 142, py + 216, 22, 16).build());

		// Approach-swing filter & Match override F8 toggle
		addRenderableWidget(Button.builder(
				Component.literal("Approach: " + (cfg.ignoreApproachSwings ? "§aSkip" : "§7Keep")),
				btn -> {
					cfg.ignoreApproachSwings = !cfg.ignoreApproachSwings;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 236, 80, 16).build());
		addRenderableWidget(Button.builder(Component.literal("Cycle F8"), btn -> {
			ctrl.getMatchGate().toggleF8Override();
		}).bounds(lx + 84, py + 236, 80, 16).build());

		// Live-indexed +S / +E buttons so incoming server chat never desyncs button targets!
		int ry = py + 52;
		for (int i = 0; i < 5; i++) {
			final int rowIdx = i;
			int rowY = ry + i * 22;
			addRenderableWidget(Button.builder(Component.literal("+S"), btn -> {
				List<String> curLines = ctrl.getMatchGate().getRecentServerLines();
				int idx = curLines.size() - 1 - rowIdx;
				if (idx >= 0 && idx < curLines.size()) {
					String lower = curLines.get(idx).toLowerCase(Locale.ROOT);
					if (!cfg.startPhrases.contains(lower)) cfg.startPhrases.add(lower);
					ctrl.saveConfig();
				}
			}).bounds(px + pw - 58, rowY, 22, 16).build());
			addRenderableWidget(Button.builder(Component.literal("+E"), btn -> {
				List<String> curLines = ctrl.getMatchGate().getRecentServerLines();
				int idx = curLines.size() - 1 - rowIdx;
				if (idx >= 0 && idx < curLines.size()) {
					String lower = curLines.get(idx).toLowerCase(Locale.ROOT);
					if (!cfg.endPhrases.contains(lower)) cfg.endPhrases.add(lower);
					ctrl.saveConfig();
				}
			}).bounds(px + pw - 33, rowY, 22, 16).build());
		}
	}

	private void buildSimpleSettingsWidgets() {
		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();

		// 3 one-click Playstyle Presets across top bar
		int totalW = pw - 24;
		int pillW = (totalW - 12) / 3;
		ConfigPreset[] presets = ConfigPreset.values();
		for (int i = 0; i < presets.length; i++) {
			ConfigPreset p = presets[i];
			boolean active = cfg.preset == p;
			Button b = Button.builder(
					Component.literal(active ? ("§a● " + p.label()) : p.label()),
					btn -> {
						cfg.applyPreset(p);
						ctrl.saveConfig();
						playClickSound();
						rebuildWidgets();
					}
			).bounds(px + 12 + i * (pillW + 6), py + 38, pillW, 20).build();
			b.active = !active;
			addRenderableWidget(b);
		}

		// Left column: 3 essential controls + Advanced drawer
		int lx = px + 12;
		int colW = 248;
		addRenderableWidget(Button.builder(
				Component.literal("Autopilot: " + (cfg.autopilot ? "§aON" : "§7OFF")),
				btn -> {
					cfg.setAutopilot(!cfg.autopilot);
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 84, colW, 20).build());

		addRenderableWidget(Button.builder(
				Component.literal("HUD: " + (cfg.hudEnabled ? "§aON" : "§cOFF")),
				btn -> {
					cfg.hudEnabled = !cfg.hudEnabled;
					ctrl.saveConfig();
					rebuildWidgets();
				}
		).bounds(lx, py + 124, 121, 20).build());

		addRenderableWidget(Button.builder(
				Component.literal("Move HUD"),
				btn -> {
					if (this.minecraft != null) this.minecraft.gui.setScreen(new HudPositionScreen(this));
				}
		).bounds(lx + 127, py + 124, 121, 20).build());

		// Mouse DPI controls + 4 quick presets
		addRenderableWidget(Button.builder(Component.literal("-"), btn -> {
			cfg.mouseDpi = Math.max(100, cfg.mouseDpi - 50);
			ctrl.saveConfig();
			rebuildWidgets();
		}).bounds(lx, py + 158, 24, 18).build());
		addRenderableWidget(Button.builder(Component.literal("+"), btn -> {
			cfg.mouseDpi = Math.min(16000, cfg.mouseDpi + 50);
			ctrl.saveConfig();
			rebuildWidgets();
		}).bounds(lx + colW - 24, py + 158, 24, 18).build());

		int[] quickDpis = { 400, 800, 1600, 3200 };
		int qw = (colW - 12) / 4;
		for (int i = 0; i < quickDpis.length; i++) {
			int d = quickDpis[i];
			Button db = Button.builder(Component.literal(String.valueOf(d)), btn -> {
				cfg.mouseDpi = d;
				ctrl.saveConfig();
				playClickSound();
				rebuildWidgets();
			}).bounds(lx + i * (qw + 4), py + 180, qw, 16).build();
			db.active = cfg.mouseDpi != d;
			addRenderableWidget(db);
		}

		addRenderableWidget(Button.builder(Component.literal("Cycle F8"), btn -> {
			ctrl.getMatchGate().toggleF8Override();
		}).bounds(lx, py + 210, 121, 18).build());

		addRenderableWidget(Button.builder(Component.literal("Advanced ▸"), btn -> {
			advancedSettingsOpen = true;
			rebuildWidgets();
		}).bounds(lx + 127, py + 210, 121, 18).build());

		// Right column: Calibration Lab shortcut inside Live Auto Status Card
		int rx = px + 272;
		int rw = pw - 284;
		addRenderableWidget(Button.builder(Component.literal("Open Calibration Lab →"), btn -> {
			activeTab = Tab.COACH;
			calibrationViewOpen = true;
			rebuildWidgets();
		}).bounds(rx + 8, py + 286, rw - 16, 18).build());
	}

	private List<SwingRecord> filteredSwings(SessionRecord rec) {
		if (rec == null) return List.of();
		List<SwingRecord> out = new ArrayList<>();
		for (SwingRecord s : rec.swings) {
			if (swingFilter == SwingFilter.ALL
					|| (swingFilter == SwingFilter.MISS && s.verdict == Verdict.MISS)
					|| (swingFilter == SwingFilter.HIT && s.verdict == Verdict.HIT)
					|| (swingFilter == SwingFilter.CRIT && s.verdict == Verdict.CRIT)) {
				out.add(s);
			}
		}
		return out;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
		g.fill(0, 0, this.width, this.height, 0x7A000000);
		MinecraftDraw.drawPanel(g, px, py, pw, ph);

		// Header divider + sword icon + title
		MinecraftDraw.drawHLine(g, px + 1, px + pw - 2, py + 28, MinecraftDraw.BORDER_LIGHT);
		g.item(new ItemStack(Items.NETHERITE_SWORD), px + 8, py + 7);
		g.text(this.font, "AimMod", px + 26, py + 11, MinecraftDraw.TEXT_MAIN, true);

		SessionRecord rec = AimSessionController.get().getCurrentSession();
		if (sessionsViewOpen) {
			renderSessionsView(g, rec, mouseX, mouseY);
		} else {
			switch (activeTab) {
				case OVERVIEW -> renderOverview(g, rec, mouseX, mouseY);
				case COACH -> renderCoach(g, rec, mouseX, mouseY);
				case VISUALS -> renderVisuals(g, rec, mouseX, mouseY);
				case SWINGS -> renderSwings(g, rec, mouseX, mouseY);
				case SETTINGS -> renderSettings(g);
			}
		}

		super.extractRenderState(g, mouseX, mouseY, a);
	}

	private void renderOverview(GuiGraphicsExtractor g, SessionRecord rec, int mouseX, int mouseY) {
		hoveredMissReason = null;
		hoveredTimelineIdx = -1;
		hoveredOverviewFooter = false;
		AimSessionController ctrl = AimSessionController.get();
		AimCalibration.SettingsSnapshot snap = ctrl.captureSettingsSnapshot(this.minecraft);
		AimCalibration.CalibrationReport cal = AimCalibration.analyze(snap, ctrl.getConfig().mouseDpi, rec, ctrl.getSessions());
		AimCoach.NextAction na = AimCoach.computeNextAction(rec, ctrl.getSessions(), snap, cal, ctrl.getConfig().activeDrill);
		liveCalReport = cal;
		liveNextAction = na;
		if (overviewActionBtn != null) {
			overviewActionBtn.setMessage(Component.literal(na.buttonLabel));
		}

		// Top full-width "WHAT TO DO NEXT" action banner
		int bx = px + 10, bTop = py + 34, bW = pw - 20, bH = 34;
		MinecraftDraw.drawInnerBox(g, bx, bTop, bW, bH);
		int bCol = switch (na.type) {
			case APPLY_SENS, FIX_BOB_VIEW, FIX_DAMAGE_TILT, FIX_FOV_EFFECT -> MinecraftDraw.COL_CRIT;
			case ACTIVATE_DRILL, INSPECT_MISSES -> MinecraftDraw.COL_AQUA;
			default -> MinecraftDraw.COL_HIT;
		};
		g.fill(bx, bTop, bx + 3, bTop + bH, bCol);
		g.text(this.font, na.badge, bx + 9, bTop + 6, bCol, true);
		int badgeEnd = bx + 9 + this.font.width(na.badge) + 8;
		int maxHeadChars = Math.max(16, (bW - 118 - (badgeEnd - bx)) / 6);
		g.text(this.font, trim(na.headline, maxHeadChars), badgeEnd, bTop + 6, MinecraftDraw.TEXT_MAIN, true);
		int maxWhyChars = Math.max(24, (bW - 122) / 5);
		g.text(this.font, trim(na.why, maxWhyChars), bx + 9, bTop + 19, MinecraftDraw.TEXT_MUTED, false);

		if (rec == null || rec.summary == null) return;
		SessionSummary sum = rec.summary;
		AimCoach.TrendReport trend = AimCoach.computeTrend(rec, ctrl.getSessions());

		// Hero Grade Plate
		MinecraftDraw.drawInnerBox(g, px + 10, py + 74, 174, 66);
		String grade = sum.aimGrade == null ? "-" : sum.aimGrade;
		g.text(this.font, grade, px + 20, py + 84, MinecraftDraw.gradeColor(grade), true);
		g.text(this.font, String.format(Locale.ROOT, "%.1f / 100", sum.aimScore), px + 46, py + 82, MinecraftDraw.TEXT_MAIN, true);
		if (trend.isNewPersonalBest) {
			g.text(this.font, "PB!", px + 148, py + 82, MinecraftDraw.COL_CRIT, true);
		} else if (trend.comparedSessions > 0) {
			String dt = String.format(Locale.ROOT, "%+.1f", trend.deltaAimScore);
			g.text(this.font, dt, px + 176 - this.font.width(dt), py + 82,
					trend.deltaAimScore >= 0 ? MinecraftDraw.COL_HIT : MinecraftDraw.COL_MISS, false);
		}
		g.text(this.font, trim(rec.name, 22), px + 46, py + 94, MinecraftDraw.TEXT_MUTED, false);

		String meta = (rec.opponentName != null ? "vs " + rec.opponentName : "Free play")
				+ (rec.kitName != null ? " · " + rec.kitName : "")
				+ (rec.matchResult != null ? " · " + rec.matchResult.toUpperCase(Locale.ROOT) : "");
		g.text(this.font, trim(meta, 26), px + 18, py + 111, MinecraftDraw.COL_AQUA, false);
		String subLine = sum.avgHitRegMs != null
				? String.format(Locale.ROOT, "Rhythm %.0f%% · HitReg %.0fms", sum.rhythmConsistencyPct, sum.avgHitRegMs)
				: String.format(Locale.ROOT, "Rhythm %.0f%% · Warmup %+.0f%%", sum.rhythmConsistencyPct, sum.fatigueDeltaPct);
		g.text(this.font, subLine, px + 18, py + 125, MinecraftDraw.TEXT_MUTED, false);

		// 6-Cell Stat Grid
		int gx = px + 190;
		int gy = py + 74;
		int cw = (pw - 200) / 3;
		int ch = 31;
		drawStatCell(g, gx, gy, cw, ch, "Hit rate", String.format(Locale.ROOT, "%.1f%%", sum.hitRatePct), MinecraftDraw.COL_HIT);
		drawStatCell(g, gx + cw + 2, gy, cw, ch, "Crit rate", String.format(Locale.ROOT, "%.1f%%", sum.critRatePct), MinecraftDraw.COL_CRIT);
		drawStatCell(g, gx + (cw + 2) * 2, gy, cw, ch, "Cooldown", String.format(Locale.ROOT, "%.0f%%", sum.cooldownDisciplinePct), MinecraftDraw.COL_AQUA);
		drawStatCell(g, gx, gy + ch + 4, cw, ch, "Smoothness", String.format(Locale.ROOT, "%.0f / 100", sum.avgSmoothness), MinecraftDraw.TEXT_MAIN);
		drawStatCell(g, gx + cw + 2, gy + ch + 4, cw, ch, "Avg error", String.format(Locale.ROOT, "%.1f°", sum.avgErrorDeg), MinecraftDraw.TEXT_MAIN);
		drawStatCell(g, gx + (cw + 2) * 2, gy + ch + 4, cw, ch, "Max combo", sum.longestCombo + " hits", MinecraftDraw.COL_CRIT);

		// Interactive Timeline
		hoveredTimelineIdx = MinecraftDraw.drawTimeline(g, this.font, tlX, tlY, tlW, tlH, rec.swings, sum.engagements, mouseX, mouseY);
		if (hoveredTimelineIdx >= 0 && hoveredTimelineIdx < rec.swings.size()) {
			SwingRecord hs = rec.swings.get(hoveredTimelineIdx);
			List<Component> tip = new ArrayList<>();
			tip.add(Component.literal("#" + (hoveredTimelineIdx + 1) + " · " + hs.verdict.name()
					+ (hs.missReason != null ? " (" + hs.missReason.label() + ")" : "")));
			tip.add(Component.literal(String.format(Locale.ROOT, "Error %.1f° · Dist %.2fb · CD %.0f%%", hs.totalErrorDeg(), hs.targetDistanceBlocks, hs.cooldownPct)));
			tip.add(Component.literal("§7Click to inspect in Swings"));
			g.setComponentTooltipForNextFrame(this.font, tip, mouseX, mouseY);
		}

		// Right sidebar: Miss Breakdown + clickable Coach/Calibrate footer
		int rx = px + pw - 178;
		int ry = py + 146;
		int rw = 168;
		int rh = ph - 158;
		MinecraftDraw.drawInnerBox(g, rx, ry, rw, rh);
		g.text(this.font, "Miss causes (" + sum.misses + ")", rx + 8, ry + 7, MinecraftDraw.TEXT_MAIN, true);

		// Sorted miss causes INCLUDING TARGET_STRAFE so totals always match header!
		List<Map.Entry<MissReason, Integer>> sortedMiss = new ArrayList<>();
		for (MissReason r : MissReason.values()) {
			sortedMiss.add(Map.entry(r, sum.missCounts.getOrDefault(r, 0)));
		}
		sortedMiss.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
		int maxC = Math.max(1, sortedMiss.isEmpty() ? 1 : sortedMiss.getFirst().getValue());

		int by = ry + 22;
		for (Map.Entry<MissReason, Integer> entry : sortedMiss) {
			MissReason r = entry.getKey();
			int c = entry.getValue();
			if (c == 0 && by > ry + 70) continue;
			boolean rowHover = c > 0 && mouseX >= rx + 4 && mouseX <= rx + rw - 4 && mouseY >= by - 1 && mouseY <= by + 14;
			if (rowHover) {
				hoveredMissReason = r;
				g.fill(rx + 4, by - 1, rx + rw - 4, by + 14, 0x22FFFFFF);
				List<Component> tip = List.of(
						Component.literal(r.label() + " (" + c + ")"),
						Component.literal("§7Click to inspect misses")
				);
				g.setComponentTooltipForNextFrame(this.font, tip, mouseX, mouseY);
			}
			g.text(this.font, trim(r.label(), 15), rx + 8, by, rowHover ? MinecraftDraw.TEXT_MAIN : MinecraftDraw.TEXT_MUTED, false);
			String cs = String.valueOf(c);
			g.text(this.font, cs, rx + rw - 8 - this.font.width(cs), by, c > 0 ? MinecraftDraw.TEXT_MAIN : MinecraftDraw.TEXT_MUTED, false);
			int bw = rw - 16;
			g.fill(rx + 8, by + 10, rx + 8 + bw, by + 13, 0xFF1F2724);
			if (c > 0) {
				g.fill(rx + 8, by + 10, rx + 8 + Math.round((c / (float) maxC) * bw), by + 13, MinecraftDraw.COL_MISS);
			}
			by += 16;
			if (by > ry + rh - 44) break;
		}

		// Clickable Coach / Calibration bottom strip
		int sy = ry + rh - 30;
		hoveredOverviewFooter = mouseX >= rx + 2 && mouseX <= rx + rw - 2 && mouseY >= sy && mouseY <= ry + rh - 2;
		if (hoveredOverviewFooter) {
			g.fill(rx + 2, sy, rx + rw - 2, ry + rh - 2, 0x22FFFFFF);
		}
		MinecraftDraw.drawHLine(g, rx + 6, rx + rw - 6, sy, MinecraftDraw.BORDER_LIGHT);
		String footerTitle = cal.guidedSuggestedSensPct != null
				? ("Try " + cal.guidedSuggestedSensPct + "% sens →")
				: "Sens: " + sum.sensitivityVerdict + " →";
		g.text(this.font, footerTitle, rx + 8, sy + 5, MinecraftDraw.COL_AQUA, false);
		g.text(this.font, String.format(Locale.ROOT, "%.1f cm/360° · Open Lab", sum.cmPer360), rx + 8, sy + 17, MinecraftDraw.TEXT_MUTED, false);
	}

	private void renderCoach(GuiGraphicsExtractor g, SessionRecord rec, int mouseX, int mouseY) {
		if (calibrationViewOpen) {
			renderCalibrationView(g, rec, mouseX, mouseY);
			return;
		}
		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();
		hoveredHabitIdx = -1;
		AimCoach.TrendReport trend = AimCoach.computeTrend(rec, ctrl.getSessions());
		cachedHabits = AimCoach.diagnose(rec);

		int lx = px + 10;
		int lw = 266;
		int rx = px + 284;
		int rw = pw - 294;

		// Left top: Cross-match Trends box
		MinecraftDraw.drawInnerBox(g, lx, py + 36, lw, 74);
		g.text(this.font, "Progress trend", lx + 8, py + 43, MinecraftDraw.TEXT_MAIN, true);
		if (trend.isNewPersonalBest) {
			String pb = "NEW PB!";
			g.text(this.font, pb, lx + lw - 8 - this.font.width(pb), py + 43, MinecraftDraw.COL_CRIT, true);
		} else {
			g.text(this.font, trim(trend.baselineLabel, 24), lx + lw - 8 - this.font.width(trim(trend.baselineLabel, 24)), py + 43, MinecraftDraw.TEXT_MUTED, false);
		}

		if (trend.comparedSessions == 0) {
			g.text(this.font, "Play 2+ matches to unlock deltas.", lx + 8, py + 68, MinecraftDraw.TEXT_MUTED, false);
			g.text(this.font, "Tip: Click Demo to add sample duels.", lx + 8, py + 82, MinecraftDraw.COL_AQUA, false);
		} else {
			int cw = (lw - 20) / 2;
			drawDeltaLine(g, lx + 8, py + 60, cw, "Score", trend.deltaAimScore, true, "");
			drawDeltaLine(g, lx + 12 + cw, py + 60, cw, "Hit %", trend.deltaHitRatePct, true, "%");
			drawDeltaLine(g, lx + 8, py + 76, cw, "Error", trend.deltaAvgErrorDeg, false, "°");
			drawDeltaLine(g, lx + 12 + cw, py + 76, cw, "Smooth", trend.deltaSmoothness, true, "");
			g.text(this.font, String.format("Personal best: %.1f / 100", trend.personalBestScore),
					lx + 8, py + 94, MinecraftDraw.TEXT_MUTED, false);
		}

		// Left bottom: Clickable Root-Cause Habit Diagnoses
		MinecraftDraw.drawInnerBox(g, lx, py + 116, lw, ph - 128);
		g.text(this.font, "Habit diagnosis", lx + 8, py + 122, MinecraftDraw.TEXT_MAIN, true);
		habitCardX = lx + 6;
		habitCardW = lw - 12;
		habitCardH = 41;
		for (int i = 0; i < Math.min(4, cachedHabits.size()); i++) {
			AimCoach.HabitDiagnosis h = cachedHabits.get(i);
			int cy = py + 134 + i * 44;
			habitCardY[i] = cy;
			boolean clickable = h.focusReason != null;
			boolean hover = clickable && mouseX >= habitCardX && mouseX <= habitCardX + habitCardW
					&& mouseY >= cy && mouseY <= cy + habitCardH;
			g.fill(habitCardX, cy, habitCardX + habitCardW, cy + habitCardH, hover ? MinecraftDraw.BG_ROW_ACTIVE : MinecraftDraw.BG_ROW);
			int sevCol = "HIGH".equals(h.severity) ? MinecraftDraw.COL_MISS
					: ("MED".equals(h.severity) ? MinecraftDraw.COL_CRIT : MinecraftDraw.COL_HIT);
			g.fill(habitCardX, cy, habitCardX + 3, cy + habitCardH, sevCol);
			g.text(this.font, trim(h.title, 28), habitCardX + 8, cy + 4, MinecraftDraw.TEXT_MAIN, true);
			g.text(this.font, h.severity, habitCardX + habitCardW - 6 - this.font.width(h.severity), cy + 4, sevCol, true);
			g.text(this.font, trim(h.evidence, 40), habitCardX + 8, cy + 16, MinecraftDraw.COL_AQUA, false);
			g.text(this.font, trim(h.action, 40), habitCardX + 8, cy + 28, MinecraftDraw.TEXT_MUTED, false);
			if (hover) {
				hoveredHabitIdx = i;
				g.setComponentTooltipForNextFrame(this.font, List.of(
						Component.literal(h.title),
						Component.literal("§7Click to inspect " + h.focusReason.label() + " misses")
				), mouseX, mouseY);
			}
		}

		// Right top: Active Coach Drill Tracker
		AimCoach.DrillProgress dp = ctrl.getDrillProgress();
		MinecraftDraw.drawInnerBox(g, rx, py + 36, rw, 104);
		g.text(this.font, "Active drill", rx + 8, py + 43, MinecraftDraw.TEXT_MAIN, true);
		String donePlain = dp.completed ? "DONE!" : (dp.drill == CoachDrill.NONE ? "Off" : (dp.current + " / " + dp.target));
		g.text(this.font, donePlain, rx + rw - 8 - this.font.width(donePlain), py + 43,
				dp.completed ? MinecraftDraw.COL_HIT : MinecraftDraw.COL_AQUA, true);

		g.text(this.font, dp.drill.label(), rx + 8, py + 58, dp.drill == CoachDrill.NONE ? MinecraftDraw.TEXT_MUTED : MinecraftDraw.COL_CRIT, true);
		g.text(this.font, trim(dp.drill.description(), 42), rx + 8, py + 71, MinecraftDraw.TEXT_MUTED, false);

		int barX = rx + 8;
		int barY = py + 86;
		int barW = rw - 16;
		g.fill(barX, barY, barX + barW, barY + 8, 0xFF1F2724);
		if (dp.target > 0) {
			float pct = Math.min(1f, dp.current / (float) dp.target);
			int fillW = Math.round(pct * barW);
			if (fillW > 0) {
				g.fill(barX, barY, barX + fillW, barY + 8, dp.completed ? MinecraftDraw.COL_HIT : MinecraftDraw.COL_AQUA);
			}
		}
		g.text(this.font, "Completed this session: " + dp.completionsToday, rx + 8, py + 100, MinecraftDraw.TEXT_MUTED, false);

		// Right bottom: Style & Efficiency box
		MinecraftDraw.drawInnerBox(g, rx, py + 146, rw, ph - 158);
		g.text(this.font, "Style & efficiency", rx + 8, py + 153, MinecraftDraw.TEXT_MAIN, true);
		if (rec != null && rec.summary != null) {
			SessionSummary sum = rec.summary;
			g.text(this.font, String.format("Aim style: §b%s§r (%.0fms lock)", sum.aimStyle, sum.avgPreClickLockMs),
					rx + 8, py + 169, MinecraftDraw.TEXT_MAIN, false);

			// Airborne vs Grounded bars
			int bw = rw - 92;
			g.text(this.font, "Airborne", rx + 8, py + 189, MinecraftDraw.TEXT_MUTED, false);
			g.fill(rx + 60, py + 190, rx + 60 + bw, py + 197, 0xFF1F2724);
			if (sum.airborneSwings > 0) {
				g.fill(rx + 60, py + 190, rx + 60 + Math.round((sum.airborneHitRatePct / 100f) * bw), py + 197, MinecraftDraw.COL_CRIT);
			}
			String airTxt = sum.airborneSwings > 0 ? String.format("%.0f%%", sum.airborneHitRatePct) : "-";
			g.text(this.font, airTxt, rx + rw - 8 - this.font.width(airTxt), py + 189, MinecraftDraw.TEXT_MAIN, false);

			g.text(this.font, "Grounded", rx + 8, py + 206, MinecraftDraw.TEXT_MUTED, false);
			g.fill(rx + 60, py + 207, rx + 60 + bw, py + 214, 0xFF1F2724);
			if (sum.groundedSwings > 0) {
				g.fill(rx + 60, py + 207, rx + 60 + Math.round((sum.groundedHitRatePct / 100f) * bw), py + 214, MinecraftDraw.COL_HIT);
			}
			String gndTxt = sum.groundedSwings > 0 ? String.format("%.0f%%", sum.groundedHitRatePct) : "-";
			g.text(this.font, gndTxt, rx + rw - 8 - this.font.width(gndTxt), py + 206, MinecraftDraw.TEXT_MAIN, false);

			g.text(this.font, "Sweet spot: §a" + sum.sweetSpotRange, rx + 8, py + 225, MinecraftDraw.TEXT_MAIN, false);
			g.text(this.font, String.format(Locale.ROOT, "W-Tap %.0f%% · Strafe %.0f%% · HS:%d · SB:%d",
					sum.sprintResetRatePct, sum.strafeActivePct, sum.hitSelectCount, sum.shieldBreaks),
					rx + 8, py + 239, MinecraftDraw.COL_AQUA, false);
		}
	}

	private void renderCalibrationView(GuiGraphicsExtractor g, SessionRecord rec, int mouseX, int mouseY) {
		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();
		CalibrationState cs = cfg.calibration;
		AimCalibration.SettingsSnapshot snap = ctrl.captureSettingsSnapshot(this.minecraft);
		AimCalibration.CalibrationReport report = AimCalibration.analyze(snap, ctrl.getConfig().mouseDpi, rec, ctrl.getSessions());
		cachedSensBoard = report.sensLeaderboard;
		hoveredSensRowIdx = -1;

		g.text(this.font, "Settings Calibration Lab", px + 76, py + 38, MinecraftDraw.TEXT_MAIN, true);

		int lx = px + 10;
		int lw = 266;
		int rx = px + 284;
		int rw = pw - 294;

		// Left-top box: Guided + Auto-Step PSA Run
		MinecraftDraw.drawInnerBox(g, lx, py + 56, lw, 122);
		float cm360 = AimMath.cmPer360(cfg.mouseDpi, snap.mcSensPct / 200.0);
		g.text(this.font, "Sensitivity calibration", lx + 8, py + 62, MinecraftDraw.TEXT_MAIN, true);
		String curTxt = String.format(Locale.ROOT, "%d%% · %.1f cm/360°", snap.mcSensPct, cm360);
		g.text(this.font, curTxt, lx + lw - 8 - this.font.width(curTxt), py + 62, MinecraftDraw.COL_AQUA, false);
		g.text(this.font, trim(report.guidedReason, 42), lx + 8, py + 78, MinecraftDraw.TEXT_MUTED, false);

		// Divider for Auto-Step section
		MinecraftDraw.drawHLine(g, lx + 6, lx + lw - 6, py + 116, MinecraftDraw.BORDER_LIGHT);
		String statusTxt = cs.runActive
				? String.format(Locale.ROOT, "§aRUNNING §r· Step %d/%d",
				Math.min(cs.currentStepIdx + 1, Math.max(1, cs.plannedStepsPct.size())),
				Math.max(1, cs.plannedStepsPct.size()))
				: "Auto-Step PSA Run (between matches)";
		g.text(this.font, statusTxt, lx + 8, py + 122, MinecraftDraw.TEXT_MAIN, false);

		String bracket;
		if (!cs.plannedStepsPct.isEmpty()) {
			StringBuilder sb = new StringBuilder("[");
			for (int i = 0; i < cs.plannedStepsPct.size(); i++) {
				if (i > 0) sb.append(" → ");
				int v = cs.plannedStepsPct.get(i);
				if (cs.runActive && i == cs.currentStepIdx) sb.append("§b").append(v).append("%§7");
				else sb.append(v).append("%");
			}
			sb.append(']');
			bracket = sb.toString();
		} else {
			bracket = cs.lastActionNote != null && !cs.lastActionNote.isBlank()
					? trim(cs.lastActionNote, 42)
					: "Click Start to test a 4-step sens bracket.";
		}
		g.text(this.font, bracket, lx + 8, py + 137, MinecraftDraw.TEXT_MUTED, false);

		// Left-bottom box: Sensitivity & FOV Leaderboard
		MinecraftDraw.drawInnerBox(g, lx, py + 184, lw, ph - 196);
		g.text(this.font, "Sensitivity leaderboard", lx + 8, py + 190, MinecraftDraw.TEXT_MAIN, true);
		g.text(this.font, "Click to apply", lx + lw - 8 - this.font.width("Click to apply"), py + 190, MinecraftDraw.TEXT_MUTED, false);

		sensBoardX = lx + 6;
		sensBoardY = py + 204;
		sensBoardW = lw - 12;
		if (report.sensLeaderboard.isEmpty()) {
			g.text(this.font, "No tested sensitivities yet.", lx + 8, py + 224, MinecraftDraw.TEXT_MUTED, false);
			g.text(this.font, "Finish a match or click Demo.", lx + 8, py + 238, MinecraftDraw.COL_AQUA, false);
		} else {
			int maxRows = Math.min(4, report.sensLeaderboard.size());
			for (int i = 0; i < maxRows; i++) {
				AimCalibration.SensBucket b = report.sensLeaderboard.get(i);
				int ry = sensBoardY + i * 21;
				boolean isCurrent = b.sensPct == snap.mcSensPct;
				boolean hover = mouseX >= sensBoardX && mouseX <= sensBoardX + sensBoardW && mouseY >= ry && mouseY < ry + 19;
				g.fill(sensBoardX, ry, sensBoardX + sensBoardW, ry + 19,
						hover ? MinecraftDraw.BG_ROW_ACTIVE : (isCurrent ? 0xD0202C27 : MinecraftDraw.BG_ROW));
				if (i == 0) g.fill(sensBoardX, ry, sensBoardX + 3, ry + 19, MinecraftDraw.COL_HIT);
				else if (isCurrent) g.fill(sensBoardX, ry, sensBoardX + 3, ry + 19, MinecraftDraw.COL_AQUA);

				g.text(this.font, b.sensPct + "%" + (isCurrent ? " *" : ""), sensBoardX + 8, ry + 6,
						i == 0 ? MinecraftDraw.COL_HIT : MinecraftDraw.TEXT_MAIN, true);
				String mid = String.format(Locale.ROOT, "%.1f · %.0f%% Hit · %dm", b.avgAimScore, b.avgHitRatePct, b.matches);
				g.text(this.font, mid, sensBoardX + sensBoardW - 8 - this.font.width(mid), ry + 6, MinecraftDraw.TEXT_MUTED, false);
				if (hover) {
					hoveredSensRowIdx = i;
					g.setComponentTooltipForNextFrame(this.font, List.of(
							Component.literal(b.sensPct + "% sens · " + b.totalSwings + " swings"),
							Component.literal(String.format(Locale.ROOT, "Overshoot %.0f%% · Avg err %.2f°", b.avgOvershootPct, b.avgErrorDeg)),
							Component.literal("§7Click to apply " + b.sensPct + "%")
					), mouseX, mouseY);
				}
			}
		}

		// Bottom FOV line
		MinecraftDraw.drawHLine(g, lx + 6, lx + lw - 6, py + 292, MinecraftDraw.BORDER_LIGHT);
		String fovLine = !report.fovLeaderboard.isEmpty()
				? String.format(Locale.ROOT, "Best FOV: %d (%.1f score · %dm)  ·  Now: %d",
				report.fovLeaderboard.getFirst().fov, report.fovLeaderboard.getFirst().avgAimScore,
				report.fovLeaderboard.getFirst().matches, snap.fov)
				: ("Current FOV: " + snap.fov + " (play to rank)");
		g.text(this.font, trim(fovLine, 42), lx + 8, py + 299, MinecraftDraw.COL_AQUA, false);

		// Right column: PvP Settings Audit (4 cards)
		MinecraftDraw.drawInnerBox(g, rx, py + 56, rw, ph - 68);
		g.text(this.font, "PvP settings audit", rx + 8, py + 62, MinecraftDraw.TEXT_MAIN, true);
		for (int i = 0; i < Math.min(4, report.audits.size()); i++) {
			AimCalibration.SettingAudit aud = report.audits.get(i);
			int cy = py + 74 + i * 54;
			g.fill(rx + 6, cy, rx + rw - 6, cy + 50, MinecraftDraw.BG_ROW);
			int sCol = "FIX".equals(aud.status) ? MinecraftDraw.COL_MISS
					: ("TIP".equals(aud.status) ? MinecraftDraw.COL_CRIT : MinecraftDraw.COL_HIT);
			g.fill(rx + 6, cy, rx + 9, cy + 50, sCol);

			g.text(this.font, aud.title, rx + 14, cy + 6, MinecraftDraw.TEXT_MAIN, true);
			g.text(this.font, aud.status, rx + 14, cy + 19, sCol, true);
			String change = "OK".equals(aud.status)
					? ("Now: " + aud.currentVal)
					: (aud.currentVal + " → " + aud.targetVal);
			g.text(this.font, change, rx + 42, cy + 19, MinecraftDraw.COL_AQUA, false);
			g.text(this.font, trim(aud.reason, 42), rx + 14, cy + 34, MinecraftDraw.TEXT_MUTED, false);
		}
		g.text(this.font, "Safe: edits mc.options between matches only.", rx + 8, py + 296, MinecraftDraw.TEXT_MUTED, false);
	}

	private void drawDeltaLine(GuiGraphicsExtractor g, int x, int y, int w, String label, float delta, boolean higherIsBetter, String unit) {
		g.text(this.font, label, x, y, MinecraftDraw.TEXT_MUTED, false);
		boolean good = higherIsBetter ? delta >= 0 : delta <= 0;
		int col = Math.abs(delta) < 0.05f ? MinecraftDraw.TEXT_MUTED : (good ? MinecraftDraw.COL_HIT : MinecraftDraw.COL_MISS);
		String txt = String.format("%+.1f%s", delta, unit);
		g.text(this.font, txt, x + w - this.font.width(txt), y, col, true);
	}

	private void renderSessionsView(GuiGraphicsExtractor g, SessionRecord cur, int mouseX, int mouseY) {
		g.text(this.font, "Filter:", px + 12, py + 41, MinecraftDraw.TEXT_MUTED, false);

		List<SessionRecord> list = filteredSessions();
		MinecraftDraw.drawInnerBox(g, sessListX, sessListY, sessListW, sessListH);
		int rowH = 24;
		int maxVisible = Math.max(1, (sessListH - 4) / rowH);
		sessionScroll = Math.max(0, Math.min(Math.max(0, list.size() - maxVisible), sessionScroll));

		if (list.isEmpty()) {
			g.centeredText(this.font, "§7No matching sessions", sessListX + sessListW / 2, sessListY + sessListH / 2 - 4, MinecraftDraw.TEXT_MUTED);
		} else {
			for (int i = 0; i < maxVisible && (sessionScroll + i) < list.size(); i++) {
				int idx = sessionScroll + i;
				SessionRecord s = list.get(idx);
				int ry = sessListY + 2 + i * rowH;
				boolean sel = (s == cur);
				boolean hover = !sel && mouseX >= sessListX + 2 && mouseX <= sessListX + sessListW - 2 && mouseY >= ry && mouseY < ry + rowH - 1;
				g.fill(sessListX + 2, ry, sessListX + sessListW - 2, ry + rowH - 1,
						sel ? MinecraftDraw.BG_ROW_ACTIVE : (hover ? 0xD0212A26 : MinecraftDraw.BG_ROW));
				if (sel) g.fill(sessListX + 2, ry, sessListX + 4, ry + rowH - 1, MinecraftDraw.COL_ACCENT);

				String grade = (s.summary != null && s.summary.aimGrade != null) ? s.summary.aimGrade : "-";
				g.text(this.font, grade, sessListX + 8, ry + 4, MinecraftDraw.gradeColor(grade), true);
				g.text(this.font, trim(s.name != null ? s.name : "Session", 26), sessListX + 26, ry + 3, MinecraftDraw.TEXT_MAIN, false);
				int sw = s.swings != null ? s.swings.size() : 0;
				float hr = s.summary != null ? s.summary.hitRatePct : 0f;
				String meta = (s.kitName != null ? s.kitName + " · " : "") + sw + "sw · " + Math.round(hr) + "%";
				g.text(this.font, trim(meta, 32), sessListX + 26, ry + 13, MinecraftDraw.TEXT_MUTED, false);
			}
		}

		// Right details panel
		int dx = sessListX + sessListW + 10;
		int dw = px + pw - 12 - dx;
		MinecraftDraw.drawInnerBox(g, dx, sessListY, dw, sessListH);
		g.text(this.font, "Selected session", dx + 8, sessListY + 8, MinecraftDraw.TEXT_MAIN, true);
		if (cur != null && cur.summary != null) {
			g.text(this.font, trim(cur.name, 30), dx + 8, sessListY + 24, MinecraftDraw.COL_AQUA, true);
			g.text(this.font, String.format(Locale.ROOT, "Grade %s (%.1f) · %.0f%% Hit · %d sw",
					cur.summary.aimGrade == null ? "-" : cur.summary.aimGrade,
					cur.summary.aimScore, cur.summary.hitRatePct, cur.summary.totalSwings),
					dx + 8, sessListY + 38, MinecraftDraw.TEXT_MAIN, false);
			String info = (cur.opponentName != null ? "vs " + cur.opponentName : "No opponent")
					+ (cur.kitName != null ? " · " + cur.kitName : "");
			g.text(this.font, trim(info, 34), dx + 8, sessListY + 51, MinecraftDraw.TEXT_MUTED, false);
			g.text(this.font, "Rename:", dx + 8, py + 132, MinecraftDraw.TEXT_MUTED, false);
			g.text(this.font, "Style: " + cur.summary.aimStyle + " · " + cur.summary.sweetSpotRange,
					dx + 8, py + 226, MinecraftDraw.TEXT_MUTED, false);
		}
	}

	private void renderVisuals(GuiGraphicsExtractor g, SessionRecord rec, int mouseX, int mouseY) {
		hoveredReticleIdx = -1;
		hoveredFightIdx = -1;
		if (rec == null || rec.summary == null) return;
		SessionSummary sum = rec.summary;

		int cardW = (pw - 26) / 2;
		g.text(this.font, "Aim profile (vs 85 reference)", px + 12, py + 36, MinecraftDraw.TEXT_MAIN, true);
		MinecraftDraw.drawRadar(g, this.font, px + 10, py + 48, cardW, 148, sum.radar);

		g.text(this.font, "Impact reticle (ΔYaw° × ΔPitch°)", px + 18 + cardW, py + 36, MinecraftDraw.TEXT_MAIN, true);
		hoveredReticleIdx = MinecraftDraw.drawAngularReticle(g, this.font, px + 16 + cardW, py + 48, cardW, 148, rec.swings, mouseX, mouseY);
		if (hoveredReticleIdx >= 0 && hoveredReticleIdx < rec.swings.size()) {
			SwingRecord rs = rec.swings.get(hoveredReticleIdx);
			List<Component> tip = List.of(
					Component.literal("#" + (hoveredReticleIdx + 1) + " · " + rs.verdict.name()
							+ (rs.missReason != null ? " (" + rs.missReason.label() + ")" : "")),
					Component.literal(String.format("ΔYaw %+.1f° · ΔPitch %+.1f°", rs.deltaYawDeg, rs.deltaPitchDeg)),
					Component.literal("§7Click to inspect in Swings")
			);
			g.setComponentTooltipForNextFrame(this.font, tip, mouseX, mouseY);
		}

		// Bottom 3 cards: Reach, Weapons, Fights
		int by = py + 202;
		int bh = ph - 214;
		int tw = (pw - 32) / 3;

		MinecraftDraw.drawReachHistogram(g, this.font, px + 10, by, tw, bh, sum.spacingBuckets, sum.sweetSpotRange);
		MinecraftDraw.drawWeaponBreakdown(g, this.font, px + 16 + tw, by, tw, bh, sum.weaponStats);

		int fx = px + 22 + tw * 2;
		MinecraftDraw.drawInnerBox(g, fx, by, tw, bh);
		g.text(this.font, "Fights (" + sum.engagements.size() + ")", fx + 6, by + 6, MinecraftDraw.TEXT_MAIN, true);
		int fy = by + 20;
		for (int i = 0; i < Math.min(5, sum.engagements.size()) && fy <= by + bh - 12; i++) {
			EngagementStats e = sum.engagements.get(i);
			boolean fHover = mouseX >= fx + 4 && mouseX <= fx + tw - 4 && mouseY >= fy - 1 && mouseY <= fy + 12;
			if (fHover) {
				hoveredFightIdx = i;
				g.fill(fx + 4, fy - 1, fx + tw - 4, fy + 12, 0x22FFFFFF);
				List<Component> tip = List.of(
						Component.literal("Fight F" + e.index + " (" + e.swings + " sw · First hit " + (e.firstHitLanded ? "WON" : "LOST") + ")"),
						Component.literal("§7Click to inspect fight")
				);
				g.setComponentTooltipForNextFrame(this.font, tip, mouseX, mouseY);
			}
			String row = String.format("F%d  %dsw  %.0f%%  %dc  %s",
					e.index, e.swings, e.hitRatePct, e.crits, e.firstHitLanded ? "§aW§f" : "§cL§f");
			g.text(this.font, row, fx + 6, fy, MinecraftDraw.TEXT_MAIN, false);
			fy += 15;
		}
	}

	private void renderSwings(GuiGraphicsExtractor g, SessionRecord rec, int mouseX, int mouseY) {
		List<SwingRecord> list = filteredSwings(rec);
		MinecraftDraw.drawInnerBox(g, listX, listY, listW, listH);

		int rowH = 22;
		int maxVisible = Math.max(1, (listH - 4) / rowH);
		swingScroll = Math.max(0, Math.min(Math.max(0, list.size() - maxVisible), swingScroll));
		if (selectedSwingIdx >= list.size()) selectedSwingIdx = Math.max(0, list.size() - 1);

		for (int i = 0; i < maxVisible && (swingScroll + i) < list.size(); i++) {
			int idx = swingScroll + i;
			SwingRecord s = list.get(idx);
			int ry = listY + 2 + i * rowH;
			boolean sel = idx == selectedSwingIdx;
			boolean hover = !sel && mouseX >= listX + 2 && mouseX <= listX + listW - 2 && mouseY >= ry && mouseY < ry + rowH - 1;
			int bg = sel ? MinecraftDraw.BG_ROW_ACTIVE : (hover ? 0xD0212A26 : MinecraftDraw.BG_ROW);
			g.fill(listX + 2, ry, listX + listW - 2, ry + rowH - 1, bg);
			if (sel) g.fill(listX + 2, ry, listX + 4, ry + rowH - 1, MinecraftDraw.COL_ACCENT);

			g.item(MinecraftDraw.stackForItemId(s.weaponItemId), listX + 6, ry + 3);
			int rawNum = (rec != null && rec.swings != null) ? (rec.swings.indexOf(s) + 1) : (idx + 1);
			if (rawNum <= 0) rawNum = idx + 1;
			String vLabel = s.shieldBreak ? "STUN" : s.verdict.name();
			g.text(this.font, "#" + rawNum + " " + vLabel, listX + 26, ry + 3,
					s.shieldBreak ? MinecraftDraw.COL_AQUA : MinecraftDraw.verdictColor(s.verdict), false);
			String sub = s.missReason != null ? s.missReason.label() : String.format(Locale.ROOT, "%.1f° · %.0f%%", s.totalErrorDeg(), s.cooldownPct);
			g.text(this.font, trim(sub, Math.max(10, (listW - 30) / 5)), listX + 26, ry + 12, MinecraftDraw.TEXT_MUTED, false);
		}

		// Crisp vertical scroll thumb when list overflows viewport
		if (list.size() > maxVisible) {
			int trackTop = listY + 2;
			int trackH = listH - 4;
			int thumbH = Math.max(12, Math.round((maxVisible / (float) list.size()) * trackH));
			int maxScroll = list.size() - maxVisible;
			int thumbY = trackTop + Math.round((swingScroll / (float) maxScroll) * (trackH - thumbH));
			g.fill(listX + listW - 4, trackTop, listX + listW - 1, trackTop + trackH, 0x44000000);
			g.fill(listX + listW - 4, thumbY, listX + listW - 1, thumbY + thumbH, MinecraftDraw.BORDER_LIGHT);
		}

		// Right stage: 2D Aim Path + Hitbox + Telemetry
		SwingRecord sel = (!list.isEmpty() && selectedSwingIdx < list.size()) ? list.get(selectedSwingIdx) : null;

		int animLimit = -1;
		if (animStartMs > 0 && sel != null && sel.trajectory != null && !sel.trajectory.isEmpty()) {
			long elapsed = System.currentTimeMillis() - animStartMs;
			float t = elapsed / 1600.0f;
			if (t >= 1.0f) {
				animStartMs = -1L;
			} else {
				animLimit = Math.max(0, (int) Math.floor(t * (sel.trajectory.size() - 1)));
			}
		}
		MinecraftDraw.drawAimPath(g, this.font, pathX, pathY, pathW, pathH, sel, animLimit);
		if (animStartMs < 0 && sel != null) {
			String hint = "Click / Space";
			g.text(this.font, hint, pathX + pathW - 6 - this.font.width(hint), pathY + 5, MinecraftDraw.TEXT_MUTED, false);
		}

		// Right telemetry column
		int tx = pathX + pathW + 10;
		int tw = px + pw - 10 - tx;
		MinecraftDraw.drawInnerBox(g, tx, pathY, tw, pathH);
		if (sel != null) {
			g.text(this.font, sel.verdict.name(), tx + 8, pathY + 8, MinecraftDraw.verdictColor(sel.verdict), true);
			g.text(this.font, sel.missReason != null ? sel.missReason.label() : "Landed clean", tx + 8, pathY + 20, MinecraftDraw.TEXT_MUTED, false);
			String[][] rows = {
					{ "Yaw err", String.format("%+.2f°", sel.deltaYawDeg) },
					{ "Pitch err", String.format("%+.2f°", sel.deltaPitchDeg) },
					{ "Distance", sel.hasTarget ? String.format("%.2f b", sel.targetDistanceBlocks) : "n/a" },
					{ "Cooldown", String.format("%.0f%%", sel.cooldownPct) },
					{ "Flick", String.format("%.0f °/s", sel.flickDegPerSec) },
					{ "Peak vel", String.format("%.0f °/s", sel.peakVelDegPerSec) },
					{ "Overshoot", String.format("%.1f° (%.0f%%)", sel.overshootDeg, sel.overshootRatio * 100f) },
					{ "Recovery", sel.recoveryMs != null ? String.format("%.0f ms", sel.recoveryMs) : "n/a" },
					{ "Hit reg", sel.hitRegMs != null ? String.format("%.0f ms", sel.hitRegMs) : "n/a" },
					{ "Smooth", String.format("%.0f / 100", sel.smoothness) },
					{ "Shake", String.format("%.1f", sel.clickShake) },
					{ "Approach", sel.approachDir },
			};
			int ry = pathY + 38;
			for (String[] r : rows) {
				g.text(this.font, r[0], tx + 8, ry, MinecraftDraw.TEXT_MUTED, false);
				g.text(this.font, r[1], tx + tw - 8 - this.font.width(r[1]), ry, MinecraftDraw.TEXT_MAIN, false);
				ry += 15;
				if (ry > pathY + pathH - 14) break;
			}
		}
	}

	private void renderSettings(GuiGraphicsExtractor g) {
		AimSessionController ctrl = AimSessionController.get();
		AimConfig cfg = ctrl.getConfig();
		double mcSens = ctrl.currentMcSensInternal();
		float cm360 = AimMath.cmPer360(cfg.mouseDpi, mcSens);

		boolean inWorld = this.minecraft != null && this.minecraft.level != null;
		boolean inSpecOrCreative = this.minecraft != null
				&& this.minecraft.gameMode != null
				&& (this.minecraft.gameMode.getPlayerMode() == GameType.SPECTATOR
				|| this.minecraft.gameMode.getPlayerMode() == GameType.CREATIVE);
		String stReason = ctrl.getMatchGate().stateReason(
				inWorld, inSpecOrCreative, ctrl.getLiveNearestOpponentDist(), ctrl.getLiveMaxReach(), cfg, System.currentTimeMillis()
		);

		if (!advancedSettingsOpen) {
			// Default Simple Settings View
			g.text(this.font, trim(cfg.preset.description(), (pw - 28) / 5), px + 14, py + 64, MinecraftDraw.TEXT_MUTED, false);
			g.text(this.font, "Auto-split, name, kit, drill & debrief", px + 14, py + 108, MinecraftDraw.TEXT_MUTED, false);

			String dpiTxt = "Mouse DPI: " + cfg.mouseDpi;
			g.text(this.font, dpiTxt, px + 12 + (248 - this.font.width(dpiTxt)) / 2, py + 163, MinecraftDraw.TEXT_MAIN, false);
			g.text(this.font, "Keys: K open menu · F8 force ON/Pause · /aim", px + 14, py + 240, MinecraftDraw.TEXT_MUTED, false);

			// Right column: Live Smart Status Card
			int rx = px + 272;
			int rw = pw - 284;
			MinecraftDraw.drawInnerBox(g, rx, py + 84, rw, ph - 96);
			g.text(this.font, "Live status", rx + 10, py + 94, MinecraftDraw.TEXT_MAIN, true);
			g.text(this.font, "State: §b" + trim(stReason, 32), rx + 10, py + 114, MinecraftDraw.TEXT_MAIN, false);

			SessionRecord cur = ctrl.getCurrentSession();
			String opp = (cur != null && cur.opponentName != null) ? cur.opponentName : "Detecting...";
			String kit = (cur != null && cur.kitName != null) ? cur.kitName : "Detecting...";
			g.text(this.font, "Opponent: §f" + trim(opp, 26), rx + 10, py + 132, MinecraftDraw.TEXT_MUTED, false);
			g.text(this.font, "Kit: §f" + trim(kit, 30), rx + 10, py + 148, MinecraftDraw.TEXT_MUTED, false);
			g.text(this.font, String.format(Locale.ROOT, "Sens: %d%% · %.1f cm/360°", Math.round(mcSens * 200), cm360),
					rx + 10, py + 168, MinecraftDraw.COL_AQUA, false);
			g.text(this.font, "Drill: " + cfg.activeDrill.label(), rx + 10, py + 186, MinecraftDraw.TEXT_MUTED, false);
			int ignAll = ctrl.getMatchGate().getIgnoredSwings();
			int ignApp = ctrl.getMatchGate().getIgnoredApproachSwings();
			String ignTxt = ignApp > 0
					? ("Ignored: " + ignAll + " (" + ignApp + " approach)")
					: ("Lobby ignored: " + ignAll + " swings");
			g.text(this.font, ignTxt, rx + 10, py + 204, MinecraftDraw.TEXT_MUTED, false);
			String calTxt = cfg.calibration.runActive
					? "Calibration: §aRUNNING"
					: (cfg.calibration.hasBackup ? "Backup saved (can revert)" : "Ready to calibrate");
			g.text(this.font, calTxt, rx + 10, py + 224, MinecraftDraw.TEXT_MUTED, false);
			return;
		}

		// Advanced Power-User View
		int lx = px + 12;
		String dpiTxt = "DPI: " + cfg.mouseDpi;
		int dpiW = this.font.width(dpiTxt);
		g.text(this.font, dpiTxt, lx + (164 - dpiW) / 2, py + 220, MinecraftDraw.TEXT_MAIN, false);

		g.text(this.font, String.format(Locale.ROOT, "MC Sens: %d%% · %.1f cm/360°", Math.round(mcSens * 200), cm360),
				lx, py + 258, MinecraftDraw.COL_AQUA, false);
		g.text(this.font, "State: " + trim(stReason, 22), lx, py + 271, MinecraftDraw.TEXT_MUTED, false);

		ScoreboardSignal sig = ctrl.getMatchGate().getScoreboardSignal();
		int ignApp = ctrl.getMatchGate().getIgnoredApproachSwings();
		String bTxt = ignApp > 0
				? ("Board: " + sig.label() + " · Ign: " + ctrl.getMatchGate().getIgnoredSwings() + " (" + ignApp + " app)")
				: ("Board: " + sig.label() + " · Ign: " + ctrl.getMatchGate().getIgnoredSwings());
		g.text(this.font, bTxt, lx, py + 284, MinecraftDraw.TEXT_MUTED, false);

		// Right panel top: Recent server chat lines
		int rx = px + 188;
		int rw = pw - 198;
		g.text(this.font, "Recent server chat (+S start / +E end)", rx, py + 38, MinecraftDraw.TEXT_MAIN, true);
		List<String> lines = ctrl.getMatchGate().getRecentServerLines();
		if (lines.isEmpty()) {
			g.text(this.font, "No server system lines yet.", rx, py + 58, MinecraftDraw.TEXT_MUTED, false);
		} else {
			int maxRows = Math.min(5, lines.size());
			for (int i = 0; i < maxRows; i++) {
				String line = lines.get(lines.size() - 1 - i);
				g.text(this.font, trim(line, 44), rx, py + 56 + i * 22, MinecraftDraw.TEXT_MUTED, false);
			}
		}

		// Right panel bottom: Live scoreboard inspector
		int sbY = py + 178;
		int sbH = ph - 190;
		MinecraftDraw.drawInnerBox(g, rx, sbY, rw, sbH);
		g.text(this.font, "Live scoreboard", rx + 8, sbY + 7, MinecraftDraw.TEXT_MAIN, true);

		int badgeCol = switch (sig) {
			case IN_MATCH -> MinecraftDraw.COL_HIT;
			case LOBBY -> MinecraftDraw.COL_CRIT;
			case UNKNOWN -> MinecraftDraw.TEXT_MUTED;
		};
		String badge = sig.label().toUpperCase(Locale.ROOT);
		g.text(this.font, badge, rx + rw - 8 - this.font.width(badge), sbY + 7, badgeCol, true);

		String sbTitle = ctrl.getMatchGate().getScoreboardTitle();
		List<String> sbLines = ctrl.getMatchGate().getScoreboardLines();
		if (sbTitle.isEmpty() && sbLines.isEmpty()) {
			g.text(this.font, "No sidebar scoreboard detected.", rx + 8, sbY + 26, MinecraftDraw.TEXT_MUTED, false);
		} else {
			int curY = sbY + 22;
			if (!sbTitle.isEmpty()) {
				g.text(this.font, trim(sbTitle, 46), rx + 8, curY, MinecraftDraw.COL_AQUA, false);
				curY += 13;
			}
			for (int i = 0; i < Math.min(6, sbLines.size()) && curY <= sbY + sbH - 12; i++) {
				g.text(this.font, trim(sbLines.get(i), 50), rx + 8, curY, MinecraftDraw.TEXT_MUTED, false);
				curY += 12;
			}
		}
	}

	private void drawStatCell(GuiGraphicsExtractor g, int x, int y, int w, int h, String label, String value, int col) {
		MinecraftDraw.drawInnerBox(g, x, y, w, h);
		g.text(this.font, label, x + 6, y + 6, MinecraftDraw.TEXT_MUTED, false);
		g.text(this.font, value, x + 6, y + 18, col, true);
	}

	private void playClickSound() {
		if (this.minecraft != null) {
			this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
		}
	}

	private void inspectSwing(int rawSwingIdx, SwingFilter filter) {
		SessionRecord rec = AimSessionController.get().getCurrentSession();
		SwingRecord target = (rec != null && rawSwingIdx >= 0 && rawSwingIdx < rec.swings.size())
				? rec.swings.get(rawSwingIdx)
				: null;

		swingFilter = filter;
		activeTab = Tab.SWINGS;
		animStartMs = -1L;
		rebuildWidgets();

		List<SwingRecord> filtered = filteredSwings(rec);
		int fIdx = 0;
		if (target != null && !filtered.isEmpty()) {
			if (filter == SwingFilter.ALL) {
				fIdx = Math.max(0, Math.min(filtered.size() - 1, rawSwingIdx));
			} else {
				int found = filtered.indexOf(target);
				fIdx = found >= 0 ? found : 0;
			}
		}
		selectedSwingIdx = fIdx;
		int maxVisible = Math.max(1, (listH - 4) / 22);
		swingScroll = Math.max(0, Math.min(Math.max(0, filtered.size() - maxVisible), fIdx - maxVisible / 2));
		playClickSound();
	}

	private void ensureSelectionVisible(int totalSize) {
		int maxVisible = Math.max(1, (listH - 4) / 22);
		if (selectedSwingIdx < swingScroll) {
			swingScroll = selectedSwingIdx;
		} else if (selectedSwingIdx >= swingScroll + maxVisible) {
			swingScroll = selectedSwingIdx - maxVisible + 1;
		}
		swingScroll = Math.max(0, Math.min(Math.max(0, totalSize - maxVisible), swingScroll));
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (super.mouseClicked(event, doubleClick)) {
			return true;
		}
		if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
			SessionRecord rec = AimSessionController.get().getCurrentSession();
			double mx = event.x(), my = event.y();

			if (sessionsViewOpen) {
				if (mx >= sessListX && mx <= sessListX + sessListW && my >= sessListY + 2 && my <= sessListY + sessListH - 2) {
					int row = ((int) my - sessListY - 2) / 24;
					int maxVisible = Math.max(1, (sessListH - 4) / 24);
					if (row < 0 || row >= maxVisible) return false;
					int idx = sessionScroll + row;
					List<SessionRecord> list = filteredSessions();
					if (idx >= 0 && idx < list.size()) {
						AimSessionController ctrl = AimSessionController.get();
						int rawIdx = ctrl.getSessions().indexOf(list.get(idx));
						if (rawIdx >= 0) {
							ctrl.selectSession(rawIdx);
							selectedSwingIdx = 0;
							swingScroll = 0;
							playClickSound();
							rebuildWidgets();
						}
						return true;
					}
				}
				return false;
			}

			if (activeTab == Tab.OVERVIEW) {
				if (hoveredTimelineIdx >= 0) {
					inspectSwing(hoveredTimelineIdx, SwingFilter.ALL);
					return true;
				}
				if (hoveredOverviewFooter) {
					activeTab = Tab.COACH;
					calibrationViewOpen = true;
					playClickSound();
					rebuildWidgets();
					return true;
				}
				if (hoveredMissReason != null && rec != null) {
					int foundIdx = findMissIndex(rec, hoveredMissReason);
					inspectSwing(foundIdx, SwingFilter.MISS);
					return true;
				}
			} else if (activeTab == Tab.COACH && rec != null) {
				if (calibrationViewOpen) {
					if (hoveredSensRowIdx >= 0 && hoveredSensRowIdx < cachedSensBoard.size()) {
						int targetSens = cachedSensBoard.get(hoveredSensRowIdx).sensPct;
						if (AimSessionController.get().applySensitivityPct(this.minecraft, targetSens)) {
							playClickSound();
							rebuildWidgets();
						}
						return true;
					}
					return false;
				}
				if (hoveredHabitIdx >= 0 && hoveredHabitIdx < cachedHabits.size()) {
					MissReason mr = cachedHabits.get(hoveredHabitIdx).focusReason;
					if (mr != null) {
						inspectSwing(findMissIndex(rec, mr), SwingFilter.MISS);
						return true;
					}
				}
			} else if (activeTab == Tab.VISUALS && rec != null) {
				if (hoveredReticleIdx >= 0) {
					inspectSwing(hoveredReticleIdx, SwingFilter.ALL);
					return true;
				}
				if (hoveredFightIdx >= 0 && rec.summary != null && hoveredFightIdx < rec.summary.engagements.size()) {
					int startIdx = 0;
					for (int k = 0; k < hoveredFightIdx; k++) {
						startIdx += rec.summary.engagements.get(k).swings;
					}
					inspectSwing(startIdx, SwingFilter.ALL);
					return true;
				}
			} else if (activeTab == Tab.SWINGS) {
				if (mx >= listX && mx <= listX + listW && my >= listY + 2 && my <= listY + listH - 2) {
					int row = ((int) my - listY - 2) / 22;
					int maxVisible = Math.max(1, (listH - 4) / 22);
					if (row < 0 || row >= maxVisible) return false;
					int idx = swingScroll + row;
					List<SwingRecord> list = filteredSwings(rec);
					if (idx >= 0 && idx < list.size()) {
						selectedSwingIdx = idx;
						animStartMs = -1L;
						playClickSound();
						return true;
					}
				}
				if (mx >= pathX && mx <= pathX + pathW && my >= pathY && my <= pathY + pathH) {
					animStartMs = System.currentTimeMillis();
					playClickSound();
					return true;
				}
			}
		}
		return false;
	}

	private static int findMissIndex(SessionRecord rec, MissReason reason) {
		if (rec == null || rec.swings == null) return 0;
		for (int i = 0; i < rec.swings.size(); i++) {
			SwingRecord s = rec.swings.get(i);
			if (s.verdict == Verdict.MISS
					&& (s.missReason == reason
					|| (reason == MissReason.TARGET_STRAFE && s.missReason == null))) {
				return i;
			}
		}
		return 0;
	}

	@Override
	public boolean mouseScrolled(double mx, double my, double hx, double vy) {
		if (sessionsViewOpen) {
			List<SessionRecord> list = filteredSessions();
			int maxVisible = Math.max(1, (sessListH - 4) / 24);
			int maxScroll = Math.max(0, list.size() - maxVisible);
			sessionScroll = Math.max(0, Math.min(maxScroll, sessionScroll - (int) Math.signum(vy)));
			return true;
		}
		if (activeTab == Tab.SWINGS) {
			List<SwingRecord> list = filteredSwings(AimSessionController.get().getCurrentSession());
			int maxVisible = Math.max(1, (listH - 4) / 22);
			int maxScroll = Math.max(0, list.size() - maxVisible);
			swingScroll = Math.max(0, Math.min(maxScroll, swingScroll - (int) Math.signum(vy)));
			return true;
		}
		return super.mouseScrolled(mx, my, hx, vy);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.key() == InputConstants.KEY_ESCAPE) {
			if (sessionsViewOpen) {
				sessionsViewOpen = false;
				rebuildWidgets();
				return true;
			}
			if (activeTab == Tab.COACH && calibrationViewOpen) {
				calibrationViewOpen = false;
				rebuildWidgets();
				return true;
			}
			if (activeTab == Tab.SETTINGS && advancedSettingsOpen) {
				advancedSettingsOpen = false;
				rebuildWidgets();
				return true;
			}
		}
		if (sessionsViewOpen) {
			return super.keyPressed(event);
		}
		if (activeTab == Tab.SWINGS) {
			List<SwingRecord> list = filteredSwings(AimSessionController.get().getCurrentSession());
			if (event.key() == InputConstants.KEY_DOWN || event.key() == InputConstants.KEY_J) {
				if (!list.isEmpty()) {
					selectedSwingIdx = (selectedSwingIdx + 1) % list.size();
					ensureSelectionVisible(list.size());
				}
				animStartMs = -1L;
				return true;
			}
			if (event.key() == InputConstants.KEY_UP || event.key() == InputConstants.KEY_K) {
				if (!list.isEmpty()) {
					selectedSwingIdx = (selectedSwingIdx - 1 + list.size()) % list.size();
					ensureSelectionVisible(list.size());
				}
				animStartMs = -1L;
				return true;
			}
			if (event.key() == InputConstants.KEY_SPACE) {
				animStartMs = System.currentTimeMillis();
				return true;
			}
		}
		return super.keyPressed(event);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private static String trim(String s, int max) {
		if (s == null) return "";
		return s.length() <= max ? s : s.substring(0, Math.max(0, max - 2)) + "..";
	}
}
