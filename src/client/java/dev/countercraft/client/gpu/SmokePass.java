package dev.countercraft.client.gpu;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.fx.SmokeVolumes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

/**
 * Smoke grenades' clouds, ray-marched through their volumes (SmokeVolumes, shaders/core/cc_smoke.fsh) in a full-screen
 * pass over the world before the viewmodel, on Minecraft's own render API like the shockwave: the frame through the
 * shader into a texture, copied back. With CC2 Shaders the pack's composite draws them instead (it has the pack's depth).
 * Any failure turns it off for the session.
 */
public final class SmokePass {
	private static final int INFO_BYTES = 64 + 16 + 16 * SmokeVolumes.MAX * 4;
	private static RenderPipeline smoke;
	private static RenderPipeline blit;
	private static GpuBuffer info;
	private static final ByteBuffer INFO = ByteBuffer.allocateDirect(INFO_BYTES).order(ByteOrder.nativeOrder());
	private static final float[] BOX = new float[SmokeVolumes.MAX * 4];
	private static final float[] LOOK = new float[SmokeVolumes.MAX * 4];
	private static final float[] LO = new float[SmokeVolumes.MAX * 4];
	private static final float[] HI = new float[SmokeVolumes.MAX * 4];
	private static GpuTexture temp;
	private static GpuTextureView tempView;
	private static int width;
	private static int height;
	private static boolean failed;

	private SmokePass() {
	}

	/** renderLevel, the world drawn and the viewmodel not yet: the clouds in it. */
	public static void afterLevel(CameraRenderState camera, Matrix4f projection) {
		Minecraft mc = Minecraft.getInstance();
		if (failed || mc.level == null || dev.countercraft.client.shaders.CcShaders.packInUse()) {
			return; // (a shader pack: CC2 Shaders' composite draws them, another pack gets SmokeClouds' puffs)
		}
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		int n = SmokeVolumes.frame(camera.pos, partial, BOX, LOOK, LO, HI, SmokeVolumes.MAX);
		if (n == 0) {
			return;
		}
		try {
			RenderTarget main = mc.gameRenderer.mainRenderTarget();
			if (!ensure(main.width, main.height)) {
				return;
			}
			Matrix4f inv = new Matrix4f(projection).mul(camera.viewRotationMatrix).invert();
			INFO.clear();
			inv.get(0, INFO);
			INFO.putFloat(64, RenderSystem.getDevice().getDeviceInfo().isZZeroToOne() ? 1f : 0f)
					.putFloat(68, (float) (SmokeVolumes.clock() % 10000.0)).putFloat(72, n)
					.putFloat(76, camera.fogType == net.minecraft.world.level.material.FogType.WATER ? 1f : 0f);
			for (int i = 0; i < SmokeVolumes.MAX * 4; i++) {
				INFO.putFloat(80 + i * 4, i < n * 4 ? BOX[i] : 0f);
				INFO.putFloat(80 + SmokeVolumes.MAX * 16 + i * 4, i < n * 4 ? LOOK[i] : 0f);
				INFO.putFloat(80 + SmokeVolumes.MAX * 32 + i * 4, i < n * 4 ? LO[i] : 0f);
				INFO.putFloat(80 + SmokeVolumes.MAX * 48 + i * 4, i < n * 4 ? HI[i] : 0f);
			}
			CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
			encoder.writeToBuffer(info.slice(), INFO.rewind());
			var linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
			try (RenderPass pass = encoder.createRenderPass(() -> "countercraft smoke", tempView, Optional.empty())) {
				pass.setPipeline(compiled(smoke));
				pass.setUniform("InSampler", main.getColorTextureView(), linear);
				pass.setUniform("DepthSampler", main.getDepthTextureView(), nearest);
				pass.setUniform("SmokeSampler", SmokeVolumes.view(), linear);
				pass.setUniform("LightSampler", mc.gameRenderer.lightmap(), linear);
				pass.setUniform("SmokeInfo", info);
				pass.draw(3, 1, 0, 0);
			}
			try (RenderPass pass = encoder.createRenderPass(() -> "countercraft smoke copy", main.getColorTextureView(), Optional.empty())) {
				pass.setPipeline(compiled(blit));
				pass.setUniform("InSampler", tempView, nearest);
				pass.draw(3, 1, 0, 0);
			}
		} catch (Throwable e) {
			failed = true;
			CounterCraft.LOG.warn("[countercraft] smoke volumes off (they failed)", e);
		}
	}

	private static boolean ensure(int w, int h) {
		if (blit == null) {
			smoke = compile("smoke", CounterCraft.id("core/cc_smoke"), "SmokeInfo", "InSampler", "DepthSampler", "SmokeSampler", "LightSampler");
			blit = compile("smoke_copy", Identifier.withDefaultNamespace("core/blit_screen"), null, "InSampler");
			if (smoke == null || blit == null) {
				failed = true;
				blit = null;
				CounterCraft.LOG.warn("[countercraft] smoke volumes off (the shader didn't compile)");
				return false;
			}
			info = RenderSystem.getDevice().createBuffer(() -> "countercraft smoke", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, INFO_BYTES);
		}
		if (compiled(smoke) == null || compiled(blit) == null || SmokeVolumes.view() == null) {
			return false; // mid resource reload, or no cloud uploaded yet
		}
		if (w != width || h != height || temp == null) {
			if (tempView != null) {
				tempView.close();
				temp.close();
			}
			width = w;
			height = h;
			temp = RenderSystem.getDevice().createTexture(() -> "countercraft smoke", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
					GpuFormat.RGBA8_UNORM, w, h, 1, 1);
			tempView = RenderSystem.getDevice().createTextureView(temp);
		}
		return true;
	}

	private static CompiledRenderPipeline compiled(RenderPipeline p) {
		return RenderSystem.getCompiledPipelineNullable(p);
	}

	private static RenderPipeline compile(String name, Identifier fragment, String ubo, String... samplers) {
		BindGroupLayout.Builder layout = BindGroupLayout.builder();
		for (String s : samplers) {
			layout.withUniform(s, UniformType.COMBINED_IMAGE_SAMPLER);
		}
		RenderPipeline.Builder b = RenderPipeline.builder()
				.withLocation(CounterCraft.id("pipeline/" + name))
				.withVertexShader(Identifier.withDefaultNamespace("core/screenquad"))
				.withFragmentShader(fragment)
				.withBindGroupLayout(layout.build())
				.withColorTargetState(ColorTargetState.DEFAULT)
				.withPrimitiveTopology(PrimitiveTopology.TRIANGLES);
		if (ubo != null) {
			b.withBindGroupLayout(BindGroupLayout.builder().withUniform(ubo, UniformType.UNIFORM_BUFFER).build());
		}
		RenderPipeline p = b.build();
		return compiled(p) != null ? p : null;
	}
}
