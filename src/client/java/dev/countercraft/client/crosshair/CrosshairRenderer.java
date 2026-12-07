package dev.countercraft.client.crosshair;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.countercraft.CounterCraft;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;

/**
 * Draws CS2's crosshair ({@link CrosshairGeometry}: what's drawn and how it's composited, measured in CS2) in physical
 * pixels about the screen centre's pixel corner. CS2 blends it in linear light, which Minecraft's GUI blending (in
 * sRGB) can't: so the frame is copied before the GUI draws ({@link #copyBackground}) and the crosshair's pipeline
 * (shaders/core/cc_crosshair.fsh) lays it over that copy in linear light, in a GUI layer of its own (so nothing drawn
 * before or after it in the HUD is reordered round it). The settings preview does the same on the CPU, over its
 * background picture. The crosshair is one texture, rasterised (and uploaded) only when its geometry or colours change.
 */
public final class CrosshairRenderer {
	private static final Layer HUD = new Layer(CounterCraft.id("dynamic/crosshair"));
	private static final Layer PREVIEW = new Layer(CounterCraft.id("dynamic/crosshair_preview"));
	private static RenderPipeline pipeline;
	private static boolean pipelineFailed;
	/** The frame under the GUI, copied this frame (cleared at the frame's start). */
	private static GpuTexture background;
	private static GpuTextureView backgroundView;
	private static boolean backgroundFresh;
	private static final Map<Identifier, NativeImage> PICTURES = new HashMap<>();

	private CrosshairRenderer() {
	}

	/** GameRenderer.render, before anything draws: last frame's copy no longer matches. */
	public static void frameStart() {
		backgroundFresh = false;
	}

	/** After the post effects, before the GUI: the frame, for the crosshair's linear-light blend. */
	public static void copyBackground() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null || !mc.options.getCameraType().isFirstPerson() || pipelineFailed) {
			return;
		}
		try {
			RenderTarget main = mc.gameRenderer.mainRenderTarget();
			GpuTexture src = main.getColorTexture();
			if (src == null) {
				return;
			}
			int w = src.getWidth(0);
			int h = src.getHeight(0);
			if (background == null || background.getWidth(0) != w || background.getHeight(0) != h || background.getFormat() != src.getFormat()) {
				if (backgroundView != null) {
					backgroundView.close();
					background.close();
				}
				background = RenderSystem.getDevice().createTexture(() -> "countercraft crosshair background",
						GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, src.getFormat(), w, h, 1, 1);
				backgroundView = RenderSystem.getDevice().createTextureView(background);
			}
			RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(src, background, 0, 0, 0, 0, 0, w, h);
			backgroundFresh = true;
		} catch (Throwable e) {
			pipelineFailed = true;
			CounterCraft.LOG.warn("[countercraft] crosshair: no linear-light blend (frame copy failed), Minecraft's blending instead", e);
		}
	}

	/** Draw centred on the screen (plus the recoil offset). */
	public static void draw(GuiGraphicsExtractor g, CrosshairGeometry.Frame f) {
		Minecraft mc = Minecraft.getInstance();
		int cx = mc.getWindow().getWidth() / 2 + Math.round(f.offX());
		int cy = mc.getWindow().getHeight() / 2 + Math.round(f.offY());
		if (!HUD.raster(f)) {
			return;
		}
		HUD.upload(null, 0, 0, 0, 0, cx, cy);
		RenderPipeline p = backgroundFresh ? pipeline() : null;
		HUD.blit(g, cx, cy, p);
	}

	/**
	 * The settings preview: centred at physical pixel (cx, cy), over {@code picture} drawn at physical pixels
	 * (px, py, pw, ph).
	 */
	public static void drawPreview(GuiGraphicsExtractor g, CrosshairGeometry.Frame f, int cx, int cy, Identifier picture, int px, int py, int pw, int ph) {
		if (!PREVIEW.raster(f)) {
			return;
		}
		PREVIEW.upload(picture(picture), px, py, pw, ph, cx, cy);
		PREVIEW.blit(g, cx, cy, null);
	}

	/** A background picture's pixels (the preview blends over them as the GUI draws them). */
	private static NativeImage picture(Identifier id) {
		return PICTURES.computeIfAbsent(id, k -> {
			try (var in = Minecraft.getInstance().getResourceManager().open(k)) {
				return NativeImage.read(in);
			} catch (Exception e) {
				return null;
			}
		});
	}

	/** The crosshair's pipeline: Minecraft's GUI quad, the fragment laid over the frame copy in linear light. */
	private static RenderPipeline pipeline() {
		if (pipeline == null && !pipelineFailed) {
			RenderPipeline p = RenderPipeline.builder()
					.withBindGroupLayout(BindGroupLayouts.GLOBALS)
					.withBindGroupLayout(BindGroupLayouts.PROJECTION)
					.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
					.withLocation(CounterCraft.id("pipeline/crosshair"))
					.withVertexShader(Identifier.withDefaultNamespace("core/position_tex_color"))
					.withFragmentShader(CounterCraft.id("core/cc_crosshair"))
					.withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
					.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
					.withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
					.withPrimitiveTopology(PrimitiveTopology.QUADS)
					.build();
			if (RenderSystem.getCompiledPipelineNullable(p) == null) {
				pipelineFailed = true;
				CounterCraft.LOG.warn("[countercraft] crosshair: its shader didn't compile, Minecraft's blending instead");
				return null;
			}
			pipeline = p;
		}
		return pipeline;
	}

	private static int argb(String prefix) {
		return CrosshairSettings.i(prefix + "_a") << 24 | CrosshairSettings.i(prefix + "_r") << 16 | CrosshairSettings.i(prefix + "_g") << 8
				| CrosshairSettings.i(prefix + "_b");
	}

	/** What a layer's texture holds; re-rasterised only when this changes. */
	private record Key(List<CrosshairGeometry.Part> parts, int outline, int fill, int line, NativeImage picture, int px, int py, int pw, int ph,
			int cx, int cy) {
	}

	/** One crosshair texture (the HUD's, the preview's: both can be drawn in one frame). */
	private static final class Layer {
		private final Identifier id;
		private DynamicTexture texture;
		private NativeImage image;
		private int texW;
		private int texH;
		private Key key;
		private List<CrosshairGeometry.Part> parts;
		private int[] bounds;
		private int[] pixels = new int[0];

		Layer(Identifier id) {
			this.id = id;
		}

		/** This frame's parts and bounds; false if nothing is drawn. */
		boolean raster(CrosshairGeometry.Frame f) {
			parts = CrosshairGeometry.parts(f, CrosshairSettings::get);
			bounds = CrosshairGeometry.bounds(parts);
			return bounds != null;
		}

		/** Rasterise and upload, if anything changed (over {@code picture} at pw x ph from (px, py): the preview's). */
		void upload(NativeImage picture, int px, int py, int pw, int ph, int cx, int cy) {
			int outline = CrosshairSettings.i("cl_crosshair_drawoutline");
			int fill = argb("cl_crosshaircolor");
			int line = argb("cl_crosshairoutline");
			// the preview's pixels depend on where they fall on the picture; the HUD's don't depend on the position
			Key k = picture != null ? new Key(parts, outline, fill, line, picture, px, py, pw, ph, cx, cy)
					: new Key(parts, outline, fill, line, null, 0, 0, 0, 0, 0, 0);
			if (k.equals(key)) {
				return;
			}
			int w = bounds[2] - bounds[0];
			int h = bounds[3] - bounds[1];
			if (pixels.length < w * h) {
				pixels = new int[w * h];
			}
			CrosshairGeometry.raster(parts, outline, fill, line, bounds[0], bounds[1], w, h, pixels);
			ensure(w, h);
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					int c = pixels[y * w + x];
					if (picture != null && (c >>> 24) != 0) {
						// over the picture as the GUI draws it (nearest texel): opaque
						int sx = cx + bounds[0] + x;
						int sy = cy + bounds[1] + y;
						int tx = (int) Math.floor((sx + 0.5 - px) * picture.getWidth() / pw);
						int ty = (int) Math.floor((sy + 0.5 - py) * picture.getHeight() / ph);
						int bg = tx >= 0 && ty >= 0 && tx < picture.getWidth() && ty < picture.getHeight() ? picture.getPixel(tx, ty) & 0xFFFFFF : 0;
						c = CrosshairGeometry.over(c, bg);
					}
					image.setPixel(x, y, c);
				}
			}
			texture.upload(); // (only [0, w) x [0, h) is drawn: what's left of a larger earlier raster doesn't show)
			key = k;
		}

		/** The texture at the centre (physical pixels), through {@code p} (linear-light blend) or Minecraft's own. */
		void blit(GuiGraphicsExtractor g, int cx, int cy, RenderPipeline p) {
			Minecraft mc = Minecraft.getInstance();
			int x0 = cx + bounds[0];
			int y0 = cy + bounds[1];
			int w = bounds[2] - bounds[0];
			int h = bounds[3] - bounds[1];
			double gs = mc.getWindow().getGuiScale();
			var pose = g.pose();
			g.nextStratum();
			pose.pushMatrix();
			pose.scale((float) (1 / gs), (float) (1 / gs)); // physical pixels
			float u1 = w / (float) texW;
			float v1 = h / (float) texH;
			if (p != null) {
				var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
				((dev.countercraft.client.mixin.GuiGraphicsAccessor) g).countercraft$guiRenderState().addGuiElement(new BlitRenderState(p,
						TextureSetup.doubleTexture(texture.getTextureView(), nearest, backgroundView, nearest), new Matrix3x2f(pose),
						x0, y0, x0 + w, y0 + h, 0f, u1, 0f, v1, 0xFFFFFFFF, null));
			} else {
				g.blit(RenderPipelines.GUI_TEXTURED, id, x0, y0, 0f, 0f, w, h, texW, texH);
			}
			pose.popMatrix();
			g.nextStratum();
		}

		/** Grow-only power-of-two texture, so a moving spread doesn't reallocate it every few frames. */
		private void ensure(int needW, int needH) {
			if (texture != null && needW <= texW && needH <= texH) {
				return;
			}
			int nw = pow2(Math.max(needW, texW));
			int nh = pow2(Math.max(needH, texH));
			if (texture != null) {
				texture.close();
			}
			texW = nw;
			texH = nh;
			image = new NativeImage(nw, nh, true);
			texture = new DynamicTexture(() -> "countercraft crosshair", image);
			Minecraft.getInstance().getTextureManager().register(id, texture);
			key = null;
		}

		private static int pow2(int v) {
			int s = 16;
			while (s < v) {
				s *= 2;
			}
			return s;
		}
	}
}
