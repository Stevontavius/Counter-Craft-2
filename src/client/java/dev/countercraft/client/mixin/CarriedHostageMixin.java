package dev.countercraft.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.fabricmc.fabric.api.client.rendering.v1.FabricRenderState;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Minecraft Retakes' carried hostage, as CS2 carries one: across the carrier's shoulders, turning with them (it rides
 * them: CarryPointMixin puts it there). Not drawn in your own first person view (CarriedHostageCullMixin).
 * <p>Approximated: CS2's carried hostage is its own model draped over the shoulder; this is the villager laid sideways.</p>
 */
@Mixin(LivingEntityRenderer.class)
abstract class CarriedHostageMixin {
	/** The carrier's facing (degrees) for a carried hostage's render state, else absent. */
	private static final RenderStateDataKey<Float> CARRIED = RenderStateDataKey.create(() -> "countercraft:carried_hostage");

	@Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
			at = @At("TAIL"))
	private void countercraft$carried(final LivingEntity entity, final LivingEntityRenderState state, final float partial, final CallbackInfo ci) {
		Float yaw = entity instanceof Villager && entity.getVehicle() instanceof Player carrier
				? Mth.rotLerp(partial, carrier.yRotO, carrier.getYRot()) : null;
		((FabricRenderState) state).setData(CARRIED, yaw);
	}

	@Inject(method = "setupRotations", at = @At("HEAD"), cancellable = true)
	private void countercraft$acrossShoulders(final LivingEntityRenderState state, final PoseStack pose, final float bodyRot, final float scale,
			final CallbackInfo ci) {
		Float yaw = ((FabricRenderState) state).getData(CARRIED);
		if (yaw == null) {
			return;
		}
		// facing the carrier's way, lying on its side across their shoulders, its middle on them
		pose.rotate(Axis.YP.rotationDegrees(180f - yaw));
		pose.rotate(Axis.ZP.rotationDegrees(90f));
		pose.translate(0, -state.boundingBoxHeight / 2f, 0);
		ci.cancel();
	}
}
