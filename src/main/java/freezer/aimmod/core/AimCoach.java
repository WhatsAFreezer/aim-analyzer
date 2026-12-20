package freezer.aimmod.core;

import freezer.aimmod.core.AimModels.*;

import java.util.*;

/**
 * Pure-Java PvP Aim Coach engine: root-cause habit diagnosis, multi-session trend tracking,
 * live active drill goal tracker, post-match debrief formatting, and Discord summary export.
 */
public final class AimCoach {
	private AimCoach() {}

	public enum HabitType {
		PANIC_CLICKING,
		NO_SPRINT_RESETS,
		STRAIGHT_LINING,
		FIRST_HIT_SPACING,
		CRIT_GREEDING,
		OVERFLICKING,
		UNDERFLICKING,
		VERTICAL_DRIFT,
		CLICK_SHAKE,
		SHIELD_BLOCKED,
		DIRECTIONAL_BIAS,
		POSITIVE,
		OTHER
	}

	public static final class HabitDiagnosis {
		public final HabitType type;
		public final String title;
		public final String severity; // "HIGH" | "MED" | "GOOD"
		public final String evidence;
		public final String action;
		public final MissReason focusReason;

		public HabitDiagnosis(String title, String severity, String evidence, String action, MissReason focusReason) {
			this(HabitType.OTHER, title, severity, evidence, action, focusReason);
		}

		public HabitDiagnosis(HabitType type, String title, String severity, String evidence, String action, MissReason focusReason) {
			this.type = type != null ? type : HabitType.OTHER;
			this.title = title;
			this.severity = severity;
			this.evidence = evidence;
			this.action = action;
			this.focusReason = focusReason;
		}
	}

	public enum NextActionType {
		PLAY_DEMO,
		APPLY_SENS,
		FIX_BOB_VIEW,
		FIX_DAMAGE_TILT,
		FIX_FOV_EFFECT,
		ACTIVATE_DRILL,
		INSPECT_MISSES,
		OPEN_CALIBRATE
	}

	public static final class NextAction {
		public final NextActionType type;
		public final String badge;
		public final String headline;
		public final String why;
		public final String buttonLabel;
		public final Integer targetSensPct;
		public final CoachDrill targetDrill;
		public final MissReason targetMissReason;

		public NextAction(
				NextActionType type, String badge, String headline, String why, String buttonLabel,
				Integer targetSensPct, CoachDrill targetDrill, MissReason targetMissReason
		) {
			this.type = type;
			this.badge = badge;
			this.headline = headline;
			this.why = why;
			this.buttonLabel = buttonLabel;
			this.targetSensPct = targetSensPct;
			this.targetDrill = targetDrill;
			this.targetMissReason = targetMissReason;
		}
	}

	public static NextAction computeNextAction(
			SessionRecord current,
			List<SessionRecord> allSessions,
			AimCalibration.SettingsSnapshot snap,
			AimCalibration.CalibrationReport calReport,
			CoachDrill activeDrill
	) {
		if (current == null || current.summary == null || current.summary.totalSwings < 3) {
			return new NextAction(
					NextActionType.PLAY_DEMO,
					"READY",
					"Just play a PvP match — Auto-Detect is on",
					"Swings, opponent, kit & fixes track automatically.",
					"Try Demo",
					null, null, null
			);
		}

		// Priority 2: FIX-severity setting audit
		if (calReport != null && calReport.audits != null) {
			for (AimCalibration.SettingAudit aud : calReport.audits) {
				if ("FIX".equals(aud.status)) {
					return actionForAudit(aud, calReport.guidedSuggestedSensPct, "CHANGE SETTING");
				}
			}
		}

		// Priority 3: Top HIGH/MED habit (run diagnose() ONCE!)
		List<HabitDiagnosis> habits = diagnose(current);
		if (!habits.isEmpty()) {
			HabitDiagnosis top = habits.getFirst();
			if ("HIGH".equals(top.severity) || "MED".equals(top.severity)) {
				CoachDrill recDrill = recommendDrillFromHabits(current, habits);
				boolean habitMatchesDrill = switch (top.type) {
					case PANIC_CLICKING, NO_SPRINT_RESETS, STRAIGHT_LINING,
							FIRST_HIT_SPACING, CRIT_GREEDING, OVERFLICKING, VERTICAL_DRIFT -> true;
					default -> false;
				};
				if (habitMatchesDrill && recDrill != null && recDrill != CoachDrill.NONE && recDrill != activeDrill) {
					return new NextAction(
							NextActionType.ACTIVATE_DRILL,
							"PRACTICE THIS",
							top.title,
							top.action,
							"Start Drill",
							null, recDrill, top.focusReason
					);
				}
				if (top.focusReason != null) {
					return new NextAction(
							NextActionType.INSPECT_MISSES,
							"REVIEW MISSES",
							top.title,
							top.evidence,
							"See Misses",
							null, null, top.focusReason
					);
				}
			}
		}

		// Priority 4: TIP-severity setting audit
		if (calReport != null && calReport.audits != null) {
			for (AimCalibration.SettingAudit aud : calReport.audits) {
				if ("TIP".equals(aud.status)) {
					return actionForAudit(aud, calReport.guidedSuggestedSensPct, "QUICK WIN");
				}
			}
		}

		// Priority 5: All clean!
		SessionSummary sum = current.summary;
		String why = String.format(Locale.ROOT, "Grade %s (%.1f) · %.0f%% Hit · %s",
				sum.aimGrade == null ? "-" : sum.aimGrade, sum.aimScore, sum.hitRatePct, sum.aimStyle);
		return new NextAction(
				NextActionType.OPEN_CALIBRATE,
				"LOOKING SHARP",
				"Form is solid — fine-tune sens in Auto-Tune",
				why,
				"Auto-Tune",
				null, null, null
		);
	}

	private static NextAction actionForAudit(AimCalibration.SettingAudit aud, Integer suggestedSens, String badge) {
		return switch (aud.key) {
			case "SENS" -> {
				int target = suggestedSens != null ? suggestedSens : 100;
				String verb = target < parsePct(aud.currentVal) ? "Lower sens: " : "Raise sens: ";
				yield new NextAction(
						NextActionType.APPLY_SENS, badge,
						verb + aud.currentVal + " → " + target + "%",
						aud.reason, "Fix Now", target, null, null
				);
			}
			case "BOB_VIEW" -> new NextAction(
					NextActionType.FIX_BOB_VIEW, badge,
					"Turn off View Bobbing (ON → OFF)",
					aud.reason, "Fix Now", null, null, null
			);
			case "DAMAGE_TILT" -> new NextAction(
					NextActionType.FIX_DAMAGE_TILT, badge,
					"Turn off Damage Tilt (" + aud.currentVal + " → 0%)",
					aud.reason, "Fix Now", null, null, null
			);
			case "FOV_EFFECT" -> new NextAction(
					NextActionType.FIX_FOV_EFFECT, badge,
					"Turn off Dynamic FOV (" + aud.currentVal + " → 0%)",
					aud.reason, "Fix Now", null, null, null
			);
			default -> new NextAction(
					NextActionType.OPEN_CALIBRATE, badge,
					"Review setting: " + aud.title,
					aud.reason, "Open Lab", null, null, null
			);
		};
	}

	private static int parsePct(String txt) {
		try {
			return Integer.parseInt(txt.replace("%", "").trim());
		} catch (Exception e) {
			return 100;
		}
	}

	public static String inferKitFromItems(Collection<String> itemIds) {
		if (itemIds == null || itemIds.isEmpty()) return null;
		boolean hasCrystal = false, hasObsidian = false, hasMace = false;
		boolean hasShield = false, hasAxe = false, hasSword = false, hasNethSword = false;
		boolean hasGapple = false, hasLava = false, hasCobweb = false, hasBow = false;
		int splashCount = 0;

		for (String raw : itemIds) {
			if (raw == null || raw.isBlank()) continue;
			String id = raw.toLowerCase(Locale.ROOT);
			if (id.contains("end_crystal")) hasCrystal = true;
			if (id.contains("obsidian")) hasObsidian = true;
			if (id.contains("mace")) hasMace = true;
			if (id.contains("shield")) hasShield = true;
			if (id.contains("_axe")) hasAxe = true;
			if (id.contains("_sword")) hasSword = true;
			if (id.contains("netherite_sword")) hasNethSword = true;
			if (id.contains("splash_potion") || id.contains("lingering_potion")) splashCount++;
			if (id.contains("golden_apple")) hasGapple = true;
			if (id.contains("lava_bucket")) hasLava = true;
			if (id.contains("cobweb")) hasCobweb = true;
			if (id.contains("bow")) hasBow = true;
		}

		if (hasCrystal && hasObsidian) return "Crystal";
		if (hasMace) return "Mace";
		if (splashCount >= 2) return hasNethSword ? "NethPot" : "Pot";
		if (hasGapple && (hasLava || hasCobweb || hasBow)) return "UHC";
		if (hasShield && hasAxe) return "Axe & Shield";
		if (hasSword) return "Sword";
		if (hasAxe) return "Axe";
		return null;
	}

	public static CoachDrill recommendDrillForSession(SessionRecord rec) {
		if (rec == null || rec.summary == null) return CoachDrill.FULL_COOLDOWN_STREAK;
		return recommendDrillFromHabits(rec, diagnose(rec));
	}

	private static CoachDrill recommendDrillFromHabits(SessionRecord rec, List<HabitDiagnosis> habits) {
		if (rec == null || rec.summary == null) return CoachDrill.FULL_COOLDOWN_STREAK;
		if (habits != null && !habits.isEmpty()) {
			switch (habits.getFirst().type) {
				case PANIC_CLICKING -> { return CoachDrill.FULL_COOLDOWN_STREAK; }
				case NO_SPRINT_RESETS -> { return CoachDrill.SPRINT_RESET_MASTER; }
				case STRAIGHT_LINING -> { return CoachDrill.STRAFE_FLOW; }
				case FIRST_HIT_SPACING -> {
					return rec.summary.firstHitRatePct < 50.0f
							? CoachDrill.FIRST_HIT_HUNTER
							: CoachDrill.SPACING_MASTER;
				}
				case CRIT_GREEDING -> { return CoachDrill.CRIT_CONTROL; }
				case OVERFLICKING -> { return CoachDrill.CLEAN_FINISH; }
				case VERTICAL_DRIFT -> { return CoachDrill.PITCH_LOCK; }
				default -> {}
			}
		}
		if (rec.summary.cooldownDisciplinePct < 85.0f) return CoachDrill.FULL_COOLDOWN_STREAK;
		if (rec.summary.sprintResetRatePct < 45.0f && rec.summary.hits >= 4) {
			boolean anyResetData = rec.swings != null && rec.swings.stream().anyMatch(sw -> sw.wasSprinting || sw.sprintResetBetweenHits || sw.wasStrafing);
			if (anyResetData) return CoachDrill.SPRINT_RESET_MASTER;
		}
		if (rec.summary.strafeActivePct < 45.0f && rec.summary.totalSwings >= 6) return CoachDrill.STRAFE_FLOW;
		return CoachDrill.SPACING_MASTER;
	}

	public static String buildAutoSessionName(String opponentName, String kitName, String fallbackTime) {
		String time = (fallbackTime == null || fallbackTime.isBlank()) ? "Now" : fallbackTime;
		boolean hasOpp = opponentName != null && !opponentName.isBlank();
		boolean hasKit = kitName != null && !kitName.isBlank();
		if (hasOpp && hasKit) return "vs " + opponentName + " · " + kitName;
		if (hasOpp) return "vs " + opponentName;
		if (hasKit) return kitName + " · " + time;
		return "Match " + time;
	}

	public static final class TrendReport {
		public int comparedSessions;
		public String baselineLabel = "No prior matches";
		public float deltaAimScore;
		public float deltaHitRatePct;
		public float deltaSmoothness;
		public float deltaAvgErrorDeg;
		public float deltaOvershootPct;
		public float personalBestScore;
		public boolean isNewPersonalBest;
	}

	public static final class DrillProgress {
		public CoachDrill drill;
		public int current;
		public int target;
		public boolean completed;
		public int completionsToday;

		public DrillProgress(CoachDrill initial) {
			reset(initial);
		}

		public void reset(CoachDrill newDrill) {
			this.drill = newDrill != null ? newDrill : CoachDrill.NONE;
			this.current = 0;
			this.target = this.drill.target();
			this.completed = false;
		}

		/**
		 * Updates live drill progress on a newly committed swing.
		 * Returns true ONLY on the exact swing that transitions from incomplete to complete.
		 */
		public boolean recordSwing(SwingRecord swing, long prevSwingMs) {
			if (swing == null || drill == CoachDrill.NONE || completed || target <= 0) {
				return false;
			}
			boolean landed = swing.verdict != Verdict.MISS;
			switch (drill) {
				case FULL_COOLDOWN_STREAK -> {
					if (landed && swing.cooldownPct >= 90.0f) {
						current++;
					} else {
						current = 0;
					}
				}
				case PITCH_LOCK -> {
					if (swing.hasTarget) {
						if (Math.abs(swing.deltaPitchDeg) <= 3.0f) {
							current++;
						} else {
							current = 0;
						}
					}
				}
				case FIRST_HIT_HUNTER -> {
					boolean isOpening = prevSwingMs <= 0 || (swing.timestampMs - prevSwingMs) > 4000L;
					if (isOpening && landed) {
						current++;
					}
				}
				case CLEAN_FINISH -> {
					if (landed && swing.overshootRatio < 0.12f) {
						current++;
					}
				}
				case CRIT_CONTROL -> {
					if (swing.verdict == Verdict.CRIT && swing.wasAirborne && !swing.knockedAirborne) {
						current++;
					}
				}
				case SPACING_MASTER -> {
					if (landed && swing.hasTarget
							&& swing.targetDistanceBlocks >= 2.4f
							&& swing.targetDistanceBlocks <= 3.00f) {
						current++;
					}
				}
				case SPRINT_RESET_MASTER -> {
					if (landed && swing.sprintResetBetweenHits) {
						current++;
					}
				}
				case STRAFE_FLOW -> {
					if (landed && swing.wasStrafing) {
						current++;
					}
				}
				case NONE -> {
					return false;
				}
			}

			if (current >= target) {
				current = target;
				completed = true;
				completionsToday++;
				return true;
			}
			return false;
		}
	}

	public static List<HabitDiagnosis> diagnose(SessionRecord rec) {
		List<HabitDiagnosis> out = new ArrayList<>();
		if (rec == null || rec.summary == null || rec.summary.totalSwings < 3) {
			out.add(new HabitDiagnosis(
					"Need more swings",
					"GOOD",
					"Record at least 3 swings in a fight for diagnosis.",
					"Play a quick duel or click Demo to preview Coach.",
					null
			));
			return out;
		}

		SessionSummary sum = rec.summary;
		int totalMiss = Math.max(1, sum.misses);

		// 1. Panic-clicking in trades (early cooldown + i-frame waste)
		int earlyCd = sum.missCounts.getOrDefault(MissReason.EARLY_COOLDOWN, 0);
		int iframe = sum.missCounts.getOrDefault(MissReason.IFRAME_WASTE, 0);
		int timedMiss = earlyCd + iframe;
		if (sum.misses >= 2 && (timedMiss >= 3 || (timedMiss / (float) totalMiss) >= 0.25f)) {
			String sev = timedMiss >= 4 ? "HIGH" : "MED";
			MissReason focus = iframe > earlyCd ? MissReason.IFRAME_WASTE : MissReason.EARLY_COOLDOWN;
			out.add(new HabitDiagnosis(
					HabitType.PANIC_CLICKING,
					"Panic-clicking in trades",
					sev,
					earlyCd + " early-CD + " + iframe + " i-frame misses (" + Math.round(sum.cooldownDisciplinePct) + "% disc.)",
					"Pace swings to full charge; never spam red-flashing targets.",
					focus
			));
		}

		// 2. First-hit spacing / reach control
		int outReach = sum.missCounts.getOrDefault(MissReason.OUT_OF_REACH, 0);
		boolean poorFirstHit = sum.engagements.size() >= 2 && sum.firstHitRatePct < 55.0f;
		if (poorFirstHit || outReach >= 2) {
			String sev = (poorFirstHit && outReach >= 1) || outReach >= 3 ? "HIGH" : "MED";
			String sweet = !"n/a".equals(sum.sweetSpotRange) ? " Sweet spot: " + sum.sweetSpotRange + "." : "";
			out.add(new HabitDiagnosis(
					HabitType.FIRST_HIT_SPACING,
					"First-hit spacing",
					sev,
					String.format(Locale.ROOT, "1st-hit %.0f%% · %dx out of reach.%s", sum.firstHitRatePct, outReach, sweet),
					"Contest at 2.8-2.98b max reach or hit-select their sprint.",
					MissReason.OUT_OF_REACH
			));
		}

		// 2b. Modern PvP: Sprint Resetting (W-Tap / S-Tap)
		if (sum.hits >= 4 && sum.groundedSwings >= 4 && sum.sprintResetRatePct < 45.0f) {
			boolean anyResetData = rec.swings.stream().anyMatch(sw -> sw.wasSprinting || sw.sprintResetBetweenHits || sw.wasStrafing);
			if (anyResetData) {
				out.add(new HabitDiagnosis(
						HabitType.NO_SPRINT_RESETS,
						"No sprint resets",
						sum.sprintResetRatePct < 20.0f ? "HIGH" : "MED",
						String.format(Locale.ROOT, "Only %.0f%% follow-up hits reset sprint", sum.sprintResetRatePct),
						"W-tap or S-tap after each hit to keep full sprint KB.",
						null
				));
			}
		}

		// 2c. Modern PvP: Straight-lining instead of A/D strafing
		if (sum.totalSwings >= 8 && sum.strafeActivePct < 45.0f) {
			boolean anyStrafeData = rec.swings.stream().anyMatch(sw -> sw.wasSprinting || sw.sprintResetBetweenHits || sw.wasStrafing);
			if (anyStrafeData) {
				out.add(new HabitDiagnosis(
						HabitType.STRAIGHT_LINING,
						"Straight-lining",
						"MED",
						String.format(Locale.ROOT, "Strafing on only %.0f%% of swings", sum.strafeActivePct),
						"Mix A/D circle-strafes instead of holding straight W.",
						null
				));
			}
		}

		// 3. Crit-greeding (airborne swings hurting hit rate)
		if (sum.airborneSwings >= 3 && sum.groundedSwings >= 3
				&& (sum.groundedHitRatePct - sum.airborneHitRatePct) >= 15.0f) {
			float gap = sum.groundedHitRatePct - sum.airborneHitRatePct;
			out.add(new HabitDiagnosis(
					HabitType.CRIT_GREEDING,
					"Crit-greeding",
					gap >= 25.0f ? "HIGH" : "MED",
					String.format(Locale.ROOT, "Airborne %.0f%% vs Grounded %.0f%% (-%.0f%%)", sum.airborneHitRatePct, sum.groundedHitRatePct, gap),
					"Save jump-crits for stunned/comboed targets; stay grounded to trade.",
					null
			));
		}

		// 4. Sensitivity mismatch (overflick / underflick)
		if (Math.abs(sum.sensitivityScore) >= 28.0f) {
			boolean high = sum.sensitivityScore > 0;
			String title = high ? "Overflicking (sens high)" : "Underflicking (sens low)";
			String sev = Math.abs(sum.sensitivityScore) >= 48.0f ? "HIGH" : "MED";
			String targetSens = sum.suggestedMcSensPct != null ? (sum.suggestedMcSensPct + "% MC sens") : "lower/raise sens";
			out.add(new HabitDiagnosis(
					high ? HabitType.OVERFLICKING : HabitType.UNDERFLICKING,
					title,
					sev,
					String.format(Locale.ROOT, "Overshoot %.0f%% · %.1f cm/360°", sum.avgOvershootPct, sum.cmPer360),
					"Test " + targetSens + " to stabilize flick stops.",
					high ? MissReason.OVERFLICK : MissReason.UNDERFLICK
			));
		}

		// 5. Directional strafe asymmetry
		if (sum.leftSplit.swings >= 3 && sum.rightSplit.swings >= 3) {
			float diff = sum.leftSplit.hitRatePct - sum.rightSplit.hitRatePct;
			if (Math.abs(diff) >= 12.0f) {
				String weak = diff > 0 ? "Right" : "Left";
				out.add(new HabitDiagnosis(
						HabitType.DIRECTIONAL_BIAS,
						weak + "-flick weakness",
						"MED",
						String.format(Locale.ROOT, "L %.0f%% vs R %.0f%% (%+.0f%%)", sum.leftSplit.hitRatePct, sum.rightSplit.hitRatePct, -diff),
						"Warm up with " + weak.toLowerCase(Locale.ROOT) + "-side strafe snaps.",
						null
				));
			}
		}

		// 6. Vertical drift / Click shake / Shield blocks
		int vDrift = sum.missCounts.getOrDefault(MissReason.VERTICAL_DRIFT, 0);
		if (out.size() < 4 && vDrift >= 2) {
			out.add(new HabitDiagnosis(
					HabitType.VERTICAL_DRIFT,
					"Vertical crosshair drift",
					vDrift >= 3 ? "HIGH" : "MED",
					String.format(Locale.ROOT, "%dx vertical drift · %.0f%% stability", vDrift, sum.verticalStabilityPct),
					"Keep crosshair locked at eye level during A/D strafes.",
					MissReason.VERTICAL_DRIFT
			));
		}
		int shake = sum.missCounts.getOrDefault(MissReason.CLICK_SHAKE, 0);
		if (out.size() < 4 && shake >= 2) {
			out.add(new HabitDiagnosis(
					HabitType.CLICK_SHAKE,
					"Click shake",
					"MED",
					shake + "x click-shake misses recorded",
					"Lighten grip tension and tap LMB gently on target.",
					MissReason.CLICK_SHAKE
			));
		}
		int shields = sum.missCounts.getOrDefault(MissReason.SHIELD_BLOCKED, 0);
		if (out.size() < 4 && shields >= 2) {
			out.add(new HabitDiagnosis(
					HabitType.SHIELD_BLOCKED,
					"Shield-blocked swings",
					"MED",
					shields + "x swings absorbed by shields",
					"Swap to an axe before committing when opponent raises shield.",
					MissReason.SHIELD_BLOCKED
			));
		}

		// 7. Positive reinforcement card
		if (out.size() < 4 && (sum.aimScore >= 80.0f || sum.hitRatePct >= 75.0f || out.isEmpty())) {
			out.add(new HabitDiagnosis(
					HabitType.POSITIVE,
					"Strong " + sum.aimStyle.toLowerCase(Locale.ROOT) + " form",
					"GOOD",
					String.format(Locale.ROOT, "Score %.1f (%s) · %.0f%% Hit · %.0f%% Smooth", sum.aimScore, sum.aimGrade, sum.hitRatePct, sum.avgSmoothness),
					"Push consistency with a live Coach drill.",
					null
			));
		}

		// Sort HIGH -> MED -> GOOD and cap at 4.
		out.sort(Comparator.comparingInt(h -> severityRank(h.severity)));
		return out.size() > 4 ? new ArrayList<>(out.subList(0, 4)) : out;
	}

	private static int severityRank(String sev) {
		if ("HIGH".equals(sev)) return 0;
		if ("MED".equals(sev)) return 1;
		return 2;
	}

	public static TrendReport computeTrend(SessionRecord current, List<SessionRecord> allSessions) {
		TrendReport tr = new TrendReport();
		if (current == null || current.summary == null) return tr;

		// Fix H5: exclude Demo sessions when viewing real matches, and ONLY compare against OLDER matches!
		List<SessionRecord> priors = new ArrayList<>();
		if (allSessions != null) {
			int curIdx = -1;
			for (int i = 0; i < allSessions.size(); i++) {
				SessionRecord s = allSessions.get(i);
				if (s == current || (current.id != null && current.id.equals(s.id))) {
					curIdx = i;
					break;
				}
			}
			for (int i = 0; i < allSessions.size(); i++) {
				SessionRecord s = allSessions.get(i);
				if (s == null || s == current || s.summary == null || s.swings == null || s.swings.size() < 3) continue;
				if (current.id != null && current.id.equals(s.id)) continue;
				if (!current.isDemo && s.isDemo) continue;
				// allSessions is newest-first: only compare against sessions AFTER curIdx (older!)
				if (curIdx >= 0 && i <= curIdx) continue;
				if (curIdx < 0 && current.startedAtIso != null && s.startedAtIso != null
						&& s.startedAtIso.compareTo(current.startedAtIso) >= 0) continue;
				priors.add(s);
			}
		}
		if (priors.isEmpty()) {
			tr.personalBestScore = current.summary.aimScore;
			return tr;
		}

		float pb = 0f;
		for (SessionRecord s : priors) {
			pb = Math.max(pb, s.summary.aimScore);
		}
		tr.personalBestScore = Math.max(pb, current.summary.aimScore);
		tr.isNewPersonalBest = current.summary.totalSwings >= 5 && current.summary.aimScore > pb;

		// Prefer same-kit baseline if at least 2 prior matches share this kit.
		List<SessionRecord> baselinePool = priors;
		String labelPrefix = "last ";
		if (current.kitName != null && !current.kitName.isBlank()) {
			List<SessionRecord> sameKit = new ArrayList<>();
			for (SessionRecord s : priors) {
				if (current.kitName.equalsIgnoreCase(s.kitName)) sameKit.add(s);
			}
			if (sameKit.size() >= 2) {
				baselinePool = sameKit;
				labelPrefix = current.kitName + " · last ";
			}
		}

		int n = Math.min(10, baselinePool.size());
		float sumScore = 0, sumHit = 0, sumSmooth = 0, sumErr = 0, sumOver = 0;
		for (int i = 0; i < n; i++) {
			SessionSummary ps = baselinePool.get(i).summary;
			sumScore += ps.aimScore;
			sumHit += ps.hitRatePct;
			sumSmooth += ps.avgSmoothness;
			sumErr += ps.avgErrorDeg;
			sumOver += ps.avgOvershootPct;
		}

		tr.comparedSessions = n;
		tr.baselineLabel = labelPrefix + n + (n == 1 ? " match" : " matches");
		tr.deltaAimScore = AimMath.round1(current.summary.aimScore - (sumScore / n));
		tr.deltaHitRatePct = AimMath.round1(current.summary.hitRatePct - (sumHit / n));
		tr.deltaSmoothness = AimMath.round1(current.summary.avgSmoothness - (sumSmooth / n));
		tr.deltaAvgErrorDeg = AimMath.round2(current.summary.avgErrorDeg - (sumErr / n));
		tr.deltaOvershootPct = AimMath.round1(current.summary.avgOvershootPct - (sumOver / n));
		return tr;
	}

	public static String formatPostMatchDebrief(SessionRecord rec, TrendReport trend) {
		if (rec == null || rec.summary == null) return "Match complete.";
		SessionSummary sum = rec.summary;
		String scoreDelta = (trend != null && trend.comparedSessions > 0)
				? String.format(Locale.ROOT, ", %+.1f", trend.deltaAimScore)
				: "";

		MissReason topMiss = null;
		int topCount = 0;
		for (Map.Entry<MissReason, Integer> e : sum.missCounts.entrySet()) {
			if (e.getValue() > topCount) {
				topCount = e.getValue();
				topMiss = e.getKey();
			}
		}
		String fix = topMiss != null ? ("Top fix: " + topCount + "x " + topMiss.label()) : "Clean match!";
		return String.format(Locale.ROOT, "Grade %s (%.1f%s) · %.0f%% Hit · %s",
				sum.aimGrade == null ? "-" : sum.aimGrade,
				sum.aimScore,
				scoreDelta,
				sum.hitRatePct,
				fix);
	}

	public static String formatDiscordSummary(SessionRecord rec, TrendReport trend) {
		if (rec == null || rec.summary == null) return "No session data.";
		SessionSummary sum = rec.summary;
		StringBuilder sb = new StringBuilder();
		sb.append("**Aim Analyzer — ").append(rec.name != null ? rec.name : "Match").append("**");
		if (rec.kitName != null && !rec.kitName.isBlank()) sb.append(" · ").append(rec.kitName);
		if (rec.matchResult != null && !rec.matchResult.isBlank()) sb.append(" · ").append(rec.matchResult.toUpperCase(Locale.ROOT));
		sb.append('\n');

		sb.append(String.format(Locale.ROOT, "Grade **%s** (%.1f/100)", sum.aimGrade == null ? "-" : sum.aimGrade, sum.aimScore));
		if (trend != null && trend.comparedSessions > 0) {
			sb.append(String.format(Locale.ROOT, " (%+.1f vs %s)", trend.deltaAimScore, trend.baselineLabel));
		}
		if (trend != null && trend.isNewPersonalBest) sb.append(" · NEW PB!");
		sb.append('\n');

		sb.append(String.format(Locale.ROOT, "Hit: **%.1f%%** · Crit: **%.1f%%** · CD Disc: **%.0f%%** · Smooth: **%.0f** · Avg Err: **%.2f°**",
				sum.hitRatePct, sum.critRatePct, sum.cooldownDisciplinePct, sum.avgSmoothness, sum.avgErrorDeg));
		if (sum.avgHitRegMs != null) {
			sb.append(String.format(Locale.ROOT, " · HitReg: **%.0fms**", sum.avgHitRegMs));
		}
		sb.append('\n');

		sb.append(String.format(Locale.ROOT, "Style: **%s** (%.0fms lock) · Sweet spot: **%s** · Air/Gnd: %.0f%%/%.0f%%",
				sum.aimStyle, sum.avgPreClickLockMs, sum.sweetSpotRange, sum.airborneHitRatePct, sum.groundedHitRatePct));
		sb.append('\n');

		if (!sum.weaponStats.isEmpty()) {
			sb.append("Weapons: ");
			for (int i = 0; i < Math.min(3, sum.weaponStats.size()); i++) {
				WeaponStats ws = sum.weaponStats.get(i);
				if (i > 0) sb.append(" | ");
				sb.append(String.format(Locale.ROOT, "%s %.0f%% (%d)", ws.category, ws.hitRatePct, ws.swings));
			}
			sb.append('\n');
		}

		List<HabitDiagnosis> habits = diagnose(rec);
		if (!habits.isEmpty()) {
			HabitDiagnosis top = habits.getFirst();
			sb.append("Top Coach Fix: **").append(top.title).append("** — ").append(top.action);
		}
		return sb.toString();
	}
}
