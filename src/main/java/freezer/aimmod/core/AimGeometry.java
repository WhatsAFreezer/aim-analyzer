package freezer.aimmod.core;

/**
 * Pure-Java 3D PvP aiming geometry helpers (zero Minecraft imports, fully unit-testable).
 * Uses Minecraft's right-handed yaw basis: yaw 0 = +Z, +90 = -X, pitch -90 = up, +90 = down.
 */
public final class AimGeometry {
	private AimGeometry() {}

	public static float[] anglesTo(double fx, double fy, double fz, double tx, double ty, double tz) {
		double dx = tx - fx;
		double dy = ty - fy;
		double dz = tz - fz;
		double horiz = Math.hypot(dx, dz);
		float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
		float pitch = (float) (-Math.toDegrees(Math.atan2(dy, horiz)));
		return new float[] { yaw, pitch };
	}

	public static float distanceToBox(
			double px, double py, double pz,
			double minX, double minY, double minZ,
			double maxX, double maxY, double maxZ
	) {
		double cx = Math.max(minX, Math.min(px, maxX));
		double cy = Math.max(minY, Math.min(py, maxY));
		double cz = Math.max(minZ, Math.min(pz, maxZ));
		double dx = px - cx;
		double dy = py - cy;
		double dz = pz - cz;
		return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/**
	 * Closest vertical point on target AABB to attacker eye height (optimal flat PvP aim = 0° pitch).
	 * Safely returns midpoint for very small hitboxes (height < 0.24b) so clamping never exits the AABB.
	 */
	public static double closestVerticalY(double eyeY, double minY, double maxY) {
		if (maxY - minY < 0.24) {
			return (minY + maxY) * 0.5;
		}
		return Math.max(minY + 0.12, Math.min(maxY - 0.12, eyeY));
	}

	/**
	 * Asymmetric angular bounds from eye position to target AABB:
	 * returns { halfWidthDeg, upperDeg, lowerDeg }.
	 * Uses horizontal center distance so eye-level aim gets realistic tight headroom above the head
	 * instead of a symmetric half-height that misclassifies over-the-head whiffs as OUT_OF_REACH.
	 */
	public static float[] asymmetricAngularBounds(
			double eyeX, double eyeY, double eyeZ,
			double minX, double minY, double minZ,
			double maxX, double maxY, double maxZ
	) {
		double cx = (minX + maxX) * 0.5;
		double cz = (minZ + maxZ) * 0.5;
		double closestY = closestVerticalY(eyeY, minY, maxY);
		double horizDist = Math.max(0.4, Math.hypot(cx - eyeX, cz - eyeZ));
		double halfBoxX = (maxX - minX) * 0.5;
		double halfWidthDeg = Math.toDegrees(Math.atan2(halfBoxX, horizDist));
		double upperDeg = Math.toDegrees(Math.atan2(Math.max(0.0, maxY - closestY), horizDist));
		double lowerDeg = Math.toDegrees(Math.atan2(Math.max(0.0, closestY - minY), horizDist));
		return new float[] {
				clampF((float) halfWidthDeg, 3.0f, 32.0f),
				clampF((float) upperDeg, 2.0f, 45.0f),
				clampF((float) lowerDeg, 2.0f, 60.0f)
		};
	}

	/**
	 * In Minecraft pitch coordinates (-90° = up, +90° = down),
	 * deltaPitchDeg = playerPitch - reqPitch < 0 means aiming ABOVE the target (headroom = upperDeg).
	 */
	public static float signedPitchBound(float deltaPitchDeg, float upperDeg, float lowerDeg) {
		return deltaPitchDeg < 0.0f ? upperDeg : lowerDeg;
	}

	/**
	 * Vanilla horizontal 180-degree XZ shield arc using target head yaw (unaffected by ±90° pitch).
	 */
	public static boolean isFacingAttackerHorizontal(
			float targetHeadYawDeg,
			double targetX, double targetZ,
			double attackerX, double attackerZ
	) {
		double rad = Math.toRadians(targetHeadYawDeg);
		double lookX = -Math.sin(rad);
		double lookZ = Math.cos(rad);
		double toX = attackerX - targetX;
		double toZ = attackerZ - targetZ;
		return (lookX * toX + lookZ * toZ) > 0.0;
	}

	/**
	 * Lateral velocity projected onto player's right vector: negative = left, positive = right.
	 * At yaw 0 (+Z forward), right is -X = (-cos(0), -sin(0)) = (-1, 0).
	 */
	public static double lateralStrafe(float playerYawDeg, double velX, double velZ) {
		double rad = Math.toRadians(playerYawDeg);
		double rightX = -Math.cos(rad);
		double rightZ = -Math.sin(rad);
		return velX * rightX + velZ * rightZ;
	}

	private static float clampF(float v, float min, float max) {
		return Math.max(min, Math.min(max, v));
	}
}
