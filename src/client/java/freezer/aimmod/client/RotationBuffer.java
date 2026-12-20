package freezer.aimmod.client;

import freezer.aimmod.core.AimModels.AngleSample;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Thread-safe ring buffer recording final read-only LocalPlayer rotation deltas (in degrees).
 * Compatible with off-thread polling mods like Ixeris, Zoomify, Freelook, and BehindYouV3.
 */
public final class RotationBuffer {
	private static final int MAX_SAMPLES = 8192;
	private static final Deque<AngleSample> SAMPLES = new ArrayDeque<>(MAX_SAMPLES);

	private RotationBuffer() {}

	public static synchronized void record(long timeNs, float dYawDeg, float dPitchDeg) {
		if (dYawDeg == 0.0f && dPitchDeg == 0.0f) return;
		if (SAMPLES.size() >= MAX_SAMPLES) {
			SAMPLES.removeFirst();
		}
		SAMPLES.addLast(new AngleSample(timeNs, dYawDeg, dPitchDeg));
	}

	public static synchronized List<AngleSample> slice(long startNs, long endNs) {
		List<AngleSample> out = new ArrayList<>();
		for (AngleSample s : SAMPLES) {
			if (s.timeNs >= startNs && s.timeNs <= endNs) {
				out.add(s);
			}
		}
		return out;
	}

	public static synchronized void clear() {
		SAMPLES.clear();
	}
}
