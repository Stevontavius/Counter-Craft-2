package dev.countercraft.client.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Minecraft Retakes: the hostage you carry isn't drawn in your own first person view, where it'd fill the screen. */
@Mixin(EntityRenderer.class)
abstract class CarriedHostageCullMixin {
	@Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
	private void countercraft$notInYourFace(final Entity entity, final Frustum frustum, final double x, final double y, final double z,
			final float partial, final CallbackInfoReturnable<Boolean> cir) {
		Minecraft mc = Minecraft.getInstance();
		if (entity instanceof Villager && entity.getVehicle() != null && entity.getVehicle() == mc.getCameraEntity()
				&& mc.options.getCameraType().isFirstPerson()) {
			cir.setReturnValue(false);
		}
	}
}
