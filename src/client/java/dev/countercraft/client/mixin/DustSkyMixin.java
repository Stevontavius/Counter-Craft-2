package dev.countercraft.client.mixin;

import dev.countercraft.client.fx.ShockwaveFx;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A C4 wave's dust and a survival bomb's burning sky in Minecraft's own sky colour (ShockwaveFx.Tint), so what's drawn
 * over the sky without hiding it (the C4's translucent smoke) shows the dusty, orange sky behind it, as the world
 * shader shows the rest.
 */
@Mixin(SkyRenderer.class)
abstract class DustSkyMixin {
	@Inject(method = "extractRenderState", at = @At("TAIL"))
	private void countercraft$dust(final ClientLevel level, final float partial, final Camera camera, final SkyRenderState state, final CallbackInfo ci) {
		ShockwaveFx.Tint t = ShockwaveFx.tint(camera.position());
		if (t != null && state.skyColor != null) {
			float[] c = t.apply(state.skyColor.x(), state.skyColor.y(), state.skyColor.z());
			state.skyColor = new Vector3f(c[0], c[1], c[2]);
		}
	}
}
