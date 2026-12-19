package freezer.aimmod.core;

import freezer.aimmod.core.AimModels.*;

import java.util.*;

/**
 * Pure-Java Settings Calibration Lab:
 *  - Sensitivity & FOV leaderboards grouped across saved matches
 *  - Guided multi-match sensitivity recommendation (anti-sens-hopping)
 *  - Opt-in PSA-style Auto-Step Calibration Run between matches
 *  - Vanilla PvP setting audits (Sensitivity, View Bobbing, Damage Tilt, Dynamic FOV)
 */
public final class AimCalibration {
	private AimCalibration() {}

	public static final class SettingsSnapshot {
		public final int mcSensPct;
		public final int fov;
		public final float fovEffectPct;
		public final boolean bobView;
		public final float damageTiltPct;

		public SettingsSnapshot(int mcSensPct, int fov, float fovEffectPct, boolean bobView, float damageTiltPct) {
			this.mcSensPct = Math.max(0, Math.min(200, mcSensPct));
			this.fov = Math.max(30, Math.min(110, fov));
			this.fovEffectPct = Math.max(0f, Math.min(100f, fovEffectPct));
			this.bobView = bobView;
			this.damageTiltPct = Math.max(0f, Math.min(100f, damageTiltPct));
		}
	}

	public static final class SensBucket {
		public int sensPct;
		public int matches;
		public int totalSwings;
		public float avgAimScore;
		public float avgHitRatePct;
		public float avgOvershootPct;
		public float avgErrorDeg;
	}

	public static final class FovBucket {
		public int fov;
		public int matches;
		public int totalSwings;
		public float avgAimScore;
		public float avgHitRatePct;
	}

	public static final class SettingAudit {
		public final String key;
		public final String title;
		public final String status; // "FIX" | "TIP" | "OK"
		public final String currentVal;
		public final String targetVal;
		public final String reason;

		public SettingAudit(String key, String title, String status, String currentVal, String targetVal, String reason) {
			this.key = key;
			this.title = title;
			this.status = status;
			this.currentVal = currentVal;
			this.targetVal = targetVal;
			this.reason = reason;
		}
	}

	public static final class CalibrationReport {
		public List<SensBucket> sensLeaderboard = new ArrayList<>();
		public List<FovBucket> fovLeaderboard = new ArrayList<>();
		public Integer guidedSuggestedSensPct;
		public String guidedReason = "";
		public List<SettingAudit> audits = new ArrayList<>();
	}

	public enum StepAction {
		NO_CHANGE,
		APPLY_SENS,
		COMPLETED_LOCK_BEST
	}

	public static final class StepResult {
		public final StepAction action;
		public final Integer newSensPct;
		public final String message;

		public StepResult(StepAction action, Integer newSensPct, String message) {
			this.action = action;
			this.newSensPct = newSensPct;
			this.message = message;
		}
	}

	public static CalibrationReport analyze(SettingsSnapshot snap, SessionRecord current, List<SessionRecord> allSessions) {
		return analyze(snap, 800, current, allSessions);
	}

	public static CalibrationReport analyze(SettingsSnapshot snap, int mouseDpi, SessionRecord current, List<SessionRecord> allSessions) {
		CalibrationReport report = new CalibrationReport();
		SettingsSnapshot s = snap != null ? snap : new SettingsSnapshot(100, 90, 100f, true, 100f);
		float cm360 = AimMath.cmPer360(mouseDpi, s.mcSensPct / 200.0);

		List<SessionRecord> pool = collectValidSessions(current, allSessions, 4);
		report.sensLeaderboard = buildSensLeaderboard(pool);
		report.fovLeaderboard = buildFovLeaderboard(pool);

		// Guided multi-match sensitivity recommendation (anti-sens-hopping + physical cm/360° guardrails)
		int matchedSessions = 0;
		int matchedSwings = 0;
		float weightedSensScore = 0f;
		float weightedHitRate = 0f;
		for (SessionRecord rec : pool) {
			if (rec.mcSensPct == null) continue;
			if (Math.abs(rec.mcSensPct - s.mcSensPct) <= 1) {
				int w = rec.swings.size();
				matchedSessions++;
				matchedSwings += w;
				weightedSensScore += rec.summary.sensitivityScore * w;
				weightedHitRate += rec.summary.hitRatePct * w;
			}
		}

		if (matchedSwings >= 40 || matchedSessions >= 2) {
			float avgSensScore = weightedSensScore / Math.max(1, matchedSwings);
			float avgHitRate = weightedHitRate / Math.max(1, matchedSwings);
			if (avgSensScore < 0f && (cm360 < 10.0f || s.mcSensPct >= 130)) {
				report.guidedSuggestedSensPct = null;
				report.guidedReason = String.format(Locale.ROOT, "%d%% (%.1f cm/360°) is already fast — avoid raising",
						s.mcSensPct, cm360);
			} else if (avgSensScore <= 24.0f && cm360 < 6.0f && avgHitRate < 75.0f) {
				int target = clamp(Math.round(s.mcSensPct * 0.92f), 5, 200);
				if (target == s.mcSensPct) target = clamp(s.mcSensPct - 2, 5, 200);
				if (target == s.mcSensPct) {
					report.guidedSuggestedSensPct = null;
					report.guidedReason = String.format(Locale.ROOT, "%.1f cm/360° (min MC sens %d%%)", cm360, s.mcSensPct);
				} else {
					report.guidedSuggestedSensPct = target;
					report.guidedReason = String.format(Locale.ROOT, "%.1f cm/360° is very fast -> try %d%%",
							cm360, target);
				}
			} else if (Math.abs(avgSensScore) >= 24.0f) {
				int shift = Math.max(4, Math.min(12, Math.round(Math.abs(avgSensScore) / 9.0f)));
				int signed = avgSensScore > 0 ? -shift : shift;
				int target = clamp(Math.round(s.mcSensPct * (1.0f + signed / 100.0f)), 5, 200);
				if (target == s.mcSensPct) {
					int nudged = clamp(s.mcSensPct + (avgSensScore > 0 ? -2 : 2), 5, 200);
					target = nudged;
				}
				if (target == s.mcSensPct) {
					report.guidedSuggestedSensPct = null;
					report.guidedReason = String.format(Locale.ROOT, "Already at %d%% sens limit", s.mcSensPct);
				} else {
					report.guidedSuggestedSensPct = target;
					report.guidedReason = String.format(Locale.ROOT, "%d matches @ %d%% show %s -> try %d%%",
							matchedSessions, s.mcSensPct, avgSensScore > 0 ? "overflicking" : "underflicking", target);
				}
			} else {
				report.guidedReason = String.format(Locale.ROOT, "%d%% looks balanced across %d matches",
						s.mcSensPct, matchedSessions);
			}
		} else {
			int need = Math.max(1, 2 - matchedSessions);
			report.guidedReason = String.format(Locale.ROOT, "Play %d+ more @ %d%% for guided tune",
					need, s.mcSensPct);
		}

		// Current session signals for setting audit severity
		SessionSummary curSum = current != null ? current.summary : null;
		int vDrift = curSum != null ? curSum.missCounts.getOrDefault(MissReason.VERTICAL_DRIFT, 0) : 0;
		int shake = curSum != null ? curSum.missCounts.getOrDefault(MissReason.CLICK_SHAKE, 0) : 0;
		int outReach = curSum != null ? curSum.missCounts.getOrDefault(MissReason.OUT_OF_REACH, 0) : 0;
		float vStab = curSum != null ? curSum.verticalStabilityPct : 100f;
		float smooth = curSum != null ? curSum.avgSmoothness : 100f;

		// 1. Sensitivity
		if (report.guidedSuggestedSensPct != null) {
			report.audits.add(new SettingAudit(
					"SENS",
					"Sensitivity",
					"FIX",
					s.mcSensPct + "%",
					report.guidedSuggestedSensPct + "%",
					report.guidedReason
			));
		} else {
			report.audits.add(new SettingAudit(
					"SENS",
					"Sensitivity",
					"OK",
					s.mcSensPct + "%",
					"Keep",
					report.guidedReason
			));
		}

		// 2. View Bobbing
		if (s.bobView) {
			boolean fix = curSum != null && curSum.totalSwings >= 3 && (vDrift >= 1 || vStab < 82f);
			report.audits.add(new SettingAudit(
					"BOB_VIEW",
					"View Bobbing",
					fix ? "FIX" : "TIP",
					"ON",
					"OFF",
					"View bobbing shifts crosshair pitch while strafing."
			));
		} else {
			report.audits.add(new SettingAudit(
					"BOB_VIEW",
					"View Bobbing",
					"OK",
					"OFF",
					"OFF",
					"Clean pitch stability while moving."
			));
		}

		// 3. Damage Tilt
		if (s.damageTiltPct > 25f) {
			boolean fix = curSum != null && curSum.totalSwings >= 3 && (shake >= 1 || vDrift >= 1);
			report.audits.add(new SettingAudit(
					"DAMAGE_TILT",
					"Damage Tilt",
					fix ? "FIX" : "TIP",
					Math.round(s.damageTiltPct) + "%",
					"0%",
					"Camera hurt-tilt shakes aim when trading hits."
			));
		} else {
			report.audits.add(new SettingAudit(
					"DAMAGE_TILT",
					"Damage Tilt",
					"OK",
					Math.round(s.damageTiltPct) + "%",
					"0%",
					"Low hurt-tilt keeps trades steady."
			));
		}

		// 4. Dynamic FOV (fovEffectScale)
		if (s.fovEffectPct > 35f) {
			boolean fix = curSum != null && curSum.totalSwings >= 3 && (smooth < 80f || outReach >= 2);
			report.audits.add(new SettingAudit(
					"FOV_EFFECT",
					"Dynamic FOV",
					fix ? "FIX" : "TIP",
					Math.round(s.fovEffectPct) + "%",
					"0%",
					"Sprint FOV zoom alters apparent target size."
			));
		} else {
			report.audits.add(new SettingAudit(
					"FOV_EFFECT",
					"Dynamic FOV",
					"OK",
					Math.round(s.fovEffectPct) + "%",
					"0%",
					"Consistent target scale while sprinting."
			));
		}

		return report;
	}

	public static int startRun(CalibrationState state, SettingsSnapshot snap, float currentSensScore) {
		return startRun(state, snap, 800, currentSensScore);
	}

	public static int startRun(CalibrationState state, SettingsSnapshot snap, int mouseDpi, float currentSensScore) {
		int base = clamp(snap != null ? snap.mcSensPct : 100, 5, 200);
		float cm360 = AimMath.cmPer360(mouseDpi, base / 200.0);
		// Cubic-aware PSA bracket: step by proportional physical cm/360° change, not raw linear %.
		int lower1 = stepByPhysicalFactor(base, 0.86f);
		int lower2 = stepByPhysicalFactor(base, 0.74f);
		int lower3 = stepByPhysicalFactor(base, 0.64f);
		int higher1 = stepByPhysicalFactor(base, 1.15f);
		int higher2 = stepByPhysicalFactor(base, 1.32f);
		int[] raw;
		if (cm360 < 10.0f || base >= 130) {
			// Already physically fast: only test equal/lower sensitivities.
			raw = new int[] { base, lower1, lower2, lower3 };
		} else if (currentSensScore >= 20f) {
			raw = new int[] { base, lower1, lower2, higher1 };
		} else if (currentSensScore <= -20f) {
			raw = new int[] { base, higher1, higher2, lower1 };
		} else {
			raw = new int[] { base, lower1, higher1, stepByPhysicalFactor(base, 0.93f) };
		}

		List<Integer> steps = new ArrayList<>();
		for (int v : raw) {
			int c = clamp(v, 5, 200);
			if (!steps.contains(c)) steps.add(c);
		}
		if (steps.isEmpty()) steps.add(base);

		state.runActive = true;
		state.runStartedAtMs = System.currentTimeMillis();
		state.plannedStepsPct = steps;
		state.currentStepIdx = 0;
		state.matchesInCurrentStep = 0;
		state.bestStepSensPct = steps.getFirst();
		state.bestStepScore = -1f;
		state.lastActionNote = String.format(Locale.ROOT, "Step 1/%d @ %d%%", steps.size(), steps.getFirst());
		return steps.getFirst();
	}

	private static int stepByPhysicalFactor(int mcSensPct, float speedFactor) {
		double s = Math.max(0.0, Math.min(1.0, mcSensPct / 200.0));
		double f = s * 0.6 + 0.2;
		double targetF = f * Math.cbrt(Math.max(0.2, speedFactor));
		double targetS = (targetF - 0.2) / 0.6;
		int pct = clamp((int) Math.round(targetS * 200.0), 5, 200);
		if (pct == mcSensPct) {
			pct = clamp(mcSensPct + (speedFactor >= 1.0f ? 2 : -2), 5, 200);
		}
		return pct;
	}

	public static StepResult onMatchFinished(
			CalibrationState state,
			SessionRecord finishedMatch,
			List<SessionRecord> allSessions
	) {
		if (state == null || !state.runActive || state.plannedStepsPct == null || state.plannedStepsPct.isEmpty()) {
			return new StepResult(StepAction.NO_CHANGE, null, "");
		}
		if (finishedMatch == null || finishedMatch.isDemo || finishedMatch.swings == null || finishedMatch.swings.size() < 6) {
			return new StepResult(StepAction.NO_CHANGE, null, "");
		}

		int curSens = state.plannedStepsPct.get(Math.min(state.currentStepIdx, state.plannedStepsPct.size() - 1));
		// Ignore matches where the player didn't actually play on the active step sensitivity.
		if (finishedMatch.mcSensPct != null && Math.abs(finishedMatch.mcSensPct - curSens) > 2) {
			return new StepResult(StepAction.NO_CHANGE, null, "");
		}

		state.matchesInCurrentStep++;

		// Evaluate ONLY matches from the active calibration run (never poisoned by historical sessions or Demos!).
		List<SessionRecord> runPool = new ArrayList<>();
		for (SessionRecord s : collectValidSessions(finishedMatch, allSessions, 6)) {
			if (s.startedAtIso != null && state.runStartedAtMs > 0L) {
				try {
					long ts = java.time.Instant.parse(s.startedAtIso).toEpochMilli();
					if (ts < state.runStartedAtMs - 1000L) continue;
				} catch (Exception ignored) {}
			}
			runPool.add(s);
		}
		if (runPool.isEmpty()) runPool.add(finishedMatch);
		List<SensBucket> board = buildSensLeaderboard(runPool);
		int maxTested = Math.min(state.currentStepIdx, state.plannedStepsPct.size() - 1);
		Set<Integer> testedSet = new HashSet<>();
		for (int i = 0; i <= maxTested; i++) testedSet.add(state.plannedStepsPct.get(i));

		float bestScore = -1f;
		int bestSens = state.bestStepSensPct > 0 ? state.bestStepSensPct : state.plannedStepsPct.getFirst();
		for (SensBucket b : board) {
			if (matchesAnyTested(b.sensPct, testedSet) && b.avgAimScore > bestScore) {
				bestScore = b.avgAimScore;
				bestSens = b.sensPct;
			}
		}
		if (bestScore >= 0f) {
			state.bestStepSensPct = bestSens;
			state.bestStepScore = bestScore;
		}

		if (state.matchesInCurrentStep < state.matchesPerStep) {
			String msg = String.format(Locale.ROOT, "Step %d/%d (%d/%d matches @ %d%%)",
					state.currentStepIdx + 1, state.plannedStepsPct.size(),
					state.matchesInCurrentStep, state.matchesPerStep, curSens);
			state.lastActionNote = msg;
			return new StepResult(StepAction.NO_CHANGE, null, msg);
		}

		state.currentStepIdx++;
		state.matchesInCurrentStep = 0;

		if (state.currentStepIdx < state.plannedStepsPct.size()) {
			// On the final step, adaptively refine to the midpoint of the top 2 tested sensitivities.
			if (state.currentStepIdx == state.plannedStepsPct.size() - 1) {
				List<SensBucket> testedRanked = new ArrayList<>();
				for (SensBucket b : board) {
					if (matchesAnyTested(b.sensPct, testedSet)) testedRanked.add(b);
				}
				if (testedRanked.size() >= 2) {
					int mid = clamp(Math.round((testedRanked.get(0).sensPct + testedRanked.get(1).sensPct) / 2.0f), 5, 200);
					if (!testedSet.contains(mid)) {
						state.plannedStepsPct.set(state.currentStepIdx, mid);
					}
				}
			}
			int nextSens = state.plannedStepsPct.get(state.currentStepIdx);
			String msg = String.format(Locale.ROOT, "Calibration step %d/%d: sens -> %d%%",
					state.currentStepIdx + 1, state.plannedStepsPct.size(), nextSens);
			state.lastActionNote = msg;
			return new StepResult(StepAction.APPLY_SENS, nextSens, msg);
		}

		state.runActive = false;
		int winner = state.bestStepSensPct > 0 ? state.bestStepSensPct : state.plannedStepsPct.getFirst();
		String msg = String.format(Locale.ROOT, "Calibration done! Locked best sens: %d%% (%.1f score)",
				winner, Math.max(0f, state.bestStepScore));
		state.lastActionNote = msg;
		return new StepResult(StepAction.COMPLETED_LOCK_BEST, winner, msg);
	}

	private static List<SessionRecord> collectValidSessions(SessionRecord current, List<SessionRecord> allSessions, int minSwings) {
		List<SessionRecord> pool = new ArrayList<>();
		Set<String> seenIds = new HashSet<>();
		if (allSessions != null) {
			for (SessionRecord s : allSessions) {
				if (s == null || s.isDemo || s.summary == null || s.swings == null || s.swings.size() < minSwings) continue;
				if (s.id != null && !seenIds.add(s.id)) continue;
				pool.add(s);
			}
		}
		if (current != null && !current.isDemo && current.summary != null && current.swings != null && current.swings.size() >= minSwings) {
			if (current.id == null || seenIds.add(current.id)) {
				pool.add(current);
			}
		}
		return pool;
	}

	private static List<SensBucket> buildSensLeaderboard(List<SessionRecord> pool) {
		Map<Integer, List<SessionRecord>> bySens = new LinkedHashMap<>();
		for (SessionRecord s : pool) {
			if (s.mcSensPct == null) continue;
			bySens.computeIfAbsent(s.mcSensPct, k -> new ArrayList<>()).add(s);
		}
		List<SensBucket> out = new ArrayList<>();
		for (Map.Entry<Integer, List<SessionRecord>> e : bySens.entrySet()) {
			SensBucket b = new SensBucket();
			b.sensPct = e.getKey();
			b.matches = e.getValue().size();
			float scoreSum = 0, hitSum = 0, overSum = 0, errSum = 0;
			int wSum = 0;
			for (SessionRecord s : e.getValue()) {
				int w = s.swings.size();
				wSum += w;
				scoreSum += s.summary.aimScore * w;
				hitSum += s.summary.hitRatePct * w;
				overSum += s.summary.avgOvershootPct * w;
				errSum += s.summary.avgErrorDeg * w;
			}
			b.totalSwings = wSum;
			if (wSum > 0) {
				b.avgAimScore = AimMath.round1(scoreSum / wSum);
				b.avgHitRatePct = AimMath.round1(hitSum / wSum);
				b.avgOvershootPct = AimMath.round1(overSum / wSum);
				b.avgErrorDeg = AimMath.round2(errSum / wSum);
			}
			out.add(b);
		}
		out.sort((a, b) -> Float.compare(b.avgAimScore, a.avgAimScore));
		return out;
	}

	private static List<FovBucket> buildFovLeaderboard(List<SessionRecord> pool) {
		Map<Integer, List<SessionRecord>> byFov = new LinkedHashMap<>();
		for (SessionRecord s : pool) {
			if (s.mcFov == null) continue;
			byFov.computeIfAbsent(s.mcFov, k -> new ArrayList<>()).add(s);
		}
		List<FovBucket> out = new ArrayList<>();
		for (Map.Entry<Integer, List<SessionRecord>> e : byFov.entrySet()) {
			FovBucket b = new FovBucket();
			b.fov = e.getKey();
			b.matches = e.getValue().size();
			float scoreSum = 0, hitSum = 0;
			int wSum = 0;
			for (SessionRecord s : e.getValue()) {
				int w = s.swings.size();
				wSum += w;
				scoreSum += s.summary.aimScore * w;
				hitSum += s.summary.hitRatePct * w;
			}
			b.totalSwings = wSum;
			if (wSum > 0) {
				b.avgAimScore = AimMath.round1(scoreSum / wSum);
				b.avgHitRatePct = AimMath.round1(hitSum / wSum);
			}
			out.add(b);
		}
		out.sort((a, b) -> Float.compare(b.avgAimScore, a.avgAimScore));
		return out;
	}

	private static boolean matchesAnyTested(int sensPct, Set<Integer> testedSet) {
		for (int t : testedSet) {
			if (Math.abs(t - sensPct) <= 2) return true;
		}
		return false;
	}

	private static int clamp(int v, int min, int max) {
		return Math.max(min, Math.min(max, v));
	}
}
