package freezer.aimmod.core;

import freezer.aimmod.core.AimModels.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Long-horizon realistic 3-to-5-minute Minecraft PvP match simulations (120-180 swings, 6-10 fights):
 *  - Gradual warmup -> peak -> fatigue evolution with subtle aim drift
 *  - Optimal flat eye-level (pitch≈0°) max-reach W-tap/strafe/hit-select/jump-reset player vs W-holding straight-liner
 *  - Mixed Sword + Axe shield-break UHC/SMP match (per-swing cooldowns)
 *  - Normalized sensitivity stability on long 150-swing high-accuracy matches
 *  - Zero-accuracy Grade D sanity check (never Grade C!)
 *  - Demo isolation & temporal (non-future) trend comparisons
 *  - MatchGate lobby "Fighting: 42" & "eliminated" false-positive guards
 */
class AimLongMatchSimTest {

	@Test
	void longFourMinuteCleanMatchDoesNotFalseFlagSensitivity() {
		// 150 swings over ~4 minutes: 97% hit rate, only 3 overflicks & 1 underflick!
		// Previously unnormalized (over - under) * 18 = +36 -> FALSE "Too high"!
		List<SwingRecord> swings = new ArrayList<>();
		long curMs = 1_700_000_000_000L;
		for (int i = 0; i < 150; i++) {
			curMs += (i % 18 == 0) ? 5000L : 660L;
			SwingRecord s = new SwingRecord();
			s.id = "clean_" + i;
			s.timestampMs = curMs;
			s.hasTarget = true;
			s.cooldownPct = 98.0f;
			s.weaponCooldownMs = 625.0f;
			s.weaponItemId = "minecraft:netherite_sword";
			s.targetDistanceBlocks = 2.65f + (i % 3) * 0.1f;
			s.smoothness = 88.0f;
			s.wasSprinting = true;
			s.sprintResetBetweenHits = true;
			s.wasStrafing = true;
			if (i == 20 || i == 65 || i == 118) {
				s.verdict = Verdict.MISS;
				s.missReason = MissReason.OVERFLICK;
				s.deltaYawDeg = 6.2f;
				s.overshootRatio = 0.30f;
			} else if (i == 92) {
				s.verdict = Verdict.MISS;
				s.missReason = MissReason.UNDERFLICK;
				s.deltaYawDeg = -5.8f;
			} else {
				s.verdict = Verdict.HIT;
				s.deltaYawDeg = (i % 2 == 0 ? 0.6f : -0.6f);
			}
			swings.add(s);
		}
		SessionSummary sum = AimMath.computeSummary(swings, 0.34, 800, 625.0f);
		assertEquals("Balanced", sum.sensitivityVerdict,
				"150-swing 97% accuracy match must stay Balanced! sensScore=" + sum.sensitivityScore);
		assertTrue(sum.aimScore >= 82.0f, "Expected strong score for 97% accuracy + W-tap! got " + sum.aimScore);
		assertTrue(sum.sprintResetRatePct >= 95.0f);
		assertTrue(sum.strafeActivePct >= 95.0f);
	}

	@Test
	void longFourMinuteWarmupPeakFatigueWithSubtleHighSensDrift() {
		// 160 swings simulating realistic 4-min match:
		// Swings 0-39: Warmup (clean)
		// Swings 40-109: Peak (sharp, high accuracy)
		// Swings 110-159: Fatigue (slight +12% hand rush / creeping overflicks & pitch shake)
		Random rng = new Random(2026L);
		List<SwingRecord> swings = new ArrayList<>();
		long curMs = 1_700_000_000_000L;
		for (int i = 0; i < 160; i++) {
			curMs += (i % 20 == 0) ? 5500L : (630L + rng.nextInt(100));
			SwingRecord s = new SwingRecord();
			s.id = "long_" + i;
			s.timestampMs = curMs;
			s.hasTarget = true;
			s.cooldownPct = 95.0f;
			s.weaponCooldownMs = 625.0f;
			s.weaponItemId = "minecraft:netherite_sword";
			s.targetDistanceBlocks = 2.55f;
			s.wasSprinting = true;
			s.sprintResetBetweenHits = true;
			s.wasStrafing = true;

			float overProb = i < 40 ? 0.08f : (i < 110 ? 0.06f : 0.34f);
			float underProb = 0.03f;
			double roll = rng.nextDouble();
			if (roll < overProb) {
				s.verdict = Verdict.MISS;
				s.missReason = MissReason.OVERFLICK;
				s.deltaYawDeg = (rng.nextBoolean() ? 1 : -1) * (5.5f + rng.nextFloat() * 4.0f);
				s.overshootRatio = 0.35f + rng.nextFloat() * 0.25f;
				s.smoothness = 62.0f;
			} else if (roll < overProb + underProb) {
				s.verdict = Verdict.MISS;
				s.missReason = MissReason.UNDERFLICK;
				s.deltaYawDeg = (rng.nextBoolean() ? 1 : -1) * 5.0f;
				s.smoothness = 72.0f;
			} else {
				s.verdict = Verdict.HIT;
				s.deltaYawDeg = (rng.nextFloat() - 0.5f) * 2.5f;
				s.smoothness = i < 110 ? 86.0f : 74.0f;
			}
			swings.add(s);
		}
		SessionSummary sum = AimMath.computeSummary(swings, 0.40, 800, 625.0f);
		assertTrue(sum.fatigueDeltaPct < -5.0f, "Expected negative second-half fatigue drop: " + sum.fatigueDeltaPct);
		assertEquals("Too high", sum.sensitivityVerdict, "Expected creeping fatigue overflicks caught: " + sum.sensitivityScore);
	}

	@Test
	void modernPvPMechanicsCompareProWTapperVsStraightLiner() {
		// Player A: Eye-level flat aim (pitch≈0°), W-tapping, A/D strafing, hit-selecting, jump-resetting (knockedAirborne!)
		SessionRecord pro = new SessionRecord();
		pro.id = "pro";
		pro.swings = new ArrayList<>();
		long t = 1_700_000_000_000L;
		for (int i = 0; i < 60; i++) {
			t += (i % 6 == 0) ? 900L : 640L;
			SwingRecord s = new SwingRecord();
			s.id = "p_" + i;
			s.timestampMs = t;
			s.hasTarget = true;
			s.deltaYawDeg = 0.8f;
			s.deltaPitchDeg = 0.4f; // Eye-level flat aim!
			s.targetDistanceBlocks = 2.88f; // Elite max-reach sweet spot!
			s.cooldownPct = 98.0f;
			s.weaponCooldownMs = 625.0f;
			s.weaponItemId = "minecraft:netherite_sword";
			s.wasSprinting = true;
			s.sprintResetBetweenHits = true;
			s.wasStrafing = true;
			s.wasHitSelect = (i % 6 == 0);
			s.knockedAirborne = (i % 8 == 0); // Juggled/jump-reset -> MUST NOT trigger Crit-greeding!
			s.wasAirborne = s.knockedAirborne;
			s.verdict = (s.knockedAirborne && i % 16 == 0) ? Verdict.MISS : Verdict.HIT;
			if (s.verdict == Verdict.MISS) s.missReason = MissReason.TARGET_STRAFE;
			pro.swings.add(s);
		}
		pro.summary = AimMath.computeSummary(pro.swings, 0.34, 800, 625.0f);
		assertTrue(pro.summary.sprintResetRatePct >= 95.0f);
		assertTrue(pro.summary.strafeActivePct >= 95.0f);
		assertTrue(pro.summary.hitSelectCount >= 8);
		assertEquals(0, pro.summary.airborneSwings, "knockedAirborne swings must not count as intentional crit attempts!");
		assertTrue(AimCoach.diagnose(pro).stream().noneMatch(h -> h.title.contains("Crit-greeding")));
		assertTrue(pro.summary.avgErrorDeg < 2.0f);

		// Player B: Holds W, never sprint-resets, never strafes, trades 1-for-1!
		SessionRecord newbie = new SessionRecord();
		newbie.id = "newbie";
		newbie.swings = new ArrayList<>();
		t = 1_700_000_000_000L;
		for (int i = 0; i < 40; i++) {
			t += 650L;
			SwingRecord s = new SwingRecord();
			s.id = "n_" + i;
			s.timestampMs = t;
			s.hasTarget = true;
			s.deltaYawDeg = 1.0f;
			s.deltaPitchDeg = 0.8f;
			s.targetDistanceBlocks = 2.1f;
			s.cooldownPct = 96.0f;
			s.weaponCooldownMs = 625.0f;
			s.weaponItemId = "minecraft:netherite_sword";
			s.wasSprinting = true;
			s.sprintResetBetweenHits = false;
			s.wasStrafing = false;
			s.tookDamageBeforeSwing = (i % 2 == 1); // 1-for-1 trading!
			s.verdict = Verdict.HIT;
			newbie.swings.add(s);
		}
		newbie.summary = AimMath.computeSummary(newbie.swings, 0.34, 800, 625.0f);
		assertEquals(2, newbie.summary.longestCombo, "1-for-1 trades must cap combo at 2 (not 40)!");
		assertEquals(2, newbie.summary.engagements.getFirst().maxCombo, "Engagement maxCombo must match session combo rule!");
		List<AimCoach.HabitDiagnosis> habits = AimCoach.diagnose(newbie);
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("No sprint resets")), "Should coach W-tapping!");
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("Straight-lining")), "Should coach strafing!");
		assertEquals(CoachDrill.SPRINT_RESET_MASTER, AimCoach.recommendDrillForSession(newbie));
	}

	@Test
	void mixedSwordAxeShieldBreakPreservesRhythmAndCreditsStun() {
		List<SwingRecord> swings = new ArrayList<>();
		long t = 1_700_000_000_000L;
		for (int i = 0; i < 20; i++) {
			boolean useAxe = (i % 4 == 0);
			float cd = useAxe ? 1000.0f : 625.0f;
			t += (long) cd;
			SwingRecord s = new SwingRecord();
			s.id = "ax_" + i;
			s.timestampMs = t;
			s.verdict = Verdict.HIT;
			s.shieldBreak = useAxe;
			s.weaponCooldownMs = cd;
			s.weaponItemId = useAxe ? "minecraft:netherite_axe" : "minecraft:netherite_sword";
			s.cooldownPct = 100.0f;
			s.hasTarget = true;
			s.targetDistanceBlocks = 2.6f;
			swings.add(s);
		}
		SessionSummary sum = AimMath.computeSummary(swings, 0.34, 800, 625.0f);
		assertEquals(5, sum.shieldBreaks);
		assertEquals(100.0f, sum.hitRatePct, 0.1f);
		assertTrue(sum.rhythmConsistencyPct >= 95.0f, "Per-swing cooldown must keep rhythm ~100%: " + sum.rhythmConsistencyPct);
	}

	@Test
	void zeroAccuracyScoresGradeDNotGradeC() {
		List<SwingRecord> misses = new ArrayList<>();
		for (int i = 0; i < 12; i++) {
			SwingRecord s = new SwingRecord();
			s.id = "z_" + i;
			s.timestampMs = 1000L + i * 700L;
			s.verdict = Verdict.MISS;
			s.missReason = MissReason.TARGET_STRAFE;
			s.hasTarget = true;
			s.deltaYawDeg = 12.0f;
			s.cooldownPct = 100.0f;
			s.smoothness = 94.0f;
			misses.add(s);
		}
		SessionSummary sum = AimMath.computeSummary(misses, 0.34, 800, 625.0f);
		assertEquals("D", sum.aimGrade, "0% accuracy must be Grade D! score=" + sum.aimScore);
		assertTrue(sum.aimScore < 30.0f, "Expected < 30 score for 0% accuracy, got " + sum.aimScore);
	}

	@Test
	void demoIsolationAndTemporalTrendsNeverCompareToFuture() {
		SessionRecord newest = new SessionRecord();
		newest.id = "new";
		newest.startedAtIso = Instant.now().toString();
		newest.mcSensPct = 70;
		newest.swings = filledSwings(10);
		newest.summary.aimScore = 90f;
		newest.summary.totalSwings = 10;

		SessionRecord demo = new SessionRecord();
		demo.id = "demo";
		demo.isDemo = true;
		demo.startedAtIso = Instant.now().minusSeconds(60).toString();
		demo.mcSensPct = 70;
		demo.swings = filledSwings(10);
		demo.summary.aimScore = 99f;
		demo.summary.totalSwings = 10;
		demo.summary.sensitivityScore = 80f;

		SessionRecord oldest = new SessionRecord();
		oldest.id = "old";
		oldest.startedAtIso = Instant.now().minusSeconds(120).toString();
		oldest.mcSensPct = 70;
		oldest.swings = filledSwings(10);
		oldest.summary.aimScore = 65f;
		oldest.summary.totalSwings = 10;

		// Newest-first list: [newest, demo, oldest]
		List<SessionRecord> list = List.of(newest, demo, oldest);

		// Trend for oldest MUST NOT compare against newest (the future!) or demo!
		AimCoach.TrendReport oldTrend = AimCoach.computeTrend(oldest, list);
		assertEquals(0, oldTrend.comparedSessions);

		// Trend for newest compares ONLY against oldest (NOT demo!)
		AimCoach.TrendReport newTrend = AimCoach.computeTrend(newest, list);
		assertEquals(1, newTrend.comparedSessions);
		assertEquals(25.0f, newTrend.deltaAimScore, 0.1f);
		assertTrue(newTrend.isNewPersonalBest);

		// Calibration leaderboard excludes Demo sessions completely!
		AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(70, 90, 0f, false, 0f);
		AimCalibration.CalibrationReport rep = AimCalibration.analyze(snap, 800, newest, list);
		assertEquals(2, rep.sensLeaderboard.getFirst().matches, "Demo must not inflate leaderboard match count!");
	}

	@Test
	void matchGateHandlesLobbyFightingCountAndOtherPlayerEliminations() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();

		// Practice lobby scoreboard with "Fighting: 42" must classify as LOBBY, not IN_MATCH!
		gate.onScoreboardLines("§6Practice", List.of("Online: 120", "Fighting: 42"), cfg, 1000L);
		assertEquals(ScoreboardSignal.LOBBY, gate.getScoreboardSignal());
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 1000L));

		// Another player eliminated in chat must NOT end our match or record a loss!
		gate.onScoreboardLines("§bDuels", List.of("Opponent: Alex", "Time Left: 4:50"), cfg, 2000L);
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 2000L));
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("§cBob was eliminated!", cfg, 3000L));
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 3000L));
		assertNull(gate.getMatchOutcome());
	}

	@Test
	void duelSimulationFiltersApproachAndPearlDisengageClicksWithoutHurtingStats() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();
		gate.onScoreboardLines("Duels", List.of("Opponent: Alex", "Kit: Sword", "Time Left: 4:59"), cfg, 1_000L);

		List<SwingRecord> recorded = new ArrayList<>();
		List<SwingRecord> rawAll = new ArrayList<>();
		long t = 2_000L;

		for (int round = 0; round < 3; round++) {
			// Phase A: 6 approach/pre-swing clicks far from opponent (16b -> 4.3b)
			float[] approachDists = { 16.0f, 12.5f, 9.0f, 6.8f, 5.2f, 4.3f };
			for (float d : approachDists) {
				SwingRecord s = new SwingRecord();
				s.id = "app_" + round + "_" + d;
				s.timestampMs = t;
				s.verdict = Verdict.MISS;
				s.hasTarget = true;
				s.targetDistanceBlocks = d;
				s.cooldownPct = 95f;
				s.smoothness = 82f;
				rawAll.add(s);
				recorded.addAll(gate.filterSwing(s, false, false, false, true, d, 3.0f, false, cfg, t));
				t += 450L;
			}

			// Phase B: real melee exchange (8 hits, 2 close misses)
			for (int i = 0; i < 10; i++) {
				boolean isHit = (i % 5 != 3);
				SwingRecord s = new SwingRecord();
				s.id = "ex_" + round + "_" + i;
				s.timestampMs = t;
				s.verdict = isHit ? Verdict.HIT : Verdict.MISS;
				s.missReason = isHit ? null : MissReason.TARGET_STRAFE;
				s.hasTarget = true;
				s.targetDistanceBlocks = isHit ? 2.5f : 2.7f;
				s.deltaYawDeg = isHit ? 0.6f : 3.2f;
				s.deltaPitchDeg = 0.5f;
				s.cooldownPct = 98f;
				s.smoothness = 86f;
				s.wasSprinting = true;
				s.sprintResetBetweenHits = true;
				s.wasStrafing = true;
				rawAll.add(s);
				recorded.addAll(gate.filterSwing(s, false, isHit, false, true, s.targetDistanceBlocks, 3.0f, false, cfg, t));
				t += 660L;
			}

			// Phase C: pearl/disengage gapple & air clicks (11b..15b)
			for (int i = 0; i < 4; i++) {
				SwingRecord s = new SwingRecord();
				s.id = "dis_" + round + "_" + i;
				s.timestampMs = t;
				s.verdict = Verdict.MISS;
				s.hasTarget = false;
				s.targetDistanceBlocks = 12.0f + i;
				s.cooldownPct = 80f;
				s.smoothness = 60f;
				rawAll.add(s);
				recorded.addAll(gate.filterSwing(s, false, false, false, true, 12.0f + i, 3.0f, i == 0, cfg, t));
				t += 550L;
			}
			// Wait past activeFight hold before next round approach
			t += 4_000L;
		}

		// All 30 real exchange swings recorded, all 30 approach + disengage clicks ignored!
		assertEquals(30, recorded.size(), "Expected only real melee exchange swings to be recorded");
		assertEquals(30, gate.getIgnoredApproachSwings(), "Expected all approach & disengage clicks ignored");

		SessionSummary cleanSum = AimMath.computeSummary(recorded, 0.45, 800, 625f);
		SessionSummary pollutedSum = AimMath.computeSummary(rawAll, 0.45, 800, 625f);

		assertEquals(80.0f, cleanSum.hitRatePct, 0.1f);
		assertTrue(cleanSum.hitRatePct - pollutedSum.hitRatePct >= 35.0f,
				"Approach filtering should prevent Hit Rate collapse (" + cleanSum.hitRatePct + " vs " + pollutedSum.hitRatePct + ")");
		assertTrue(cleanSum.aimScore > pollutedSum.aimScore + 15.0f,
				"Approach filtering should protect Aim Score (" + cleanSum.aimScore + " vs " + pollutedSum.aimScore + ")");
		assertEquals("Balanced", cleanSum.sensitivityVerdict);
	}

	private static List<SwingRecord> filledSwings(int n) {
		List<SwingRecord> list = new ArrayList<>(n);
		for (int i = 0; i < n; i++) list.add(new SwingRecord());
		return list;
	}
}
