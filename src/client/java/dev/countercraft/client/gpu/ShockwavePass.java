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
import dev.countercraft.client.fx.ShockwaveFx;
import dev.countercraft.gun.PlantedC4;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * A C4's shockwave on screen, two full-screen passes on Minecraft's own render API (like the anti-aliasing):
 * <ul>
 * <li>the wave in the world (shaders/core/cc_shockwave_world.fsh), over the world before the viewmodel, while a wave
 * is spreading and its dust settling ({@link ShockwaveFx#waves}): it needs the world's depth, from before the viewmodel
 * draws;</li>
 * <li>being struck (shaders/core/cc_shockwave_hit.fsh), the screen's shake and blur, over the finished 3D frame
 * before the HUD.</li>
 * </ul>
 * Each draws the frame into a texture through its shader and copies it back. Any failure turns them off for the session.
 */
public final class ShockwavePass {
	private static final int WAVE_BYTES = 64 + 80;
	private static final int HIT_BYTES = 16;
	/** The wave's band where it meets the world (blocks). */
	private static final float BAND = 1.6f;
	private static RenderPipeline world;
	private static RenderPipeline hit;
	private static RenderPipeline blit;
	private static GpuBuffer waveInfo;
	private static GpuBuffer hitInfo;
	private static final ByteBuffer WAVE = ByteBuffer.allocateDirect(WAVE_BYTES).order(ByteOrder.nativeOrder());
	private static final ByteBuffer HIT = ByteBuffer.allocateDirect(HIT_BYTES).order(ByteOrder.nativeOrder());
	private static GpuTexture temp;
	private static GpuTextureView tempView;
	private static int width;
	private static int height;
	private static boolean failed;
	/** This frame's world projection (as it went up, before any anti-aliasing jitter). */
	private static final Matrix4f PROJECTION = new Matrix4f();

	private ShockwavePass() {
	}

	/** It turned itself off this session (a failure, logged). */
	public static boolean failed() {
		return failed;
	}

	/** This frame's world projection (the smoke's pass needs it too). */
	public static Matrix4f projectionNow() {
		return PROJECTION;
	}

	/** renderLevel: the world's projection, each frame. */
	public static void projection(Matrix4f projection) {
		PROJECTION.set(projection);
	}

	/**
	 * The nearest wave for CC2 Shaders, which draws it itself (its world pass and sky, with the pack's depth): the bomb
	 * camera-relative and the front's radius; the strength, seconds since it went off, the band's width and 1; the dust's
	 * density, the radius it has reached, the light here and how far the sky burns; the dust's colour (and 0); the burning
	 * sky's colour (and 0). Null when no wave's dust is about.
	 */
	public static float[] packWave(Vec3 cam) {
		ShockwaveFx.Tint tint = ShockwaveFx.waves().isEmpty() ? null : ShockwaveFx.tint(cam);
		if (tint == null) {
			return null;
		}
		ShockwaveFx.Wave w = tint.wave();
		double front = tint.front();
		Vec3 c = w.centre().subtract(cam);
		float[] d = tint.dust();
		float[] b = tint.burn();
		return new float[] {(float) c.x, (float) c.y, (float) c.z, (float) front, (float) Math.pow(Math.max(0, 1 - front / w.heard()), 0.5),
				(float) ((System.nanoTime() - w.start()) / 1e9), BAND, 1f, tint.density(), (float) tint.radius(), tint.light(), tint.orange(),
				d[0], d[1], d[2], 0f, b[0], b[1], b[2], 0f};
	}

	/** renderLevel, the world drawn and the viewmodel not yet: the wave spreading through it. */
	public static void afterLevel(CameraRenderState camera) {
		Minecraft mc = Minecraft.getInstance();
		// (CC2 Shaders draws it itself: the pack's frame has no depth here)
		if (failed || mc.level == null || ShockwaveFx.waves().isEmpty() || dev.countercraft.client.shaders.CcShaders.enabled()) {
			return;
		}
		try {
			RenderTarget main = mc.gameRenderer.mainRenderTarget();
			if (!ensure(main.width, main.height)) {
				return;
			}
			// the nearest wave (two at once is rare)
			Vec3 cam = camera.pos;
			ShockwaveFx.Tint tint = ShockwaveFx.tint(cam);
			if (tint == null) {
				return;
			}
			ShockwaveFx.Wave w = tint.wave();
			double front = tint.front();
			float strength = (float) Math.pow(Math.max(0, 1 - front / w.heard()), 0.5); // (clearly on past the blast)
			Vec3 c = w.centre().subtract(cam);
			Matrix4f viewProj = new Matrix4f(PROJECTION).mul(camera.viewRotationMatrix);
			Matrix4f inv = new Matrix4f(viewProj).invert();
			// the bomb on screen (the middle when it's behind)
			Vector4f s = viewProj.transform(new Vector4f((float) c.x, (float) c.y, (float) c.z, 1f));
			float sx = 0.5f;
			float sy = 0.5f;
			if (s.w > 0.01f) {
				sx = (s.x / s.w) * 0.5f + 0.5f;
				sy = (s.y / s.w) * 0.5f + 0.5f;
			}
			boolean zeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
			WAVE.clear();
			inv.get(0, WAVE);
			WAVE.putFloat(64, (float) c.x).putFloat(68, (float) c.y).putFloat(72, (float) c.z).putFloat(76, (float) front);
			WAVE.putFloat(80, strength).putFloat(84, zeroToOne ? 1f : 0f).putFloat(88, (float) ((System.nanoTime() - w.start()) / 1e9)).putFloat(92, BAND);
			// Screen.w: the dust Minecraft's sky colour already has (ShockwaveFx.Tint); the shader adds a sky pixel's own rest
			WAVE.putFloat(96, sx).putFloat(100, sy).putFloat(104, (float) main.width / main.height).putFloat(108, tint.skyDust());
			// the dust: in the sphere the front has swept, its colour as lit where you are (the sky itself burns through
			// Minecraft's sky colour)
			WAVE.putFloat(112, tint.density()).putFloat(116, (float) tint.radius()).putFloat(120, tint.light()).putFloat(124, tint.orange());
			float[] dust = tint.dust();
			WAVE.putFloat(128, dust[0]).putFloat(132, dust[1]).putFloat(136, dust[2]).putFloat(140, 0f);
			CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
			encoder.writeToBuffer(waveInfo.slice(), WAVE.rewind());
			var linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
			try (RenderPass pass = encoder.createRenderPass(() -> "countercraft shockwave", tempView, Optional.empty())) {
				pass.setPipeline(compiled(world));
				pass.setUniform("InSampler", main.getColorTextureView(), linear);
				pass.setUniform("DepthSampler", main.getDepthTextureView(), nearest);
				pass.setUniform("WaveInfo", waveInfo);
				pass.draw(3, 1, 0, 0);
			}
			copyBack(encoder, main);
		} catch (Throwable e) {
			fail(e);
		}
	}

	/** After vanilla's post effects (and the anti-aliasing), before the HUD: struck, the shake and its blur. */
	public static void afterPost() {
		double t = ShockwaveFx.hitTime();
		Minecraft mc = Minecraft.getInstance();
		if (t < 0 || failed || mc.level == null) {
			return;
		}
		try {
			RenderTarget main = mc.gameRenderer.mainRenderTarget();
			if (!ensure(main.width, main.height)) {
				return;
			}
			HIT.clear();
			HIT.putFloat(0, (float) t).putFloat(4, ShockwaveFx.strength()).putFloat(8, ShockwaveFx.seed()).putFloat(12, (float) main.width / main.height);
			CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
			encoder.writeToBuffer(hitInfo.slice(), HIT.rewind());
			try (RenderPass pass = encoder.createRenderPass(() -> "countercraft shockwave hit", tempView, Optional.empty())) {
				pass.setPipeline(compiled(hit));
				pass.setUniform("InSampler", main.getColorTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
				pass.setUniform("HitInfo", hitInfo);
				pass.draw(3, 1, 0, 0);
			}
			copyBack(encoder, main);
		} catch (Throwable e) {
			fail(e);
		}
	}

	private static void copyBack(CommandEncoder encoder, RenderTarget main) {
		try (RenderPass pass = encoder.createRenderPass(() -> "countercraft shockwave copy", main.getColorTextureView(), Optional.empty())) {
			pass.setPipeline(compiled(blit));
			pass.setUniform("InSampler", tempView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
			pass.draw(3, 1, 0, 0);
		}
	}

	private static void fail(Throwable e) {
		failed = true;
		CounterCraft.LOG.warn("[countercraft] shockwave shaders off (they failed)", e);
	}

	private static boolean ensure(int w, int h) {
		if (blit == null) {
			world = compile("shockwave_world", CounterCraft.id("core/cc_shockwave_world"), "WaveInfo", "InSampler", "DepthSampler");
			hit = compile("shockwave_hit", CounterCraft.id("core/cc_shockwave_hit"), "HitInfo", "InSampler");
			blit = compile("shockwave_copy", Identifier.withDefaultNamespace("core/blit_screen"), null, "InSampler");
			if (world == null || hit == null || blit == null) {
				failed = true;
				blit = null;
				CounterCraft.LOG.warn("[countercraft] shockwave shaders off (they didn't compile)");
				return false;
			}
			waveInfo = RenderSystem.getDevice().createBuffer(() -> "countercraft shockwave wave", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, WAVE_BYTES);
			hitInfo = RenderSystem.getDevice().createBuffer(() -> "countercraft shockwave hit", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, HIT_BYTES);
		}
		if (compiled(world) == null || compiled(hit) == null || compiled(blit) == null) {
			return false; // mid resource reload
		}
		if (w != width || h != height || temp == null) {
			if (tempView != null) {
				tempView.close();
				temp.close();
			}
			width = w;
			height = h;
			temp = RenderSystem.getDevice().createTexture(() -> "countercraft shockwave", GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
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
