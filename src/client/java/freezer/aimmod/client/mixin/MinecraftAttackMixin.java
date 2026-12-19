package freezer.aimmod.client.mixin;

import freezer.aimmod.client.AimSessionController;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Read-only attack observation at HEAD of Minecraft.startAttack().
 * Non-cancellable: never alters reach, hitboxes, cooldowns, or packets.
 */
@Mixin(Minecraft.class)
public class MinecraftAttackMixin {
	@Inject(method = "startAttack", at = @At("HEAD"))
	private void aimAnalyzer$observeAttack(CallbackInfoReturnable<Boolean> cir) {
		AimSessionController.get().onLocalPlayerAttack((Minecraft) (Object) this);
	}
}
