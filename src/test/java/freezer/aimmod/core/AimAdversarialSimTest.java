package freezer.aimmod.core;

import freezer.aimmod.core.AimModels.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Independent 3D physics adversarial simulator:
 *  - Simulates moving/strafing opponent AABBs (0.6 x 1.8 blocks)
 *  - Converts physical hand movement (cm) -> integer mouse counts via DPI & cubic MC sens curve
 *  - Generates realistic raw AngleSample buffers at 125Hz, 250Hz, 500Hz, and 1000Hz polling
 *  - Feeds ONLY raw AngleSamples + 3D click geometry into the REAL AimMath -> AimCoach -> AimCalibration pipeline
 *  - Zero shortcuts: NEVER synthesizes SwingRecord missReason / smoothness / overshoot directly!
 */
class AimAdversarialSimTest {

	private enum Archetype {
		TOO_HIGH_CIRCLE_STRAFE,
		TOO_LOW_ARM_SWIPER,
		BALANCED_CHAOTIC_STRAFE,
		PANIC_CLICK_SPAMMER,
		OUT_OF_REACH_OPENER,
		CRIT_GREEDER,
		CLICK_SHAKER,
		VERTICAL_PITCH_DRIFT,
		RIGHT_FLICK_WEAKNESS,
		HIGH_DPI_LOW_MC_SENS
	}

	private record SimConfig(
			Archetype archetype,
			int mouseDpi,
			double mcSensInternal,
			int pollingHz,
			boolean bobView,
			int swingCount,
			long seed
	) {}

	private static double degPerCount(double mcSensInternal) {
		double f = mcSensInternal * 0.6 + 0.2;
		return 1.2 * f * f * f;
	}

	private static double wrapDeg(double a) {
		double d = a % 360.0;
		if (d > 180.0) d -= 360.0;
		if (d < -180.0) d += 360.0;
		return d;
	}

	private static SessionRecord runDuelSimulation(SimConfig cfg) {
		Random rng = new Random(cfg.seed);
		double dpc = degPerCount(cfg.mcSensInternal);
		double dtSec = 1.0 / cfg.pollingHz;
		long dtNs = Math.round(dtSec * 1_000_000_000.0);

		int sensPct = (int) Math.round(cfg.mcSensInternal * 200.0);
		List<SwingRecord> swings = new ArrayList<>();
		long baseMs = 1_700_000_000_000L;
		long curMs = baseMs;

		for (int i = 0; i < cfg.swingCount; i++) {
			boolean isOpener = (i % 5 == 0);
			long gapMs = isOpener ? 5200L : (cfg.archetype == Archetype.PANIC_CLICK_SPAMMER ? 340L + rng.nextInt(140) : 640L + rng.nextInt(160));
			curMs += gapMs;

			// 3D opponent initial state
			double dist = 2.15 + rng.nextDouble() * 0.65;
			if (cfg.archetype == Archetype.OUT_OF_REACH_OPENER && isOpener) {
				dist = 3.20 + rng.nextDouble() * 0.45;
			}
			double targetAngleDeg = (i % 2 == 0 ? -1 : 1) * (10.0 + rng.nextDouble() * 14.0);
			double strafeDir = rng.nextBoolean() ? 1.0 : -1.0;
			double nextJukeMs = -180.0 + rng.nextInt(120);
			double strafeSpeedDegPerSec = 48.0 + rng.nextDouble() * 34.0;
			if (cfg.archetype == Archetype.BALANCED_CHAOTIC_STRAFE) {
				strafeSpeedDegPerSec = 70.0 + rng.nextDouble() * 45.0;
			} else if (cfg.archetype == Archetype.TOO_HIGH_CIRCLE_STRAFE) {
				strafeSpeedDegPerSec = 65.0 + rng.nextDouble() * 45.0;
			} else if (cfg.archetype == Archetype.TOO_LOW_ARM_SWIPER) {
				strafeSpeedDegPerSec = 85.0 + rng.nextDouble() * 40.0;
			}

			// Player starting crosshair angle (offset away from opponent)
			double startSign = rng.nextBoolean() ? 1.0 : -1.0;
			double startOffset = 10.0 + rng.nextDouble() * 12.0;
			if (cfg.archetype == Archetype.RIGHT_FLICK_WEAKNESS) {
				// Half swings approach from left (require flicking right), half from right (flicking left)
				startSign = (i % 2 == 0) ? -1.0 : 1.0;
				startOffset = 12.0 + rng.nextDouble() * 8.0;
			}
			double playerYaw = targetAngleDeg + startSign * startOffset;
			double playerPitch = (rng.nextDouble() - 0.5) * 3.0;
			double targetPitch = 0.0;

			// True opponent airborne state for crit-greeding archetype
			boolean wasAirborne = false;
			if (cfg.archetype == Archetype.CRIT_GREEDER) {
				wasAirborne = (i % 2 == 1);
			}

			// Track cooldown & i-frames
			float cooldownPct = 94.0f + rng.nextFloat() * 6.0f;
			MissReason preReason = null;
			if (cfg.archetype == Archetype.PANIC_CLICK_SPAMMER && (i % 3 != 0)) {
				if (rng.nextBoolean()) {
					cooldownPct = 45.0f + rng.nextFloat() * 28.0f;
				} else {
					cooldownPct = 88.0f + rng.nextFloat() * 10.0f;
					preReason = MissReason.IFRAME_WASTE;
				}
			}

			// Per-swing angular half-size of 0.6 x 1.8 Minecraft player hitbox at distance `dist`
			float halfW = (float) Math.toDegrees(Math.atan2(0.30, dist));
			float halfH = (float) Math.toDegrees(Math.atan2(0.90, dist));

			// Simulation window: [-260ms, +160ms] relative to click at t = 0
			long clickNs = 1_000_000_000L;
			int stepsBefore = (int) Math.round(0.260 / dtSec);
			int stepsAfter = (int) Math.round(0.160 / dtSec);
			List<AngleSample> samples = new ArrayList<>(stepsBefore + stepsAfter + 1);

			// Physical hand velocity/overshoot parameters
			double kp = 16.0;
			double tremorDeg = 0.0;
			double yawCarryDeg = 0.0;
			boolean injectedJuke = false;
			boolean injectedShake = false;
			double shakeDir = rng.nextBoolean() ? 1.0 : -1.0;

			// Ground-truth swing outcome snapshot at t = 0
			double clickDeltaYaw = 0.0;
			double clickDeltaPitch = 0.0;
			double clickTargetYaw = targetAngleDeg;
			double clickTargetPitch = targetPitch;

			// Desired end yaw error for specific archetypes where human timing/error is injected physically
			double desiredBiasYaw = 0.0;
			double desiredBiasPitch = 0.0;
			boolean flickingRight = startSign < 0; // moving +yaw to reach target

			if (cfg.archetype == Archetype.TOO_HIGH_CIRCLE_STRAFE) {
				kp = 30.0;
				tremorDeg = 0.85;
				// Overshoots target in flick direction and keeps rotating slightly with circle strafe
				desiredBiasYaw = (flickingRight ? 1.0 : -1.0) * (halfW + 3.5 + rng.nextDouble() * 5.0);
			} else if (cfg.archetype == Archetype.TOO_LOW_ARM_SWIPER) {
				kp = 10.5;
				// Falls short of target (opposite sign to flick direction)
				desiredBiasYaw = (flickingRight ? -1.0 : 1.0) * (halfW + 3.0 + rng.nextDouble() * 5.5);
			} else if (cfg.archetype == Archetype.BALANCED_CHAOTIC_STRAFE) {
				kp = 18.0;
				tremorDeg = 0.08;
			} else if (cfg.archetype == Archetype.RIGHT_FLICK_WEAKNESS) {
				if (flickingRight) {
					desiredBiasYaw = (rng.nextDouble() < 0.65 ? (rng.nextBoolean() ? 1 : -1) * (halfW + 4.0) : 0.0);
				} else {
					desiredBiasYaw = (rng.nextDouble() - 0.5) * halfW * 0.6;
				}
			} else if (cfg.archetype == Archetype.VERTICAL_PITCH_DRIFT) {
				desiredBiasPitch = (rng.nextBoolean() ? 1.0 : -1.0) * (halfH + 4.0 + rng.nextDouble() * 6.0);
			} else if (cfg.archetype == Archetype.CRIT_GREEDER && wasAirborne) {
				desiredBiasPitch = (rng.nextDouble() < 0.72) ? ((rng.nextBoolean() ? 1 : -1) * (halfH + 3.5)) : 0.0;
			} else if (cfg.archetype == Archetype.HIGH_DPI_LOW_MC_SENS) {
				// Chaotic high-DPI hand with occasional false underflick bias
				kp = 24.0;
				tremorDeg = 0.55;
				desiredBiasYaw = (flickingRight ? -1.0 : 1.0) * (halfW + 2.5 + rng.nextDouble() * 3.0);
			}

			// Step through time and produce QUANTIZED mouse count AngleSamples!
			for (int step = -stepsBefore; step <= stepsAfter; step++) {
				double tMs = step * dtSec * 1000.0;
				long sampleNs = clickNs + step * dtNs;

				// Move opponent unpredictably
				if (tMs >= nextJukeMs) {
					strafeDir = -strafeDir;
					nextJukeMs = tMs + 140.0 + rng.nextInt(180);
				}
				if (cfg.archetype == Archetype.BALANCED_CHAOTIC_STRAFE && !injectedJuke && tMs >= -25.0 && (i % 3 == 0)) {
					injectedJuke = true;
					strafeDir = -strafeDir;
					// Sudden last-25ms dodge by opponent
					targetAngleDeg += strafeDir * (halfW + 4.5);
				}
				targetAngleDeg += strafeDir * strafeSpeedDegPerSec * dtSec;
				targetPitch = Math.sin(tMs * 0.015) * 0.8;

				// Human hand aim controller tracking target + archetype bias
				double aimGoalYaw = targetAngleDeg + desiredBiasYaw;
				double aimGoalPitch = targetPitch + desiredBiasPitch;

				if (cfg.archetype == Archetype.TOO_HIGH_CIRCLE_STRAFE && tMs > 10.0) {
					// After overshooting, player whips back OR keeps chasing the circle strafe
					aimGoalYaw = targetAngleDeg + (i % 2 == 0 ? 0.0 : desiredBiasYaw * 0.55);
				}
				if (cfg.archetype == Archetype.TOO_LOW_ARM_SWIPER && tMs > 10.0) {
					// Still dragging hand in same direction toward target after clicking short
					aimGoalYaw = targetAngleDeg;
				}
				if (cfg.archetype == Archetype.OUT_OF_REACH_OPENER) {
					aimGoalYaw = targetAngleDeg;
					aimGoalPitch = targetPitch;
				}

				double rawDyaw = wrapDeg(aimGoalYaw - playerYaw) * Math.min(1.0, kp * dtSec);
				double rawDpitch = (aimGoalPitch - playerPitch) * Math.min(1.0, kp * dtSec);

				// Physical max arm swipe speed cap for ultra-low sens
				if (cfg.archetype == Archetype.TOO_LOW_ARM_SWIPER) {
					double maxDegStep = 140.0 * dtSec;
					rawDyaw = Math.max(-maxDegStep, Math.min(maxDegStep, rawDyaw));
				}

				// Realistic tremor scaled to sensitivity
				if (tremorDeg > 0.0) {
					double scale = Math.sqrt(dtSec / 0.008); // scale noise appropriately with polling interval
					rawDyaw += rng.nextGaussian() * tremorDeg * scale;
					rawDpitch += rng.nextGaussian() * tremorDeg * 0.55 * scale;
				}

				// Involuntary death-grip click-finger jerk inside [-12ms .. +10ms]
				if (cfg.archetype == Archetype.CLICK_SHAKER && !injectedShake && tMs >= -12.0) {
					injectedShake = true;
					// Inject sharp impulse spread over ~8ms regardless of polling rate (125Hz or 1000Hz)!
					yawCarryDeg += shakeDir * (4.8 + rng.nextDouble() * 1.8);
				}
				if (Math.abs(yawCarryDeg) > 0.01) {
					double release = yawCarryDeg * Math.min(1.0, dtSec / 0.008);
					rawDyaw += release;
					yawCarryDeg -= release;
				}

				// Convert physical motion -> integer raw mouse counts -> exact MC rotation degrees!
				long countsYaw = Math.round(rawDyaw / dpc);
				long countsPitch = Math.round(rawDpitch / dpc);
				double dYawApplied = countsYaw * dpc;
				double dPitchApplied = countsPitch * dpc;

				playerYaw += dYawApplied;
				playerPitch = Math.max(-89.0, Math.min(89.0, playerPitch + dPitchApplied));

				if (step == 0) {
					clickTargetYaw = targetAngleDeg;
					clickTargetPitch = targetPitch;
					clickDeltaYaw = wrapDeg(playerYaw - clickTargetYaw);
					clickDeltaPitch = playerPitch - clickTargetPitch;
				}

				if (countsYaw != 0 || countsPitch != 0) {
					samples.add(new AngleSample(sampleNs, (float) dYawApplied, (float) dPitchApplied));
				}
			}

			// True 3D hitbox verdict at click time
			boolean onYaw = Math.abs(clickDeltaYaw) <= halfW;
			boolean onPitch = Math.abs(clickDeltaPitch) <= halfH;
			Verdict verdict;
			MissReason SwingPreReason = preReason;
			if (SwingPreReason == MissReason.IFRAME_WASTE) {
				verdict = Verdict.MISS;
			} else if (onYaw && onPitch && dist <= 3.0) {
				verdict = wasAirborne && cooldownPct >= 90f ? Verdict.CRIT : Verdict.HIT;
			} else {
				verdict = Verdict.MISS;
				if (SwingPreReason == null && onYaw && onPitch && dist > 3.0 && dist <= 4.6) {
					SwingPreReason = MissReason.OUT_OF_REACH;
				}
			}

			// Feed ONLY raw AngleSamples + 3D click geometry into REAL AimMath.analyzeTrajectory!
			AimMath.TrajectoryAnalysis ta = AimMath.analyzeTrajectory(
					samples, clickNs, cooldownPct, verdict, SwingPreReason,
					true, (float) clickDeltaYaw, halfW, (float) clickDeltaPitch, halfH
			);

			SwingRecord rec = new SwingRecord();
			rec.id = "sim_" + i;
			rec.timestampMs = curMs;
			rec.verdict = verdict;
			rec.missReason = ta.missReason;
			rec.hasTarget = true;
			rec.deltaYawDeg = AimMath.round2((float) clickDeltaYaw);
			rec.deltaPitchDeg = AimMath.round2((float) clickDeltaPitch);
			rec.targetDistanceBlocks = AimMath.round2((float) dist);
			rec.targetHalfWidthDeg = AimMath.round1(halfW);
			rec.targetHalfHeightDeg = AimMath.round1(halfH);
			rec.cooldownPct = AimMath.round1(cooldownPct);
			rec.wasAirborne = wasAirborne;
			rec.flickDegPerSec = ta.flickDegPerSec;
			rec.peakVelDegPerSec = ta.peakVelDegPerSec;
			rec.preClickLockMs = ta.preClickLockMs;
			rec.overshootRatio = ta.overshootRatio;
			rec.overshootDeg = ta.overshootDeg;
			rec.underflickDeg = ta.underflickDeg;
			rec.recoveryMs = ta.recoveryMs;
			rec.smoothness = ta.smoothness;
			rec.clickShake = ta.clickShake;
			rec.verticalRatio = ta.verticalRatio;
			rec.approachDir = ta.approachDir;
			rec.weaponItemId = "minecraft:netherite_sword";
			rec.trajectory = ta.trajectory;
			swings.add(rec);
		}

		SessionRecord sess = new SessionRecord();
		sess.id = cfg.archetype.name() + "_" + cfg.seed + "_" + cfg.pollingHz;
		sess.name = cfg.archetype.name();
		sess.mcSensPct = sensPct;
		sess.mcFov = 90;
		sess.viewBobbing = cfg.bobView;
		sess.swings = swings;
		sess.summary = AimMath.computeSummary(swings, cfg.mcSensInternal, cfg.mouseDpi, 625.0f);
		return sess;
	}

	private static String diag(SessionRecord s) {
		SessionSummary sum = s.summary;
		return String.format(Locale.ROOT,
				"[%s] sens=%d%% cm=%.1f hit=%.0f%% smooth=%.0f over=%d under=%d reach=%d vDrift=%d shake=%d cd=%d sensScore=%.1f verdict=%s",
				s.id, s.mcSensPct, sum.cmPer360, sum.hitRatePct, sum.avgSmoothness,
				sum.missCounts.getOrDefault(MissReason.OVERFLICK, 0),
				sum.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
				sum.missCounts.getOrDefault(MissReason.OUT_OF_REACH, 0),
				sum.missCounts.getOrDefault(MissReason.VERTICAL_DRIFT, 0),
				sum.missCounts.getOrDefault(MissReason.CLICK_SHAKE, 0),
				sum.missCounts.getOrDefault(MissReason.EARLY_COOLDOWN, 0),
				sum.sensitivityScore, sum.sensitivityVerdict);
	}

	@Test
	void tooHighSensWithCircleStrafeNeverSuggestsRaising() {
		for (long seed : new long[] { 101L, 202L, 303L }) {
			SessionRecord s = runDuelSimulation(new SimConfig(Archetype.TOO_HIGH_CIRCLE_STRAFE, 800, 0.775, 500, false, 24, seed));
			System.out.println(diag(s));
			assertNotEquals("Too low", s.summary.sensitivityVerdict, diag(s));
			assertTrue(s.summary.sensitivityScore >= 28.0f, "Expected Too high on fast shaky circle-strafe: " + diag(s));
		}
	}

	@Test
	void tooLowSensArmSwiperDetectsTooLow() {
		for (long seed : new long[] { 11L, 22L, 33L }) {
			SessionRecord s = runDuelSimulation(new SimConfig(Archetype.TOO_LOW_ARM_SWIPER, 800, 0.13, 500, false, 24, seed));
			System.out.println(diag(s));
			int over = s.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0);
			int under = s.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0);
			assertTrue(under > over, "Expected UNDERFLICK > OVERFLICK: " + diag(s));
			assertEquals("Too low", s.summary.sensitivityVerdict, diag(s));
		}
	}

	@Test
	void balancedSensVsChaoticStrafeStaysBalanced() {
		for (long seed : new long[] { 7L, 8L, 9L }) {
			SessionRecord s = runDuelSimulation(new SimConfig(Archetype.BALANCED_CHAOTIC_STRAFE, 800, 0.325, 500, false, 24, seed));
			System.out.println(diag(s));
			assertEquals("Balanced", s.summary.sensitivityVerdict, "Should not blame sens for chaotic strafes: " + diag(s));
		}
	}

	@Test
	void panicClickCooldownSpammerDiagnosedProperly() {
		SessionRecord s = runDuelSimulation(new SimConfig(Archetype.PANIC_CLICK_SPAMMER, 800, 0.34, 500, false, 24, 42L));
		System.out.println(diag(s));
		List<AimCoach.HabitDiagnosis> habits = AimCoach.diagnose(s);
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("Panic-clicking")), "Habits: " + habits.stream().map(h -> h.title).toList());
		assertEquals(CoachDrill.FULL_COOLDOWN_STREAK, AimCoach.recommendDrillForSession(s));
	}

	@Test
	void outOfReachOpenerDiagnosedProperly() {
		SessionRecord s = runDuelSimulation(new SimConfig(Archetype.OUT_OF_REACH_OPENER, 800, 0.34, 500, false, 25, 77L));
		System.out.println(diag(s));
		assertTrue(s.summary.missCounts.getOrDefault(MissReason.OUT_OF_REACH, 0) >= 3, diag(s));
		List<AimCoach.HabitDiagnosis> habits = AimCoach.diagnose(s);
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("First-hit spacing")), diag(s));
		assertEquals("Balanced", s.summary.sensitivityVerdict, diag(s));
	}

	@Test
	void critGreederDiagnosedProperly() {
		SessionRecord s = runDuelSimulation(new SimConfig(Archetype.CRIT_GREEDER, 800, 0.34, 500, false, 26, 99L));
		System.out.println(diag(s));
		assertTrue(s.summary.groundedHitRatePct - s.summary.airborneHitRatePct >= 20.0f, diag(s));
		List<AimCoach.HabitDiagnosis> habits = AimCoach.diagnose(s);
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("Crit-greeding")), diag(s));
	}

	@Test
	void deathGripClickShakerInvariantAcross125HzAnd1000Hz() {
		for (int hz : new int[] { 125, 1000 }) {
			SessionRecord s = runDuelSimulation(new SimConfig(Archetype.CLICK_SHAKER, 800, 0.34, hz, false, 24, 55L));
			System.out.println(diag(s));
			assertTrue(s.summary.missCounts.getOrDefault(MissReason.CLICK_SHAKE, 0) >= 3,
					"Expected CLICK_SHAKE detected at " + hz + "Hz: " + diag(s));
			assertNotEquals("Too low", s.summary.sensitivityVerdict, diag(s));
		}
	}

	@Test
	void verticalPitchDriftTriggersBobbingFixAndNextAction() {
		SessionRecord s = runDuelSimulation(new SimConfig(Archetype.VERTICAL_PITCH_DRIFT, 800, 0.34, 500, true, 24, 123L));
		System.out.println(diag(s));
		assertTrue(s.summary.missCounts.getOrDefault(MissReason.VERTICAL_DRIFT, 0) >= 5, diag(s));
		List<AimCoach.HabitDiagnosis> habits = AimCoach.diagnose(s);
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("Vertical crosshair drift")), diag(s));

		AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(68, 90, 0f, true, 0f);
		AimCalibration.CalibrationReport rep = AimCalibration.analyze(snap, 800, s, List.of(s));
		assertEquals("FIX", rep.audits.get(1).status); // BOB_VIEW
		AimCoach.NextAction na = AimCoach.computeNextAction(s, List.of(s), snap, rep, CoachDrill.NONE);
		assertEquals(AimCoach.NextActionType.FIX_BOB_VIEW, na.type);
	}

	@Test
	void asymmetricRightFlickWeaknessDetected() {
		SessionRecord s = runDuelSimulation(new SimConfig(Archetype.RIGHT_FLICK_WEAKNESS, 800, 0.34, 500, false, 26, 88L));
		System.out.println(diag(s));
		assertTrue(s.summary.leftSplit.hitRatePct - s.summary.rightSplit.hitRatePct >= 15.0f,
				String.format(Locale.ROOT, "L=%.0f%% R=%.0f%% %s", s.summary.leftSplit.hitRatePct, s.summary.rightSplit.hitRatePct, diag(s)));
		List<AimCoach.HabitDiagnosis> habits = AimCoach.diagnose(s);
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("Right-flick weakness")), diag(s));
	}

	@Test
	void highDpiLowMcSensNeverSuggestsRaising() {
		SessionRecord s1 = runDuelSimulation(new SimConfig(Archetype.HIGH_DPI_LOW_MC_SENS, 3200, 0.225, 1000, false, 20, 17L));
		SessionRecord s2 = runDuelSimulation(new SimConfig(Archetype.HIGH_DPI_LOW_MC_SENS, 3200, 0.225, 1000, false, 20, 18L));
		System.out.println(diag(s1));
		System.out.println(diag(s2));
		assertNotEquals("Too low", s1.summary.sensitivityVerdict, diag(s1));
		assertNotEquals("Too low", s2.summary.sensitivityVerdict, diag(s2));
		AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(45, 90, 0f, false, 0f);
		AimCalibration.CalibrationReport rep = AimCalibration.analyze(snap, 3200, s2, List.of(s1, s2));
		if (rep.guidedSuggestedSensPct != null) {
			assertTrue(rep.guidedSuggestedSensPct <= 45, "Must never raise high-DPI fast sens: " + rep.guidedSuggestedSensPct);
		}
	}

	/**
	 * Closed-loop physical hand duel simulator:
	 *  - Player's muscle memory is calibrated to `trueSensInternal` (in cm/360°).
	 *  - When playing on `currentSensInternal`, the real physical gain mismatch
	 *    `gainRatio = degPerCount(currentSens) / degPerCount(trueSens)` causes natural
	 *    proportional overshoot (>1) or undershoot (<1) on moving/strafing 3D targets.
	 *  - Optional mild View Bobbing and Damage Tilt add realistic pitch/trade noise.
	 */
	private static SessionRecord runNaturalHandDuel(
			double trueSensInternal,
			double currentSensInternal,
			int mouseDpi,
			int pollingHz,
			boolean bobView,
			float damageTiltPct,
			int swingCount,
			long seed
	) {
		Random rng = new Random(seed);
		double trueDpc = degPerCount(trueSensInternal);
		double curDpc = degPerCount(currentSensInternal);
		double gainRatio = curDpc / Math.max(1e-6, trueDpc);
		// Partial human visual-motor adaptation: still overshoots/undershoots proportionally to mismatch.
		double effectiveGain = 1.0 + (gainRatio - 1.0) * 0.72;
		double dtSec = 1.0 / pollingHz;
		long dtNs = Math.round(dtSec * 1_000_000_000.0);

		int curSensPct = (int) Math.round(currentSensInternal * 200.0);
		List<SwingRecord> swings = new ArrayList<>();
		long curMs = 1_700_000_000_000L;

		for (int i = 0; i < swingCount; i++) {
			curMs += (i % 5 == 0) ? 5000L : (650L + rng.nextInt(140));
			double dist = 2.2 + rng.nextDouble() * 0.55;
			double targetYaw = (i % 2 == 0 ? -1 : 1) * (10.0 + rng.nextDouble() * 12.0);
			double targetPitch = 0.0;
			double strafeDir = rng.nextBoolean() ? 1.0 : -1.0;
			double strafeSpeed = 35.0 + rng.nextDouble() * 35.0;
			double nextJukeMs = -170.0 + rng.nextInt(120);

			// Player starts 11..20° off target so each swing requires a real hand flick + stop
			double startSign = (i % 2 == 0) ? -1.0 : 1.0;
			double startOffset = 11.0 + rng.nextDouble() * 9.0;
			double playerYaw = targetYaw + startSign * startOffset;
			double playerPitch = (rng.nextDouble() - 0.5) * 2.0;

			// Initial ballistic flick error scales naturally with (effectiveGain - 1.0) * flickSize!
			double flickSign = -startSign;
			double initialErrorYaw = flickSign * startOffset * (effectiveGain - 1.0);
			double tremorScale = Math.max(0.05, 0.14 * Math.sqrt(gainRatio));

			// Mild view bobbing / damage tilt disturbances
			double bobAmpDeg = bobView && (i % 3 == 0) ? (3.5 + rng.nextDouble() * 2.5) * (rng.nextBoolean() ? 1 : -1) : 0.0;
			double tiltAmpDeg = (damageTiltPct > 25f) && (i % 3 == 1) ? (2.8 + rng.nextDouble() * 2.0) * (damageTiltPct / 100.0) * (rng.nextBoolean() ? 1 : -1) : 0.0;

			float halfW = (float) Math.toDegrees(Math.atan2(0.30, dist));
			float halfH = (float) Math.toDegrees(Math.atan2(0.90, dist));

			long clickNs = 1_000_000_000L;
			int stepsBefore = (int) Math.round(0.260 / dtSec);
			int stepsAfter = (int) Math.round(0.160 / dtSec);
			List<AngleSample> samples = new ArrayList<>(stepsBefore + stepsAfter + 1);

			double clickDeltaYaw = 0.0;
			double clickDeltaPitch = 0.0;

			for (int step = -stepsBefore; step <= stepsAfter; step++) {
				double tMs = step * dtSec * 1000.0;
				long sampleNs = clickNs + step * dtNs;

				if (tMs >= nextJukeMs) {
					strafeDir = -strafeDir;
					nextJukeMs = tMs + 180.0 + rng.nextInt(180);
				}
				targetYaw += strafeDir * strafeSpeed * dtSec;
				targetPitch = Math.sin(tMs * 0.012) * 0.6;

				// Pre-click ballistic aim goes toward (target + gain-induced error);
				// post-click visual correction smoothly pulls back toward exact targetYaw.
				double goalYaw = tMs <= 8.0 ? (targetYaw + initialErrorYaw) : targetYaw;
				double goalPitch = targetPitch + (tMs >= -80.0 && tMs <= 30.0 ? (bobAmpDeg + tiltAmpDeg) : 0.0);

				double kp = tMs <= 8.0 ? (17.5 * Math.min(1.4, Math.max(0.7, effectiveGain))) : 16.0;
				double rawDyaw = wrapDeg(goalYaw - playerYaw) * Math.min(1.0, kp * dtSec);
				double rawDpitch = (goalPitch - playerPitch) * Math.min(1.0, 18.0 * dtSec);

				double noiseScale = Math.sqrt(dtSec / 0.008);
				rawDyaw += rng.nextGaussian() * tremorScale * noiseScale;
				rawDpitch += rng.nextGaussian() * (tremorScale * 0.55) * noiseScale;

				long cYaw = Math.round(rawDyaw / curDpc);
				long cPitch = Math.round(rawDpitch / curDpc);
				double appliedYaw = cYaw * curDpc;
				double appliedPitch = cPitch * curDpc;

				playerYaw += appliedYaw;
				playerPitch = Math.max(-89.0, Math.min(89.0, playerPitch + appliedPitch));

				if (step == 0) {
					clickDeltaYaw = wrapDeg(playerYaw - targetYaw);
					clickDeltaPitch = playerPitch - targetPitch;
				}
				if (cYaw != 0 || cPitch != 0) {
					samples.add(new AngleSample(sampleNs, (float) appliedYaw, (float) appliedPitch));
				}
			}

			boolean hit = Math.abs(clickDeltaYaw) <= halfW && Math.abs(clickDeltaPitch) <= halfH && dist <= 3.0;
			Verdict verdict = hit ? Verdict.HIT : Verdict.MISS;
			AimMath.TrajectoryAnalysis ta = AimMath.analyzeTrajectory(
					samples, clickNs, 98.0f, verdict, null,
					true, (float) clickDeltaYaw, halfW, (float) clickDeltaPitch, halfH
			);

			SwingRecord rec = new SwingRecord();
			rec.id = "cl_" + i;
			rec.timestampMs = curMs;
			rec.verdict = verdict;
			rec.missReason = ta.missReason;
			rec.hasTarget = true;
			rec.deltaYawDeg = AimMath.round2((float) clickDeltaYaw);
			rec.deltaPitchDeg = AimMath.round2((float) clickDeltaPitch);
			rec.targetDistanceBlocks = AimMath.round2((float) dist);
			rec.targetHalfWidthDeg = AimMath.round1(halfW);
			rec.targetHalfHeightDeg = AimMath.round1(halfH);
			rec.cooldownPct = 98.0f;
			rec.flickDegPerSec = ta.flickDegPerSec;
			rec.peakVelDegPerSec = ta.peakVelDegPerSec;
			rec.preClickLockMs = ta.preClickLockMs;
			rec.overshootRatio = ta.overshootRatio;
			rec.overshootDeg = ta.overshootDeg;
			rec.underflickDeg = ta.underflickDeg;
			rec.recoveryMs = ta.recoveryMs;
			rec.smoothness = ta.smoothness;
			rec.clickShake = ta.clickShake;
			rec.verticalRatio = ta.verticalRatio;
			rec.approachDir = ta.approachDir;
			rec.weaponItemId = "minecraft:netherite_sword";
			rec.trajectory = ta.trajectory;
			swings.add(rec);
		}

		SessionRecord sess = new SessionRecord();
		sess.id = "nat_" + curSensPct + "_" + seed;
		sess.startedAtIso = java.time.Instant.now().toString();
		sess.name = "NaturalHand@" + curSensPct + "%";
		sess.mcSensPct = curSensPct;
		sess.mcFov = 90;
		sess.viewBobbing = bobView;
		sess.damageTiltPct = damageTiltPct;
		sess.swings = swings;
		sess.summary = AimMath.computeSummary(swings, currentSensInternal, mouseDpi, 625.0f);
		return sess;
	}

	@Test
	void closedLoopSlightlyTooHighSensConvergesAndImproves() {
		double trueSens = 0.34; // 68% (~14.4 cm/360° @ 800 DPI)
		int curSensPct = 88;    // slightly too high (+20%)
		int startSensPct = curSensPct;

		SessionRecord initial = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 30, 501L);
		float startHit = initial.summary.hitRatePct;
		float startScore = initial.summary.aimScore;
		System.out.printf(Locale.ROOT, "[SLIGHT_HIGH] START %d%% -> hit=%.1f%% score=%.1f over=%d under=%d sensScore=%.1f (%s)%n",
				curSensPct, startHit, startScore,
				initial.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0),
				initial.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
				initial.summary.sensitivityScore, initial.summary.sensitivityVerdict);

		List<SessionRecord> history = new ArrayList<>();
		for (int round = 1; round <= 4; round++) {
			SessionRecord m1 = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 24, 1000L + round * 10);
			SessionRecord m2 = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 24, 1001L + round * 10);
			history.add(m1);
			history.add(m2);
			AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(curSensPct, 90, 0f, false, 0f);
			AimCalibration.CalibrationReport rep = AimCalibration.analyze(snap, 800, m2, history);
			System.out.printf(Locale.ROOT, "  Round %d @ %d%%: m1=%.1f(%d/%d) m2=%.1f(%d/%d) hit=%.1f%% score=%.1f over=%d under=%d -> suggested=%s (%s)%n",
					round, curSensPct,
					m1.summary.sensitivityScore, m1.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0), m1.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
					m2.summary.sensitivityScore, m2.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0), m2.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
					m2.summary.hitRatePct, m2.summary.aimScore,
					m2.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0),
					m2.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
					rep.guidedSuggestedSensPct, rep.guidedReason);
			for (SwingRecord sw : m2.swings) {
				if (sw.verdict == Verdict.MISS) {
					System.out.printf(Locale.ROOT, "    MISS %s dYaw=%.1f app=%s overR=%.2f underD=%.1f smooth=%.0f%n",
							sw.missReason, sw.deltaYawDeg, sw.approachDir, sw.overshootRatio, sw.underflickDeg, sw.smoothness);
				}
			}
			if (rep.guidedSuggestedSensPct == null) break;
			if (round == 1) {
				assertTrue(rep.guidedSuggestedSensPct < startSensPct, "Round 1 must lower slightly-high sens!");
			}
			curSensPct = rep.guidedSuggestedSensPct;
		}

		SessionRecord after = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 30, 501L);
		System.out.printf(Locale.ROOT, "[SLIGHT_HIGH] END   %d%% -> hit=%.1f%% score=%.1f (delta hit %+.1f%%, score %+.1f)%n",
				curSensPct, after.summary.hitRatePct, after.summary.aimScore,
				after.summary.hitRatePct - startHit, after.summary.aimScore - startScore);

		assertTrue(Math.abs(curSensPct - 68) < Math.abs(startSensPct - 68),
				"Expected converged sens closer to 68%, start=" + startSensPct + " end=" + curSensPct);
		assertTrue(Math.abs(curSensPct - 68) <= 12, "Expected within +-12% of 68%, got " + curSensPct);
		assertTrue(after.summary.hitRatePct > startHit, "Expected higher hit rate after rerun!");
		assertTrue(after.summary.aimScore > startScore, "Expected higher aim score after rerun!");
	}

	@Test
	void closedLoopSlightlyTooLowSensConvergesAndImproves() {
		double trueSens = 0.37; // 74% (~12.6 cm/360° @ 800 DPI)
		int curSensPct = 54;    // slightly too low (-20%)
		int startSensPct = curSensPct;

		SessionRecord initial = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 30, 601L);
		float startHit = initial.summary.hitRatePct;
		float startScore = initial.summary.aimScore;
		System.out.printf(Locale.ROOT, "[SLIGHT_LOW]  START %d%% -> hit=%.1f%% score=%.1f over=%d under=%d sensScore=%.1f (%s)%n",
				curSensPct, startHit, startScore,
				initial.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0),
				initial.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
				initial.summary.sensitivityScore, initial.summary.sensitivityVerdict);

		List<SessionRecord> history = new ArrayList<>();
		for (int round = 1; round <= 4; round++) {
			SessionRecord m1 = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 24, 2000L + round * 10);
			SessionRecord m2 = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 24, 2001L + round * 10);
			history.add(m1);
			history.add(m2);
			AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(curSensPct, 90, 0f, false, 0f);
			AimCalibration.CalibrationReport rep = AimCalibration.analyze(snap, 800, m2, history);
			System.out.printf(Locale.ROOT, "  Round %d @ %d%%: m1=%.1f(%d/%d) m2=%.1f(%d/%d) hit=%.1f%% score=%.1f over=%d under=%d -> suggested=%s (%s)%n",
					round, curSensPct,
					m1.summary.sensitivityScore, m1.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0), m1.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
					m2.summary.sensitivityScore, m2.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0), m2.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
					m2.summary.hitRatePct, m2.summary.aimScore,
					m2.summary.missCounts.getOrDefault(MissReason.OVERFLICK, 0),
					m2.summary.missCounts.getOrDefault(MissReason.UNDERFLICK, 0),
					rep.guidedSuggestedSensPct, rep.guidedReason);
			for (SwingRecord sw : m2.swings) {
				if (sw.verdict == Verdict.MISS) {
					System.out.printf(Locale.ROOT, "    MISS %s dYaw=%.1f app=%s overR=%.2f underD=%.1f smooth=%.0f%n",
							sw.missReason, sw.deltaYawDeg, sw.approachDir, sw.overshootRatio, sw.underflickDeg, sw.smoothness);
				}
			}
			if (rep.guidedSuggestedSensPct == null) break;
			if (round == 1) {
				assertTrue(rep.guidedSuggestedSensPct > startSensPct, "Round 1 must raise slightly-low sens!");
			}
			curSensPct = rep.guidedSuggestedSensPct;
		}

		SessionRecord after = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 30, 601L);
		System.out.printf(Locale.ROOT, "[SLIGHT_LOW]  END   %d%% -> hit=%.1f%% score=%.1f (delta hit %+.1f%%, score %+.1f)%n",
				curSensPct, after.summary.hitRatePct, after.summary.aimScore,
				after.summary.hitRatePct - startHit, after.summary.aimScore - startScore);

		assertTrue(Math.abs(curSensPct - 74) < Math.abs(startSensPct - 74),
				"Expected converged sens closer to 74%, start=" + startSensPct + " end=" + curSensPct);
		assertTrue(Math.abs(curSensPct - 74) <= 12 || after.summary.hitRatePct >= 95.0f,
				"Expected within +-12% of 74% (or >=95% hit rate), got sens=" + curSensPct + "% hit=" + after.summary.hitRatePct + "%");
		assertTrue(after.summary.hitRatePct > startHit, "Expected higher hit rate after rerun!");
		assertTrue(after.summary.aimScore > startScore, "Expected higher aim score after rerun!");
	}

	@Test
	void closedLoopAutoStepPsaRunFindsBetterSens() {
		double trueSens = 0.34; // 68%
		int startSensPct = 84;  // slightly off (+16%)
		int curSensPct = startSensPct;

		CalibrationState st = new CalibrationState();
		st.matchesPerStep = 2;
		SessionRecord seedMatch = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 24, 3000L);
		AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(curSensPct, 90, 0f, false, 0f);
		curSensPct = AimCalibration.startRun(st, snap, 800, seedMatch.summary.sensitivityScore);
		System.out.println("[PSA_RUN] Planned steps: " + st.plannedStepsPct);

		List<SessionRecord> history = new ArrayList<>();
		int winner = -1;
		for (int match = 0; match < 12 && st.runActive; match++) {
			SessionRecord m = runNaturalHandDuel(trueSens, curSensPct / 200.0, 800, 500, false, 0f, 24, 3100L + match);
			history.add(m);
			AimCalibration.StepResult res = AimCalibration.onMatchFinished(st, m, history);
			System.out.printf(Locale.ROOT, "  Match %d @ %d%%: hit=%.1f%% score=%.1f -> %s (%s)%n",
					match + 1, curSensPct, m.summary.hitRatePct, m.summary.aimScore, res.action, res.message);
			if (res.action == AimCalibration.StepAction.APPLY_SENS && res.newSensPct != null) {
				curSensPct = res.newSensPct;
			} else if (res.action == AimCalibration.StepAction.COMPLETED_LOCK_BEST && res.newSensPct != null) {
				winner = res.newSensPct;
			}
		}

		assertFalse(st.runActive, "PSA run should finish!");
		assertTrue(winner > 0, "Expected valid locked winning sensitivity!");

		SessionRecord valBefore = runNaturalHandDuel(trueSens, startSensPct / 200.0, 800, 500, false, 0f, 36, 9999L);
		SessionRecord valAfter = runNaturalHandDuel(trueSens, winner / 200.0, 800, 500, false, 0f, 36, 9999L);
		System.out.printf(Locale.ROOT, "[PSA_RUN] Validation: %d%% (hit=%.1f%% score=%.1f) -> %d%% (hit=%.1f%% score=%.1f)%n",
				startSensPct, valBefore.summary.hitRatePct, valBefore.summary.aimScore,
				winner, valAfter.summary.hitRatePct, valAfter.summary.aimScore);

		assertTrue(Math.abs(winner - 68) < Math.abs(startSensPct - 68),
				"Winner " + winner + "% should be closer to 68% than " + startSensPct + "%");
		assertTrue(valAfter.summary.aimScore > valBefore.summary.aimScore,
				"Expected validation aim score improvement at locked winner!");
	}

	@Test
	void closedLoopSlightlyOffBobbingAndDamageTiltCaughtFixedAndImproved() {
		double trueSens = 0.34; // 68%
		SessionRecord before = runNaturalHandDuel(trueSens, trueSens, 800, 500, true, 85f, 30, 777L);
		AimCalibration.SettingsSnapshot snapBefore = new AimCalibration.SettingsSnapshot(68, 90, 0f, true, 85f);
		AimCalibration.CalibrationReport repBefore = AimCalibration.analyze(snapBefore, 800, before, List.of(before));
		System.out.printf(Locale.ROOT, "[BOB_TILT] BEFORE: hit=%.1f%% score=%.1f vDrift=%d bob=%s tilt=%s%n",
				before.summary.hitRatePct, before.summary.aimScore,
				before.summary.missCounts.getOrDefault(MissReason.VERTICAL_DRIFT, 0),
				repBefore.audits.get(1).status, repBefore.audits.get(2).status);

		assertNotEquals("OK", repBefore.audits.get(1).status); // BOB_VIEW flagged
		assertNotEquals("OK", repBefore.audits.get(2).status); // DAMAGE_TILT flagged

		// Apply BOTH recommended fixes and rerun the exact same seeds!
		SessionRecord after = runNaturalHandDuel(trueSens, trueSens, 800, 500, false, 0f, 30, 777L);
		AimCalibration.SettingsSnapshot snapAfter = new AimCalibration.SettingsSnapshot(68, 90, 0f, false, 0f);
		AimCalibration.CalibrationReport repAfter = AimCalibration.analyze(snapAfter, 800, after, List.of(after));
		System.out.printf(Locale.ROOT, "[BOB_TILT] AFTER:  hit=%.1f%% score=%.1f vDrift=%d bob=%s tilt=%s (delta hit %+.1f%%, score %+.1f)%n",
				after.summary.hitRatePct, after.summary.aimScore,
				after.summary.missCounts.getOrDefault(MissReason.VERTICAL_DRIFT, 0),
				repAfter.audits.get(1).status, repAfter.audits.get(2).status,
				after.summary.hitRatePct - before.summary.hitRatePct,
				after.summary.aimScore - before.summary.aimScore);

		assertEquals("OK", repAfter.audits.get(1).status);
		assertEquals("OK", repAfter.audits.get(2).status);
		assertTrue(after.summary.hitRatePct >= before.summary.hitRatePct, "Expected equal or higher hit rate after fixing bob+tilt!");
		assertTrue(after.summary.verticalStabilityPct > before.summary.verticalStabilityPct, "Expected better vertical stability after fixing bob+tilt!");
		assertTrue(after.summary.aimScore >= before.summary.aimScore - 1.0f, "Expected maintained/improved aim score at 100% hit rate!");
	}
}
