package freezer.aimmod.client.mixin;

import freezer.aimmod.client.RotationBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Read-only observation of final LocalPlayer rotation deltas.
 * Never hooks GLFW callbacks and never alters camera rotation.
 */
@Mixin(Entity.class)
public class EntityTurnMixin {
	@Inject(method = "turn", at = @At("TAIL"))
	private void aimAnalyzer$observeTurn(double dYaw, double dPitch, CallbackInfo ci) {
		Minecraft mc = Minecraft.getInstance();
		if (mc != null && (Object) this == mc.player) {
			// Minecraft's Entity.turn multiplies incoming turn delta by 0.15 to get exact degrees.
			RotationBuffer.record(System.nanoTime(), (float) (dYaw * 0.15), (float) (dPitch * 0.15));
		}
	}
}
