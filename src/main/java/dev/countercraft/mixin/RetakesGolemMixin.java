package dev.countercraft.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.golem.IronGolem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Minecraft Retakes: an iron golem never goes for a Counter-Terrorist, whatever they do to it. */
@Mixin(Mob.class)
abstract class RetakesGolemMixin {
	@Inject(method = "setTarget", at = @At("HEAD"), cancellable = true)
	private void countercraft$sparesCts(final LivingEntity target, final CallbackInfo ci) {
		if ((Object) this instanceof IronGolem g && target instanceof ServerPlayer p && g.level() instanceof ServerLevel level
				&& dev.countercraft.CounterCraft.retakes(level) && dev.countercraft.team.Teams.CT.equals(dev.countercraft.team.Teams.of(p))) {
			ci.cancel();
		}
	}
}
