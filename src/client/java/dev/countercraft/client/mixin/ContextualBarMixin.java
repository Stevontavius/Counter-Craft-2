package dev.countercraft.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minecraft's bar over the hotbar: no experience bar where the vitals show experience
 * ({@link dev.countercraft.client.hud.VitalsHud}), no player locator bar while the compass shows the players
 * ({@link dev.countercraft.client.hud.CompassHud}). A ridden horse's jump bar stays.
 */
@Mixin(Hud.class)
abstract class ContextualBarMixin {
	@Inject(method = "nextContextualInfoState", at = @At("RETURN"), cancellable = true)
	@SuppressWarnings({"unchecked", "rawtypes"})
	private void countercraft$bar(final CallbackInfoReturnable<Object> cir) {
		Object info = cir.getReturnValue();
		String name = ((Enum<?>) info).name();
		if (name.equals("EXPERIENCE") && dev.countercraft.client.hud.VitalsHud.showsExperience(Minecraft.getInstance())
				|| name.equals("LOCATOR") && dev.countercraft.client.options.CcOptions.compass()) {
			cir.setReturnValue(Enum.valueOf((Class) ((Enum<?>) info).getDeclaringClass(), "EMPTY"));
		}
	}
}
