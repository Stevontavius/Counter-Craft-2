package dev.countercraft.client.mixin;

import dev.countercraft.client.fx.ShockwaveFx;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * As DustSkyMixin, Minecraft's fog colour (the far terrain's, the horizon's): the dust and the burning sky in it too.
 * (Applied before Iris's own, which copies the colour for shader packs' fogColor: CC2 Shaders' Nether air has them.)
 */
@Mixin(value = FogRenderer.class, priority = 900)
abstract class DustFogMixin {
	@Inject(method = "setupFog", at = @At("RETURN"))
	private void countercraft$dust(final Camera camera, final int renderDistance, final DeltaTracker delta, final float darken, final ClientLevel level,
			final CallbackInfoReturnable<FogData> cir) {
		FogData fog = cir.getReturnValue();
		if (fog != null) {
			dev.countercraft.client.shaders.CcShaders.fogSetUp(fog, camera);
		}
		ShockwaveFx.Tint t = fog == null || fog.color == null ? null : ShockwaveFx.tint(camera.position());
		if (t != null) {
			float[] c = t.apply(fog.color.x, fog.color.y, fog.color.z);
			fog.color.set(c[0], c[1], c[2], fog.color.w);
		}
	}
}
