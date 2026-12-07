package dev.countercraft.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A mob's hit that hurt a player: their agent flinches (HitReact.byMob). */
@Mixin(LivingEntity.class)
abstract class LivingEntityHurtMixin {
	@Inject(method = "hurtServer", at = @At("RETURN"))
	private void countercraft$mobHitFlinch(final ServerLevel level, final DamageSource source, final float amount, final CallbackInfoReturnable<Boolean> cir) {
		if (cir.getReturnValueZ() && (Object) this instanceof ServerPlayer p) {
			dev.countercraft.HitReact.byMob(p, source, amount);
		}
	}
}
