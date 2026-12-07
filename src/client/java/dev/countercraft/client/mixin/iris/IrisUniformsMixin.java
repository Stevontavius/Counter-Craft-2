package dev.countercraft.client.mixin.iris;

import dev.countercraft.client.shaders.PackWave;
import net.irisshaders.iris.gl.uniform.UniformHolder;
import net.irisshaders.iris.gl.uniform.UniformUpdateFrequency;
import net.irisshaders.iris.shaderpack.properties.PackDirectives;
import net.irisshaders.iris.uniforms.FrameUpdateNotifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Counter-Craft 2's own uniforms in every shader pack program (Iris builds each program's uniforms here: the world's,
 * the composites', the final pass): a C4's shockwave and dust, which CC2 Shaders draws itself ({@link PackWave}),
 * smoke grenades' clouds, which it ray-marches ({@link dev.countercraft.client.shaders.PackSmoke}), an End flash's
 * brightness ({@link dev.countercraft.client.shaders.CcShaders#endFlash}), and Minecraft's day and fog
 * ({@link dev.countercraft.client.shaders.CcShaders#sky}, {@code #sunset}, {@code #fog}).
 * Applied only with Iris installed (IrisMixinPlugin).
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CommonUniforms", remap = false)
abstract class IrisUniformsMixin {
	@Inject(method = "generalCommonUniforms", at = @At("TAIL"), remap = false)
	private static void countercraft$waveUniforms(final UniformHolder uniforms, final FrameUpdateNotifier updateNotifier,
			final PackDirectives directives, final CallbackInfo ci) {
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_waveCentre", () -> PackWave.get(0));
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_waveParams", () -> PackWave.get(1));
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_waveFog", () -> PackWave.get(2));
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_waveDust", () -> PackWave.get(3));
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_waveBurn", () -> PackWave.get(4));
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_endFlash", dev.countercraft.client.shaders.CcShaders::endFlash);
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_sky", dev.countercraft.client.shaders.CcShaders::sky);
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_sunset", dev.countercraft.client.shaders.CcShaders::sunset);
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_fog", dev.countercraft.client.shaders.CcShaders::fog);
		uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_smokeParams", () -> dev.countercraft.client.shaders.PackSmoke.get(0));
		for (int i = 0; i < dev.countercraft.client.shaders.PackSmoke.MAX; i++) {
			int k = i;
			uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_smokeBox" + i, () -> dev.countercraft.client.shaders.PackSmoke.get(1 + k));
			uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_smokeLook" + i,
					() -> dev.countercraft.client.shaders.PackSmoke.get(1 + dev.countercraft.client.shaders.PackSmoke.MAX + k));
			uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_smokeLo" + i,
					() -> dev.countercraft.client.shaders.PackSmoke.get(1 + dev.countercraft.client.shaders.PackSmoke.MAX * 2 + k));
			uniforms.uniform4f(UniformUpdateFrequency.PER_FRAME, "cc_smokeHi" + i,
					() -> dev.countercraft.client.shaders.PackSmoke.get(1 + dev.countercraft.client.shaders.PackSmoke.MAX * 3 + k));
		}
	}
}
