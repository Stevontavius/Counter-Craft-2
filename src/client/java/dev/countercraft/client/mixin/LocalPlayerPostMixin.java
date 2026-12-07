package dev.countercraft.client.mixin;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** CS2's death cam colour grading as a post effect while the death cam plays; Minecraft Retakes' freeze time grey. */
@Mixin(LocalPlayer.class)
abstract class LocalPlayerPostMixin {
	@Inject(method = "getActivePostEffects", at = @At("RETURN"), cancellable = true)
	private void countercraft$deathcam(final CallbackInfoReturnable<List<Identifier>> cir) {
		Identifier gray = dev.countercraft.client.retakes.RetakesClient.grayEffect();
		if (dev.countercraft.client.death.DeathCam.active() || gray != null) {
			List<Identifier> out = new ArrayList<>(cir.getReturnValue());
			dev.countercraft.client.death.DeathCam.addEffects(out);
			if (gray != null) {
				out.add(gray);
			}
			cir.setReturnValue(out);
		}
	}
}
