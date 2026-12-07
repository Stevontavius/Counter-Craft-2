package dev.countercraft.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Minecraft Retakes: villagers (its hostages) can't be hurt. A hit flashes them red and they cry out, as a hurt one
 * would, no more (no damage, no knockback); a player's hit costs them CS2's hostage penalty ({@code Match.hostageHurt}).
 */
@Mixin(LivingEntity.class)
abstract class RetakesVillagerMixin {
	@Inject(method = "hurtServer", at = @At("HEAD"), cancellable = true)
	private void countercraft$hostage(final ServerLevel level, final DamageSource source, final float amount, final CallbackInfoReturnable<Boolean> cir) {
		if (!((Object) this instanceof AbstractVillager v) || !dev.countercraft.CounterCraft.retakes(level) || source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
			return;
		}
		if (v.getInvulnerableTime() <= 10) {
			v.setInvulnerableTime(20); // (one flinch a hit, as Minecraft's own; bullets reset it, as for anyone)
			level.broadcastDamageEvent(v, source);
			level.playSound(null, v.getX(), v.getY(), v.getZ(), SoundEvents.VILLAGER_HURT, v.getSoundSource(), 1f, 1f);
			if (source.getEntity() instanceof ServerPlayer p) {
				dev.countercraft.retakes.Match.hostageHurt(p);
			}
		}
		cir.setReturnValue(false);
	}
}
