package dev.countercraft.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Minecraft damage that armor takes wears CS2 kevlar down too, as it wears armor ({@code Combat.wearKevlar}). */
@Mixin(Player.class)
abstract class KevlarWearMixin {
	@Inject(method = "hurtArmor", at = @At("HEAD"))
	private void countercraft$wearKevlar(final DamageSource source, final float damage, final CallbackInfo ci) {
		if ((Object) this instanceof ServerPlayer p) {
			dev.countercraft.Combat.wearKevlar(p, damage);
		}
	}
}
