package freezer.aimmod.core;

import freezer.aimmod.core.AimModels.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AimCoreTest {
	@Test
	void sensitivityAndCmPer360MathMatchesMinecraftJava() {
		// options.txt 0.5 == UI 100%
		float dpc = AimMath.degPerCount(0.5);
		assertEquals(0.15f, dpc, 0.005f);
		float cm = AimMath.cmPer360(800, 0.5);
		assertTrue(cm > 7.0f && cm < 8.0f, "Expected ~7.6 cm/360, got " + cm);
	}

	@Test
	void trajectoryClassifiesOverflickUnderflickVerticalAndShake() {
		long t0 = 1_000_000_000L;

		List<AngleSample> over = List.of(
				new AngleSample(t0 - 90_000_000L, 4.0f, 0.0f),
				new AngleSample(t0 - 50_000_000L, 4.0f, 0.0f),
				new AngleSample(t0 - 10_000_000L, 2.0f, 0.0f),
				new AngleSample(t0 + 30_000_000L, -2.5f, 0.0f),
				new AngleSample(t0 + 70_000_000L, -2.5f, 0.0f)
		);
		AimMath.TrajectoryAnalysis taOver = AimMath.analyzeTrajectory(over, t0, 100.0f, Verdict.MISS, null);
		assertEquals(MissReason.OVERFLICK, taOver.missReason);
		assertEquals("right", taOver.approachDir);
		assertNotNull(taOver.recoveryMs);

		List<AngleSample> under = List.of(
				new AngleSample(t0 - 80_000_000L, 2.0f, 0.0f),
				new AngleSample(t0 - 30_000_000L, 2.0f, 0.0f),
				new AngleSample(t0 + 30_000_000L, 2.5f, 0.0f),
				new AngleSample(t0 + 80_000_000L, 2.5f, 0.0f)
		);
		AimMath.TrajectoryAnalysis taUnder = AimMath.analyzeTrajectory(under, t0, 100.0f, Verdict.MISS, null);
		assertEquals(MissReason.UNDERFLICK, taUnder.missReason);

		// Pre-reasons (OUT_OF_REACH / SHIELD_BLOCKED / IFRAME_WASTE) are preserved.
		AimMath.TrajectoryAnalysis taReach = AimMath.analyzeTrajectory(under, t0, 100.0f, Verdict.MISS, MissReason.OUT_OF_REACH);
		assertEquals(MissReason.OUT_OF_REACH, taReach.missReason);
	}

	@Test
	void summaryComputesGradeRadarEngagementsAndSensitivity() {
		List<SwingRecord> swings = new ArrayList<>();
		for (int i = 0; i < 12; i++) {
			SwingRecord s = new SwingRecord();
			s.id = "s" + i;
			s.timestampMs = (i < 6 ? 1000L + i * 700L : 10000L + (i - 6) * 700L);
			s.hasTarget = true;
			s.cooldownPct = 98.0f;
			s.smoothness = 84.0f;
			s.approachDir = (i % 2 == 0) ? "left" : "right";
			if (i % 4 == 0) {
				s.verdict = Verdict.CRIT;
			} else if (i % 3 == 0) {
				s.verdict = Verdict.MISS;
				s.missReason = MissReason.OVERFLICK;
				s.overshootRatio = 0.45f;
			} else {
				s.verdict = Verdict.HIT;
			}
			swings.add(s);
		}
		SessionSummary sum = AimMath.computeSummary(swings, 0.5, 800, 625.0f);
		assertEquals(12, sum.totalSwings);
		assertEquals(2, sum.engagements.size());
		assertTrue(sum.aimScore > 0 && !sum.aimGrade.equals("-"));
		assertFalse(sum.recommendedDrill.isBlank());
	}

	@Test
	void matchGateRetroactiveStagingAndAntiTrollChat() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();

		// Player chat troll must not trigger match start.
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("<Troll> duel starting! victory!", cfg, 1000L));
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 1000L));

		// Server structured messages extract opponent/kit and arm match.
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("§eKit: §bSword", cfg, 2000L));
		assertEquals("Sword", gate.getKitName());

		// In SMART_AUTO before log start, opening miss is staged; hit within 2.5s flushes both!
		SwingRecord openingMiss = new SwingRecord();
		openingMiss.timestampMs = 5000L;
		openingMiss.verdict = Verdict.MISS;
		assertTrue(gate.filterSwing(openingMiss, false, cfg, 5000L).isEmpty());
		assertEquals(1, gate.getStagedCount());

		SwingRecord openingHit = new SwingRecord();
		openingHit.timestampMs = 5900L;
		openingHit.verdict = Verdict.HIT;
		List<SwingRecord> committed = gate.filterSwing(openingHit, false, cfg, 5900L);
		assertEquals(2, committed.size());
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 6000L));

		// Spectator auto-pauses
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, true, cfg, 6100L));

		// Opponent line extracts name without duplicating ENTERED_MATCH while already combat-armed; Victory ends it with win outcome.
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("§aOpponent: §fSteve", cfg, 7000L));
		assertEquals("Steve", gate.getOpponentName());
		assertEquals(MatchGate.Transition.LEFT_MATCH, gate.onServerMessage("§aVictory!", cfg, 20000L));
		assertEquals("win", gate.getMatchOutcome());
	}

	@Test
	void smartAutoRejectsUnconfirmedLobbyHitsAndLobbyItems() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();

		// Stage an opening miss at t=1000.
		SwingRecord openingMiss = new SwingRecord();
		openingMiss.timestampMs = 1000L;
		openingMiss.verdict = Verdict.MISS;
		assertTrue(gate.filterSwing(openingMiss, false, false, false, true, cfg, 1000L).isEmpty());
		assertEquals(1, gate.getStagedCount());

		// Clicking a lobby player with PvP disabled (hurtTime stayed 0) must NOT arm or flush!
		SwingRecord unconfirmedHit = new SwingRecord();
		unconfirmedHit.timestampMs = 1300L;
		unconfirmedHit.verdict = Verdict.HIT;
		assertTrue(gate.filterSwing(unconfirmedHit, false, false, false, true, cfg, 1300L).isEmpty());
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 1300L));
		assertEquals(1, gate.getStagedCount());

		// Swinging with a lobby compass must be ignored and NOT staged.
		SwingRecord compassSwing = new SwingRecord();
		compassSwing.timestampMs = 1500L;
		compassSwing.verdict = Verdict.MISS;
		assertTrue(MatchGate.isLobbyItem("minecraft:compass"));
		assertFalse(MatchGate.isLobbyItem("minecraft:netherite_sword"));
		assertFalse(MatchGate.isLobbyItem("minecraft:white_wool"));
		assertTrue(gate.filterSwing(compassSwing, false, false, true, true, cfg, 1500L).isEmpty());
		assertEquals(1, gate.getStagedCount());

		// Clicking an invalid target (Villager/ArmorStand) even with hurtConfirmed must NOT arm.
		SwingRecord npcHit = new SwingRecord();
		npcHit.timestampMs = 1700L;
		npcHit.verdict = Verdict.HIT;
		assertTrue(gate.filterSwing(npcHit, false, true, false, false, cfg, 1700L).isEmpty());
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 1700L));

		// Real server-confirmed hit on a valid opponent MUST arm and flush the staged opening miss!
		SwingRecord confirmedHit = new SwingRecord();
		confirmedHit.timestampMs = 2000L;
		confirmedHit.verdict = Verdict.HIT;
		List<SwingRecord> committed = gate.filterSwing(confirmedHit, false, true, false, true, cfg, 2000L);
		assertEquals(2, committed.size());
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 2100L));
	}

	@Test
	void smartAutoScoreboardDetectionOverridesAndExtractsMetadata() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();

		// Active duel scoreboard arms match and extracts metadata.
		MatchGate.Transition trEnter = gate.onScoreboardLines(
				"§b§lDuels",
				List.of("§fOpponent: §aAlex", "§fKit: §eNethPot", "§fTime Left: §74:59"),
				cfg,
				1000L
		);
		assertEquals(MatchGate.Transition.ENTERED_MATCH, trEnter);
		assertEquals(ScoreboardSignal.IN_MATCH, gate.getScoreboardSignal());
		assertEquals("Alex", gate.getOpponentName());
		assertEquals("NethPot", gate.getKitName());
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 1000L));

		// Warping back to lobby overrides combat latch and forces LOBBY immediately.
		MatchGate.Transition trLeave = gate.onScoreboardLines(
				"§6PvP Legacy",
				List.of("Lobby #2", "Players Online: 412", "In Queue: Sword"),
				cfg,
				5000L
		);
		assertEquals(MatchGate.Transition.LEFT_MATCH, trLeave);
		assertEquals(ScoreboardSignal.LOBBY, gate.getScoreboardSignal());
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 5000L));

		// Swings while scoreboard says LOBBY are ignored even if server-confirmed.
		SwingRecord lobbySwing = new SwingRecord();
		lobbySwing.timestampMs = 5200L;
		lobbySwing.verdict = Verdict.HIT;
		assertTrue(gate.filterSwing(lobbySwing, false, true, false, true, cfg, 5200L).isEmpty());
	}

	@Test
	void smartAutoIncomingDamageArmsAndTeleportDisarms() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();

		// Stage an opening whiff before opponent hits us first.
		SwingRecord openingMiss = new SwingRecord();
		openingMiss.timestampMs = 1000L;
		openingMiss.verdict = Verdict.MISS;
		assertTrue(gate.filterSwing(openingMiss, false, false, false, true, cfg, 1000L).isEmpty());

		// Opponent hits us first -> arms match and flushes staged opening miss.
		List<SwingRecord> flushed = gate.onPlayerDamaged(true, false, cfg, 1600L);
		assertEquals(1, flushed.size());
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 1600L));

		// Death immediately disarms back to LOBBY.
		MatchGate.Transition tr = gate.onTeleportOrDeathOrWorldChange(false, "Died", cfg, 2000L);
		assertEquals(MatchGate.Transition.LEFT_MATCH, tr);
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 2000L));
	}

	@Test
	void deeperTelemetryComputesSpacingBucketsWeaponsAirborneAndAimStyle() {
		long t0 = 1_000_000_000L;
		// Calm pre-click tracking samples -> high preClickLockMs
		List<AngleSample> calm = List.of(
				new AngleSample(t0 - 200_000_000L, 0.2f, 0.0f),
				new AngleSample(t0 - 150_000_000L, 0.2f, 0.0f),
				new AngleSample(t0 - 100_000_000L, 0.1f, 0.0f),
				new AngleSample(t0 - 50_000_000L, 0.1f, 0.0f),
				new AngleSample(t0 - 10_000_000L, 0.1f, 0.0f)
		);
		AimMath.TrajectoryAnalysis taCalm = AimMath.analyzeTrajectory(calm, t0, 100f, Verdict.HIT, null);
		assertTrue(taCalm.preClickLockMs >= 150.0f, "Expected calm tracking lock >= 150ms, got " + taCalm.preClickLockMs);

		List<SwingRecord> swings = new ArrayList<>();
		// 4 grounded sword hits at 2.3b (sweet spot)
		for (int i = 0; i < 4; i++) {
			SwingRecord s = new SwingRecord();
			s.id = "g" + i;
			s.timestampMs = 1000L + i * 700L;
			s.verdict = Verdict.HIT;
			s.hasTarget = true;
			s.targetDistanceBlocks = 2.3f;
			s.cooldownPct = 98f;
			s.preClickLockMs = 140f;
			s.flickDegPerSec = 40f;
			s.weaponItemId = "minecraft:netherite_sword";
			s.wasAirborne = false;
			swings.add(s);
		}
		// 2 axe hits at 2.6b
		for (int i = 0; i < 2; i++) {
			SwingRecord s = new SwingRecord();
			s.id = "a" + i;
			s.timestampMs = 4000L + i * 1000L;
			s.verdict = Verdict.CRIT;
			s.hasTarget = true;
			s.targetDistanceBlocks = 2.6f;
			s.cooldownPct = 100f;
			s.preClickLockMs = 110f;
			s.flickDegPerSec = 50f;
			s.weaponItemId = "minecraft:netherite_axe";
			s.wasAirborne = true;
			swings.add(s);
		}
		// 2 airborne misses at 3.3b
		for (int i = 0; i < 2; i++) {
			SwingRecord s = new SwingRecord();
			s.id = "m" + i;
			s.timestampMs = 6000L + i * 700L;
			s.verdict = Verdict.MISS;
			s.missReason = MissReason.OUT_OF_REACH;
			s.hasTarget = true;
			s.targetDistanceBlocks = 3.3f;
			s.cooldownPct = 95f;
			s.preClickLockMs = 100f;
			s.flickDegPerSec = 55f;
			s.weaponItemId = "minecraft:netherite_sword";
			s.wasAirborne = true;
			swings.add(s);
		}

		SessionSummary sum = AimMath.computeSummary(swings, 0.5, 800, 625f);
		assertEquals(5, sum.spacingBuckets.size());
		assertEquals("2.0-2.5b (100%)", sum.sweetSpotRange);
		assertEquals(2, sum.weaponStats.size());
		assertEquals("Sword", sum.weaponStats.getFirst().category);
		assertEquals(6, sum.weaponStats.getFirst().swings);
		assertEquals("Axe", sum.weaponStats.get(1).category);
		assertEquals(100f, sum.groundedHitRatePct, 0.1f);
		assertEquals(50f, sum.airborneHitRatePct, 0.1f);
		assertEquals("Tracker", sum.aimStyle);
	}

	@Test
	void coachDiagnosesHabitsAndComputesCrossMatchTrends() {
		SessionRecord old1 = new SessionRecord();
		old1.id = "old1";
		old1.kitName = "Sword";
		old1.swings = new ArrayList<>();
		for (int i = 0; i < 6; i++) old1.swings.add(new SwingRecord());
		old1.summary.totalSwings = 6;
		old1.summary.aimScore = 70f;
		old1.summary.hitRatePct = 60f;
		old1.summary.avgSmoothness = 72f;
		old1.summary.avgErrorDeg = 4.0f;

		SessionRecord old2 = new SessionRecord();
		old2.id = "old2";
		old2.kitName = "Sword";
		old2.swings = new ArrayList<>();
		for (int i = 0; i < 6; i++) old2.swings.add(new SwingRecord());
		old2.summary.totalSwings = 6;
		old2.summary.aimScore = 74f;
		old2.summary.hitRatePct = 64f;
		old2.summary.avgSmoothness = 76f;
		old2.summary.avgErrorDeg = 3.6f;

		SessionRecord cur = new SessionRecord();
		cur.id = "cur";
		cur.name = "Duel vs Alex";
		cur.kitName = "Sword";
		cur.swings = new ArrayList<>();
		for (int i = 0; i < 10; i++) cur.swings.add(new SwingRecord());
		cur.summary.totalSwings = 10;
		cur.summary.misses = 6;
		cur.summary.aimScore = 82f;
		cur.summary.aimGrade = "A";
		cur.summary.hitRatePct = 75f;
		cur.summary.avgSmoothness = 84f;
		cur.summary.avgErrorDeg = 2.5f;
		cur.summary.sensitivityScore = 36f;
		cur.summary.suggestedMcSensPct = 88;
		cur.summary.airborneSwings = 4;
		cur.summary.airborneHitRatePct = 40f;
		cur.summary.groundedSwings = 6;
		cur.summary.groundedHitRatePct = 80f;
		cur.summary.engagements = List.of(new EngagementStats(), new EngagementStats());
		cur.summary.firstHitRatePct = 35f;
		cur.summary.missCounts.put(MissReason.EARLY_COOLDOWN, 3);
		cur.summary.missCounts.put(MissReason.IFRAME_WASTE, 1);
		cur.summary.missCounts.put(MissReason.OUT_OF_REACH, 2);
		cur.summary.missCounts.put(MissReason.OVERFLICK, 2);

		AimCoach.TrendReport trend = AimCoach.computeTrend(cur, List.of(cur, old1, old2));
		assertEquals(2, trend.comparedSessions);
		assertTrue(trend.baselineLabel.startsWith("Sword"));
		assertEquals(10.0f, trend.deltaAimScore, 0.1f);
		assertTrue(trend.isNewPersonalBest);

		List<AimCoach.HabitDiagnosis> habits = AimCoach.diagnose(cur);
		assertFalse(habits.isEmpty());
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("Panic-clicking")));
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("First-hit spacing")));
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("Crit-greeding")));
		assertTrue(habits.stream().anyMatch(h -> h.title.contains("Overflicking")));
	}

	@Test
	void coachDrillTrackerCompletesAndResetsCorrectly() {
		AimCoach.DrillProgress dp = new AimCoach.DrillProgress(CoachDrill.FULL_COOLDOWN_STREAK);
		assertEquals(15, dp.target);

		// Build streak of 10, break with early CD, verify reset to 0.
		for (int i = 0; i < 10; i++) {
			SwingRecord s = new SwingRecord();
			s.verdict = Verdict.HIT;
			s.cooldownPct = 95f;
			assertFalse(dp.recordSwing(s, i * 700L));
		}
		assertEquals(10, dp.current);

		SwingRecord early = new SwingRecord();
		early.verdict = Verdict.HIT;
		early.cooldownPct = 60f;
		assertFalse(dp.recordSwing(early, 7000L));
		assertEquals(0, dp.current);

		// Complete full 15 streak -> returns true ONLY on #15!
		boolean completedOnce = false;
		for (int i = 0; i < 15; i++) {
			SwingRecord s = new SwingRecord();
			s.verdict = Verdict.HIT;
			s.cooldownPct = 96f;
			boolean done = dp.recordSwing(s, 8000L + i * 700L);
			if (i < 14) assertFalse(done);
			else completedOnce = done;
		}
		assertTrue(completedOnce);
		assertTrue(dp.completed);
		assertEquals(1, dp.completionsToday);

		// Extra hits after completion don't re-trigger.
		SwingRecord extra = new SwingRecord();
		extra.verdict = Verdict.HIT;
		extra.cooldownPct = 100f;
		assertFalse(dp.recordSwing(extra, 30000L));

		// Switch to SPACING_MASTER and verify cumulative progress.
		dp.reset(CoachDrill.SPACING_MASTER);
		assertEquals(0, dp.current);
		assertEquals(1, dp.completionsToday);
		SwingRecord sweet = new SwingRecord();
		sweet.verdict = Verdict.HIT;
		sweet.hasTarget = true;
		sweet.targetDistanceBlocks = 2.4f;
		assertFalse(dp.recordSwing(sweet, 1000L));
		assertEquals(1, dp.current);
	}

	@Test
	void coachFormattersAndMatchGateIgnoreSelfDebrief() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("§7[Aim] Grade A (84.2) · Victory!", cfg, 1000L));
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("§a[Coach] Drill complete: fight!", cfg, 2000L));
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 2000L));

		SessionRecord rec = new SessionRecord();
		rec.name = "Duel vs Steve";
		rec.kitName = "Sword";
		rec.matchResult = "win";
		rec.summary.aimGrade = "A";
		rec.summary.aimScore = 84.2f;
		rec.summary.hitRatePct = 76.0f;
		rec.summary.totalSwings = 12;
		rec.summary.missCounts.put(MissReason.OUT_OF_REACH, 4);
		rec.summary.sweetSpotRange = "2.0-2.5b (88%)";

		AimCoach.TrendReport trend = new AimCoach.TrendReport();
		trend.comparedSessions = 3;
		trend.baselineLabel = "Sword · last 3 matches";
		trend.deltaAimScore = 3.1f;

		String debrief = AimCoach.formatPostMatchDebrief(rec, trend);
		assertTrue(debrief.contains("Grade A"));
		assertTrue(debrief.contains("+3.1"));
		assertTrue(debrief.contains("Out of reach"));

		String discord = AimCoach.formatDiscordSummary(rec, trend);
		assertTrue(discord.contains("**Aim Analyzer"));
		assertTrue(discord.contains("2.0-2.5b (88%)"));
		assertTrue(discord.contains("Top Coach Fix"));
	}

	@Test
	void calibrationLeaderboardAndGuidedSuggestion() {
		// Single small session should NOT trigger a guided sensitivity change (anti-sens-hopping).
		SessionRecord s1 = makeCalSession("s1", 100, 90, 12, 74f, 65f, 40f);
		AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(100, 90, 100f, true, 100f);
		AimCalibration.CalibrationReport r1 = AimCalibration.analyze(snap, s1, List.of(s1));
		assertNull(r1.guidedSuggestedSensPct);
		assertEquals("OK", r1.audits.getFirst().status);

		// Two consistent overflicking sessions at 100% + one stronger session at 88%
		SessionRecord s2 = makeCalSession("s2", 100, 90, 14, 72f, 62f, 44f);
		SessionRecord s3 = makeCalSession("s3", 88, 85, 16, 86f, 80f, 4f);
		AimCalibration.CalibrationReport r2 = AimCalibration.analyze(snap, s2, List.of(s1, s2, s3));
		assertNotNull(r2.guidedSuggestedSensPct);
		assertTrue(r2.guidedSuggestedSensPct < 100, "Expected lower suggested sens, got " + r2.guidedSuggestedSensPct);
		assertEquals("FIX", r2.audits.getFirst().status);
		assertEquals(2, r2.sensLeaderboard.size());
		assertEquals(88, r2.sensLeaderboard.getFirst().sensPct);
		assertEquals(85, r2.fovLeaderboard.getFirst().fov);
	}

	@Test
	void calibrationAuditsDetectBobbingDamageTiltAndFovEffect() {
		SessionRecord cur = makeCalSession("c", 90, 90, 12, 76f, 68f, 0f);
		cur.summary.verticalStabilityPct = 72f;
		cur.summary.avgSmoothness = 70f;
		cur.summary.missCounts.put(MissReason.VERTICAL_DRIFT, 2);
		cur.summary.missCounts.put(MissReason.CLICK_SHAKE, 2);

		AimCalibration.SettingsSnapshot bad = new AimCalibration.SettingsSnapshot(90, 90, 100f, true, 100f);
		AimCalibration.CalibrationReport rBad = AimCalibration.analyze(bad, cur, List.of(cur));
		assertEquals("FIX", rBad.audits.get(1).status); // BOB_VIEW
		assertEquals("FIX", rBad.audits.get(2).status); // DAMAGE_TILT
		assertEquals("FIX", rBad.audits.get(3).status); // FOV_EFFECT

		AimCalibration.SettingsSnapshot good = new AimCalibration.SettingsSnapshot(90, 90, 0f, false, 0f);
		AimCalibration.CalibrationReport rGood = AimCalibration.analyze(good, cur, List.of(cur));
		assertEquals("OK", rGood.audits.get(1).status);
		assertEquals("OK", rGood.audits.get(2).status);
		assertEquals("OK", rGood.audits.get(3).status);
	}

	@Test
	void calibrationAutoStepRunProgressesRefinesAndLocksBest() {
		CalibrationState st = new CalibrationState();
		st.matchesPerStep = 1;
		AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(100, 90, 0f, false, 0f);
		int first = AimCalibration.startRun(st, snap, 30f);
		assertEquals(100, first);
		assertTrue(st.runActive);
		assertEquals(4, st.plannedStepsPct.size());

		List<SessionRecord> all = new ArrayList<>();
		// Tiny aborted match (<6 swings) must NOT advance step.
		SessionRecord tiny = makeCalSession("tiny", 100, 90, 3, 50f, 50f, 0f);
		assertEquals(AimCalibration.StepAction.NO_CHANGE, AimCalibration.onMatchFinished(st, tiny, all).action);
		assertEquals(0, st.currentStepIdx);

		// Step 1 (100% -> score 75) advances to cubic-scaled step 2 (92%)
		SessionRecord m1 = makeCalSession("m1", 100, 90, 10, 75f, 70f, 20f);
		all.add(m1);
		AimCalibration.StepResult res1 = AimCalibration.onMatchFinished(st, m1, all);
		assertEquals(AimCalibration.StepAction.APPLY_SENS, res1.action);
		assertEquals(92, res1.newSensPct);

		// Step 2 (92% -> score 88 BEST!) advances to cubic-scaled step 3 (84%)
		SessionRecord m2 = makeCalSession("m2", 92, 90, 10, 88f, 82f, 2f);
		all.add(m2);
		AimCalibration.StepResult res2 = AimCalibration.onMatchFinished(st, m2, all);
		assertEquals(AimCalibration.StepAction.APPLY_SENS, res2.action);
		assertEquals(84, res2.newSensPct);

		// Step 3 (84% -> score 82) adaptively refines step 4 to midpoint of top 2 (92 & 84 -> 88!)
		SessionRecord m3 = makeCalSession("m3", 84, 90, 10, 82f, 76f, -10f);
		all.add(m3);
		AimCalibration.StepResult res3 = AimCalibration.onMatchFinished(st, m3, all);
		assertEquals(AimCalibration.StepAction.APPLY_SENS, res3.action);
		assertEquals(88, res3.newSensPct);

		// Step 4 (88% -> score 85) finishes run and locks best tested sens (92% @ 88.0!)
		SessionRecord m4 = makeCalSession("m4", 88, 90, 10, 85f, 79f, 0f);
		all.add(m4);
		AimCalibration.StepResult res4 = AimCalibration.onMatchFinished(st, m4, all);
		assertEquals(AimCalibration.StepAction.COMPLETED_LOCK_BEST, res4.action);
		assertEquals(92, res4.newSensPct);
		assertFalse(st.runActive);
	}

	private static SessionRecord makeCalSession(
			String id, int sensPct, int fov, int swings,
			float aimScore, float hitRate, float sensScore
	) {
		SessionRecord r = new SessionRecord();
		r.id = id;
		r.startedAtIso = java.time.Instant.now().toString();
		r.mcSensPct = sensPct;
		r.mcFov = fov;
		r.swings = new ArrayList<>();
		for (int i = 0; i < swings; i++) r.swings.add(new SwingRecord());
		r.summary.totalSwings = swings;
		r.summary.aimScore = aimScore;
		r.summary.hitRatePct = hitRate;
		r.summary.sensitivityScore = sensScore;
		return r;
	}

	@Test
	void presetsAndAutopilotConfigureFlagsCleanly() {
		AimConfig cfg = new AimConfig();
		assertEquals(ConfigPreset.PVP_SERVERS, cfg.preset);
		assertTrue(cfg.autopilot);
		assertTrue(cfg.autoSplitMatches);

		cfg.applyPreset(ConfigPreset.SMP);
		assertEquals(ConfigPreset.SMP, cfg.preset);
		assertTrue(cfg.allowPvEMobs);
		assertFalse(cfg.ignoreLobbyItems);
		assertFalse(cfg.autoSplitMatches);

		cfg.applyPreset(ConfigPreset.PRACTICE);
		assertEquals(MatchGateMode.ALWAYS_IN_WORLD, cfg.matchGateMode);
		assertTrue(cfg.allowPvEMobs);

		cfg.applyPreset(ConfigPreset.PVP_SERVERS);
		assertEquals(MatchGateMode.SMART_AUTO, cfg.matchGateMode);
		assertFalse(cfg.allowPvEMobs);
		assertTrue(cfg.ignoreLobbyItems);

		cfg.setAutopilot(false);
		assertFalse(cfg.autopilot);
		assertFalse(cfg.autoCoachDrill);
		assertFalse(cfg.postMatchDebrief);
		assertFalse(cfg.autoSplitMatches);

		cfg.setAutopilot(true);
		assertTrue(cfg.autopilot);
		assertTrue(cfg.autoSplitMatches);
	}

	@Test
	void autoKitInferenceAndAutoSessionNaming() {
		assertEquals("Crystal", AimCoach.inferKitFromItems(List.of("minecraft:end_crystal", "minecraft:obsidian", "minecraft:netherite_sword")));
		assertEquals("Mace", AimCoach.inferKitFromItems(List.of("minecraft:mace", "minecraft:wind_charge")));
		assertEquals("NethPot", AimCoach.inferKitFromItems(List.of(
				"minecraft:netherite_sword", "minecraft:splash_potion", "minecraft:splash_potion", "minecraft:splash_potion"
		)));
		assertEquals("Pot", AimCoach.inferKitFromItems(List.of(
				"minecraft:diamond_sword", "minecraft:splash_potion", "minecraft:splash_potion", "minecraft:splash_potion"
		)));
		assertEquals("Axe & Shield", AimCoach.inferKitFromItems(List.of("minecraft:diamond_axe", "minecraft:shield")));
		assertEquals("UHC", AimCoach.inferKitFromItems(List.of("minecraft:diamond_sword", "minecraft:golden_apple", "minecraft:lava_bucket")));
		assertEquals("Sword", AimCoach.inferKitFromItems(List.of("minecraft:netherite_sword")));
		assertEquals("Axe", AimCoach.inferKitFromItems(List.of("minecraft:iron_axe")));
		assertNull(AimCoach.inferKitFromItems(List.of("minecraft:bread")));

		assertEquals("vs Alex · Sword", AimCoach.buildAutoSessionName("Alex", "Sword", "14:20"));
		assertEquals("vs Alex", AimCoach.buildAutoSessionName("Alex", null, "14:20"));
		assertEquals("Crystal · 14:20", AimCoach.buildAutoSessionName(null, "Crystal", "14:20"));
		assertEquals("Match 14:20", AimCoach.buildAutoSessionName(null, null, "14:20"));
	}

	@Test
	void autoCoachDrillRecommendationMatchesDominantHabit() {
		SessionRecord panic = makeCalSession("p", 90, 90, 10, 70f, 65f, 0f);
		panic.summary.misses = 5;
		panic.summary.missCounts.put(MissReason.EARLY_COOLDOWN, 3);
		panic.summary.missCounts.put(MissReason.IFRAME_WASTE, 1);
		assertEquals(CoachDrill.FULL_COOLDOWN_STREAK, AimCoach.recommendDrillForSession(panic));

		SessionRecord reach = makeCalSession("r", 90, 90, 10, 70f, 65f, 0f);
		reach.summary.misses = 4;
		reach.summary.firstHitRatePct = 30f;
		reach.summary.missCounts.put(MissReason.OUT_OF_REACH, 3);
		assertEquals(CoachDrill.FIRST_HIT_HUNTER, AimCoach.recommendDrillForSession(reach));

		SessionRecord vDrift = makeCalSession("v", 90, 90, 10, 72f, 68f, 0f);
		vDrift.summary.misses = 4;
		vDrift.summary.missCounts.put(MissReason.VERTICAL_DRIFT, 3);
		assertEquals(CoachDrill.PITCH_LOCK, AimCoach.recommendDrillForSession(vDrift));
	}

	@Test
	void nextActionPrioritizesSettingFixThenPracticeDrillThenReadyState() {
		AimCalibration.SettingsSnapshot snap = new AimCalibration.SettingsSnapshot(100, 90, 0f, false, 0f);

		// Empty session -> READY / Try Demo
		SessionRecord empty = new SessionRecord();
		AimCoach.NextAction naEmpty = AimCoach.computeNextAction(empty, List.of(empty), snap, null, CoachDrill.NONE);
		assertEquals(AimCoach.NextActionType.PLAY_DEMO, naEmpty.type);
		assertEquals("Try Demo", naEmpty.buttonLabel);

		// FIX setting audit takes priority -> CHANGE SETTING
		SessionRecord cur = makeCalSession("c", 100, 90, 12, 72f, 62f, 45f);
		cur.summary.misses = 4;
		cur.summary.missCounts.put(MissReason.EARLY_COOLDOWN, 3);
		SessionRecord prev = makeCalSession("p", 100, 90, 12, 70f, 60f, 42f);
		AimCalibration.CalibrationReport cal = AimCalibration.analyze(snap, cur, List.of(cur, prev));
		AimCoach.NextAction naFix = AimCoach.computeNextAction(cur, List.of(cur, prev), snap, cal, CoachDrill.NONE);
		assertEquals(AimCoach.NextActionType.APPLY_SENS, naFix.type);
		assertEquals("Fix Now", naFix.buttonLabel);

		// Without FIX audit, dominant habit suggests ACTIVATE_DRILL -> Start Drill
		AimCoach.NextAction naDrill = AimCoach.computeNextAction(cur, List.of(cur), snap, null, CoachDrill.NONE);
		assertEquals(AimCoach.NextActionType.ACTIVATE_DRILL, naDrill.type);
		assertEquals(CoachDrill.FULL_COOLDOWN_STREAK, naDrill.targetDrill);
	}

	@Test
	void matchGateCountdownGuardAndOverlayDeduplication() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();

		// Pre-game countdown must NOT arm match.
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("§eStarting in 3...", true, cfg, 1000L));
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("§e3", true, cfg, 2000L));
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 2000L));

		// Spammy identical action-bar lines are deduplicated and don't pollute recentServerLines.
		int before = gate.getRecentServerLines().size();
		for (int i = 0; i < 10; i++) {
			gate.onServerMessage("§7CPS: 12 | Ping: 42ms", true, cfg, 2500L + i * 50L);
		}
		assertEquals(before, gate.getRecentServerLines().size());

		// "GO!" within 6s of countdown enters match cleanly!
		assertEquals(MatchGate.Transition.ENTERED_MATCH, gate.onServerMessage("§aGO!", true, cfg, 3500L));
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 3500L));
	}

	@Test
	void sensitivityAdvisorNeverRaisesFastSensAndUsesGeometry() {
		// 1. Clean low-shake session with zero over/underflicks must be Balanced (0.0), NEVER negative!
		List<SwingRecord> clean = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			SwingRecord s = new SwingRecord();
			s.id = "cl" + i;
			s.timestampMs = 1000L + i * 700L;
			s.verdict = Verdict.HIT;
			s.hasTarget = true;
			s.cooldownPct = 100f;
			s.smoothness = 90f;
			s.overshootRatio = 0f;
			s.clickShake = 0f;
			clean.add(s);
		}
		SessionSummary cleanSum = AimMath.computeSummary(clean, 0.5, 800, 625f);
		assertEquals(0.0f, cleanSum.sensitivityScore, 0.01f);
		assertEquals("Balanced", cleanSum.sensitivityVerdict);

		// 2. Geometric check: flicking right (preYaw100 > 0) with deltaYawDeg = +6° (passed target) -> OVERFLICK!
		long t0 = 1_000_000_000L;
		List<AngleSample> flickRight = List.of(
				new AngleSample(t0 - 80_000_000L, 3.0f, 0.0f),
				new AngleSample(t0 - 40_000_000L, 3.0f, 0.0f),
				new AngleSample(t0 + 40_000_000L, 3.0f, 0.0f)
		);
		AimMath.TrajectoryAnalysis geoOver = AimMath.analyzeTrajectory(flickRight, t0, 100f, Verdict.MISS, null, true, 6.0f, 5.0f);
		assertEquals(MissReason.OVERFLICK, geoOver.missReason);

		AimMath.TrajectoryAnalysis geoUnder = AimMath.analyzeTrajectory(flickRight, t0, 100f, Verdict.MISS, null, true, -6.0f, 5.0f);
		assertEquals(MissReason.UNDERFLICK, geoUnder.missReason);

		// 3. Fast sens (150% @ 800 DPI -> ~3.0 cm/360°) with underflicks MUST NOT suggest raising sens!
		List<SwingRecord> fastMisses = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			SwingRecord s = new SwingRecord();
			s.id = "fm" + i;
			s.timestampMs = 1000L + i * 700L;
			s.verdict = Verdict.MISS;
			s.missReason = MissReason.UNDERFLICK;
			s.hasTarget = true;
			s.deltaYawDeg = -6.0f;
			s.smoothness = 65f;
			s.cooldownPct = 95f;
			fastMisses.add(s);
		}
		SessionSummary fastSum = AimMath.computeSummary(fastMisses, 0.75, 800, 625f);
		assertNotEquals("Too low", fastSum.sensitivityVerdict);
		assertTrue(fastSum.sensitivityScore >= 0.0f);

		// 4. Calibration startRun at 140% (800 DPI) only tests equal/lower sensitivities!
		CalibrationState st = new CalibrationState();
		AimCalibration.SettingsSnapshot fastSnap = new AimCalibration.SettingsSnapshot(140, 90, 0f, false, 0f);
		AimCalibration.startRun(st, fastSnap, 800, -40f);
		for (int stepPct : st.plannedStepsPct) {
			assertTrue(stepPct <= 140, "Expected step <= 140%, got " + stepPct);
		}

		// 5. Guided analyze at 140% with negative sens score refuses to recommend raising!
		SessionRecord fs1 = makeCalSession("fs1", 140, 90, 10, 70f, 60f, -35f);
		SessionRecord fs2 = makeCalSession("fs2", 140, 90, 10, 70f, 60f, -35f);
		AimCalibration.CalibrationReport fastReport = AimCalibration.analyze(fastSnap, 800, fs2, List.of(fs1, fs2));
		assertNull(fastReport.guidedSuggestedSensPct);
	}

	@Test
	void blindVerifierRegressionsPickaxeDirFlipsMatchGateAndCalibration() {
		// 1. Pickaxes must NOT be misclassified as axes (cooldown or category).
		assertEquals("Other", AimMath.weaponCategory("minecraft:diamond_pickaxe"));
		assertEquals(250.0f, AimMath.weaponCooldownMs("minecraft:diamond_pickaxe"), 0.1f);
		assertEquals("Axe", AimMath.weaponCategory("minecraft:diamond_axe"));
		assertEquals(1000.0f, AimMath.weaponCooldownMs("minecraft:diamond_axe"), 0.1f);

		// 2. High-polling-rate (1000Hz) smooth reversals must count as direction flips without micro-jitter noise.
		long t0 = 1_000_000_000L;
		List<AngleSample> highHzReversals = new ArrayList<>();
		for (int i = 0; i < 60; i++) {
			// -150ms .. -91ms: 20ms right (+0.15°/ms), 20ms left (-0.15°/ms), 20ms right (+0.15°/ms) -> 2 flips!
			float dy = (i < 20) ? 0.15f : (i < 40 ? -0.15f : 0.15f);
			highHzReversals.add(new AngleSample(t0 - (140L - i) * 1_000_000L, dy, 0.0f));
		}
		AimMath.TrajectoryAnalysis ta = AimMath.analyzeTrajectory(highHzReversals, t0, 100f, Verdict.HIT, null);
		assertTrue(ta.smoothness < 92.0f, "Expected 1000Hz reversals to reduce smoothness, got " + ta.smoothness);

		List<AngleSample> microJitter = new ArrayList<>();
		for (int i = 0; i < 60; i++) {
			float dy = (i % 2 == 0) ? 0.12f : -0.04f; // net right, sub-threshold opposing bounce
			microJitter.add(new AngleSample(t0 - (140L - i) * 1_000_000L, dy, 0.0f));
		}
		AimMath.TrajectoryAnalysis taJitter = AimMath.analyzeTrajectory(microJitter, t0, 100f, Verdict.HIT, null);
		assertTrue(taJitter.smoothness > ta.smoothness, "Expected smooth drift + micro-jitter > reversals");

		// 3. MatchGate: "Fighting: 42" lobby scoreboard must NOT set opponentName="42",
		//    and same-world death/teleport must immediately drop effectiveState to LOBBY.
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();
		gate.onScoreboardLines("Duels", List.of("Fighting: 42", "Online: 120"), cfg, 10_000L);
		assertNull(gate.getOpponentName(), "Lobby player count must not become opponentName");
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 10_000L));

		gate.onScoreboardLines("Duels", List.of("Opponent: Steve", "Kit: Sword"), cfg, 11_000L);
		assertEquals("Steve", gate.getOpponentName());
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 11_000L));
		MatchGate.Transition trDie = gate.onTeleportOrDeathOrWorldChange(false, "Died", cfg, 12_000L);
		assertEquals(MatchGate.Transition.LEFT_MATCH, trDie);
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 12_000L));

		// 4. Calibration: ±1% sens tolerance counts toward bestSens & midpoint refinement, and midpoint can go below 20%.
		CalibrationState st = new CalibrationState();
		st.matchesPerStep = 1;
		AimCalibration.SettingsSnapshot lowSnap = new AimCalibration.SettingsSnapshot(16, 90, 0f, false, 0f);
		AimCalibration.startRun(st, lowSnap, 800, 35f);
		List<SessionRecord> pool = new ArrayList<>();
		int s0 = st.plannedStepsPct.get(0);
		int s1 = st.plannedStepsPct.get(1);
		int s2 = st.plannedStepsPct.get(2);
		SessionRecord m0 = makeCalSession("low0", s0, 90, 10, 72f, 68f, 15f);
		pool.add(m0);
		assertEquals(AimCalibration.StepAction.APPLY_SENS, AimCalibration.onMatchFinished(st, m0, pool).action);
		// Play at s1 - 1% (within ±2% tolerance) and score highest!
		SessionRecord m1 = makeCalSession("low1", Math.max(5, s1 - 1), 90, 10, 91f, 85f, 0f);
		pool.add(m1);
		assertEquals(AimCalibration.StepAction.APPLY_SENS, AimCalibration.onMatchFinished(st, m1, pool).action);
		assertEquals(Math.max(5, s1 - 1), st.bestStepSensPct);
		SessionRecord m2 = makeCalSession("low2", s2, 90, 10, 82f, 75f, -5f);
		pool.add(m2);
		AimCalibration.StepResult refine = AimCalibration.onMatchFinished(st, m2, pool);
		assertEquals(AimCalibration.StepAction.APPLY_SENS, refine.action);
		assertTrue(refine.newSensPct < 20, "Expected midpoint refinement below 20%, got " + refine.newSensPct);
	}

	@Test
	void approachPreSwingsAndUtilityClicksAreIgnoredInActiveDuel() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();
		gate.onScoreboardLines("Duels", List.of("Opponent: Alex", "Time Left: 4:59"), cfg, 10_000L);
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 10_000L));

		// 1. Approach pre-swings at 18b, 10b, 5.5b, 4.2b MUST be ignored!
		float[] farDists = { 18.0f, 10.0f, 5.5f, 4.2f };
		for (int i = 0; i < farDists.length; i++) {
			SwingRecord m = new SwingRecord();
			m.timestampMs = 10_100L + i * 300L;
			m.verdict = Verdict.MISS;
			m.hasTarget = true;
			m.targetDistanceBlocks = farDists[i];
			assertTrue(gate.filterSwing(m, false, false, false, true, farDists[i], 3.0f, false, cfg, m.timestampMs).isEmpty());
		}
		assertEquals(4, gate.getIgnoredApproachSwings());
		assertFalse(gate.isActivelyFighting(6.0f, 3.0f, cfg, 11_200L));
		assertEquals("Approaching (paused)", gate.stateReason(true, false, 6.0f, 3.0f, cfg, 11_200L));

		// 2. Opening contest miss at 3.5b (hasTarget=true) stages (max 1) and flushes when a hit lands 400ms later.
		SwingRecord openMiss = new SwingRecord();
		openMiss.timestampMs = 12_000L;
		openMiss.verdict = Verdict.MISS;
		openMiss.hasTarget = true;
		openMiss.targetDistanceBlocks = 3.5f;
		assertTrue(gate.filterSwing(openMiss, false, false, false, true, 3.5f, 3.0f, false, cfg, 12_000L).isEmpty());

		SwingRecord openHit = new SwingRecord();
		openHit.timestampMs = 12_400L;
		openHit.verdict = Verdict.HIT;
		openHit.hasTarget = true;
		openHit.targetDistanceBlocks = 2.6f;
		List<SwingRecord> flushed = gate.filterSwing(openHit, false, true, false, true, 2.6f, 3.0f, false, cfg, 12_400L);
		assertEquals(2, flushed.size(), "Expected opening contest miss + hit to flush together");
		assertTrue(gate.isActivelyFighting(2.6f, 3.0f, cfg, 12_500L));
		assertEquals("Fighting", gate.stateReason(true, false, 2.6f, 3.0f, cfg, 12_500L));

		// Bait/fake swing at 3.5b with no follow-up expires after 1.5s once activeFight window ends.
		SwingRecord bait = new SwingRecord();
		bait.timestampMs = 17_000L;
		bait.verdict = Verdict.MISS;
		bait.hasTarget = true;
		bait.targetDistanceBlocks = 3.5f;
		assertTrue(gate.filterSwing(bait, false, false, false, true, 3.5f, 3.0f, false, cfg, 17_000L).isEmpty());
		SwingRecord lateHit = new SwingRecord();
		lateHit.timestampMs = 19_000L;
		lateHit.verdict = Verdict.HIT;
		lateHit.hasTarget = true;
		List<SwingRecord> lateOut = gate.filterSwing(lateHit, false, true, false, true, 2.5f, 3.0f, false, cfg, 19_000L);
		assertEquals(1, lateOut.size(), "Bait swing older than 1.5s must not flush");

		// 3. Close-range strafe miss (2.4b, hasTarget=false) DURING active fight IS recorded;
		//    mid-fight pearl/disengage (14b) immediately ignores air clicks.
		SwingRecord strafeMiss = new SwingRecord();
		strafeMiss.timestampMs = 19_500L;
		strafeMiss.verdict = Verdict.MISS;
		strafeMiss.hasTarget = false;
		assertEquals(1, gate.filterSwing(strafeMiss, false, false, false, true, 2.4f, 3.0f, false, cfg, 19_500L).size());

		SwingRecord pearlAir = new SwingRecord();
		pearlAir.timestampMs = 20_000L;
		pearlAir.verdict = Verdict.MISS;
		pearlAir.hasTarget = false;
		assertFalse(gate.isActivelyFighting(14.0f, 3.0f, cfg, 20_000L));
		assertTrue(gate.filterSwing(pearlAir, false, false, false, true, 14.0f, 3.0f, false, cfg, 20_000L).isEmpty());

		// 4. Utility item misses ignored, hits allowed, sword/air misses allowed.
		assertTrue(MatchGate.isUtilityItem("minecraft:golden_apple"));
		assertTrue(MatchGate.isUtilityItem("minecraft:ender_pearl"));
		assertTrue(MatchGate.isUtilityItem("minecraft:splash_potion"));
		assertTrue(MatchGate.isUtilityItem("minecraft:bow"));
		assertFalse(MatchGate.isUtilityItem("minecraft:air"));
		assertFalse(MatchGate.isUtilityItem("minecraft:netherite_sword"));
		assertFalse(MatchGate.isUtilityItem("minecraft:diamond_axe"));

		SwingRecord gappleMiss = new SwingRecord();
		gappleMiss.timestampMs = 20_200L;
		gappleMiss.verdict = Verdict.MISS;
		gappleMiss.hasTarget = true;
		assertTrue(gate.filterSwing(gappleMiss, false, false, false, true, 2.5f, 3.0f, true, cfg, 20_200L).isEmpty());

		// 5. Countdown suppresses close air clicks until "GO!", and ALWAYS_IN_WORLD / F8 bypass approach filter.
		MatchGate cdGate = new MatchGate();
		cdGate.onScoreboardLines("Duels", List.of("Opponent: Steve", "Time Left: 5:00"), cfg, 30_000L);
		cdGate.onServerMessage("3", cfg, 30_100L);
		assertEquals("Countdown (paused)", cdGate.stateReason(true, false, 2.5f, 3.0f, cfg, 30_200L));
		SwingRecord cdAir = new SwingRecord();
		cdAir.timestampMs = 30_200L;
		cdAir.verdict = Verdict.MISS;
		cdAir.hasTarget = true;
		assertTrue(cdGate.filterSwing(cdAir, false, false, false, true, 2.5f, 3.0f, false, cfg, 30_200L).isEmpty());
		cdGate.onServerMessage("GO!", cfg, 31_000L);
		SwingRecord postGo = new SwingRecord();
		postGo.timestampMs = 31_100L;
		postGo.verdict = Verdict.MISS;
		postGo.hasTarget = true;
		assertEquals(1, cdGate.filterSwing(postGo, false, false, false, true, 2.5f, 3.0f, false, cfg, 31_100L).size());

		// F8 manual ON bypasses approach filter
		cdGate.setManualOverride(Boolean.TRUE);
		assertTrue(cdGate.isActivelyFighting(25.0f, 3.0f, cfg, 32_000L));
		SwingRecord f8Air = new SwingRecord();
		f8Air.timestampMs = 32_000L;
		f8Air.verdict = Verdict.MISS;
		assertEquals(1, cdGate.filterSwing(f8Air, false, false, false, true, 25.0f, 3.0f, true, cfg, 32_000L).size());

		// ALWAYS_IN_WORLD bypasses approach filter
		AimConfig alwaysCfg = new AimConfig();
		alwaysCfg.matchGateMode = MatchGateMode.ALWAYS_IN_WORLD;
		assertTrue(cdGate.isActivelyFighting(25.0f, 3.0f, alwaysCfg, 33_000L));
		cdGate.setManualOverride(null);
		assertEquals(1, cdGate.filterSwing(f8Air, false, false, false, true, 25.0f, 3.0f, true, alwaysCfg, 33_000L).size());
	}

	@Test
	void pureGeometryWrapDeltaAsymmetricBoundsShieldAndStrafe() {
		// 1. wrapDeltaDeg across ±180° North seam and unbounded yaws
		assertEquals(2.0f, AimMath.wrapDeltaDeg(179.0f, -179.0f), 0.01f);
		assertEquals(-2.0f, AimMath.wrapDeltaDeg(-179.0f, 179.0f), 0.01f);
		assertEquals(10.0f, AimMath.wrapDeltaDeg(720.0f, 370.0f), 0.01f);

		// 2. closestVerticalY handles normal players and tiny AABBs (<0.24b height)
		assertEquals(1.62, AimGeometry.closestVerticalY(1.62, 0.0, 1.80), 0.001);
		assertEquals(0.10, AimGeometry.closestVerticalY(1.62, 0.0, 0.20), 0.001);

		// 3. Asymmetric angular bounds: aiming 10° ABOVE head triggers VERTICAL_DRIFT, not OUT_OF_REACH!
		float[] bounds = AimGeometry.asymmetricAngularBounds(
				0.0, 1.62, 0.0,
				-0.30, 0.0, 2.20,
				0.30, 1.80, 2.80
		);
		float upper = bounds[1];
		float lower = bounds[2];
		assertTrue(upper < 6.0f, "Expected tight headroom above eye level, got " + upper);
		assertTrue(lower > 25.0f, "Expected generous lower bound down to feet, got " + lower);
		assertEquals(upper, AimGeometry.signedPitchBound(-10.0f, upper, lower), 0.01f);
		assertEquals(lower, AimGeometry.signedPitchBound(10.0f, upper, lower), 0.01f);

		long t0 = 1_000_000_000L;
		AimMath.TrajectoryAnalysis overHead = AimMath.analyzeTrajectory(
				List.of(new AngleSample(t0 - 20_000_000L, 0.0f, -1.0f)),
				t0, 100.0f, Verdict.MISS, null,
				true, 0.0f, bounds[0], -10.0f, AimGeometry.signedPitchBound(-10.0f, upper, lower)
		);
		assertEquals(MissReason.VERTICAL_DRIFT, overHead.missReason);

		// 4. Shield facing uses horizontal head yaw (works even when looking straight down at +90° pitch!)
		assertTrue(AimGeometry.isFacingAttackerHorizontal(0.0f, 0.0, 0.0, 0.0, 3.0));
		assertFalse(AimGeometry.isFacingAttackerHorizontal(0.0f, 0.0, 0.0, 0.0, -3.0));

		// 5. Lateral strafe right is positive, left is negative (yaw 0 = +Z, right = -X)
		assertTrue(AimGeometry.lateralStrafe(0.0f, -0.2, 0.0) > 0.1);
		assertTrue(AimGeometry.lateralStrafe(0.0f, 0.2, 0.0) < -0.1);
	}

	@Test
	void multiRateTrajectoryPostHitPotFlickAndScoreFloor() {
		long t0 = 1_000_000_000L;

		// 1. Low FPS (40 FPS = 25ms frames): peakVel must NOT collapse to 0.0!
		List<AngleSample> lowFps = List.of(
				new AngleSample(t0 - 100_000_000L, 2.0f, 0.0f),
				new AngleSample(t0 - 75_000_000L, 3.0f, 0.0f),
				new AngleSample(t0 - 50_000_000L, 4.0f, 0.0f),
				new AngleSample(t0 - 25_000_000L, 2.0f, 0.0f)
		);
		AimMath.TrajectoryAnalysis taLow = AimMath.analyzeTrajectory(lowFps, t0, 100f, Verdict.HIT, null);
		assertTrue(taLow.peakVelDegPerSec >= 100.0f, "Expected peakVel > 100 deg/s at 40 FPS, got " + taLow.peakVelDegPerSec);

		// 2. 1000Hz smooth Tracker at 100% sens (dpc=0.15° ticks 1-3ms apart, ~50 deg/s): must keep high preClickLockMs!
		List<AngleSample> tracker1k = new ArrayList<>();
		for (int t = -240; t <= 0; t += 3) {
			tracker1k.add(new AngleSample(t0 + t * 1_000_000L, 0.15f, 0.0f));
		}
		AimMath.TrajectoryAnalysis taTrack = AimMath.analyzeTrajectory(tracker1k, t0, 100f, Verdict.HIT, null);
		assertTrue(taTrack.preClickLockMs >= 150.0f, "Expected 1000Hz tracker lock >= 150ms, got " + taTrack.preClickLockMs);

		// 3. Clean post-hit pot flick / 180° turn MUST NOT be penalized as overshoot!
		List<AngleSample> potFlick = List.of(
				new AngleSample(t0 - 90_000_000L, 5.0f, 0.0f),
				new AngleSample(t0 - 40_000_000L, 5.0f, 0.0f),
				new AngleSample(t0 + 25_000_000L, -18.0f, 25.0f),
				new AngleSample(t0 + 60_000_000L, -12.0f, 20.0f)
		);
		AimMath.TrajectoryAnalysis taPot = AimMath.analyzeTrajectory(potFlick, t0, 100f, Verdict.HIT, null);
		assertEquals(0.0f, taPot.overshootRatio, 0.001f);
		assertNull(taPot.recoveryMs);

		// 4. Early-pullback overshoot on MISS keeps flickSignYaw from preYaw250 instead of flipping on preYaw100!
		List<AngleSample> earlyPull = List.of(
				new AngleSample(t0 - 200_000_000L, 8.0f, 0.0f),
				new AngleSample(t0 - 150_000_000L, 7.0f, 0.0f),
				new AngleSample(t0 - 60_000_000L, -3.0f, 0.0f),
				new AngleSample(t0 + 40_000_000L, -4.0f, 0.0f)
		);
		AimMath.TrajectoryAnalysis taEarly = AimMath.analyzeTrajectory(earlyPull, t0, 100f, Verdict.MISS, null);
		assertTrue(taEarly.overshootRatio > 0.25f, "Expected early pullback overshoot > 0.25, got " + taEarly.overshootRatio);
		assertEquals(MissReason.OVERFLICK, taEarly.missReason);

		// 5. Spam clicking (<150ms) gives 0% rhythm, 25% accuracy cannot score Grade B, and hasTarget=false misses penalize precision!
		List<SwingRecord> spam = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			SwingRecord s = new SwingRecord();
			s.id = "sp" + i;
			s.timestampMs = 1000L + i * 100L;
			s.verdict = (i < 2) ? Verdict.HIT : Verdict.MISS;
			s.hasTarget = false;
			s.cooldownPct = 95f;
			s.smoothness = 94f;
			spam.add(s);
		}
		SessionSummary spSum = AimMath.computeSummary(spam, 0.5, 800, 625f);
		assertEquals(0.0f, spSum.rhythmConsistencyPct, 0.01f);
		assertTrue(spSum.radar[1] < 80.0f, "Expected hasTarget=false whiffs to penalize precision, got " + spSum.radar[1]);
		assertNotEquals("B", spSum.aimGrade);
		assertTrue(spSum.aimScore < 63.0f, "Expected 25% accuracy below Grade B (<63), got " + spSum.aimScore);

		// 6. Single-swing high-sens session must stay Balanced (minimum 6 swings for sensitivityScore)
		SwingRecord one = new SwingRecord();
		one.id = "one";
		one.verdict = Verdict.MISS;
		one.smoothness = 40f;
		one.hasTarget = true;
		one.deltaYawDeg = 8.0f;
		SessionSummary oneSum = AimMath.computeSummary(List.of(one), 0.9, 1600, 625f);
		assertEquals(0.0f, oneSum.sensitivityScore, 0.01f);
		assertEquals("Balanced", oneSum.sensitivityVerdict);
	}

	@Test
	void securitySpoofChatScoreboardExitSanitizeAndAxeShieldBreak() {
		AimConfig cfg = new AimConfig();
		MatchGate gate = new MatchGate();

		// 1. Unicode badge chat spoof must NOT end an active match!
		gate.onScoreboardLines("Duels", List.of("Opponent: Alex", "Kit: Sword", "Time Left: 4:59"), cfg, 1_000L);
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 1_000L));
		assertEquals(MatchGate.Transition.NONE, gate.onServerMessage("★ TrollPlayer: victory!", cfg, 1_500L));
		assertEquals(MatchState.IN_MATCH, gate.effectiveState(true, false, cfg, 1_500L));

		// 2. Real system end phrase on scoreboard-entered match MUST return LEFT_MATCH and clear stale meta!
		assertEquals(MatchGate.Transition.LEFT_MATCH, gate.onServerMessage("§aVictory!", cfg, 2_000L));
		assertEquals(MatchState.LOBBY, gate.effectiveState(true, false, cfg, 2_000L));
		assertNull(gate.getOpponentName());
		assertNull(gate.getKitName());
		assertEquals(ScoreboardSignal.UNKNOWN, gate.getScoreboardSignal());

		// 3. onServerChange clears recentServerLines & activeFightUntilMs
		gate.onServerMessage("Welcome to PvP Server", cfg, 2_500L);
		assertFalse(gate.getRecentServerLines().isEmpty());
		gate.onServerChange();
		assertTrue(gate.getRecentServerLines().isEmpty());
		assertFalse(gate.isActivelyTrading(cfg, 2_600L));

		// 4. SessionRecord.sanitize() defeats path-traversal IDs and null summary/swings!
		SessionRecord bad = new SessionRecord();
		bad.id = "../../evil";
		bad.startedAtIso = null;
		bad.swings = null;
		bad.summary = null;
		bad.sanitize();
		assertTrue(SessionRecord.UUID_PATTERN.matcher(bad.id).matches(), "Expected sanitized UUID, got " + bad.id);
		assertNotNull(bad.swings);
		assertNotNull(bad.summary);
		assertNotNull(bad.startedAtIso);

		// 5. Opening Axe shield-break arms active fight even when target took 0 damage (hurtConfirmed passed as true by controller)
		MatchGate sbGate = new MatchGate();
		SwingRecord axeStun = new SwingRecord();
		axeStun.timestampMs = 10_000L;
		axeStun.verdict = Verdict.HIT;
		axeStun.shieldBreak = true;
		assertEquals(1, sbGate.filterSwing(axeStun, false, true, false, true, 2.4f, 3.0f, false, cfg, 10_000L).size());
		assertTrue(sbGate.isActivelyTrading(cfg, 10_500L));
		assertEquals("Fighting", sbGate.stateReasonFairPlay(true, false, cfg, 10_500L));
		// No through-wall distance needed; after 3.5s hold it transitions cleanly back to Armed!
		assertFalse(sbGate.isActivelyTrading(cfg, 14_000L));
	}
}
