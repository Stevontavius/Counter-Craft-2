package dev.countercraft.mixin;

import dev.countercraft.gun.C4Item;
import dev.countercraft.team.CsInventory;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Hoppers and droppers don't put a second C4 in a container that has one ({@link CsInventory#holdsC4}). */
@Mixin(HopperBlockEntity.class)
abstract class HopperC4Mixin {
	@Inject(method = "canPlaceItemInContainer", at = @At("HEAD"), cancellable = true)
	private static void countercraft$oneC4(final Container container, final ItemStack stack, final int slot, final Direction from,
			final CallbackInfoReturnable<Boolean> cir) {
		if (stack.getItem() instanceof C4Item && CsInventory.holdsC4(container, stack, ItemStack.EMPTY)) {
			cir.setReturnValue(false);
		}
	}
}
