package freezer.aimmod.core;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public final class AimModels {
	private AimModels() {}

	public enum Verdict {
		HIT, CRIT, MISS
	}

	public enum MissReason {
		OVERFLICK("Overflick"),
		UNDERFLICK("Underflick"),
		OUT_OF_REACH("Out of reach"),
		EARLY_COOLDOWN("Early cooldown"),
		IFRAME_WASTE("i-Frame waste"),
		SHIELD_BLOCKED("Shield blocked"),
		VERTICAL_DRIFT("Vertical drift"),
		CLICK_SHAKE("Click shake"),
		TARGET_STRAFE("Strafe or miss");

		private final String label;

		MissReason(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	public enum MatchGateMode {
		SMART_AUTO("Smart auto"),
		LOG_STRICT("Log only"),
		ALWAYS_IN_WORLD("Always on");

		private final String label;

		MatchGateMode(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}

		public MatchGateMode next() {
			MatchGateMode[] vals = values();
			return vals[(ordinal() + 1) % vals.length];
		}
	}

	public enum ConfigPreset {
		PVP_SERVERS("PvP Servers", "Auto-detect duels, ignore lobbies & NPCs, auto-split matches"),
		SMP("SMP / Survival", "Track PvP + PvE fights in open worlds without splitting"),
		PRACTICE("Practice", "Record all in-world swings (bots, dummies, singleplayer)");

		private final String label;
		private final String description;

		ConfigPreset(String label, String description) {
			this.label = label;
			this.description = description;
		}

		public String label() { return label; }
		public String description() { return description; }
	}

	public enum MatchState {
		MENU("Menu"),
		LOBBY("Lobby"),
		IN_MATCH("In match"),
		MANUAL_PAUSED("Paused");

		private final String label;

		MatchState(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	public enum ScoreboardSignal {
		UNKNOWN("Unknown"),
		LOBBY("Lobby"),
		IN_MATCH("In match");

		private final String label;

		ScoreboardSignal(String label) {
			this.label = label;
		}

		public String label() {
			return label;
		}
	}

	public enum CoachDrill {
		NONE("None", "Goal", "No active drill", 0),
		FULL_COOLDOWN_STREAK("Cooldown Discipline", "CD", "Land 15 full-charge hits (>=90% CD) in a row", 15),
		PITCH_LOCK("Pitch Lock", "Pitch", "Streak 20 swings within 3.0° of eye level", 20),
		FIRST_HIT_HUNTER("First-Hit Hunter", "1stHit", "Win 5 opening fight hits", 5),
		CLEAN_FINISH("Anti-Overflick", "Clean", "Land 15 hits with overshoot < 12%", 15),
		CRIT_CONTROL("Controlled Crits", "Crits", "Land 8 airborne crits cleanly", 8),
		SPACING_MASTER("Max-Reach Spacing", "Space", "Land 15 hits within 2.4-3.00b reach", 15),
		SPRINT_RESET_MASTER("Sprint Reset (W-Tap)", "W-Tap", "Land 12 hits with a W-tap/S-tap sprint reset", 12),
		STRAFE_FLOW("Strafe Flow", "Strafe", "Land 15 hits while actively A/D strafing", 15);

		private final String label;
		private final String shortLabel;
		private final String description;
		private final int target;

		CoachDrill(String label, String shortLabel, String description, int target) {
			this.label = label;
			this.shortLabel = shortLabel;
			this.description = description;
			this.target = target;
		}

		public String label() { return label; }
		public String shortLabel() { return shortLabel; }
		public String description() { return description; }
		public int target() { return target; }

		public CoachDrill next() {
			CoachDrill[] vals = values();
			return vals[(ordinal() + 1) % vals.length];
		}
	}

	public static final class SpacingBucket {
		public String label;
		public int swings;
		public int hits;
		public float hitRatePct;

		public SpacingBucket() {}

		public SpacingBucket(String label) {
			this.label = label;
		}
	}

	public static final class WeaponStats {
		public String category;
		public String sampleItemId;
		public int swings;
		public int hits;
		public int crits;
		public float hitRatePct;
		public float avgCooldownPct;
		public float avgErrorDeg;

		public WeaponStats() {}
	}

	public static final class AngleSample {
		public long timeNs;
		public float dYawDeg;
		public float dPitchDeg;

		public AngleSample() {}

		public AngleSample(long timeNs, float dYawDeg, float dPitchDeg) {
			this.timeNs = timeNs;
			this.dYawDeg = dYawDeg;
			this.dPitchDeg = dPitchDeg;
		}
	}

	public static final class TrajectoryPoint {
		public float tMs;
		public float yawDeg;
		public float pitchDeg;

		public TrajectoryPoint() {}

		public TrajectoryPoint(float tMs, float yawDeg, float pitchDeg) {
			this.tMs = tMs;
			this.yawDeg = yawDeg;
			this.pitchDeg = pitchDeg;
		}
	}

	public static final class SwingRecord {
		public String id;
		public long timestampMs;
		public Verdict verdict = Verdict.MISS;
		public MissReason missReason;
		public float deltaYawDeg;
		public float deltaPitchDeg;
		public float targetDistanceBlocks;
		public float targetHalfWidthDeg = 6.0f;
		public float targetHalfHeightDeg = 12.0f;
		public boolean hasTarget;
		public float cooldownPct = 100.0f;
		public float flickDegPerSec;
		public float peakVelDegPerSec;
		public float overshootRatio;
		public float overshootDeg;
		public float underflickDeg;
		public Float recoveryMs;
		public Float hitRegMs;
		public boolean wasAirborne;
		public boolean knockedAirborne;
		public boolean wasSprinting;
		public boolean sprintResetBetweenHits;
		public boolean wasStrafing;
		public int strafeDir; // -1 left, 0 straight, +1 right
		public boolean wasHitSelect;
		public boolean shieldBreak;
		public boolean tookDamageBeforeSwing;
		public float weaponCooldownMs = 625.0f;
		public float preClickLockMs;
		public float smoothness = 100.0f;
		public float clickShake;
		public float verticalRatio;
		public String approachDir = "center";
		public String weaponItemId = "minecraft:netherite_sword";
		public List<TrajectoryPoint> trajectory = new ArrayList<>();

		public float totalErrorDeg() {
			return (float) Math.hypot(deltaYawDeg, deltaPitchDeg);
		}
	}

	public static final class DirectionSplit {
		public int swings;
		public float hitRatePct;
		public float avgOvershootPct;
		public float avgFlickDegPerSec;
	}

	public static final class EngagementStats {
		public int index;
		public long startMs;
		public long endMs;
		public int swings;
		public int hits;
		public int crits;
		public float hitRatePct;
		public boolean firstHitLanded;
		public int maxCombo;
	}

	public static final class SessionSummary {
		public int totalSwings;
		public int hits;
		public int crits;
		public int misses;
		public float hitRatePct;
		public float critRatePct;
		public float cooldownDisciplinePct;
		public float avgSmoothness;
		public float avgErrorDeg;
		public float avgFlickDegPerSec;
		public float avgPreClickLockMs;
		public String aimStyle = "Hybrid";
		public int airborneSwings;
		public float airborneHitRatePct;
		public int groundedSwings;
		public float groundedHitRatePct;
		public float sprintResetRatePct;
		public float strafeActivePct;
		public int hitSelectCount;
		public int shieldBreaks;
		public int jumpResetCount;
		public String sweetSpotRange = "n/a";
		public List<SpacingBucket> spacingBuckets = new ArrayList<>();
		public List<WeaponStats> weaponStats = new ArrayList<>();
		public float avgOvershootPct;
		public float avgOvershootDeg;
		public Float avgRecoveryMs;
		public Float avgHitRegMs;
		public float verticalStabilityPct;
		public float rhythmConsistencyPct = 100.0f;
		public float fatigueDeltaPct;
		public int longestCombo;
		public float firstHitRatePct;
		public float dpsEfficiencyPct;
		public float aimScore;
		public String aimGrade = "-";
		/** Order: Accuracy, Precision, Smoothness, Timing, Crits, Discipline. */
		public float[] radar = new float[6];
		public DirectionSplit leftSplit = new DirectionSplit();
		public DirectionSplit rightSplit = new DirectionSplit();
		public DirectionSplit centerSplit = new DirectionSplit();
		public String dominantBias = "Balanced";
		public float sensitivityScore;
		public String sensitivityVerdict = "Balanced";
		public String sensitivityRecommendation = "Record more swings to calibrate sensitivity.";
		public Integer suggestedMcSensPct;
		public float cmPer360;
		public Map<MissReason, Integer> missCounts = new EnumMap<>(MissReason.class);
		public List<EngagementStats> engagements = new ArrayList<>();
		public List<String> coachingTips = new ArrayList<>();
		public String recommendedDrill = "";
	}

	public static final class SessionRecord {
		public static final java.util.regex.Pattern UUID_PATTERN =
				java.util.regex.Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

		public int schemaVersion = 2;
		public String id;
		public String name;
		public boolean customName;
		public boolean isDemo;
		public int jumpResetCount;
		public String startedAtIso;
		public String serverHost;
		public String opponentName;
		public String kitName;
		public String matchResult; // "win" | "loss" | null
		public Integer mcSensPct;
		public Integer mcFov;
		public Float fovEffectPct;
		public Boolean viewBobbing;
		public Float damageTiltPct;
		public float weaponCooldownMs = 625.0f;
		public List<SwingRecord> swings = new ArrayList<>();
		public SessionSummary summary = new SessionSummary();

		public void sanitize() {
			if (id == null || !UUID_PATTERN.matcher(id).matches()) {
				id = java.util.UUID.randomUUID().toString();
			}
			if (startedAtIso == null) startedAtIso = "";
			if (swings == null) {
				swings = new ArrayList<>();
			} else {
				swings.removeIf(s -> s == null || s.verdict == null);
			}
			if (summary == null) {
				summary = new SessionSummary();
			}
			if (summary.missCounts == null) summary.missCounts = new EnumMap<>(MissReason.class);
			if (summary.engagements == null) summary.engagements = new ArrayList<>();
			if (summary.spacingBuckets == null) summary.spacingBuckets = new ArrayList<>();
			if (summary.weaponStats == null) summary.weaponStats = new ArrayList<>();
			if (summary.coachingTips == null) summary.coachingTips = new ArrayList<>();
			if (summary.radar == null || summary.radar.length != 6) summary.radar = new float[6];
			if (summary.leftSplit == null) summary.leftSplit = new DirectionSplit();
			if (summary.rightSplit == null) summary.rightSplit = new DirectionSplit();
			if (summary.centerSplit == null) summary.centerSplit = new DirectionSplit();
			if (weaponCooldownMs <= 0.0f) weaponCooldownMs = 625.0f;
		}
	}

	public static final class CalibrationState {
		public boolean runActive = false;
		public long runStartedAtMs = 0L;
		public int matchesPerStep = 2;
		public int currentStepIdx = 0;
		public int matchesInCurrentStep = 0;
		public Integer pendingStepSensPct;
		public List<Integer> plannedStepsPct = new ArrayList<>();
		public int bestStepSensPct = -1;
		public float bestStepScore = -1.0f;
		public String lastActionNote = "";
		public boolean hasBackup = false;
		public double backupSens = 0.5;
		public int backupFov = 90;
		public double backupFovEffect = 1.0;
		public boolean backupBobView = true;
		public double backupDamageTilt = 1.0;
	}

	public static final class AimConfig {
		public int schemaVersion = 2;
		public ConfigPreset preset = ConfigPreset.PVP_SERVERS;
		public boolean autopilot = true;
		public boolean autoCoachDrill = true;
		public boolean hudEnabled = true;
		public int hudX = 8;
		public int hudY = 8;
		public float hudOpacity = 0.84f;
		public MatchGateMode matchGateMode = MatchGateMode.SMART_AUTO;
		public boolean autoArmOnHit = true;
		public boolean requireServerHurtConfirm = true;
		public boolean useScoreboardDetection = true;
		public boolean ignoreLobbyItems = true;
		public boolean ignoreApproachSwings = true;
		public boolean armOnIncomingDamage = true;
		public boolean disarmOnTeleportOrDeath = true;
		public boolean allowPvEMobs = false;
		public CoachDrill activeDrill = CoachDrill.NONE;
		public boolean showDrillOnHud = true;
		public boolean postMatchDebrief = true;
		public CalibrationState calibration = new CalibrationState();
		public int combatTimeoutSec = 20;
		public boolean autoSplitMatches = true;
		public boolean pauseInSpectatorOrCreative = true;
		public int mouseDpi = 800;
		public List<String> startPhrases = defaultStartPhrases();
		public List<String> endPhrases = defaultEndPhrases();

		public void applyPreset(ConfigPreset p) {
			this.preset = p != null ? p : ConfigPreset.PVP_SERVERS;
			switch (this.preset) {
				case PVP_SERVERS -> {
					matchGateMode = MatchGateMode.SMART_AUTO;
					autoArmOnHit = true;
					requireServerHurtConfirm = true;
					useScoreboardDetection = true;
					ignoreLobbyItems = true;
					ignoreApproachSwings = true;
					armOnIncomingDamage = true;
					disarmOnTeleportOrDeath = true;
					allowPvEMobs = false;
					pauseInSpectatorOrCreative = true;
					autoSplitMatches = autopilot;
				}
				case SMP -> {
					matchGateMode = MatchGateMode.SMART_AUTO;
					autoArmOnHit = true;
					requireServerHurtConfirm = true;
					useScoreboardDetection = true;
					ignoreLobbyItems = false;
					ignoreApproachSwings = true;
					armOnIncomingDamage = true;
					disarmOnTeleportOrDeath = true;
					allowPvEMobs = true;
					pauseInSpectatorOrCreative = true;
					autoSplitMatches = false;
				}
				case PRACTICE -> {
					matchGateMode = MatchGateMode.ALWAYS_IN_WORLD;
					ignoreApproachSwings = false;
					allowPvEMobs = true;
					pauseInSpectatorOrCreative = true;
					autoSplitMatches = false;
				}
			}
		}

		public void setAutopilot(boolean enabled) {
			this.autopilot = enabled;
			this.autoCoachDrill = enabled;
			this.postMatchDebrief = enabled;
			this.autoSplitMatches = enabled && preset == ConfigPreset.PVP_SERVERS;
		}

		public void sanitize() {
			hudX = Math.max(2, hudX);
			hudY = Math.max(2, hudY);
			hudOpacity = Math.max(0.25f, Math.min(1.0f, hudOpacity));
			combatTimeoutSec = Math.max(5, Math.min(120, combatTimeoutSec));
			mouseDpi = Math.max(100, Math.min(16000, mouseDpi));
			if (preset == null) preset = ConfigPreset.PVP_SERVERS;
			if (matchGateMode == null) matchGateMode = MatchGateMode.SMART_AUTO;
			if (activeDrill == null) activeDrill = CoachDrill.NONE;
			if (calibration == null) calibration = new CalibrationState();
			calibration.matchesPerStep = Math.max(1, Math.min(5, calibration.matchesPerStep));
			if (calibration.plannedStepsPct == null) calibration.plannedStepsPct = new ArrayList<>();
			if (startPhrases == null) startPhrases = defaultStartPhrases();
			startPhrases.removeIf(p -> p == null || p.isBlank());
			if (startPhrases.isEmpty()) startPhrases = defaultStartPhrases();
			if (endPhrases == null) endPhrases = defaultEndPhrases();
			endPhrases.removeIf(p -> p == null || p.isBlank());
			if (endPhrases.isEmpty()) endPhrases = defaultEndPhrases();
		}

		public static List<String> defaultStartPhrases() {
			return new ArrayList<>(List.of(
					"duel starting",
					"match started",
					"match has started",
					"the game has started",
					"fight!",
					"opponent:",
					"opponents:",
					"round 1",
					"protect your bed",
					"cages open",
					"battle begins",
					"duel has started",
					"you are fighting"
			));
		}

		public static List<String> defaultEndPhrases() {
			return new ArrayList<>(List.of(
					"victory!",
					"defeat!",
					"winner:",
					"match ended",
					"game over",
					"sending you to",
					"teleporting to",
					"returning to",
					"joined the queue",
					"queued for",
					"you are now spectating",
					"you died!",
					"you were eliminated",
					"you have been eliminated",
					"welcome to"
			));
		}
	}
}
