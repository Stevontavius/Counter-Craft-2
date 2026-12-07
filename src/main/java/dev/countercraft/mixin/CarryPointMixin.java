package dev.countercraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minecraft Retakes' carried hostage: a villager riding its carrier. Minecraft lets nothing ride a player (a vehicle
 * that isn't saved with the world), so a villager may here; it sits on the carrier's shoulders, a little behind, not
 * on their head (CarriedHostageMixin lays it across them).
 */
@Mixin(Entity.class)
abstract class CarryPointMixin {
	@ModifyExpressionValue(method = "startRiding(Lnet/minecraft/world/entity/Entity;ZZ)Z",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/EntityType;canSerialize()Z"))
	private boolean countercraft$carried(final boolean saved, @Local(argsOnly = true) final Entity vehicle) {
		return saved || (Object) this instanceof Villager && vehicle instanceof Player;
	}

	@Inject(method = "getPassengerAttachmentPoint", at = @At("HEAD"), cancellable = true)
	private void countercraft$shoulders(final Entity passenger, final EntityDimensions dimensions, final float scale, final CallbackInfoReturnable<Vec3> cir) {
		if ((Object) this instanceof Player && passenger instanceof Villager) {
			cir.setReturnValue(new Vec3(0, dimensions.height() * 0.82, -0.18));
		}
	}
}
