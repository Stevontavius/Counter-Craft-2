package dev.countercraft.client.mixin;

import dev.countercraft.client.Experimental;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Experimental features on (the -devcc flag, {@link Experimental}): no server can be joined, whatever the way in. */
@Mixin(ConnectScreen.class)
abstract class ConnectScreenMixin {
	@Inject(method = "startConnecting", at = @At("HEAD"), cancellable = true)
	private static void countercraft$locked(final Screen parent, final Minecraft mc, final ServerAddress address, final ServerData data,
			final boolean quickPlay, final TransferState transfer, final CallbackInfo ci) {
		if (Experimental.on()) {
			mc.gui.setScreen(new AlertScreen(() -> mc.gui.setScreen(parent), Experimental.TITLE, Experimental.LOCKED));
			ci.cancel();
		}
	}
}
