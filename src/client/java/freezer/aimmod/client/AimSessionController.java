package freezer.aimmod.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import freezer.aimmod.core.AimCalibration;
import freezer.aimmod.core.AimCoach;
import freezer.aimmod.core.AimMath;
import freezer.aimmod.core.AimModels.*;
import freezer.aimmod.core.MatchGate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Central client controller: manages config/session persistence in config/aim-analyzer/,
 * exact 3D post-click angular error computation, MatchGate filtering, and demo duel generation.
 */
public final class AimSessionController {
	private static final AimSessionController INSTANCE = new AimSessionController();
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private final MatchGate matchGate = new MatchGate();
	private final Deque<PendingSwing> pendingSwings = new ArrayDeque<>();
	private final List<SessionRecord> sessions = new ArrayList<>();
	private final AimCoach.DrillProgress drillProgress = new AimCoach.DrillProgress(CoachDrill.NONE);
	private AimConfig config = new AimConfig();
	private SessionRecord currentSession;
	private String lastDebriefSessionId;
	private int lastDebriefSwingCount;
	private String lastCalibratedSessionId;
	private static final int MAX_SAVED_SESSIONS = 40;
	private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "aim-analyzer-io");
		t.setDaemon(true);
		return t;
	});

	private long lastCommittedSwingMs = -1L;
	private final Map<String, Integer> sessionOpponentHits = new HashMap<>();
	private boolean wasOnGround = true;
	private boolean sprintDroppedSinceLastHit;
	private boolean tookDamageSinceLastSwing;
	private long lastPlayerDamagedMs = -1L;
	private Path configDir;
	private Path sessionsDir;
	private Path configFile;
	private String lastServerId;
	private boolean initialized;
	private int tickCounter;
	private ClientLevel lastLevel;
	private Vec3 lastPlayerPos;
	private int lastPlayerHurtTime;
	private boolean wasDead;
	private volatile float liveNearestOpponentDist = Float.POSITIVE_INFINITY;
	private volatile float liveMaxReach = 3.0f;

	private static final class PendingSwing {
		long clickNs;
		long timestampMs;
		Verdict verdict;
		MissReason preReason;
		float deltaYawDeg;
		float deltaPitchDeg;
		float targetDistBlocks;
		float halfWidthDeg;
		float halfHeightDeg;
		boolean hasTarget;
		float cooldownPct;
		String weaponItemId;
		float weaponCooldownMs;
		boolean inSpecOrCreative;
		WeakReference<LivingEntity> targetRef;
		int initialHurtTime;
		boolean hurtConfirmed;
		Long hurtObservedNs;
		boolean holdingLobbyItem;
		boolean holdingUtilityItem;
		boolean validPvpTarget;
		float nearestOppDistBlocks = Float.POSITIVE_INFINITY;
		float maxReachBlocks = 3.0f;
		boolean likelyNpc;
		boolean wasAirborne;
		boolean knockedAirborne;
		boolean wasSprinting;
		boolean sprintResetBetweenHits;
		boolean wasStrafing;
		int strafeDir;
		boolean wasHitSelect;
		boolean shieldBreak;
		boolean tookDamageBeforeSwing;
		String targetPlayerName;
		SessionRecord targetSession;
	}

	private AimSessionController() {}

	public static AimSessionController get() {
		return INSTANCE;
	}

	public synchronized void init(Minecraft mc) {
		if (initialized) return;
		initialized = true;
		configDir = mc.gameDirectory.toPath().resolve("config").resolve("aim-analyzer");
		sessionsDir = configDir.resolve("sessions");
		configFile = configDir.resolve("config.json");
		try {
			Files.createDirectories(sessionsDir);
		} catch (IOException ignored) {}

		loadConfig();
		drillProgress.reset(config.activeDrill);
		loadSessions();
		if (sessions.isEmpty()) {
			startNewSession("Session " + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
		} else {
			currentSession = sessions.getFirst();
		}
	}

	public synchronized AimConfig getConfig() { return config; }
	public synchronized MatchGate getMatchGate() { return matchGate; }
	public synchronized List<SessionRecord> getSessions() { return new ArrayList<>(sessions); }
	public synchronized SessionRecord getCurrentSession() { return currentSession; }
	public synchronized AimCoach.DrillProgress getDrillProgress() { return drillProgress; }
	public float getLiveNearestOpponentDist() { return liveNearestOpponentDist; }
	public float getLiveMaxReach() { return liveMaxReach; }

	public synchronized void cycleActiveDrill() {
		config.activeDrill = config.activeDrill.next();
		drillProgress.reset(config.activeDrill);
		saveConfig();
	}

	public synchronized void setActiveDrill(CoachDrill drill) {
		config.activeDrill = drill != null ? drill : CoachDrill.NONE;
		drillProgress.reset(config.activeDrill);
		saveConfig();
	}

	public synchronized void resetDrillProgress() {
		drillProgress.reset(config.activeDrill);
	}

	public synchronized void renameSession(SessionRecord rec, String newName) {
		if (rec == null) return;
		String trimmed = newName == null ? "" : newName.trim();
		if (trimmed.isEmpty()) return;
		rec.name = trimmed.length() > 36 ? trimmed.substring(0, 36) : trimmed;
		rec.customName = true;
		persistSession(rec);
	}

	public synchronized void deleteSession(SessionRecord rec) {
		if (rec == null) return;
		sessions.remove(rec);
		if (sessionsDir != null && rec.id != null) {
			Path file = sessionsDir.resolve(rec.id + ".json");
			IO_EXECUTOR.submit(() -> {
				try {
					Files.deleteIfExists(file);
				} catch (IOException ignored) {}
			});
		}
		if (currentSession == rec) {
			if (sessions.isEmpty()) {
				startNewSession(null);
			} else {
				currentSession = sessions.getFirst();
			}
		}
	}

	public synchronized boolean copyDiscordSummaryToClipboard(Minecraft mc, SessionRecord rec) {
		if (mc == null || mc.keyboardHandler == null || rec == null) return false;
		AimCoach.TrendReport trend = AimCoach.computeTrend(rec, sessions);
		String text = AimCoach.formatDiscordSummary(rec, trend);
		mc.keyboardHandler.setClipboard(text);
		return true;
	}

	public synchronized AimCalibration.SettingsSnapshot captureSettingsSnapshot(Minecraft mc) {
		if (mc == null || mc.options == null) {
			return new AimCalibration.SettingsSnapshot(100, 90, 100f, true, 100f);
		}
		int sensPct = (int) Math.round(mc.options.sensitivity().get() * 200.0);
		int fov = mc.options.fov().get();
		float fovEff = (float) Math.round(mc.options.fovEffectScale().get() * 100.0);
		boolean bob = mc.options.bobView().get();
		float tilt = (float) Math.round(mc.options.damageTiltStrength().get() * 100.0);
		return new AimCalibration.SettingsSnapshot(sensPct, fov, fovEff, bob, tilt);
	}

	private void stampSessionSettings(SessionRecord rec, Minecraft mc) {
		if (rec == null || mc == null || mc.options == null) return;
		AimCalibration.SettingsSnapshot snap = captureSettingsSnapshot(mc);
		rec.mcSensPct = snap.mcSensPct;
		rec.mcFov = snap.fov;
		rec.fovEffectPct = snap.fovEffectPct;
		rec.viewBobbing = snap.bobView;
		rec.damageTiltPct = snap.damageTiltPct;
	}

	private void ensureCalibrationBackup(Minecraft mc) {
		if (config.calibration.hasBackup || mc == null || mc.options == null) return;
		config.calibration.backupSens = mc.options.sensitivity().get();
		config.calibration.backupFov = mc.options.fov().get();
		config.calibration.backupFovEffect = mc.options.fovEffectScale().get();
		config.calibration.backupBobView = mc.options.bobView().get();
		config.calibration.backupDamageTilt = mc.options.damageTiltStrength().get();
		config.calibration.hasBackup = true;
		saveConfig();
	}

	public synchronized boolean applySensitivityPct(Minecraft mc, int sensPct) {
		if (mc == null || mc.options == null) return false;
		ensureCalibrationBackup(mc);
		int clamped = Math.max(0, Math.min(200, sensPct));
		mc.options.sensitivity().set(clamped / 200.0);
		mc.options.save();
		if (currentSession != null && currentSession.swings.isEmpty()) {
			currentSession.mcSensPct = clamped;
		}
		config.calibration.lastActionNote = "Applied sensitivity: " + clamped + "%";
		saveConfig();
		return true;
	}

	public synchronized boolean applySettingFix(Minecraft mc, String key, AimCalibration.CalibrationReport report) {
		if (mc == null || mc.options == null || key == null) return false;
		ensureCalibrationBackup(mc);
		switch (key) {
			case "SENS" -> {
				if (report != null && report.guidedSuggestedSensPct != null) {
					return applySensitivityPct(mc, report.guidedSuggestedSensPct);
				}
				return false;
			}
			case "BOB_VIEW" -> {
				mc.options.bobView().set(false);
				mc.options.save();
				config.calibration.lastActionNote = "Set View Bobbing -> OFF";
			}
			case "DAMAGE_TILT" -> {
				mc.options.damageTiltStrength().set(0.0);
				mc.options.save();
				config.calibration.lastActionNote = "Set Damage Tilt -> 0%";
			}
			case "FOV_EFFECT" -> {
				mc.options.fovEffectScale().set(0.0);
				mc.options.save();
				config.calibration.lastActionNote = "Set Dynamic FOV -> 0%";
			}
			default -> {
				return false;
			}
		}
		saveConfig();
		return true;
	}

	public synchronized int applyAllSafePvpFixes(Minecraft mc, AimCalibration.CalibrationReport report) {
		if (mc == null || mc.options == null || report == null || report.audits == null) return 0;
		int count = 0;
		for (AimCalibration.SettingAudit aud : report.audits) {
			if (!"SENS".equals(aud.key) && !"OK".equals(aud.status)) {
				if (applySettingFix(mc, aud.key, report)) count++;
			}
		}
		return count;
	}

	public synchronized boolean revertSettingsBackup(Minecraft mc) {
		if (mc == null || mc.options == null || !config.calibration.hasBackup) return false;
		mc.options.sensitivity().set(Math.max(0.0, Math.min(1.0, config.calibration.backupSens)));
		mc.options.fov().set(Math.max(30, Math.min(110, config.calibration.backupFov)));
		mc.options.fovEffectScale().set(Math.max(0.0, Math.min(1.0, config.calibration.backupFovEffect)));
		mc.options.bobView().set(config.calibration.backupBobView);
		mc.options.damageTiltStrength().set(Math.max(0.0, Math.min(1.0, config.calibration.backupDamageTilt)));
		mc.options.save();
		config.calibration.runActive = false;
		config.calibration.lastActionNote = "Reverted to original MC settings backup.";
		saveConfig();
		return true;
	}

	public synchronized void startCalibrationRun(Minecraft mc) {
		ensureCalibrationBackup(mc);
		AimCalibration.SettingsSnapshot snap = captureSettingsSnapshot(mc);
		float sensScore = (currentSession != null && currentSession.summary != null)
				? currentSession.summary.sensitivityScore : 0f;
		AimCalibration.startRun(config.calibration, snap, config.mouseDpi, sensScore);
		saveConfig();
	}

	public synchronized void stopCalibrationRun() {
		config.calibration.runActive = false;
		config.calibration.lastActionNote = "Calibration run stopped.";
		saveConfig();
	}

	public synchronized void cycleCalibrationMatchesPerStep() {
		int cur = config.calibration.matchesPerStep;
		config.calibration.matchesPerStep = cur >= 3 ? 1 : cur + 1;
		saveConfig();
	}

	private void maybeSendPostMatchDebrief(Minecraft mc) {
		maybeSendPostMatchDebrief(mc, true);
	}

	private void maybeSendPostMatchDebrief(Minecraft mc, boolean allowCalibrationApply) {
		if (mc == null || currentSession == null || currentSession.isDemo) return;
		int count = currentSession.swings.size();

		// 1. Auto-assign highest-impact Coach drill on Autopilot
		if (config.autopilot && config.autoCoachDrill && count >= 6
				&& (config.activeDrill == CoachDrill.NONE || drillProgress.completed)) {
			CoachDrill next = AimCoach.recommendDrillForSession(currentSession);
			if (next != null && next != CoachDrill.NONE) {
				config.activeDrill = next;
				drillProgress.reset(next);
				saveConfig();
			}
		}

		// 2. Optional post-match quiet chat debrief (with 1-click [Coach] and [Try XX%] pills!)
		if (config.postMatchDebrief && mc.gui != null && count >= 4
				&& !(Objects.equals(currentSession.id, lastDebriefSessionId) && count == lastDebriefSwingCount)) {
			lastDebriefSessionId = currentSession.id;
			lastDebriefSwingCount = count;

			AimCoach.TrendReport trend = AimCoach.computeTrend(currentSession, sessions);
			String summary = AimCoach.formatPostMatchDebrief(currentSession, trend);
			MutableComponent line = Component.literal("§7[Aim] §f" + summary + " ")
					.append(Component.literal("§b[Coach]").withStyle(style -> style
							.withClickEvent(new ClickEvent.RunCommand("/aim coach"))
							.withHoverEvent(new HoverEvent.ShowText(Component.literal("Click to open Aim Coach")))));

			if (allowCalibrationApply && !config.calibration.runActive) {
				AimCalibration.CalibrationReport cal = AimCalibration.analyze(
						captureSettingsSnapshot(mc), config.mouseDpi, currentSession, sessions
				);
				if (cal.guidedSuggestedSensPct != null) {
					int target = cal.guidedSuggestedSensPct;
					line.append(Component.literal(" "))
							.append(Component.literal("§a[Try " + target + "%]").withStyle(style -> style
									.withClickEvent(new ClickEvent.RunCommand("/aim applysens " + target))
									.withHoverEvent(new HoverEvent.ShowText(Component.literal("Click to apply " + target + "% sens (backup saved)")))));
				}
			}
			mc.gui.chatListener().handleSystemMessage(line, false);
		}

		// 3. Opt-in Auto-Step Calibration progression (STRICTLY on genuine LEFT_MATCH, never mid-fight idle split!)
		if (allowCalibrationApply && config.calibration.runActive && count >= 6
				&& !Objects.equals(currentSession.id, lastCalibratedSessionId)) {
			lastCalibratedSessionId = currentSession.id;
			if (currentSession.mcSensPct == null) {
				stampSessionSettings(currentSession, mc);
			}
			persistSession(currentSession);

			AimCalibration.StepResult res = AimCalibration.onMatchFinished(config.calibration, currentSession, sessions);
			saveConfig();
			if ((res.action == AimCalibration.StepAction.APPLY_SENS
					|| res.action == AimCalibration.StepAction.COMPLETED_LOCK_BEST)
					&& res.newSensPct != null) {
				applySensitivityPct(mc, res.newSensPct);
				if (mc.gui != null) {
					MutableComponent calLine = Component.literal("§7[Coach] §b" + res.message + " ")
							.append(Component.literal("§a[Lab]").withStyle(style -> style
									.withClickEvent(new ClickEvent.RunCommand("/aim calibrate"))
									.withHoverEvent(new HoverEvent.ShowText(Component.literal("Click to open Calibration Lab")))));
					mc.gui.chatListener().handleSystemMessage(calLine, false);
				}
			} else if (res.message != null && !res.message.isBlank() && mc.player != null) {
				mc.player.sendOverlayMessage(Component.literal("§b[Coach] " + res.message));
			}
		}
	}

	public synchronized void selectSession(int index) {
		if (index >= 0 && index < sessions.size()) {
			currentSession = sessions.get(index);
		}
	}

	public synchronized void saveConfig() {
		if (configFile == null) return;
		config.sanitize();
		final String json = GSON.toJson(config);
		final Path target = configFile;
		IO_EXECUTOR.submit(() -> {
			try {
				Files.writeString(target, json, StandardCharsets.UTF_8);
			} catch (IOException ignored) {}
		});
	}

	private void loadConfig() {
		if (configFile == null || !Files.exists(configFile)) {
			saveConfig();
			return;
		}
		try {
			AimConfig loaded = GSON.fromJson(Files.readString(configFile, StandardCharsets.UTF_8), AimConfig.class);
			if (loaded != null) {
				loaded.sanitize();
				config = loaded;
			}
		} catch (Exception ignored) {}
	}

	private void loadSessions() {
		sessions.clear();
		if (sessionsDir == null || !Files.isDirectory(sessionsDir)) return;
		try (var stream = Files.list(sessionsDir)) {
			List<Path> files = stream.filter(p -> p.toString().endsWith(".json")).toList();
			for (Path p : files) {
				try {
					SessionRecord rec = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), SessionRecord.class);
					if (rec != null && rec.id != null) {
						if (rec.swings != null && !rec.swings.isEmpty()) {
							double recSens = rec.mcSensPct != null ? rec.mcSensPct / 200.0 : currentMcSensInternal();
							rec.summary = AimMath.computeSummary(rec.swings, recSens, config.mouseDpi, rec.weaponCooldownMs);
							rec.summary.jumpResetCount = rec.jumpResetCount;
						}
						sessions.add(rec);
					}
				} catch (Exception ignored) {}
			}
		} catch (IOException ignored) {}
		sessions.sort((a, b) -> String.valueOf(b.startedAtIso).compareTo(String.valueOf(a.startedAtIso)));
		pruneOldSessions();
	}

	private void pruneOldSessions() {
		while (sessions.size() > MAX_SAVED_SESSIONS) {
			SessionRecord dropped = sessions.removeLast();
			if (sessionsDir != null && dropped != null && dropped.id != null) {
				final Path file = sessionsDir.resolve(dropped.id + ".json");
				IO_EXECUTOR.submit(() -> {
					try {
						Files.deleteIfExists(file);
					} catch (IOException ignored) {}
				});
			}
		}
	}

	private void persistSession(SessionRecord rec) {
		if (sessionsDir == null || rec == null || rec.id == null) return;
		final String json = GSON.toJson(rec);
		final Path p = sessionsDir.resolve(rec.id + ".json");
		IO_EXECUTOR.submit(() -> {
			try {
				Files.writeString(p, json, StandardCharsets.UTF_8);
			} catch (IOException ignored) {}
		});
	}

	public synchronized SessionRecord startNewSession(String name) {
		// Prevent piling up empty 0-swing sessions when auto-starting.
		if ((name == null || name.isBlank()) && currentSession != null
				&& currentSession.swings.isEmpty() && !currentSession.customName) {
			sessionOpponentHits.clear();
			lastCommittedSwingMs = -1L;
			currentSession.opponentName = matchGate.getOpponentName();
			currentSession.kitName = matchGate.getKitName();
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.player != null && currentSession.kitName == null) {
				currentSession.kitName = inferCurrentKit(mc.player);
			}
			autoNameSession(currentSession);
			stampSessionSettings(currentSession, mc);
			persistSession(currentSession);
			return currentSession;
		}

		sessionOpponentHits.clear();
		lastCommittedSwingMs = -1L;
		SessionRecord rec = new SessionRecord();
		rec.id = UUID.randomUUID().toString();
		rec.customName = name != null && !name.isBlank();
		rec.opponentName = matchGate.getOpponentName();
		rec.kitName = matchGate.getKitName();
		Minecraft mc = Minecraft.getInstance();
		if (mc != null && mc.player != null && rec.kitName == null) {
			rec.kitName = inferCurrentKit(mc.player);
		}
		String shortTime = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
		rec.name = rec.customName ? name : AimCoach.buildAutoSessionName(rec.opponentName, rec.kitName, shortTime);
		rec.startedAtIso = Instant.now().toString();
		rec.serverHost = lastServerId;
		stampSessionSettings(rec, mc);
		double sens = mc != null && mc.options != null ? mc.options.sensitivity().get() : 0.5;
		rec.summary = AimMath.computeSummary(rec.swings, sens, config.mouseDpi, rec.weaponCooldownMs);
		sessions.addFirst(rec);
		currentSession = rec;
		// Keep up to MAX_SAVED_SESSIONS recent sessions in memory and on disk.
		pruneOldSessions();
		persistSession(rec);
		return rec;
	}

	private void autoNameSession(SessionRecord rec) {
		if (rec == null || rec.customName) return;
		if (rec.opponentName == null && rec.kitName == null) return;
		String shortTime = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
		rec.name = AimCoach.buildAutoSessionName(rec.opponentName, rec.kitName, shortTime);
	}

	private static String inferCurrentKit(LocalPlayer player) {
		if (player == null) return null;
		List<String> ids = new ArrayList<>();
		for (int i = 0; i < 36; i++) {
			ItemStack st = player.getInventory().getItem(i);
			if (!st.isEmpty()) {
				Identifier id = BuiltInRegistries.ITEM.getKey(st.getItem());
				if (id != null) ids.add(id.toString());
			}
		}
		ItemStack off = player.getOffhandItem();
		if (!off.isEmpty()) {
			Identifier id = BuiltInRegistries.ITEM.getKey(off.getItem());
			if (id != null) ids.add(id.toString());
		}
		return AimCoach.inferKitFromItems(ids);
	}

	public synchronized void onServerMessage(Component message) {
		onServerMessage(message, false);
	}

	public synchronized void onServerMessage(Component message, boolean isOverlay) {
		if (message == null) return;
		String text = message.getString();
		if (text == null || text.isBlank()) return;
		MatchGate.Transition tr = matchGate.onServerMessage(text, isOverlay, config, System.currentTimeMillis());

		syncSessionMeta(tr);
	}

	public synchronized void onLocalPlayerAttack(Minecraft mc) {
		if (!initialized || mc.player == null || mc.level == null || mc.gui.screen() != null) return;
		LocalPlayer player = mc.player;

		// C3: Ignore left-clicks while hands busy, mining/breaking blocks, or hitting non-living entities (End Crystals, boats, frames).
		if (player.isHandsBusy()) return;
		HitResult hr = mc.hitResult;
		if (hr != null && hr.getType() == HitResult.Type.BLOCK) return;
		if (hr instanceof EntityHitResult ehr && !(ehr.getEntity() instanceof LivingEntity)) return;

		boolean inSpecOrCreative = false;
		if (mc.gameMode != null) {
			GameType mode = mc.gameMode.getPlayerMode();
			inSpecOrCreative = (mode == GameType.SPECTATOR || mode == GameType.CREATIVE);
		}

		ItemStack held = player.getMainHandItem();
		Identifier itemId = BuiltInRegistries.ITEM.getKey(held.getItem());
		String weaponId = itemId != null ? itemId.toString() : "minecraft:air";
		// M2: Exact per-swing weapon cooldown from MC attributes/effects (fixes Sword/Axe/Mace swaps!).
		float delayTicks = player.getCurrentItemAttackStrengthDelay();
		float weaponCdMs = delayTicks > 0.5f ? delayTicks * 50.0f : AimMath.weaponCooldownMs(weaponId);
		float cooldownPct = Math.max(0.0f, Math.min(100.0f, player.getAttackStrengthScale(0.5f) * 100.0f));
		long nowMs = System.currentTimeMillis();

		PendingSwing ps = new PendingSwing();
		ps.clickNs = System.nanoTime();
		ps.timestampMs = nowMs;
		ps.cooldownPct = cooldownPct;
		ps.weaponItemId = weaponId;
		ps.weaponCooldownMs = weaponCdMs;
		ps.inSpecOrCreative = inSpecOrCreative;
		ps.holdingLobbyItem = MatchGate.isLobbyItem(weaponId);
		ps.holdingUtilityItem = MatchGate.isUtilityItem(weaponId);
		ps.wasAirborne = !player.onGround() && !player.isInWater() && !player.onClimbable() && !player.isPassenger();
		ps.knockedAirborne = ps.wasAirborne && lastPlayerDamagedMs > 0 && (nowMs - lastPlayerDamagedMs) <= 900L;
		ps.wasSprinting = player.isSprinting();
		ps.sprintResetBetweenHits = sprintDroppedSinceLastHit && ps.wasSprinting;
		ps.tookDamageBeforeSwing = tookDamageSinceLastSwing;
		tookDamageSinceLastSwing = false;

		// Read-only strafe vector relative to player's horizontal look-right direction (MC yaw 0 = +Z, right = -X)
		Vec3 vel = player.getDeltaMovement();
		double yawRad = Math.toRadians(player.getYRot());
		double rightX = -Math.cos(yawRad);
		double rightZ = -Math.sin(yawRad);
		double lateral = vel.x * rightX + vel.z * rightZ;
		if (Math.abs(lateral) >= 0.04) {
			ps.wasStrafing = true;
			ps.strafeDir = lateral > 0 ? 1 : -1;
		}
		ps.targetSession = currentSession;

		Vec3 eye = player.getEyePosition();
		float pYaw = player.getYRot();
		float pPitch = player.getXRot();
		double maxReach = player.entityInteractionRange();
		ps.maxReachBlocks = (float) maxReach;

		if (hr instanceof EntityHitResult ehr && ehr.getEntity() instanceof LivingEntity target) {
			ps.targetRef = new WeakReference<>(target);
			ps.initialHurtTime = target.hurtTime;
			ps.validPvpTarget = isValidCombatTarget(mc, target, config);
			ps.likelyNpc = isLikelyLobbyNpc(mc, target);
			if (target instanceof Player p && !ps.likelyNpc) {
				ps.targetPlayerName = p.getName().getString();
			}

			AABB box = target.getBoundingBox();
			// C1: Aim at closest vertical point (eye-level) so optimal flat pitch≈0° aim has ~0° pitch error!
			Vec3 aimPoint = closestVerticalPoint(eye, box);
			float[] req = anglesTo(eye, aimPoint);
			ps.hasTarget = true;
			ps.deltaYawDeg = AimMath.round2(AimMath.wrapDeltaDeg(req[0], pYaw));
			ps.deltaPitchDeg = AimMath.round2(pPitch - req[1]);
			ps.targetDistBlocks = AimMath.round2(distanceToBox(eye, box));
			ps.nearestOppDistBlocks = ps.targetDistBlocks;
			float[] hw = angularHalfSize(box, ps.targetDistBlocks);
			ps.halfWidthDeg = hw[0];
			ps.halfHeightDeg = hw[1];

			boolean blockingFront = target.isBlocking() && isFacingAttacker(target, eye);
			String lw = weaponId.toLowerCase(Locale.ROOT);
			boolean isAxe = lw.contains("axe") && !lw.contains("pickaxe");
			if (blockingFront && isAxe) {
				// H1: Axe shield-stun/disable is a winning play, NOT a miss!
				ps.verdict = Verdict.HIT;
				ps.shieldBreak = true;
			} else if (blockingFront) {
				ps.verdict = Verdict.MISS;
				ps.preReason = MissReason.SHIELD_BLOCKED;
			} else if (target.hurtTime > 0) {
				ps.verdict = Verdict.MISS;
				ps.preReason = MissReason.IFRAME_WASTE;
			} else if (ps.wasAirborne && player.fallDistance > 0.0f
					&& !player.isSprinting()
					&& !player.hasEffect(MobEffects.BLINDNESS)
					&& cooldownPct > 90.0f) {
				// C2: Exact vanilla crit conditions (including !isSprinting and !BLINDNESS)!
				ps.verdict = Verdict.CRIT;
			} else {
				ps.verdict = Verdict.HIT;
			}
			if (ps.verdict != Verdict.MISS) {
				sprintDroppedSinceLastHit = false;
				ps.wasHitSelect = cooldownPct >= 92.0f && lastPlayerDamagedMs > 0
						&& (nowMs - lastPlayerDamagedMs) >= 120L && (nowMs - lastPlayerDamagedMs) <= 550L;
			}
		} else {
			ps.verdict = Verdict.MISS;
			ps.validPvpTarget = true;
			ps.nearestOppDistBlocks = nearestValidOpponentDistance(mc, player, eye, 12.0, config);
			// Strictly post-click geometry lookup to measure how far off the nearest opponent was.
			LivingEntity nearest = findNearestFrontTarget(mc, player, eye, pYaw, pPitch, config);
			if (nearest != null) {
				AABB box = nearest.getBoundingBox();
				Vec3 aimPoint = closestVerticalPoint(eye, box);
				float[] req = anglesTo(eye, aimPoint);
				ps.hasTarget = true;
				ps.deltaYawDeg = AimMath.round2(AimMath.wrapDeltaDeg(req[0], pYaw));
				ps.deltaPitchDeg = AimMath.round2(pPitch - req[1]);
				ps.targetDistBlocks = AimMath.round2(distanceToBox(eye, box));
				ps.nearestOppDistBlocks = Math.min(ps.nearestOppDistBlocks, ps.targetDistBlocks);
				float[] hw = angularHalfSize(box, ps.targetDistBlocks);
				ps.halfWidthDeg = hw[0];
				ps.halfHeightDeg = hw[1];

				// M1: Use exact player.entityInteractionRange() instead of hardcoded 3.0f!
				if (Math.abs(ps.deltaYawDeg) <= hw[0] * 1.15f
						&& Math.abs(ps.deltaPitchDeg) <= hw[1] * 1.05f
						&& ps.targetDistBlocks > (float) (maxReach - 0.08)
						&& ps.targetDistBlocks <= 4.6f) {
					ps.preReason = MissReason.OUT_OF_REACH;
				}
			}
		}

		pendingSwings.addLast(ps);
	}

	public synchronized void onEndClientTick(Minecraft mc) {
		if (!initialized) init(mc);

		// Track server changes cleanly.
		ServerData sd = mc.getCurrentServer();
		String curServer = sd != null ? sd.ip : (mc.hasSingleplayerServer() ? "Singleplayer" : null);
		if (!Objects.equals(curServer, lastServerId)) {
			lastServerId = curServer;
			matchGate.onServerChange();
		}

		long nowNs = System.nanoTime();
		long nowMs = System.currentTimeMillis();
		matchGate.pruneExpired(nowMs);

		// Track world/level changes, death, pearl-safe teleports, incoming damage, and scoreboard.
		if (mc.level != lastLevel) {
			ClientLevel prev = lastLevel;
			lastLevel = mc.level;
			lastPlayerPos = null;
			lastPlayerHurtTime = 0;
			wasDead = false;
			if (mc.level != null && prev != null) {
				MatchGate.Transition trWorld = matchGate.onTeleportOrDeathOrWorldChange(true, "World changed", config, nowMs);
				pendingSwings.clear();
				syncSessionMeta(trWorld);
			}
		}

		if (mc.player != null && mc.level != null) {
			LocalPlayer player = mc.player;
			liveNearestOpponentDist = nearestValidOpponentDistance(mc, player, player.getEyePosition(), 12.0, config);
			liveMaxReach = (float) player.entityInteractionRange();
			boolean inSpecOrCreative = false;
			if (mc.gameMode != null) {
				GameType mode = mc.gameMode.getPlayerMode();
				inSpecOrCreative = (mode == GameType.SPECTATOR || mode == GameType.CREATIVE);
			}

			// Track read-only sprint resets (W-tap / S-tap) & jump-resets
			if (!player.isSprinting()) {
				sprintDroppedSinceLastHit = true;
			}
			boolean onGround = player.onGround();
			if (!onGround && wasOnGround && lastPlayerDamagedMs > 0 && (nowMs - lastPlayerDamagedMs) <= 180L
					&& mc.options.keyJump.isDown()
					&& matchGate.effectiveState(true, inSpecOrCreative, config, nowMs) == MatchState.IN_MATCH
					&& currentSession != null) {
				currentSession.jumpResetCount++;
				if (currentSession.summary != null) {
					currentSession.summary.jumpResetCount = currentSession.jumpResetCount;
				}
			}
			wasOnGround = onGround;

			// Death disarm (propagates transition for debrief / calibration!)
			boolean dead = player.isDeadOrDying();
			if (dead && !wasDead) {
				MatchGate.Transition trDie = matchGate.onTeleportOrDeathOrWorldChange(false, "Died", config, nowMs);
				syncSessionMeta(trDie);
			}
			wasDead = dead;

			// Pearl-safe teleport disarm (propagates transition!)
			Vec3 pos = player.position();
			if (lastPlayerPos != null) {
				double moved = pos.distanceTo(lastPlayerPos);
				boolean lobbyWarp = (moved > 64.0 && !hasNearbyOpponent(mc, player, 12.0, config))
						|| (moved > 24.0 && player.hurtTime == 0 && hasLobbyItemInHotbar(player));
				if (lobbyWarp) {
					MatchGate.Transition trTp = matchGate.onTeleportOrDeathOrWorldChange(false, "Teleported", config, nowMs);
					syncSessionMeta(trTp);
				}
			}
			lastPlayerPos = pos;

			// Incoming damage tracking & auto-arm (works even while on fire!)
			int ht = player.hurtTime;
			if (ht > lastPlayerHurtTime && ht >= 7) {
				lastPlayerDamagedMs = nowMs;
				tookDamageSinceLastSwing = true;
				if (player.fallDistance < 2.5f) {
					boolean oppNear = hasNearbyOpponent(mc, player, 6.5, config);
					List<SwingRecord> flushed = matchGate.onPlayerDamaged(oppNear, inSpecOrCreative, config, nowMs);
					if (!flushed.isEmpty()) {
						commitSwings(mc, currentSession, flushed, currentSession != null ? currentSession.weaponCooldownMs : 625.0f);
					}
				}
			}
			lastPlayerHurtTime = ht;

			// Poll sidebar scoreboard every 10 ticks (~0.5s)
			if ((++tickCounter % 10) == 0) {
				Scoreboard sb = mc.level.getScoreboard();
				Objective obj = sb.getDisplayObjective(DisplaySlot.SIDEBAR);
				MatchGate.Transition tr;
				if (obj != null) {
					String title = obj.getDisplayName().getString();
					List<PlayerScoreEntry> entries = new ArrayList<>();
					for (PlayerScoreEntry entry : sb.listPlayerScores(obj)) {
						if (!entry.isHidden()) entries.add(entry);
					}
					entries.sort(Comparator.comparingInt(PlayerScoreEntry::value).reversed());
					List<String> lines = new ArrayList<>(Math.min(15, entries.size()));
					for (int i = 0; i < Math.min(15, entries.size()); i++) {
						PlayerScoreEntry entry = entries.get(i);
						String text;
						if (entry.display() != null) {
							text = entry.display().getString();
						} else {
							PlayerTeam team = sb.getPlayersTeam(entry.owner());
							text = PlayerTeam.formatNameForTeam(team, entry.ownerName()).getString();
						}
						lines.add(text);
					}
					tr = matchGate.onScoreboardLines(title, lines, config, nowMs);
				} else {
					tr = matchGate.onScoreboardLines("", List.of(), config, nowMs);
				}
				syncSessionMeta(tr);
			}
		} else {
			liveNearestOpponentDist = Float.POSITIVE_INFINITY;
			liveMaxReach = 3.0f;
		}

		// Poll hurtTime on ALL pending swings to catch server-confirmed hits and measure hitRegMs.
		for (PendingSwing ps : pendingSwings) {
			if (!ps.hurtConfirmed && ps.targetRef != null) {
				LivingEntity t = ps.targetRef.get();
				if (t != null && (t.hurtTime > ps.initialHurtTime || (ps.initialHurtTime == 0 && t.hurtTime > 0) || !t.isAlive())) {
					ps.hurtConfirmed = true;
					ps.hurtObservedNs = nowNs;
				}
			}
		}

		// Finalize swings after +160ms (or up to +240ms while waiting on server hurtTime confirmation for hits).
		while (!pendingSwings.isEmpty()) {
			PendingSwing head = pendingSwings.getFirst();
			long elapsedNs = nowNs - head.clickNs;
			boolean waitForHurt = head.verdict != Verdict.MISS || head.preReason == MissReason.IFRAME_WASTE;
			boolean ready = elapsedNs >= 160_000_000L
					&& (!waitForHurt || head.hurtConfirmed || head.targetRef == null || elapsedNs >= 240_000_000L);
			if (!ready) break;

			PendingSwing ps = pendingSwings.removeFirst();
			List<AngleSample> samples = RotationBuffer.slice(
					ps.clickNs - 250_000_000L,
					ps.clickNs + 155_000_000L
			);
			AimMath.TrajectoryAnalysis ta = AimMath.analyzeTrajectory(
					samples, ps.clickNs, ps.cooldownPct, ps.verdict, ps.preReason,
					ps.hasTarget, ps.deltaYawDeg, ps.halfWidthDeg, ps.deltaPitchDeg, ps.halfHeightDeg
			);

			SwingRecord rec = new SwingRecord();
			rec.id = UUID.randomUUID().toString();
			rec.timestampMs = ps.timestampMs;
			rec.verdict = ps.verdict;
			rec.missReason = ta.missReason;
			// H1: If server confirmed damage on a fire-tick/ping IFRAME_WASTE swing, upgrade back to HIT!
			if (ps.preReason == MissReason.IFRAME_WASTE && ps.hurtConfirmed) {
				rec.verdict = Verdict.HIT;
				rec.missReason = null;
			}
			rec.deltaYawDeg = ps.deltaYawDeg;
			rec.deltaPitchDeg = ps.deltaPitchDeg;
			rec.targetDistanceBlocks = ps.targetDistBlocks;
			rec.targetHalfWidthDeg = ps.halfWidthDeg;
			rec.targetHalfHeightDeg = ps.halfHeightDeg;
			rec.hasTarget = ps.hasTarget;
			rec.cooldownPct = AimMath.round1(ps.cooldownPct);
			rec.weaponCooldownMs = ps.weaponCooldownMs;
			rec.flickDegPerSec = ta.flickDegPerSec;
			rec.peakVelDegPerSec = ta.peakVelDegPerSec;
			rec.overshootRatio = ta.overshootRatio;
			rec.overshootDeg = ta.overshootDeg;
			rec.underflickDeg = ta.underflickDeg;
			rec.recoveryMs = ta.recoveryMs;
			rec.hitRegMs = (ps.hurtConfirmed && ps.hurtObservedNs != null)
					? AimMath.round1(Math.max(0.0f, (ps.hurtObservedNs - ps.clickNs) / 1_000_000.0f))
					: null;
			rec.wasAirborne = ps.wasAirborne;
			rec.knockedAirborne = ps.knockedAirborne;
			rec.wasSprinting = ps.wasSprinting;
			rec.sprintResetBetweenHits = ps.sprintResetBetweenHits;
			rec.wasStrafing = ps.wasStrafing;
			rec.strafeDir = ps.strafeDir;
			rec.wasHitSelect = ps.wasHitSelect;
			rec.shieldBreak = ps.shieldBreak;
			rec.tookDamageBeforeSwing = ps.tookDamageBeforeSwing;
			rec.preClickLockMs = ta.preClickLockMs;
			rec.smoothness = ta.smoothness;
			rec.clickShake = ta.clickShake;
			rec.verticalRatio = ta.verticalRatio;
			rec.approachDir = ta.approachDir;
			rec.weaponItemId = ps.weaponItemId;
			rec.trajectory = ta.trajectory;

			boolean validTarget = ps.validPvpTarget && (!ps.likelyNpc || ps.hurtConfirmed);
			List<SwingRecord> committed = matchGate.filterSwing(
					rec, ps.inSpecOrCreative, ps.hurtConfirmed, ps.holdingLobbyItem, validTarget,
					ps.nearestOppDistBlocks, ps.maxReachBlocks, ps.holdingUtilityItem, config, nowMs
			);
			if (!committed.isEmpty()) {
				SessionRecord target = ps.targetSession != null ? ps.targetSession : currentSession;
				if (ps.hurtConfirmed && ps.targetPlayerName != null && target != null) {
					int hits = sessionOpponentHits.merge(ps.targetPlayerName, 1, Integer::sum);
					if (matchGate.getOpponentName() == null && (target.opponentName == null || hits >= 2)) {
						String bestOpp = target.opponentName;
						int bestCnt = bestOpp != null ? sessionOpponentHits.getOrDefault(bestOpp, 0) : 0;
						if (hits > bestCnt) {
							target.opponentName = ps.targetPlayerName;
							autoNameSession(target);
						}
					}
				}
				commitSwings(mc, target, committed, ps.weaponCooldownMs);
			}
		}
	}

	private void commitSwings(Minecraft mc, SessionRecord target, List<SwingRecord> committed, float weaponCooldownMs) {
		if (target == null) target = startNewSession(null);

		// Smart idle auto-split (45s gap) for FFA / servers without chat or scoreboard match transitions
		// NEVER mutate mc.options.sensitivity mid-fight during an idle split! (allowCalibrationApply = false)
		if (config.autopilot && config.autoSplitMatches && target == currentSession
				&& !target.swings.isEmpty() && lastCommittedSwingMs > 0
				&& !committed.isEmpty()
				&& (committed.getFirst().timestampMs - lastCommittedSwingMs) > 45_000L) {
			maybeSendPostMatchDebrief(mc, false);
			target = startNewSession(null);
		}

		long prevSwingMs = target.swings.isEmpty() ? 0L : target.swings.getLast().timestampMs;
		for (SwingRecord s : committed) {
			if (drillProgress.recordSwing(s, prevSwingMs) && mc != null && mc.player != null) {
				mc.player.sendOverlayMessage(Component.literal("§a[Coach] Drill complete: " + drillProgress.drill.label() + "!"));
			}
			prevSwingMs = s.timestampMs;
		}
		if (!committed.isEmpty()) {
			lastCommittedSwingMs = committed.getLast().timestampMs;
		}

		target.weaponCooldownMs = weaponCooldownMs;
		target.serverHost = lastServerId;
		if (target.mcSensPct == null) {
			stampSessionSettings(target, mc);
		}
		if (target.kitName == null && mc != null && mc.player != null) {
			String inferred = inferCurrentKit(mc.player);
			if (inferred != null) {
				target.kitName = inferred;
				autoNameSession(target);
			}
		}
		target.swings.addAll(committed);
		double sens = target.mcSensPct != null
				? target.mcSensPct / 200.0
				: ((mc != null && mc.options != null) ? mc.options.sensitivity().get() : 0.5);
		target.summary = AimMath.computeSummary(target.swings, sens, config.mouseDpi, target.weaponCooldownMs);
		target.summary.jumpResetCount = target.jumpResetCount;
		persistSession(target);
	}

	private void syncSessionMeta(MatchGate.Transition tr) {
		if (currentSession != null) {
			boolean metaChanged = false;
			if (matchGate.getOpponentName() != null && !Objects.equals(currentSession.opponentName, matchGate.getOpponentName())) {
				currentSession.opponentName = matchGate.getOpponentName();
				autoNameSession(currentSession);
				metaChanged = true;
			}
			if (matchGate.getKitName() != null && !Objects.equals(currentSession.kitName, matchGate.getKitName())) {
				currentSession.kitName = matchGate.getKitName();
				autoNameSession(currentSession);
				metaChanged = true;
			}
			if (tr == MatchGate.Transition.LEFT_MATCH && matchGate.getMatchOutcome() != null) {
				currentSession.matchResult = matchGate.getMatchOutcome();
				metaChanged = true;
			}
			if (metaChanged) {
				persistSession(currentSession);
			}
		}

		if (tr == MatchGate.Transition.LEFT_MATCH) {
			maybeSendPostMatchDebrief(Minecraft.getInstance());
		}

		if (tr == MatchGate.Transition.ENTERED_MATCH && config.autoSplitMatches && currentSession != null && !currentSession.swings.isEmpty()) {
			startNewSession(null);
		}
	}

	private static boolean isNonCombatEntity(LivingEntity e) {
		return e instanceof ArmorStand
				|| e instanceof AbstractVillager
				|| e instanceof WanderingTrader
				|| e.isInvulnerable();
	}

	private static boolean isValidCombatTarget(Minecraft mc, LivingEntity target, AimConfig cfg) {
		if (isNonCombatEntity(target)) return false;
		if (target instanceof Player) return true;
		return cfg.allowPvEMobs || mc.hasSingleplayerServer();
	}

	private static boolean isLikelyLobbyNpc(Minecraft mc, LivingEntity target) {
		if (target instanceof Player p && !mc.hasSingleplayerServer() && mc.getConnection() != null) {
			return mc.getConnection().getPlayerInfo(p.getUUID()) == null;
		}
		return false;
	}

	private static boolean hasNearbyOpponent(Minecraft mc, LocalPlayer player, double radius, AimConfig cfg) {
		AABB box = player.getBoundingBox().inflate(radius);
		boolean allowMobs = cfg.allowPvEMobs || mc.hasSingleplayerServer();
		List<Entity> list = mc.level.getEntities(player, box, e ->
				e instanceof LivingEntity le
						&& le != player
						&& le.isAlive()
						&& !le.isInvisible()
						&& !isNonCombatEntity(le)
						&& (le instanceof Player || allowMobs)
		);
		return !list.isEmpty();
	}

	private static boolean hasLobbyItemInHotbar(LocalPlayer player) {
		for (int i = 0; i < 9; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty()) {
				Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
				if (id != null && MatchGate.isLobbyItem(id.toString())) {
					return true;
				}
			}
		}
		return false;
	}

	private static float nearestValidOpponentDistance(Minecraft mc, LocalPlayer player, Vec3 eye, double maxRadius, AimConfig cfg) {
		AABB box = player.getBoundingBox().inflate(maxRadius);
		boolean allowMobs = cfg.allowPvEMobs || mc.hasSingleplayerServer();
		List<Entity> list = mc.level.getEntities(player, box, e ->
				e instanceof LivingEntity le
						&& le != player
						&& le.isAlive()
						&& !le.isInvisible()
						&& !isNonCombatEntity(le)
						&& !isLikelyLobbyNpc(mc, le)
						&& (le instanceof Player || allowMobs)
		);
		float best = Float.POSITIVE_INFINITY;
		for (Entity e : list) {
			float d = distanceToBox(eye, e.getBoundingBox());
			if (d < best) best = d;
		}
		return best;
	}

	private static LivingEntity findNearestFrontTarget(Minecraft mc, LocalPlayer player, Vec3 eye, float pYaw, float pPitch, AimConfig cfg) {
		Vec3 look = player.getLookAngle();
		AABB search = player.getBoundingBox().inflate(5.8);
		List<Entity> candidates = mc.level.getEntities(player, search, e ->
				e instanceof LivingEntity le && le.isAlive() && !le.isInvisible() && !isNonCombatEntity(le)
						&& !isLikelyLobbyNpc(mc, le)
						&& isValidCombatTarget(mc, le, cfg)
		);
		LivingEntity best = null;
		double bestScore = Double.MAX_VALUE;
		for (Entity e : candidates) {
			LivingEntity le = (LivingEntity) e;
			Vec3 to = le.getBoundingBox().getCenter().subtract(eye);
			double dist = to.length();
			if (dist < 0.3 || dist > 5.8) continue;
			double dot = look.dot(to.normalize());
			if (dot < 0.65) continue;
			// Prioritize players over mobs.
			double score = dist * (1.25 - dot) * (le instanceof Player ? 0.5 : 1.0);
			if (score < bestScore) {
				bestScore = score;
				best = le;
			}
		}
		return best;
	}

	private static float[] anglesTo(Vec3 from, Vec3 to) {
		double dx = to.x - from.x;
		double dy = to.y - from.y;
		double dz = to.z - from.z;
		double horiz = Math.hypot(dx, dz);
		float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
		float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
		return new float[] { yaw, pitch };
	}

	private static float distanceToBox(Vec3 p, AABB b) {
		double cx = Math.max(b.minX, Math.min(p.x, b.maxX));
		double cy = Math.max(b.minY, Math.min(p.y, b.maxY));
		double cz = Math.max(b.minZ, Math.min(p.z, b.maxZ));
		return (float) p.distanceTo(new Vec3(cx, cy, cz));
	}

	private static float[] angularHalfSize(AABB box, float dist) {
		float d = Math.max(0.6f, dist);
		float hw = (float) Math.toDegrees(Math.atan2((box.maxX - box.minX) * 0.5, d));
		float hh = (float) Math.toDegrees(Math.atan2((box.maxY - box.minY) * 0.5, d));
		return new float[] { Math.max(3.0f, Math.min(28.0f, hw)), Math.max(5.0f, Math.min(40.0f, hh)) };
	}

	/** C1: Closest vertical point on target AABB to attacker eye height (optimal flat PvP aim = 0° pitch). */
	private static Vec3 closestVerticalPoint(Vec3 eye, AABB box) {
		Vec3 center = box.getCenter();
		double clampedY = Math.max(box.minY + 0.12, Math.min(box.maxY - 0.12, eye.y));
		return new Vec3(center.x, clampedY, center.z);
	}

	private static boolean isFacingAttacker(LivingEntity target, Vec3 attackerEye) {
		// H1: Vanilla horizontal 180-degree XZ shield arc (dotXZ > 0.0).
		Vec3 look = target.getLookAngle();
		Vec3 toAttacker = attackerEye.subtract(target.getEyePosition());
		double dotXZ = look.x * toAttacker.x + look.z * toAttacker.z;
		return dotXZ > 0.0;
	}

	public synchronized double currentMcSensInternal() {
		Minecraft mc = Minecraft.getInstance();
		return (mc != null && mc.options != null) ? mc.options.sensitivity().get() : 0.5;
	}

	public synchronized SessionRecord generateDemoSession() {
		SessionRecord rec = new SessionRecord();
		rec.id = UUID.randomUUID().toString();
		rec.isDemo = true;
		rec.name = "Demo Duel: vs Alex";
		rec.startedAtIso = Instant.now().toString();
		rec.serverHost = "play.pvplegacy.net";
		rec.opponentName = "Alex";
		rec.kitName = "Sword";
		rec.matchResult = "win";
		rec.weaponCooldownMs = 625.0f;
		stampSessionSettings(rec, Minecraft.getInstance());

		long base = System.currentTimeMillis() - 30_000L;
		Object[][] plan = new Object[][] {
				{ 0L, Verdict.HIT, null, -0.8f, 1.2f, 2.5f, 99f, "left", 88f, "minecraft:netherite_sword" },
				{ 700L, Verdict.CRIT, null, 0.4f, -1.0f, 2.3f, 100f, "left", 91f, "minecraft:netherite_sword" },
				{ 1380L, Verdict.HIT, null, 1.3f, 0.5f, 2.7f, 97f, "right", 85f, "minecraft:netherite_sword" },
				{ 2050L, Verdict.CRIT, null, -0.3f, 0.9f, 2.4f, 100f, "left", 90f, "minecraft:netherite_sword" },
				{ 2720L, Verdict.HIT, null, 0.9f, -0.4f, 2.6f, 98f, "left", 84f, "minecraft:netherite_sword" },
				{ 3300L, Verdict.MISS, MissReason.IFRAME_WASTE, 0.5f, 0.2f, 2.5f, 64f, "right", 72f, "minecraft:netherite_sword" },
				{ 4050L, Verdict.MISS, MissReason.OVERFLICK, 9.4f, 1.6f, 2.6f, 99f, "right", 52f, "minecraft:netherite_sword" },
				{ 4800L, Verdict.HIT, null, -1.4f, 1.1f, 2.4f, 96f, "left", 86f, "minecraft:netherite_sword" },
				// Fight 2
				{ 9800L, Verdict.MISS, MissReason.OUT_OF_REACH, 0.7f, -0.8f, 3.38f, 100f, "right", 89f, "minecraft:netherite_sword" },
				{ 10550L, Verdict.HIT, null, -1.1f, -0.5f, 2.5f, 98f, "left", 82f, "minecraft:netherite_sword" },
				{ 11250L, Verdict.CRIT, null, 0.6f, -1.5f, 2.2f, 100f, "left", 92f, "minecraft:netherite_sword" },
				{ 11900L, Verdict.MISS, MissReason.SHIELD_BLOCKED, 0.2f, 0.4f, 2.4f, 95f, "center", 84f, "minecraft:netherite_sword" },
				{ 12650L, Verdict.HIT, null, -0.6f, 1.0f, 2.3f, 100f, "right", 88f, "minecraft:netherite_axe" },
				{ 13100L, Verdict.CRIT, null, 0.5f, -0.6f, 2.25f, 100f, "left", 90f, "minecraft:netherite_axe" },
				{ 13650L, Verdict.MISS, MissReason.UNDERFLICK, -8.2f, 0.9f, 2.7f, 97f, "right", 66f, "minecraft:netherite_sword" },
				{ 14350L, Verdict.MISS, MissReason.EARLY_COOLDOWN, 1.5f, 0.4f, 2.5f, 58f, "right", 71f, "minecraft:netherite_sword" },
				{ 15100L, Verdict.CRIT, null, -0.9f, 0.6f, 2.4f, 100f, "left", 93f, "minecraft:netherite_sword" },
				// Fight 3
				{ 20400L, Verdict.HIT, null, -0.7f, -0.4f, 2.5f, 100f, "left", 87f, "minecraft:netherite_sword" },
				{ 21120L, Verdict.MISS, MissReason.VERTICAL_DRIFT, 1.2f, 14.5f, 2.6f, 96f, "right", 59f, "minecraft:netherite_sword" },
				{ 21850L, Verdict.HIT, null, 0.8f, 0.8f, 2.4f, 99f, "left", 85f, "minecraft:netherite_sword" },
				{ 22560L, Verdict.CRIT, null, 0.1f, -0.7f, 2.2f, 100f, "left", 94f, "minecraft:netherite_sword" },
				{ 23280L, Verdict.MISS, MissReason.CLICK_SHAKE, 7.6f, -4.1f, 2.6f, 95f, "right", 49f, "minecraft:netherite_sword" },
				{ 24000L, Verdict.HIT, null, 1.1f, 0.1f, 2.5f, 100f, "right", 83f, "minecraft:netherite_sword" },
				{ 24720L, Verdict.CRIT, null, -0.5f, -0.3f, 2.3f, 99f, "left", 91f, "minecraft:netherite_sword" },
				{ 25450L, Verdict.HIT, null, -0.4f, 0.5f, 2.4f, 98f, "left", 89f, "minecraft:netherite_sword" },
		};

		for (int i = 0; i < plan.length; i++) {
			Object[] row = plan[i];
			SwingRecord s = new SwingRecord();
			s.id = UUID.randomUUID().toString();
			s.timestampMs = base + (Long) row[0];
			s.verdict = (Verdict) row[1];
			s.missReason = (MissReason) row[2];
			s.deltaYawDeg = (Float) row[3];
			s.deltaPitchDeg = (Float) row[4];
			s.targetDistanceBlocks = (Float) row[5];
			s.hasTarget = true;
			s.targetHalfWidthDeg = AimMath.round1((float) Math.toDegrees(Math.atan2(0.35, s.targetDistanceBlocks)));
			s.targetHalfHeightDeg = AimMath.round1((float) Math.toDegrees(Math.atan2(0.90, s.targetDistanceBlocks)));
			s.cooldownPct = (Float) row[6];
			s.approachDir = (String) row[7];
			s.smoothness = (Float) row[8];
			s.weaponItemId = (String) row[9];
			float dir = "left".equals(s.approachDir) ? -1f : 1f;
			s.flickDegPerSec = s.missReason == MissReason.OVERFLICK ? 132f : 56f + (i % 4) * 9f;
			s.peakVelDegPerSec = s.flickDegPerSec * 1.65f;
			s.overshootRatio = s.missReason == MissReason.OVERFLICK ? 0.58f : 0.08f;
			s.overshootDeg = s.missReason == MissReason.OVERFLICK ? 5.2f : 0.4f;
			s.recoveryMs = s.missReason == MissReason.OVERFLICK ? 62f : null;
			s.hitRegMs = s.verdict != Verdict.MISS ? (42f + (i % 4) * 8f) : null;
			s.wasAirborne = s.verdict == Verdict.CRIT
					|| s.missReason == MissReason.OVERFLICK
					|| s.missReason == MissReason.VERTICAL_DRIFT
					|| s.missReason == MissReason.OUT_OF_REACH;
			s.preClickLockMs = s.missReason == MissReason.OVERFLICK ? 32f : (55f + (i % 5) * 14f);
			s.wasSprinting = true;
			s.sprintResetBetweenHits = (i % 3 != 0);
			s.wasStrafing = (i % 4 != 0);
			s.strafeDir = (i % 2 == 0) ? -1 : 1;
			s.wasHitSelect = (i == 7 || i == 15);
			s.shieldBreak = (i == 12);
			s.weaponCooldownMs = AimMath.weaponCooldownMs(s.weaponItemId);
			s.clickShake = s.missReason == MissReason.CLICK_SHAKE ? 24f : 3.2f;
			s.verticalRatio = s.missReason == MissReason.VERTICAL_DRIFT ? 0.72f : 0.14f;

			// Synthetic smooth angular trajectory centered on (0, 0) at click time.
			for (int k = 0; k <= 36; k++) {
				float t = -240f + k * 11f;
				float yaw;
				float pitch;
				if (s.missReason == MissReason.OVERFLICK) {
					yaw = t < 0 ? dir * (t * 0.06f) : dir * (-t * 0.036f);
					pitch = (float) Math.sin(t * 0.02f) * 0.6f;
				} else if (s.missReason == MissReason.UNDERFLICK) {
					yaw = t * dir * 0.03f;
					pitch = (float) Math.cos(t * 0.02f) * 0.4f;
				} else if (s.missReason == MissReason.VERTICAL_DRIFT) {
					yaw = t * 0.008f;
					pitch = t * 0.055f;
				} else {
					yaw = t < 0 ? t * dir * 0.028f : t * dir * 0.011f;
					pitch = t < 0 ? t * 0.006f : t * 0.003f;
				}
				s.trajectory.add(new TrajectoryPoint(AimMath.round1(t), AimMath.round2(yaw), AimMath.round2(pitch)));
			}
			rec.swings.add(s);
		}

		rec.summary = AimMath.computeSummary(rec.swings, currentMcSensInternal(), config.mouseDpi, rec.weaponCooldownMs);
		sessions.addFirst(rec);
		currentSession = rec;
		persistSession(rec);
		return rec;
	}
}
