package freezer.aimmod.core;

import freezer.aimmod.core.AimModels.*;

import java.util.*;

public final class AimMath {
	private AimMath() {}

	/** Exact Minecraft Java Edition yaw degrees per raw mouse count from internal options.txt sens (0..1). */
	public static float degPerCount(double mcSensInternal) {
		double s = Math.max(0.0, Math.min(1.0, mcSensInternal));
		double f = s * 0.6 + 0.2;
		return (float) (1.2 * f * f * f);
	}

	/** Physical cm needed for a 360-degree turn. */
	public static float cmPer360(int mouseDpi, double mcSensInternal) {
		float dpc = Math.max(1e-4f, degPerCount(mcSensInternal));
		float counts360 = 360.0f / dpc;
		return round1((counts360 / Math.max(100, mouseDpi)) * 2.54f);
	}

	/**
	 * Steps Minecraft sensitivity percentage (5..200%) by a proportional physical speed factor
	 * using exact cube-root inversion of Java Edition's sensitivity curve: dpc = 1.2 * (0.6*s + 0.2)^3.
	 */
	public static int stepMcSensByPhysicalFactor(int mcSensPct, float speedFactor) {
		double s = Math.max(0.0, Math.min(1.0, mcSensPct / 200.0));
		double f = s * 0.6 + 0.2;
		double targetF = f * Math.cbrt(Math.max(0.2, speedFactor));
		double targetS = (targetF - 0.2) / 0.6;
		int pct = Math.max(5, Math.min(200, (int) Math.round(targetS * 200.0)));
		if (pct == mcSensPct) {
			pct = Math.max(5, Math.min(200, mcSensPct + (speedFactor >= 1.0f ? 2 : -2)));
		}
		return pct;
	}

	/** Geometric midpoint between two MC sensitivity percentages in cubic physical speed space. */
	public static int physicalMidpointMcSensPct(int aPct, int bPct) {
		double fa = Math.max(0.0, Math.min(1.0, aPct / 200.0)) * 0.6 + 0.2;
		double fb = Math.max(0.0, Math.min(1.0, bPct / 200.0)) * 0.6 + 0.2;
		double fm = Math.cbrt(Math.sqrt((fa * fa * fa) * (fb * fb * fb)));
		double s = (fm - 0.2) / 0.6;
		return Math.max(5, Math.min(200, (int) Math.round(s * 200.0)));
	}

	/** Shortest signed angular difference from `fromDeg` to `toDeg` in [-180, 180]. */
	public static float wrapDeltaDeg(float fromDeg, float toDeg) {
		float d = (toDeg - fromDeg) % 360.0f;
		if (d > 180.0f) d -= 360.0f;
		if (d < -180.0f) d += 360.0f;
		return d;
	}

	public static float weaponCooldownMs(String itemId) {
		if (itemId == null) return 625.0f;
		String l = itemId.toLowerCase(Locale.ROOT);
		if (l.contains("mace")) return 1667.0f;
		if (l.contains("wooden_axe") || l.contains("stone_axe")) return 1250.0f;
		if (l.contains("iron_axe")) return 1111.0f;
		if (l.contains("axe") && !l.contains("pickaxe")) return 1000.0f;
		if (l.contains("trident")) return 909.0f;
		if (l.contains("sword")) return 625.0f;
		return 250.0f;
	}

	public static String weaponCategory(String itemId) {
		if (itemId == null || itemId.isBlank()) return "Other";
		String l = itemId.toLowerCase(Locale.ROOT);
		if (l.contains("sword")) return "Sword";
		if (l.contains("axe") && !l.contains("pickaxe")) return "Axe";
		if (l.contains("mace")) return "Mace";
		if (l.contains("trident")) return "Trident";
		return "Other";
	}

	public static final class TrajectoryAnalysis {
		public float flickDegPerSec;
		public float peakVelDegPerSec;
		public float preClickLockMs;
		public float overshootRatio;
		public float overshootDeg;
		public float underflickDeg;
		public Float recoveryMs;
		public float smoothness;
		public float clickShake;
		public float verticalRatio;
		public String approachDir;
		public MissReason missReason;
		public List<TrajectoryPoint> trajectory;
	}

	public static TrajectoryAnalysis analyzeTrajectory(
			List<AngleSample> samples,
			long clickNs,
			float cooldownPct,
			Verdict verdict,
			MissReason preReason
	) {
		return analyzeTrajectory(samples, clickNs, cooldownPct, verdict, preReason, false, 0.0f, 6.0f);
	}

	public static TrajectoryAnalysis analyzeTrajectory(
			List<AngleSample> samples,
			long clickNs,
			float cooldownPct,
			Verdict verdict,
			MissReason preReason,
			boolean hasTarget,
			float deltaYawDeg,
			float targetHalfWidthDeg
	) {
		return analyzeTrajectory(samples, clickNs, cooldownPct, verdict, preReason, hasTarget, deltaYawDeg, targetHalfWidthDeg, 0.0f, 12.0f);
	}

	public static TrajectoryAnalysis analyzeTrajectory(
			List<AngleSample> samples,
			long clickNs,
			float cooldownPct,
			Verdict verdict,
			MissReason preReason,
			boolean hasTarget,
			float deltaYawDeg,
			float targetHalfWidthDeg,
			float deltaPitchDeg,
			float targetHalfHeightDeg
	) {
		float preYaw250 = 0;
		float preYaw120 = 0, prePitch120 = 0;
		float preYaw100 = 0, preYaw60 = 0, postYaw120 = 0;
		float pathLen150 = 0, netYaw150 = 0, netPitch150 = 0;
		int dirFlips = 0;
		int prevSign = 0;
		float runSameDir = 0;
		float oppRun = 0;
		float absYawWin = 0, absPitchWin = 0;
		float clickPathDeg = 0;
		float basePathDeg = 0;
		float peakVel = 0;

		float[] dts = new float[samples.size()];
		for (int i = 0; i < samples.size(); i++) {
			AngleSample s = samples.get(i);
			float dt = (s.timeNs - clickNs) / 1_000_000.0f;
			dts[i] = dt;
			float dyaw = s.dYawDeg;
			float dpitch = s.dPitchDeg;
			float step = (float) Math.hypot(dyaw, dpitch);

			if (dt >= -150.0f && dt <= 30.0f) {
				// Fixed-interval trailing velocity window; falls back to single interval for <50 FPS frames.
				float winDist = 0.0f;
				float winDt = 0.0f;
				for (int j = i + 1; j < samples.size(); j++) {
					float ndt = (samples.get(j).timeNs - clickNs) / 1_000_000.0f;
					if (ndt - dt > 20.0f) break;
					winDist += (float) Math.hypot(samples.get(j).dYawDeg, samples.get(j).dPitchDeg);
					winDt = ndt - dt;
				}
				if (winDt >= 8.0f) {
					peakVel = Math.max(peakVel, winDist / (winDt / 1000.0f));
				} else if (i + 1 < samples.size()) {
					float ndt = (samples.get(i + 1).timeNs - clickNs) / 1_000_000.0f;
					float singleDt = ndt - dt;
					if (singleDt > 0.0f && singleDt <= 80.0f) {
						float singleDist = (float) Math.hypot(samples.get(i + 1).dYawDeg, samples.get(i + 1).dPitchDeg);
						peakVel = Math.max(peakVel, singleDist / (singleDt / 1000.0f));
					}
				}
			}

			if (dt >= -250.0f && dt <= 0.0f) {
				preYaw250 += dyaw;
			}
			if (dt >= -120.0f && dt <= 0.0f) {
				preYaw120 += dyaw;
				prePitch120 += dpitch;
			}
			if (dt >= -100.0f && dt <= 0.0f) {
				preYaw100 += dyaw;
			}
			if (dt >= -60.0f && dt <= 0.0f) {
				preYaw60 += dyaw;
			}
			if (dt >= 10.0f && dt <= 120.0f) {
				postYaw120 += dyaw;
			}
			if (dt >= -150.0f && dt <= 0.0f) {
				pathLen150 += step;
				netYaw150 += dyaw;
				netPitch150 += dpitch;
				if (Math.abs(dyaw) > 1e-4f) {
					int sign = dyaw > 0 ? 1 : -1;
					if (prevSign == 0) {
						prevSign = sign;
						runSameDir = Math.abs(dyaw);
						oppRun = 0.0f;
					} else if (sign == prevSign) {
						runSameDir += Math.abs(dyaw);
						oppRun = Math.max(0.0f, oppRun - Math.abs(dyaw));
					} else {
						// Accumulate opposing motion so 500-1000Hz smooth reversals count as flips without jitter noise.
						oppRun += Math.abs(dyaw);
						if (oppRun >= 0.45f) {
							if (runSameDir >= 0.45f) {
								dirFlips++;
							}
							prevSign = sign;
							runSameDir = oppRun;
							oppRun = 0.0f;
						}
					}
				}
			}
			if (dt >= -100.0f && dt <= 30.0f) {
				absYawWin += Math.abs(dyaw);
				absPitchWin += Math.abs(dpitch);
			}
			// Sample-rate-invariant angular path totals in fixed time windows
			if (dt >= -15.0f && dt <= 15.0f) {
				clickPathDeg += step;
			} else if (dt >= -120.0f && dt < -25.0f) {
				basePathDeg += step;
			}
		}

		float flickDist = (float) Math.hypot(preYaw120, prePitch120);
		float flickDegPerSec = flickDist / 0.12f;

		// Pre-click lock duration: sliding 20ms velocity window (<= 95 deg/s) so 1000Hz 1-count quantization
		// doesn't shatter Tracker lock times, while also checking sample 0's step magnitude.
		float preClickLockMs = 0.0f;
		List<Integer> preIdx = new ArrayList<>();
		for (int i = 0; i < samples.size(); i++) {
			float dt = dts[i];
			if (dt >= -250.0f && dt <= 0.0f) preIdx.add(i);
		}
		if (preIdx.isEmpty()) {
			preClickLockMs = flickDist < 1.0f ? 250.0f : 0.0f;
		} else {
			boolean allCalm = true;
			float lockStartDt = dts[preIdx.getLast()];
			for (int k = preIdx.size() - 1; k >= 0; k--) {
				int idxCur = preIdx.get(k);
				AngleSample cur = samples.get(idxCur);
				float dtCur = dts[idxCur];
				float stepDeg = (float) Math.hypot(cur.dYawDeg, cur.dPitchDeg);
				if (stepDeg > 2.2f) {
					allCalm = false;
					break;
				}
				// Aggregate path inside trailing 20ms window ending at dtCur
				float winDist = stepDeg;
				float winStartDt = dtCur;
				for (int m = k - 1; m >= 0; m--) {
					int idxM = preIdx.get(m);
					float dtM = dts[idxM];
					if (dtCur - dtM > 20.0f) break;
					AngleSample sm = samples.get(idxM);
					winDist += (float) Math.hypot(sm.dYawDeg, sm.dPitchDeg);
					winStartDt = dtM;
				}
				float winSpanMs = Math.max(15.0f, dtCur - winStartDt);
				float winVel = winDist / (winSpanMs / 1000.0f);
				if (winVel <= 95.0f) {
					lockStartDt = k > 0 ? dts[preIdx.get(k - 1)] : dtCur;
				} else {
					allCalm = false;
					break;
				}
			}
			if (allCalm && flickDist < 1.0f) {
				preClickLockMs = 250.0f;
			} else {
				preClickLockMs = Math.max(0.0f, Math.min(250.0f, -lockStartDt));
			}
		}

		// Use the full pre-click ballistic flick window (preYaw250 / preYaw120) directly without overriding
		// by short-window preYaw100, so early-pullback high-sens overshoots keep the right sign.
		float flickSignYaw = (Math.abs(preYaw250) >= 2.5f && Math.abs(preYaw250) >= Math.abs(preYaw120) * 1.15f)
				? preYaw250
				: (Math.abs(preYaw120) >= 2.0f ? preYaw120 : (Math.abs(preYaw100) >= 1.2f ? preYaw100 : preYaw60));
		float overshootRatio = 0, reversalDeg = 0, underflickDeg = 0;
		float refFlickYaw = flickSignYaw;
		// Only score overshoot/recovery on misses so clean post-hit pot flicks & 180° turns aren't penalized!
		if (verdict == Verdict.MISS && Math.abs(refFlickYaw) >= 2.2f && (flickDegPerSec >= 35.0f || Math.abs(preYaw250) >= 4.0f)) {
			boolean opposite = (refFlickYaw > 0 && postYaw120 < 0) || (refFlickYaw < 0 && postYaw120 > 0);
			if (opposite) {
				reversalDeg = Math.abs(postYaw120);
				overshootRatio = Math.min(2.0f, reversalDeg / Math.abs(refFlickYaw));
			} else {
				underflickDeg = Math.abs(postYaw120);
			}
		}

		Float recoveryMs = null;
		if (reversalDeg >= 1.2f) {
			float bestVel = 0;
			for (int i = 0; i < samples.size(); i++) {
				float dt = dts[i];
				if (dt >= 10.0f && dt <= 150.0f) {
					float dy = samples.get(i).dYawDeg;
					boolean rev = (refFlickYaw > 0 && dy < 0) || (refFlickYaw < 0 && dy > 0);
					if (rev) {
						float stepDtMs = i > 0 ? Math.max(1.0f, dt - dts[i - 1]) : 8.0f;
						float revVel = Math.abs(dy) / stepDtMs;
						if (revVel > bestVel) {
							bestVel = revVel;
							recoveryMs = round1(dt);
						}
					}
				}
			}
		}

		float straight150 = (float) Math.hypot(netYaw150, netPitch150);
		float efficiency = pathLen150 > 0.3f ? Math.min(1.0f, straight150 / pathLen150) : 0.94f;
		float flipPenalty = Math.min(0.45f, dirFlips * 0.06f);
		float smoothness = Math.max(5.0f, Math.min(100.0f, (efficiency - flipPenalty) * 100.0f));

		// Sample-rate-invariant click shake (125Hz..1000Hz): angular velocity spike in [-15ms..+15ms] vs [-120ms..-25ms]
		float clickVelDegPerSec = clickPathDeg / 0.030f;
		float baseVelDegPerSec = basePathDeg / 0.095f;
		float velSpike = clickVelDegPerSec - Math.max(baseVelDegPerSec * 1.15f, 35.0f);
		float clickShake = velSpike > 0f
				? Math.max(0.0f, Math.min(60.0f, velSpike * 0.16f))
				: 0.0f;

		float verticalRatio = absPitchWin / (absYawWin + absPitchWin + 1e-6f);
		String approachDir = flickSignYaw <= -1.2f ? "left" : (flickSignYaw >= 1.2f ? "right" : "center");

		MissReason finalReason = null;
		if (verdict == Verdict.MISS) {
			if (preReason != null) {
				finalReason = preReason;
			} else if (cooldownPct < 85.0f) {
				finalReason = MissReason.EARLY_COOLDOWN;
			} else {
				// 1. Geometric vertical-dominant miss check FIRST (never mislabel pitch drift as yaw over/underflick)
				float yawNormErr = hasTarget ? Math.abs(deltaYawDeg) / Math.max(0.5f, targetHalfWidthDeg) : 0f;
				float pitchNormErr = hasTarget ? Math.abs(deltaPitchDeg) / Math.max(0.5f, targetHalfHeightDeg) : 0f;
				boolean verticalMiss = hasTarget
						&& Math.abs(deltaPitchDeg) > targetHalfHeightDeg * 0.85f
						&& (yawNormErr <= 1.15f || pitchNormErr >= yawNormErr);

				// 2. Sample-rate-invariant death-grip click shake spike (ignore clean straight late micro-flicks!)
				boolean isClickShake = clickShake >= 16.0f
						&& clickVelDegPerSec >= Math.max(150.0f, baseVelDegPerSec * 1.85f)
						&& (efficiency < 0.94f || dirFlips >= 1 || clickShake >= 24.0f);

				if (verticalMiss) {
					finalReason = MissReason.VERTICAL_DRIFT;
				} else if (isClickShake) {
					finalReason = MissReason.CLICK_SHAKE;
				} else if (hasTarget && Math.abs(flickSignYaw) >= 1.2f
						&& Math.abs(deltaYawDeg) >= Math.max(2.0f, targetHalfWidthDeg * 0.65f)) {
					// Exact geometric check: crosshair passed target = OVERFLICK, stopped short = UNDERFLICK
					boolean sameSign = (flickSignYaw > 0 && deltaYawDeg > 0) || (flickSignYaw < 0 && deltaYawDeg < 0);
					finalReason = sameSign ? MissReason.OVERFLICK : MissReason.UNDERFLICK;
				} else if (overshootRatio >= 0.25f && reversalDeg >= 1.8f) {
					finalReason = MissReason.OVERFLICK;
				} else if (Math.abs(preYaw100) >= 1.5f && underflickDeg >= 3.5f) {
					finalReason = MissReason.UNDERFLICK;
				} else if (verticalRatio >= 0.52f && absPitchWin >= 1.8f) {
					finalReason = MissReason.VERTICAL_DRIFT;
				} else if (clickShake >= 14.0f) {
					finalReason = MissReason.CLICK_SHAKE;
				} else {
					finalReason = MissReason.TARGET_STRAFE;
				}
			}
		}

		TrajectoryAnalysis out = new TrajectoryAnalysis();
		out.flickDegPerSec = round1(flickDegPerSec);
		out.peakVelDegPerSec = round1(peakVel);
		out.preClickLockMs = round1(preClickLockMs);
		out.overshootRatio = round3(overshootRatio);
		out.overshootDeg = round1(reversalDeg);
		out.underflickDeg = round1(underflickDeg);
		out.recoveryMs = recoveryMs;
		out.smoothness = round1(smoothness);
		out.clickShake = round1(clickShake);
		out.verticalRatio = round3(verticalRatio);
		out.approachDir = approachDir;
		out.missReason = finalReason;
		out.trajectory = buildCumulativeTrajectory(samples, dts);
		return out;
	}

	private static List<TrajectoryPoint> buildCumulativeTrajectory(List<AngleSample> samples, float[] dts) {
		List<TrajectoryPoint> out = new ArrayList<>();
		if (samples.isEmpty()) {
			out.add(new TrajectoryPoint(0, 0, 0));
			return out;
		}
		float cy = 0, cp = 0;
		float clickYaw = 0, clickPitch = 0;
		float bestDt = Float.MAX_VALUE;
		List<TrajectoryPoint> raw = new ArrayList<>(samples.size());
		for (int i = 0; i < samples.size(); i++) {
			cy += samples.get(i).dYawDeg;
			cp += samples.get(i).dPitchDeg;
			raw.add(new TrajectoryPoint(dts[i], cy, cp));
			if (Math.abs(dts[i]) < bestDt) {
				bestDt = Math.abs(dts[i]);
				clickYaw = cy;
				clickPitch = cp;
			}
		}
		int target = 44;
		float step = Math.max(1.0f, raw.size() / (float) target);
		for (float f = 0; (int) f < raw.size(); f += step) {
			TrajectoryPoint p = raw.get((int) f);
			out.add(new TrajectoryPoint(round1(p.tMs), round2(p.yawDeg - clickYaw), round2(p.pitchDeg - clickPitch)));
		}
		TrajectoryPoint last = raw.getLast();
		if (out.isEmpty() || Math.abs(out.getLast().tMs - round1(last.tMs)) > 0.5f) {
			out.add(new TrajectoryPoint(round1(last.tMs), round2(last.yawDeg - clickYaw), round2(last.pitchDeg - clickPitch)));
		}
		return out;
	}

	public static SessionSummary computeSummary(
			List<SwingRecord> swings,
			double mcSensInternal,
			int mouseDpi,
			float weaponCooldownMs
	) {
		SessionSummary sum = new SessionSummary();
		sum.cmPer360 = cmPer360(mouseDpi, mcSensInternal);
		int mcSensPct = (int) Math.round(mcSensInternal * 200.0);

		for (MissReason r : MissReason.values()) {
			sum.missCounts.put(r, 0);
		}

		int total = swings.size();
		sum.totalSwings = total;
		if (total == 0) return sum;

		int disciplined = 0, curCombo = 0, longestCombo = 0;
		long prevHitMs = -1;
		float sumSmooth = 0, sumErr = 0, sumFlick = 0, sumLock = 0, sumOver = 0, sumOverDeg = 0, sumShake = 0, sumVert = 0, dpsMultSum = 0;
		int errCount = 0;
		int airSwings = 0, airHits = 0, gndSwings = 0, gndHits = 0;
		int followUpHits = 0, sprintResetHits = 0, strafeSwings = 0, hitSelects = 0, shieldBreaks = 0;
		SpacingBucket[] buckets = {
				new SpacingBucket("<2.0b"),
				new SpacingBucket("2.0-2.5b"),
				new SpacingBucket("2.5-2.85b"),
				new SpacingBucket("2.85-3.0b"),
				new SpacingBucket(">3.0b")
		};
		Map<String, float[]> weaponAcc = new LinkedHashMap<>();
		Map<String, String> weaponSampleId = new LinkedHashMap<>();
		List<Float> recoveryVals = new ArrayList<>();
		List<Float> hitRegVals = new ArrayList<>();
		List<SwingRecord> left = new ArrayList<>(), right = new ArrayList<>(), center = new ArrayList<>();

		for (SwingRecord s : swings) {
			if ("left".equals(s.approachDir)) left.add(s);
			else if ("right".equals(s.approachDir)) right.add(s);
			else center.add(s);

			if (s.verdict == Verdict.HIT || s.verdict == Verdict.CRIT) {
				if (s.verdict == Verdict.HIT) sum.hits++;
				else sum.crits++;
				float cdNorm = Math.max(0.0f, Math.min(1.0f, s.cooldownPct / 100.0f));
				float dmg = 0.2f + 0.8f * cdNorm * cdNorm;
				if (s.verdict == Verdict.CRIT) dmg *= 1.5f;
				dpsMultSum += Math.min(1.5f, dmg);

				if (prevHitMs >= 0 && !s.tookDamageBeforeSwing && (s.timestampMs - prevHitMs) <= 1800L) curCombo++;
				else curCombo = 1;
				prevHitMs = s.timestampMs;
				longestCombo = Math.max(longestCombo, curCombo);
				if (s.shieldBreak) shieldBreaks++;
				if (s.wasHitSelect) hitSelects++;
				if (curCombo >= 2 && !s.wasAirborne) {
					followUpHits++;
					if (s.sprintResetBetweenHits) sprintResetHits++;
				}
			} else {
				sum.misses++;
				curCombo = 0;
				prevHitMs = -1;
				MissReason r = s.missReason != null ? s.missReason : MissReason.TARGET_STRAFE;
				sum.missCounts.put(r, sum.missCounts.getOrDefault(r, 0) + 1);
			}

			if (s.cooldownPct >= 85.0f) disciplined++;
			if (s.wasStrafing) strafeSwings++;
			sumSmooth += s.smoothness;
			sumFlick += s.flickDegPerSec;
			sumLock += s.preClickLockMs;
			sumOver += s.overshootRatio * 100.0f;
			sumOverDeg += s.overshootDeg;
			sumShake += s.clickShake;
			sumVert += s.verticalRatio;
			boolean landedHit = (s.verdict != Verdict.MISS);
			// Exclude knockedAirborne (juggled in opponent combo) so it never falsely triggers "Crit-greeding"!
			if (s.wasAirborne && !s.knockedAirborne) {
				airSwings++;
				if (landedHit) airHits++;
			} else if (!s.wasAirborne) {
				gndSwings++;
				if (landedHit) gndHits++;
			}
			if (s.hasTarget) {
				float errDeg = s.totalErrorDeg();
				sumErr += errDeg;
				errCount++;
				float d = s.targetDistanceBlocks;
				int bi = d < 2.0f ? 0 : (d < 2.5f ? 1 : (d < 2.85f ? 2 : (d <= 3.0f ? 3 : 4)));
				buckets[bi].swings++;
				if (landedHit) buckets[bi].hits++;
			}
			String wCat = weaponCategory(s.weaponItemId);
			float[] acc = weaponAcc.computeIfAbsent(wCat, k -> new float[6]); // swings, hits, crits, cdSum, errSum, errCount
			acc[0] += 1;
			if (s.verdict == Verdict.HIT) acc[1] += 1;
			if (s.verdict == Verdict.CRIT) acc[2] += 1;
			acc[3] += s.cooldownPct;
			if (s.hasTarget) {
				acc[4] += s.totalErrorDeg();
				acc[5] += 1;
			}
			if (s.weaponItemId != null && !s.weaponItemId.isBlank()) {
				weaponSampleId.putIfAbsent(wCat, s.weaponItemId);
			}
			if (s.recoveryMs != null) recoveryVals.add(s.recoveryMs);
			if (s.hitRegMs != null) hitRegVals.add(s.hitRegMs);
		}

		// Fight segmentation (gap > 4s)
		int segStart = 0;
		for (int i = 1; i <= swings.size(); i++) {
			boolean split = i == swings.size() || (swings.get(i).timestampMs - swings.get(i - 1).timestampMs) > 4000L;
			if (split) {
				List<SwingRecord> seg = swings.subList(segStart, i);
				EngagementStats es = new EngagementStats();
				es.index = sum.engagements.size() + 1;
				es.startMs = seg.getFirst().timestampMs;
				es.endMs = seg.getLast().timestampMs;
				es.swings = seg.size();
				es.firstHitLanded = seg.getFirst().verdict != Verdict.MISS;
				int sc = 0;
				long pHit = -1;
				for (SwingRecord x : seg) {
					if (x.verdict == Verdict.HIT) es.hits++;
					if (x.verdict == Verdict.CRIT) es.crits++;
					if (x.verdict != Verdict.MISS) {
						if (pHit >= 0 && !x.tookDamageBeforeSwing && (x.timestampMs - pHit) <= 1800L) sc++;
						else sc = 1;
						pHit = x.timestampMs;
						es.maxCombo = Math.max(es.maxCombo, sc);
					} else {
						sc = 0;
						pHit = -1;
					}
				}
				es.hitRatePct = round1(((es.hits + es.crits) / (float) es.swings) * 100.0f);
				sum.engagements.add(es);
				segStart = i;
			}
		}

		int landed = sum.hits + sum.crits;
		sum.hitRatePct = round1((landed / (float) total) * 100.0f);
		sum.critRatePct = landed > 0 ? round1((sum.crits / (float) landed) * 100.0f) : 0;
		sum.cooldownDisciplinePct = round1((disciplined / (float) total) * 100.0f);
		sum.avgSmoothness = round1(sumSmooth / total);
		sum.avgErrorDeg = errCount > 0 ? round2(sumErr / errCount) : 0;
		sum.avgFlickDegPerSec = round1(sumFlick / total);
		sum.avgPreClickLockMs = round1(sumLock / total);
		if (sum.avgPreClickLockMs >= 85.0f && sum.avgFlickDegPerSec < 85.0f) {
			sum.aimStyle = "Tracker";
		} else if (sum.avgPreClickLockMs < 45.0f || sum.avgFlickDegPerSec >= 105.0f) {
			sum.aimStyle = "Flicker";
		} else {
			sum.aimStyle = "Hybrid";
		}
		sum.airborneSwings = airSwings;
		sum.airborneHitRatePct = airSwings > 0 ? round1((airHits / (float) airSwings) * 100.0f) : 0f;
		sum.groundedSwings = gndSwings;
		sum.groundedHitRatePct = gndSwings > 0 ? round1((gndHits / (float) gndSwings) * 100.0f) : 0f;
		sum.sprintResetRatePct = followUpHits > 0 ? round1((sprintResetHits / (float) followUpHits) * 100.0f) : 0f;
		sum.strafeActivePct = total > 0 ? round1((strafeSwings / (float) total) * 100.0f) : 0f;
		sum.hitSelectCount = hitSelects;
		sum.shieldBreaks = shieldBreaks;

		SpacingBucket bestBucket = null;
		for (SpacingBucket b : buckets) {
			b.hitRatePct = b.swings > 0 ? round1((b.hits / (float) b.swings) * 100.0f) : 0f;
			sum.spacingBuckets.add(b);
			if (b.swings >= 2 && (bestBucket == null || b.hitRatePct > bestBucket.hitRatePct
					|| (b.hitRatePct == bestBucket.hitRatePct && b.swings > bestBucket.swings))) {
				bestBucket = b;
			}
		}
		sum.sweetSpotRange = bestBucket != null
				? String.format(Locale.ROOT, "%s (%.0f%%)", bestBucket.label, bestBucket.hitRatePct)
				: "n/a";

		for (Map.Entry<String, float[]> e : weaponAcc.entrySet()) {
			float[] a = e.getValue();
			WeaponStats ws = new WeaponStats();
			ws.category = e.getKey();
			ws.sampleItemId = weaponSampleId.getOrDefault(e.getKey(), "minecraft:iron_sword");
			ws.swings = Math.round(a[0]);
			ws.hits = Math.round(a[1]);
			ws.crits = Math.round(a[2]);
			ws.hitRatePct = ws.swings > 0 ? round1(((ws.hits + ws.crits) / (float) ws.swings) * 100.0f) : 0f;
			ws.avgCooldownPct = ws.swings > 0 ? round1(a[3] / ws.swings) : 0f;
			ws.avgErrorDeg = a[5] > 0 ? round2(a[4] / a[5]) : 0f;
			sum.weaponStats.add(ws);
		}
		sum.weaponStats.sort((a, b) -> Integer.compare(b.swings, a.swings));
		sum.avgOvershootPct = round1(sumOver / total);
		sum.avgOvershootDeg = round1(sumOverDeg / total);
		sum.verticalStabilityPct = round1(Math.max(0.0f, Math.min(1.0f, 1.0f - (sumVert / total))) * 100.0f);
		sum.dpsEfficiencyPct = round1(Math.min(100.0f, (dpsMultSum / total) * 100.0f));
		sum.longestCombo = longestCombo;

		if (!recoveryVals.isEmpty()) {
			float sRec = 0;
			for (float v : recoveryVals) sRec += v;
			sum.avgRecoveryMs = round1(sRec / recoveryVals.size());
		}

		if (!hitRegVals.isEmpty()) {
			float sHr = 0;
			for (float v : hitRegVals) sHr += v;
			sum.avgHitRegMs = round1(sHr / hitRegVals.size());
		}

		if (!sum.engagements.isEmpty()) {
			long wins = sum.engagements.stream().filter(e -> e.firstHitLanded).count();
			sum.firstHitRatePct = round1((wins / (float) sum.engagements.size()) * 100.0f);
		}

		// Rhythm consistency (per-swing exact cooldown + ignores intentional hit-select delays!)
		List<Float> rScores = new ArrayList<>();
		for (int i = 1; i < swings.size(); i++) {
			SwingRecord cur = swings.get(i);
			if (cur.wasHitSelect) continue;
			float expectedCd = cur.weaponCooldownMs > 50.0f ? cur.weaponCooldownMs : weaponCooldownMs;
			float dt = cur.timestampMs - swings.get(i - 1).timestampMs;
			if (dt >= 150.0f && dt <= expectedCd * 2.2f) {
				float err = Math.min(1.0f, Math.abs(dt - expectedCd) / Math.max(100.0f, expectedCd));
				rScores.add((1.0f - err) * 100.0f);
			}
		}
		if (!rScores.isEmpty()) {
			float rs = 0;
			for (float v : rScores) rs += v;
			sum.rhythmConsistencyPct = round1(rs / rScores.size());
		} else if (total >= 2) {
			sum.rhythmConsistencyPct = 0.0f;
		}

		// Warmup / fatigue drift
		if (total >= 8) {
			int mid = total / 2;
			float h1 = countLanded(swings.subList(0, mid)) / (float) mid;
			float h2 = countLanded(swings.subList(mid, total)) / (float) (total - mid);
			sum.fatigueDeltaPct = round1((h2 - h1) * 100.0f);
		}

		// Direction splits
		sum.leftSplit = buildSplit(left);
		sum.rightSplit = buildSplit(right);
		sum.centerSplit = buildSplit(center);
		if (left.size() >= 3 && right.size() >= 3) {
			float diff = sum.leftSplit.hitRatePct - sum.rightSplit.hitRatePct;
			if (diff >= 12.0f) sum.dominantBias = String.format(Locale.ROOT, "Right flicks trail left by %.0f%%", diff);
			else if (diff <= -12.0f) sum.dominantBias = String.format(Locale.ROOT, "Left flicks trail right by %.0f%%", -diff);
			else sum.dominantBias = "Balanced left/right flicks";
		} else {
			sum.dominantBias = "Need more left/right swings";
		}

		// Normalized sensitivity advisor gated on minimum sample size (>=6 swings) + cubic physical steps
		int over = sum.missCounts.getOrDefault(MissReason.OVERFLICK, 0);
		int under = sum.missCounts.getOrDefault(MissReason.UNDERFLICK, 0);
		int shakeMiss = sum.missCounts.getOrDefault(MissReason.CLICK_SHAKE, 0);
		float avgShake = sumShake / total;
		float rawSens = 0.0f;
		if (total >= 6) {
			float overPush = over > under
					? Math.max(0.0f, sum.avgOvershootPct - 24.0f) * 0.9f
					: 0.0f;
			float shakePush = shakeMiss >= 2 ? Math.max(0.0f, avgShake - 18.0f) * 0.65f : 0.0f;
			float jitterPush = (sum.cmPer360 < 11.0f && sum.avgSmoothness < 76.0f)
					? (76.0f - sum.avgSmoothness) * 1.1f
					: 0.0f;
			float ultraFastPush = (sum.cmPer360 < 6.5f && sum.avgErrorDeg > 4.0f && sum.hitRatePct < 75.0f)
					? 26.0f
					: 0.0f;
			float ultraSlowPush = (sum.cmPer360 > 32.0f && under > over && sum.hitRatePct < 55.0f)
					? -18.0f
					: 0.0f;
			float normDiv = Math.max(12.0f, total);
			float missDiff = ((over - under) / normDiv) * 320.0f;
			rawSens = missDiff + overPush + shakePush + jitterPush + ultraFastPush + ultraSlowPush;
		}

		// Hard guardrail: NEVER recommend raising sens when already fast, shaky (at medium/fast sens), or lacking real underflicks.
		boolean tooShakyToRaise = sum.cmPer360 < 18.0f && sum.avgSmoothness < 72.0f;
		if (rawSens < 0.0f && (sum.cmPer360 < 10.0f || mcSensPct >= 130 || tooShakyToRaise || under < 2)) {
			rawSens = 0.0f;
		}
		sum.sensitivityScore = round1(Math.max(-100.0f, Math.min(100.0f, rawSens)));
		if (sum.sensitivityScore >= 28.0f) {
			float drop = Math.max(4, Math.min(15, Math.round(sum.sensitivityScore / 10.0f)));
			int target = stepMcSensByPhysicalFactor(mcSensPct, 1.0f - drop / 100.0f);
			if (target >= mcSensPct) {
				sum.suggestedMcSensPct = null;
				sum.sensitivityVerdict = "Too high";
				sum.sensitivityRecommendation = "Already at minimum " + mcSensPct + "% sens — lower mouse DPI to cut overflicking.";
			} else {
				sum.suggestedMcSensPct = target;
				sum.sensitivityVerdict = "Too high";
				sum.sensitivityRecommendation = "Try " + target + "% sens (now " + mcSensPct + "%) to cut overflicking.";
			}
		} else if (sum.sensitivityScore <= -28.0f) {
			float boost = Math.max(4, Math.min(15, Math.round(-sum.sensitivityScore / 10.0f)));
			int target = stepMcSensByPhysicalFactor(mcSensPct, 1.0f + boost / 100.0f);
			if (target <= mcSensPct) {
				sum.suggestedMcSensPct = null;
				sum.sensitivityVerdict = "Too low";
				sum.sensitivityRecommendation = "Already at maximum " + mcSensPct + "% sens — raise mouse DPI to finish flicks faster.";
			} else {
				sum.suggestedMcSensPct = target;
				sum.sensitivityVerdict = "Too low";
				sum.sensitivityRecommendation = "Try " + target + "% sens (now " + mcSensPct + "%) to finish flicks faster.";
			}
		} else {
			sum.sensitivityVerdict = "Balanced";
			sum.sensitivityRecommendation = "Keep " + mcSensPct + "% sens and focus on timing and strafes.";
		}

		// 6-Axis Radar & Grade (penalizes hasTarget=false misses and applies smooth accuracy floor below 50%)
		float precision = (errCount == 0 && sum.misses > 0)
				? Math.max(10.0f, Math.min(100.0f, 100.0f - (sum.misses / (float) total) * 65.0f - avgShake * 0.75f))
				: Math.max(10.0f, Math.min(100.0f, 100.0f - sum.avgErrorDeg * 3.5f - sum.avgOvershootPct * 1.1f - avgShake * 0.75f));
		int timedMiss = sum.missCounts.getOrDefault(MissReason.EARLY_COOLDOWN, 0)
				+ sum.missCounts.getOrDefault(MissReason.IFRAME_WASTE, 0);
		float timing = Math.max(10.0f, Math.min(100.0f, (1.0f - timedMiss / (float) total) * 100.0f));
		float techMastery = Math.max(10.0f, Math.min(100.0f, Math.max(sum.critRatePct * 1.85f, sum.sprintResetRatePct)));
		sum.radar = new float[] {
				round1(sum.hitRatePct),
				round1(precision),
				round1(sum.avgSmoothness),
				round1(timing),
				round1(techMastery),
				round1(sum.cooldownDisciplinePct)
		};

		float rawScore = 0.30f * sum.radar[0]
				+ 0.18f * sum.radar[1]
				+ 0.16f * sum.radar[2]
				+ 0.16f * sum.radar[3]
				+ 0.12f * sum.radar[5]
				+ 0.08f * sum.radar[4];
		// Smooth accuracy floor below 50% so 25% accuracy cannot score Grade B and 0% stays Grade D.
		if (sum.hitRatePct < 50.0f) {
			rawScore *= (0.32f + 0.68f * (sum.hitRatePct / 50.0f));
		}
		sum.aimScore = round1(Math.max(0.0f, Math.min(100.0f, rawScore)));

		sum.aimGrade = sum.aimScore >= 92 ? "S+"
				: sum.aimScore >= 85 ? "S"
				: sum.aimScore >= 75 ? "A"
				: sum.aimScore >= 63 ? "B"
				: sum.aimScore >= 50 ? "C" : "D";

		// Top coaching tips + 5-min drill
		List<Map.Entry<MissReason, Integer>> sorted = new ArrayList<>(sum.missCounts.entrySet());
		sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
		for (Map.Entry<MissReason, Integer> e : sorted) {
			if (e.getValue() <= 0 || sum.coachingTips.size() >= 3) break;
			sum.coachingTips.add(tipFor(e.getKey()));
		}
		if (sum.coachingTips.isEmpty() && total >= 5) {
			sum.coachingTips.add("Clean session! Cooldown timing and crosshair control look sharp.");
		}
		MissReason topReason = sorted.isEmpty() || sorted.getFirst().getValue() == 0 ? null : sorted.getFirst().getKey();
		sum.recommendedDrill = drillFor(topReason);
		return sum;
	}

	private static String tipFor(MissReason r) {
		return switch (r) {
			case OVERFLICK -> "Overflicking leads your misses: slow the final 20% of horizontal snaps.";
			case UNDERFLICK -> "Underflicking leads your misses: commit further into wide strafe snaps.";
			case OUT_OF_REACH -> "Swings landed on target outside 3.0b reach: close spacing before clicking.";
			case EARLY_COOLDOWN -> "Early-cooldown swings: wait until the crosshair bar fills above 90%.";
			case IFRAME_WASTE -> "i-Frame waste: pace swings after a hit instead of clicking during hurt time.";
			case SHIELD_BLOCKED -> "Shield blocks: switch to an axe or bait drops before committing a sword hit.";
			case VERTICAL_DRIFT -> "Vertical drift: lock crosshair at opponent eye level while A/D strafing.";
			case CLICK_SHAKE -> "Click shake: lighten grip tension and tap LMB softly on target.";
			case TARGET_STRAFE -> "Clean misses from opponent strafing: mirror their A/D movement tighter.";
		};
	}

	private static String drillFor(MissReason r) {
		if (r == null) return "5-min drill: Run warm-up strafe duels aiming for 85%+ first-hit rate.";
		return switch (r) {
			case OVERFLICK -> "5-min drill: Wide 45-deg flicks stopping dead on a target before clicking.";
			case UNDERFLICK -> "5-min drill: Continuous 180-deg strafe tracking committing past center.";
			case OUT_OF_REACH -> "5-min drill: Hold 2.4-2.8b spacing using sprint-resets before swinging.";
			case EARLY_COOLDOWN -> "5-min drill: Hit 20 full-charge swings in a row with zero early clicks.";
			case IFRAME_WASTE -> "5-min drill: Pace swings to a 625ms rhythm; never spam during red flash.";
			case SHIELD_BLOCKED -> "5-min drill: Practice sword-to-axe hotbar swap stuns against bots.";
			case VERTICAL_DRIFT -> "5-min drill: Strafe along a flat stripe keeping pitch locked to 0-2 deg.";
			case CLICK_SHAKE -> "5-min drill: Relax mouse grip and make light single taps while tracking.";
			case TARGET_STRAFE -> "5-min drill: Mirror-strafe duels matching direction changes instantly.";
		};
	}

	private static int countLanded(List<SwingRecord> list) {
		int c = 0;
		for (SwingRecord s : list) if (s.verdict != Verdict.MISS) c++;
		return c;
	}

	private static DirectionSplit buildSplit(List<SwingRecord> list) {
		DirectionSplit ds = new DirectionSplit();
		if (list.isEmpty()) return ds;
		ds.swings = list.size();
		int landed = countLanded(list);
		float over = 0, flick = 0;
		for (SwingRecord s : list) {
			over += s.overshootRatio * 100.0f;
			flick += s.flickDegPerSec;
		}
		ds.hitRatePct = round1((landed / (float) list.size()) * 100.0f);
		ds.avgOvershootPct = round1(over / list.size());
		ds.avgFlickDegPerSec = round1(flick / list.size());
		return ds;
	}

	public static float round1(float v) {
		return Math.round(v * 10.0f) / 10.0f;
	}

	public static float round2(float v) {
		return Math.round(v * 100.0f) / 100.0f;
	}

	public static float round3(float v) {
		return Math.round(v * 1000.0f) / 1000.0f;
	}
}
