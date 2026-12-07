package dev.countercraft.client.mixin.iris;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * CC2's Aspect Ratio (Video) with a shader pack: Iris draws the hand and viewmodel itself, its projection set up from
 * the window's own size, so the viewmodel stayed unstretched while the world stretched. Here it gets the same factor as
 * the world (CameraMixin) and the vanilla hand (GameRendererMixin). Applied only with Iris installed (IrisMixinPlugin).
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pathways.HandRenderer", remap = false)
abstract class IrisHandMixin {
	@ModifyArg(method = "setupGlState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Projection;setupPerspective(FFFFF)V"),
			index = 3, remap = false)
	private float countercraft$aspectHand(final float width) {
		return width * dev.countercraft.client.options.CcOptions.aspectFactor();
	}
}
