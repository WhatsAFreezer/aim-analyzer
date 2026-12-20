package freezer.aimmod.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import freezer.aimmod.core.AimCalibration;
import freezer.aimmod.core.AimCoach;
import freezer.aimmod.core.AimGeometry;
import freezer.aimmod.core.AimMath;
import freezer.aimmod.core.AimModels.*;
import freezer.aimmod.core.MatchGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Central client controller: manages config/session persistence in config/aim-analyzer/,
 * exact 3D post-click angular error computation, MatchGate filtering, and demo duel generation.
 */
public final class AimSessionController {
	private static final Logger LOGGER = LoggerFactory.getLogger("aim-analyzer");
	private static final AimSessionController INSTANCE = new AimSessionController();
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Gson GSON_COMPACT = new Gson();
	private static final int MAX_SAVED_SESSIONS = 40;
	private static final int MAX_SWINGS_PER_SESSION = 1500;
	private static final long PERSIST_DEBOUNCE_MS = 10_000L;

	private final MatchGate matchGate = new MatchGate();
	private final Deque<PendingSwing> pendingSwings = new ArrayDeque<>();
	private final List<SessionRecord> sessions = new ArrayList<>();
	private final AimCoach.DrillProgress drillProgress = new AimCoach.DrillProgress(CoachDrill.NONE);
	private AimConfig config = new AimConfig();
	private SessionRecord currentSession;
	private String lastDebriefSessionId;
	private int lastDebriefSwingCount;
	private String lastCalibratedSessionId;
	private volatile long dataVersion = 0L;
	private SessionRecord dirtySession;
	private long dirtySinceMs = -1L;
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
	private float liveMaxReach = 3.0f;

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
		} catch (IOException e) {
			LOGGER.warn("Failed to create sessions directory {}", sessionsDir, e);
		}

		loadConfig();
		drillProgress.reset(config.activeDrill);
		loadSessions();
		if (sessions.isEmpty()) {
			startNewSession("Session " + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")));
		} else {
			currentSession = sessions.getFirst();
		}
		bumpDataVersion();
	}

	public synchronized void shutdown() {
		flushDirtySession();
		IO_EXECUTOR.shutdown();
		try {
			if (!IO_EXECUTOR.awaitTermination(2, TimeUnit.SECONDS)) {
				IO_EXECUTOR.shutdownNow();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			IO_EXECUTOR.shutdownNow();
		}
	}

	public long getDataVersion() { return dataVersion; }
	private void bumpDataVersion() { dataVersion++; }

	public synchronized AimConfig getConfig() { return config; }
	public synchronized MatchGate getMatchGate() { return matchGate; }
	public synchronized List<SessionRecord> getSessions() { return new ArrayList<>(sessions); }
	public synchronized SessionRecord getCurrentSession() { return currentSession; }
	public synchronized AimCoach.DrillProgress getDrillProgress() { return drillProgress; }
	public float getLiveMaxReach() { return liveMaxReach; }

	public synchronized boolean toggleHud() {
		config.hudEnabled = !config.hudEnabled;
		saveConfig();
		return config.hudEnabled;
	}

	public synchronized Boolean toggleF8Override() {
		matchGate.toggleF8Override();
		bumpDataVersion();
		return matchGate.getManualOverride();
	}

	public synchronized void setMatchGateMode(MatchGateMode mode) {
		if (mode == null) return;
		config.matchGateMode = mode;
		saveConfig();
	}

	public synchronized MatchGateMode cycleMatchGateMode() {
		config.matchGateMode = config.matchGateMode.next();
		saveConfig();
		return config.matchGateMode;
	}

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
		persistSessionNow(rec);
		bumpDataVersion();
	}

	public synchronized void deleteSession(SessionRecord rec) {
		if (rec == null) return;
		sessions.remove(rec);
		// Prevent pending swings from resurrecting a deleted session 160ms later!
		pendingSwings.removeIf(ps -> ps.targetSession == rec);
		if (dirtySession == rec) {
			dirtySession = null;
			dirtySinceMs = -1L;
		}
		Path file = safeSessionFile(rec.id);
		if (file != null) {
			IO_EXECUTOR.submit(() -> {
				try {
					Files.deleteIfExists(file);
				} catch (IOException e) {
					LOGGER.warn("Failed to delete session file {}", file, e);
				}
			});
		}
		if (currentSession == rec) {
			if (sessions.isEmpty()) {
				startNewSession(null);
			} else {
				currentSession = sessions.getFirst();
			}
		}
		bumpDataVersion();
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
		config.calibration.hasBackup = false; // Allow next change to snapshot current user settings!
		config.calibration.pendingStepSensPct = null;
		config.calibration.lastActionNote = "Reverted to original MC settings backup.";
		saveConfig();
		return true;
	}

	public synchronized void startCalibrationRun(Minecraft mc) {
		ensureCalibrationBackup(mc);
		AimCalibration.SettingsSnapshot snap = captureSettingsSnapshot(mc);
		float sensScore = (currentSession != null && currentSession.summary != null)
				? currentSession.summary.sensitivityScore : 0f;
		int initial = AimCalibration.startRun(config.calibration, snap, config.mouseDpi, sensScore);
		if (Math.abs(snap.mcSensPct - initial) > 1) {
			config.calibration.pendingStepSensPct = initial;
			config.calibration.lastActionNote = "Step 1 ready: apply " + initial + "% sens to start.";
		}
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

		// 3. Opt-in Auto-Step Calibration progression (NEVER silently mutate sensitivity on chat/teleport events!)
		if (allowCalibrationApply && config.calibration.runActive && count >= 6
				&& !Objects.equals(currentSession.id, lastCalibratedSessionId)) {
			lastCalibratedSessionId = currentSession.id;
			if (currentSession.mcSensPct == null) {
				stampSessionSettings(currentSession, mc);
			}
			persistSessionNow(currentSession);

			AimCalibration.StepResult res = AimCalibration.onMatchFinished(config.calibration, currentSession, sessions);
			saveConfig();
			if ((res.action == AimCalibration.StepAction.APPLY_SENS
					|| res.action == AimCalibration.StepAction.COMPLETED_LOCK_BEST)
					&& res.newSensPct != null) {
				int nextPct = res.newSensPct;
				if (mc.gui != null) {
					MutableComponent calLine = Component.literal("§7[Coach] §b" + res.message + " ")
							.append(Component.literal("§a[Apply " + nextPct + "%]").withStyle(style -> style
									.withClickEvent(new ClickEvent.RunCommand("/aim applysens " + nextPct))
									.withHoverEvent(new HoverEvent.ShowText(Component.literal("Click to apply " + nextPct + "% sens (backup saved)")))))
							.append(Component.literal(" "))
							.append(Component.literal("§7[Lab]").withStyle(style -> style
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
			bumpDataVersion();
		}
	}

	private Path safeSessionFile(String id) {
		if (sessionsDir == null || id == null || !SessionRecord.UUID_PATTERN.matcher(id).matches()) {
			return null;
		}
		Path normDir = sessionsDir.toAbsolutePath().normalize();
		Path resolved = normDir.resolve(id + ".json").normalize();
		return resolved.startsWith(normDir) ? resolved : null;
	}

	private static void writeAtomically(Path target, String content) throws IOException {
		Path parent = target.getParent();
		if (parent != null) Files.createDirectories(parent);
		Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
		Files.writeString(tmp, content, StandardCharsets.UTF_8);
		try {
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	public synchronized void saveConfig() {
		bumpDataVersion();
		if (configFile == null) return;
		config.sanitize();
		final String json = GSON.toJson(config);
		final Path target = configFile;
		IO_EXECUTOR.submit(() -> {
			try {
				writeAtomically(target, json);
			} catch (IOException e) {
				LOGGER.warn("Failed to save config {}", target, e);
			}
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
		} catch (Exception e) {
			LOGGER.warn("Failed to load config {}, using defaults", configFile, e);
		}
	}

	private void loadSessions() {
		sessions.clear();
		if (sessionsDir == null || !Files.isDirectory(sessionsDir)) return;
		try (var stream = Files.list(sessionsDir)) {
			List<Path> files = stream.filter(p -> p.toString().endsWith(".json")).toList();
			for (Path p : files) {
				try {
					SessionRecord rec = GSON_COMPACT.fromJson(Files.readString(p, StandardCharsets.UTF_8), SessionRecord.class);
					if (rec != null) {
						rec.sanitize();
						if (!rec.swings.isEmpty()) {
							double recSens = rec.mcSensPct != null ? rec.mcSensPct / 200.0 : currentMcSensInternal();
							rec.summary = AimMath.computeSummary(rec.swings, recSens, config.mouseDpi, rec.weaponCooldownMs);
							rec.summary.jumpResetCount = rec.jumpResetCount;
						}
						sessions.add(rec);
					}
				} catch (Exception e) {
					LOGGER.warn("Skipping corrupted session file {}", p, e);
				}
			}
		} catch (IOException e) {
			LOGGER.warn("Failed to list sessions directory {}", sessionsDir, e);
		}
		sessions.sort((a, b) -> {
			String sa = a.startedAtIso == null ? "" : a.startedAtIso;
			String sb = b.startedAtIso == null ? "" : b.startedAtIso;
			return sb.compareTo(sa);
		});
		pruneOldSessions();
	}

	private void pruneOldSessions() {
		while (sessions.size() > MAX_SAVED_SESSIONS) {
			SessionRecord dropped = sessions.removeLast();
			Path file = dropped != null ? safeSessionFile(dropped.id) : null;
			if (file != null) {
				IO_EXECUTOR.submit(() -> {
					try {
						Files.deleteIfExists(file);
					} catch (IOException e) {
						LOGGER.warn("Failed to prune old session file {}", file, e);
					}
				});
			}
		}
	}

	private void markSessionDirty(SessionRecord rec, long nowMs) {
		if (rec == null) return;
		dirtySession = rec;
		if (dirtySinceMs < 0L) dirtySinceMs = nowMs;
	}

	private void flushDirtySession() {
		if (dirtySession != null) {
			SessionRecord toSave = dirtySession;
			dirtySession = null;
			dirtySinceMs = -1L;
			persistSessionNow(toSave);
		}
	}

	private void persistSessionNow(SessionRecord rec) {
		if (rec == null) return;
		Path p = safeSessionFile(rec.id);
		if (p == null) return;
		final String json = GSON_COMPACT.toJson(rec);
		IO_EXECUTOR.submit(() -> {
			try {
				writeAtomically(p, json);
			} catch (IOException e) {
				LOGGER.warn("Failed to persist session {}", p, e);
			}
		});
	}

	public synchronized SessionRecord startNewSession(String name) {
		flushDirtySession();
		// Prevent piling up empty 0-swing sessions when auto-starting; refresh startedAtIso so calibration runs keep Step 1!
		if ((name == null || name.isBlank()) && currentSession != null
				&& currentSession.swings.isEmpty() && !currentSession.customName) {
			sessionOpponentHits.clear();
			lastCommittedSwingMs = -1L;
			currentSession.startedAtIso = Instant.now().toString();
			currentSession.opponentName = matchGate.getOpponentName();
			currentSession.kitName = matchGate.getKitName();
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.player != null && currentSession.kitName == null) {
				currentSession.kitName = inferCurrentKit(mc.player);
			}
			autoNameSession(currentSession);
			stampSessionSettings(currentSession, mc);
			persistSessionNow(currentSession);
			bumpDataVersion();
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
		pruneOldSessions();
		persistSessionNow(rec);
		bumpDataVersion();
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
		double lateral = AimGeometry.lateralStrafe(player.getYRot(), vel.x, vel.z);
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

		boolean inSpecOrCreativeMatch = inSpecOrCreative;
		boolean matchActiveNow = matchGate.effectiveState(true, inSpecOrCreativeMatch, config, nowMs) == MatchState.IN_MATCH;

		if (hr instanceof EntityHitResult ehr && ehr.getEntity() instanceof LivingEntity target) {
			ps.targetRef = new WeakReference<>(target);
			ps.initialHurtTime = target.hurtTime;
			ps.validPvpTarget = isValidCombatTarget(mc, target, config);
			ps.likelyNpc = isLikelyLobbyNpc(mc, target);
			// Privacy/fair-play: NEVER leak an invisible player's identity into session metadata!
			if (target instanceof Player p && !ps.likelyNpc && !p.isInvisible()) {
				ps.targetPlayerName = p.getName().getString();
			}

			AABB box = target.getBoundingBox();
			double aimY = AimGeometry.closestVerticalY(eye.y, box.minY, box.maxY);
			Vec3 center = box.getCenter();
			float[] req = AimGeometry.anglesTo(eye.x, eye.y, eye.z, center.x, aimY, center.z);
			ps.hasTarget = true;
			ps.deltaYawDeg = AimMath.round2(AimMath.wrapDeltaDeg(req[0], pYaw));
			ps.deltaPitchDeg = AimMath.round2(pPitch - req[1]);
			ps.targetDistBlocks = AimMath.round2(AimGeometry.distanceToBox(
					eye.x, eye.y, eye.z, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ
			));
			ps.nearestOppDistBlocks = ps.targetDistBlocks;
			float[] bounds = AimGeometry.asymmetricAngularBounds(
					eye.x, eye.y, eye.z, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ
			);
			ps.halfWidthDeg = bounds[0];
			ps.halfHeightDeg = AimGeometry.signedPitchBound(ps.deltaPitchDeg, bounds[1], bounds[2]);

			boolean blockingFront = target.isBlocking() && AimGeometry.isFacingAttackerHorizontal(
					target.getYHeadRot(), target.getX(), target.getZ(), eye.x, eye.z
			);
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
			// Post-click line-of-sight only! Inside active matches allow non-tablist practice bots.
			ps.nearestOppDistBlocks = nearestValidOpponentDistance(mc, player, eye, 12.0, config, matchActiveNow);
			LivingEntity nearest = findNearestFrontTarget(mc, player, eye, config, matchActiveNow);
			if (nearest != null) {
				AABB box = nearest.getBoundingBox();
				double aimY = AimGeometry.closestVerticalY(eye.y, box.minY, box.maxY);
				Vec3 center = box.getCenter();
				float[] req = AimGeometry.anglesTo(eye.x, eye.y, eye.z, center.x, aimY, center.z);
				ps.hasTarget = true;
				ps.deltaYawDeg = AimMath.round2(AimMath.wrapDeltaDeg(req[0], pYaw));
				ps.deltaPitchDeg = AimMath.round2(pPitch - req[1]);
				ps.targetDistBlocks = AimMath.round2(AimGeometry.distanceToBox(
						eye.x, eye.y, eye.z, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ
				));
				ps.nearestOppDistBlocks = Math.min(ps.nearestOppDistBlocks, ps.targetDistBlocks);
				float[] bounds = AimGeometry.asymmetricAngularBounds(
						eye.x, eye.y, eye.z, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ
				);
				ps.halfWidthDeg = bounds[0];
				float pitchBound = AimGeometry.signedPitchBound(ps.deltaPitchDeg, bounds[1], bounds[2]);
				ps.halfHeightDeg = pitchBound;

				// Exact asymmetric bounds so aiming over the head triggers VERTICAL_DRIFT, never OUT_OF_REACH!
				if (Math.abs(ps.deltaYawDeg) <= bounds[0] * 1.15f
						&& Math.abs(ps.deltaPitchDeg) <= pitchBound * 1.05f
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

		// Track world/level changes, disconnects, death, pearl-safe teleports, incoming damage, and scoreboard.
		if (mc.level != lastLevel) {
			ClientLevel prev = lastLevel;
			lastLevel = mc.level;
			lastPlayerPos = null;
			lastPlayerHurtTime = 0;
			wasDead = false;
			if (prev != null) {
				pendingSwings.clear();
				RotationBuffer.clear();
				flushDirtySession();
				MatchGate.Transition trWorld = matchGate.onTeleportOrDeathOrWorldChange(
						true, mc.level != null ? "World changed" : "Disconnected", config, nowMs
				);
				syncSessionMeta(trWorld);
			}
		}

		// Flush debounced session writes every PERSIST_DEBOUNCE_MS
		if (dirtySession != null && dirtySinceMs > 0L && (nowMs - dirtySinceMs) >= PERSIST_DEBOUNCE_MS) {
			flushDirtySession();
		}

		if (mc.player != null && mc.level != null) {
			LocalPlayer player = mc.player;
			liveMaxReach = (float) player.entityInteractionRange();
			boolean inSpecOrCreative = false;
			if (mc.gameMode != null) {
				GameType mode = mc.gameMode.getPlayerMode();
				inSpecOrCreative = (mode == GameType.SPECTATOR || mode == GameType.CREATIVE);
			}

			// Track real W-tap / S-tap sprint resets via actual movement key release/S-tap (not vanilla attack() auto-unsprint!)
			if (!mc.options.keyUp.isDown() || mc.options.keyDown.isDown()) {
				sprintDroppedSinceLastHit = true;
			}
			boolean onGround = player.onGround();
			if (!onGround && wasOnGround && lastPlayerDamagedMs > 0 && (nowMs - lastPlayerDamagedMs) <= 80L
					&& mc.options.keyJump.isDown()
					&& matchGate.effectiveState(true, inSpecOrCreative, config, nowMs) == MatchState.IN_MATCH
					&& currentSession != null) {
				currentSession.jumpResetCount++;
				if (currentSession.summary != null) {
					currentSession.summary.jumpResetCount = currentSession.jumpResetCount;
				}
				markSessionDirty(currentSession, nowMs);
				bumpDataVersion();
			}
			wasOnGround = onGround;

			// Death disarm (propagates transition for debrief / calibration!)
			boolean dead = player.isDeadOrDying();
			if (dead && !wasDead) {
				MatchGate.Transition trDie = matchGate.onTeleportOrDeathOrWorldChange(false, "Died", config, nowMs);
				syncSessionMeta(trDie);
			}
			wasDead = dead;

			// Pearl-safe teleport disarm (strict lobby items so UHC/Hoplite compasses & books never kill a duel!)
			Vec3 pos = player.position();
			if (lastPlayerPos != null) {
				double moved = pos.distanceTo(lastPlayerPos);
				boolean lobbyWarp = (moved > 96.0 && !hasNearbyOpponent(mc, player, 12.0, config, false))
						|| (moved > 24.0 && player.hurtTime == 0 && hasStrictLobbyItemInHotbar(player));
				if (lobbyWarp) {
					MatchGate.Transition trTp = matchGate.onTeleportOrDeathOrWorldChange(false, "Teleported", config, nowMs);
					syncSessionMeta(trTp);
				}
			}
			lastPlayerPos = pos;

			// Incoming melee damage tracking (filters out stationary fire/lava ticks that otherwise reset combos!)
			int ht = player.hurtTime;
			if (ht > lastPlayerHurtTime && ht >= 7) {
				boolean inMatchNow = matchGate.effectiveState(true, inSpecOrCreative, config, nowMs) == MatchState.IN_MATCH;
				boolean oppNear = hasNearbyOpponent(mc, player, 6.5, config, inMatchNow);
				boolean likelyEnvTick = player.isInLava()
						|| (player.isOnFire() && player.onGround() && player.getDeltaMovement().y <= 0.08);
				if (oppNear && player.fallDistance < 2.5f && !likelyEnvTick) {
					lastPlayerDamagedMs = nowMs;
					tookDamageSinceLastSwing = true;
					List<SwingRecord> flushed = matchGate.onPlayerDamaged(true, inSpecOrCreative, config, nowMs);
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
			boolean waitForHurt = head.verdict != Verdict.MISS
					|| head.preReason == MissReason.IFRAME_WASTE
					|| head.preReason == MissReason.SHIELD_BLOCKED;
			boolean ready = elapsedNs >= 160_000_000L
					&& (!waitForHurt || head.hurtConfirmed || head.targetRef == null || elapsedNs >= 240_000_000L);
			if (!ready) break;

			PendingSwing ps = pendingSwings.removeFirst();
			List<AngleSample> samples = RotationBuffer.slice(
					ps.clickNs - 250_000_000L,
					ps.clickNs + 155_000_000L
			);
			Verdict effectiveVerdict = ps.verdict;
			MissReason effectivePre = ps.preReason;
			// If server confirmed damage on a fire-tick/ping IFRAME_WASTE or custom-delay SHIELD_BLOCKED swing, upgrade to HIT!
			if ((ps.preReason == MissReason.IFRAME_WASTE || ps.preReason == MissReason.SHIELD_BLOCKED) && ps.hurtConfirmed) {
				effectiveVerdict = Verdict.HIT;
				effectivePre = null;
			}
			AimMath.TrajectoryAnalysis ta = AimMath.analyzeTrajectory(
					samples, ps.clickNs, ps.cooldownPct, effectiveVerdict, effectivePre,
					ps.hasTarget, ps.deltaYawDeg, ps.halfWidthDeg, ps.deltaPitchDeg, ps.halfHeightDeg
			);

			SwingRecord rec = new SwingRecord();
			rec.id = UUID.randomUUID().toString();
			rec.timestampMs = ps.timestampMs;
			rec.verdict = effectiveVerdict;
			rec.missReason = ta.missReason;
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

			boolean validTarget = ps.validPvpTarget && (!ps.likelyNpc || ps.hurtConfirmed || ps.shieldBreak);
			List<SwingRecord> committed = matchGate.filterSwing(
					rec, ps.inSpecOrCreative, ps.hurtConfirmed || ps.shieldBreak, ps.holdingLobbyItem, validTarget,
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
		if (target.swings.size() >= MAX_SWINGS_PER_SESSION) {
			flushDirtySession();
			target = startNewSession(null);
		}
		target.swings.addAll(committed);
		double sens = target.mcSensPct != null
				? target.mcSensPct / 200.0
				: ((mc != null && mc.options != null) ? mc.options.sensitivity().get() : 0.5);
		target.summary = AimMath.computeSummary(target.swings, sens, config.mouseDpi, target.weaponCooldownMs);
		target.summary.jumpResetCount = target.jumpResetCount;
		markSessionDirty(target, System.currentTimeMillis());
		bumpDataVersion();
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
				markSessionDirty(currentSession, System.currentTimeMillis());
				bumpDataVersion();
			}
		}

		if (tr == MatchGate.Transition.LEFT_MATCH) {
			flushDirtySession();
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

	private static boolean hasNearbyOpponent(Minecraft mc, LocalPlayer player, double radius, AimConfig cfg, boolean allowNonTabBots) {
		AABB box = player.getBoundingBox().inflate(radius);
		boolean allowMobs = cfg.allowPvEMobs || mc.hasSingleplayerServer();
		List<Entity> list = mc.level.getEntities(player, box, e ->
				e instanceof LivingEntity le
						&& le != player
						&& le.isAlive()
						&& !le.isInvisible()
						&& !le.isSpectator()
						&& !isNonCombatEntity(le)
						&& (allowNonTabBots || !isLikelyLobbyNpc(mc, le))
						&& (le instanceof Player || allowMobs)
		);
		return !list.isEmpty();
	}

	private static boolean hasStrictLobbyItemInHotbar(LocalPlayer player) {
		for (int i = 0; i < 9; i++) {
			ItemStack stack = player.getInventory().getItem(i);
			if (!stack.isEmpty()) {
				Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
				if (id != null && MatchGate.isStrictLobbyItem(id.toString())) {
					return true;
				}
			}
		}
		return false;
	}

	private static float nearestValidOpponentDistance(
			Minecraft mc, LocalPlayer player, Vec3 eye, double maxRadius, AimConfig cfg, boolean allowNonTabBots
	) {
		AABB box = player.getBoundingBox().inflate(maxRadius);
		boolean allowMobs = cfg.allowPvEMobs || mc.hasSingleplayerServer();
		List<Entity> list = mc.level.getEntities(player, box, e ->
				e instanceof LivingEntity le
						&& le != player
						&& le.isAlive()
						&& !le.isInvisible()
						&& !le.isSpectator()
						&& !isNonCombatEntity(le)
						&& (allowNonTabBots || !isLikelyLobbyNpc(mc, le))
						&& (le instanceof Player || allowMobs)
						&& player.hasLineOfSight(le)
		);
		float best = Float.POSITIVE_INFINITY;
		for (Entity e : list) {
			AABB b = e.getBoundingBox();
			float d = AimGeometry.distanceToBox(eye.x, eye.y, eye.z, b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ);
			if (d < best) best = d;
		}
		return best;
	}

	private static LivingEntity findNearestFrontTarget(
			Minecraft mc, LocalPlayer player, Vec3 eye, AimConfig cfg, boolean allowNonTabBots
	) {
		Vec3 look = player.getLookAngle();
		AABB search = player.getBoundingBox().inflate(5.8);
		List<Entity> candidates = mc.level.getEntities(player, search, e ->
				e instanceof LivingEntity le && le.isAlive() && !le.isInvisible() && !le.isSpectator()
						&& !isNonCombatEntity(le)
						&& (allowNonTabBots || !isLikelyLobbyNpc(mc, le))
						&& isValidCombatTarget(mc, le, cfg)
						&& player.hasLineOfSight(le)
		);
		LivingEntity best = null;
		double bestScore = Double.MAX_VALUE;
		for (Entity e : candidates) {
			LivingEntity le = (LivingEntity) e;
			Vec3 to = le.getBoundingBox().getCenter().subtract(eye);
			double dist = to.length();
			if (dist < 0.3 || dist > 5.8) continue;
			double dot = look.dot(to.normalize());
			if (dot < 0.25) continue; // ~75.5° cone catches wide close-range whiffs!
			double score = dist * (1.25 - dot) * (le instanceof Player ? 0.5 : 1.0);
			if (score < bestScore) {
				bestScore = score;
				best = le;
			}
		}
		return best;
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
		pruneOldSessions();
		persistSessionNow(rec);
		bumpDataVersion();
		return rec;
	}
}
