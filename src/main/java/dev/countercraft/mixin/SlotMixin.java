package dev.countercraft.mixin;

import dev.countercraft.team.HotbarRule;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * CS2 weapons don't go in the hotbar or off-hand slots of any menu ({@link HotbarRule}), and a second C4 doesn't go in
 * an inventory or chest that has one ({@link dev.countercraft.team.CsInventory#holdsC4}).
 */
@Mixin(Slot.class)
abstract class SlotMixin {
	@Inject(method = "mayPlace", at = @At("RETURN"), cancellable = true)
	private void countercraft$noCsInHand(final ItemStack stack, final CallbackInfoReturnable<Boolean> cir) {
		Slot self = (Slot) (Object) this;
		if (cir.getReturnValueZ() && (HotbarRule.blocked(self.container, self.getContainerSlot(), stack)
				|| stack.getItem() instanceof dev.countercraft.gun.C4Item && dev.countercraft.team.CsInventory.holdsC4(self.container, stack, self.getItem()))) {
			cir.setReturnValue(false);
		}
	}
}
