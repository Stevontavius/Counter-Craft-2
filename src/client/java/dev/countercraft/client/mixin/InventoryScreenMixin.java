package dev.countercraft.client.mixin;

import dev.countercraft.client.loadout.CsSlotPanel;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The CS slot column beside the survival inventory; the player preview as your CS2 agent. */
@Mixin(InventoryScreen.class)
abstract class InventoryScreenMixin {
	/** Your agent in CS2's standing pose with what you hold, turned toward the mouse (PaperdollHud.inventory). */
	@Inject(method = "extractEntityInInventoryFollowsMouse", at = @At("HEAD"), cancellable = true)
	private static void countercraft$agentPreview(final GuiGraphicsExtractor g, final int x0, final int y0, final int x1, final int y1, final int size,
			final float yOffset, final float mouseX, final float mouseY, final net.minecraft.world.entity.LivingEntity entity, final CallbackInfo ci) {
		if (entity instanceof net.minecraft.client.player.LocalPlayer p && dev.countercraft.client.hud.PaperdollHud.inventory(g, p, x0, y0, x1, y1, mouseX)) {
			ci.cancel();
		}
	}

	@Inject(method = "extractBackground", at = @At("TAIL"))
	private void countercraft$csPanel(final GuiGraphicsExtractor g, final int mouseX, final int mouseY, final float delta, final CallbackInfo ci) {
		ContainerScreenAccessor s = (ContainerScreenAccessor) this;
		CsSlotPanel.draw(g, s.countercraft$leftPos(), s.countercraft$topPos());
	}
}
