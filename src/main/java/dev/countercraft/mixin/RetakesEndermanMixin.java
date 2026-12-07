package dev.countercraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.monster.Enderman;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Minecraft Retakes: bullets hurt endermen (an End City's defenders). Minecraft has an enderman teleport away from any
 * projectile unhurt, and CS2's bullets count as one; everywhere else they still do.
 */
@Mixin(Enderman.class)
abstract class RetakesEndermanMixin {
	@ModifyExpressionValue(method = "hurtServer", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/damagesource/DamageSource;is(Lnet/minecraft/tags/TagKey;)Z"))
	private boolean countercraft$bulletsHurt(final boolean projectile, @Local(argsOnly = true) final ServerLevel level,
			@Local(argsOnly = true) final DamageSource source) {
		return projectile && !(dev.countercraft.CounterCraft.retakes(level) && source.is(dev.countercraft.CounterCraft.BULLET));
	}
}
