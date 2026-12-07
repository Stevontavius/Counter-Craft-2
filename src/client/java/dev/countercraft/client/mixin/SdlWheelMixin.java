package dev.countercraft.client.mixin;

import com.mojang.blaze3d.platform.SDLEventHandler;
import dev.countercraft.client.movement.CsPlayerMovement;
import org.lwjgl.sdl.SDLTimer;
import org.lwjgl.sdl.SDL_Event;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * When a wheel notch really came: SDL stamps each event as it arrives (with the mouse captured, on its raw input thread),
 * while Minecraft only reads them once a frame. The scroll wheel's jumps (CsPlayerMovement.scrollJump) take SDL's time, so
 * CS2's 7.8 ms bunny hop window isn't cut to whole frames. Kept between the last poll and now, in case a stamp is off.
 */
@Mixin(SDLEventHandler.class)
abstract class SdlWheelMixin {
	@Unique
	private static long countercraft$lastPoll;

	@Inject(method = "handleMouseWheelEvent", at = @At("HEAD"))
	private void countercraft$stamp(final SDL_Event event, final CallbackInfo ci) {
		long now = System.nanoTime();
		long stamp = event.wheel().timestamp();
		long at = stamp == 0 ? now : now - (SDLTimer.SDL_GetTicksNS() - stamp);
		CsPlayerMovement.wheelEvent(Math.max(Math.min(at, now), countercraft$lastPoll)); // Minecraft scrolls right away, within this
	}

	@Inject(method = "handleMouseWheelEvent", at = @At("RETURN"))
	private void countercraft$stamped(final SDL_Event event, final CallbackInfo ci) {
		CsPlayerMovement.wheelEvent(0);
	}

	@Inject(method = "pollEvents", at = @At("RETURN"))
	private void countercraft$polled(final CallbackInfo ci) {
		countercraft$lastPoll = System.nanoTime();
	}
}
