package dev.countercraft.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Minecraft Retakes: the Ender Dragon isn't there by default ({@link dev.countercraft.retakes.Retakes#DRAGON}). The
 * first time the End is looked over (Minecraft's scan when a player is first there) and no dragon has been killed or is
 * alive, its fight is left won, as after the first kill: the exit portal open and the first gateway out (no egg: nobody
 * killed it). End crystals can still bring it back, as in any world.
 */
@Mixin(EnderDragonFight.class)
abstract class DragonFightMixin {
	@Shadow
	private ServerLevel level;
	@Shadow
	private boolean dragonKilled;
	@Shadow
	private boolean hasPreviouslyKilledDragon;

	@Shadow
	abstract void spawnExitPortal(boolean activated);

	@Shadow
	abstract void spawnNewGateway();

	@Inject(method = "scanState", at = @At("TAIL"))
	private void countercraft$noDragon(final CallbackInfo ci) {
		if (!hasPreviouslyKilledDragon && dev.countercraft.CounterCraft.retakes(level) && !level.getGameRules().get(dev.countercraft.retakes.Retakes.DRAGON)
				&& level.getDragons().isEmpty()) {
			spawnExitPortal(true);
			spawnNewGateway();
			hasPreviouslyKilledDragon = true;
			dragonKilled = true;
			((EnderDragonFight) (Object) this).setDirty();
		}
	}
}
