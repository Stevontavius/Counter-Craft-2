package dev.countercraft.client.gpu;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.resources.Identifier;

/**
 * The CS2 pack's big textures (2048 x 2048 PNGs, tens of milliseconds each to decode) loaded off the render thread:
 * the PNG decodes on a worker, only the upload runs on the render thread (between frames). Minecraft's own
 * getTexture decodes in the frame that first draws it, which is what hitched every first equip, buy and dropped gun.
 * Counter-Craft's own textures are scaled down on the worker to Video > Texture Quality's largest side. The uploads are
 * spread over frames ({@link #uploadSome}: a few milliseconds' worth each): all at once, a few new agents' dozens of
 * 2048 x 2048 textures (each with its mipmaps) kept the GPU busy for a second or two, and the frame rate fell to a third.
 */
public final class TextureStream {
	private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
		Thread t = new Thread(r, "countercraft texture loader");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		return t;
	});
	/** false: loading; true: uploaded (or missing: then getTexture makes the missing texture). */
	private static final Map<Identifier, Boolean> STATE = new ConcurrentHashMap<>();
	/** Bumped by {@link #reloadAll}: a load started before it doesn't register. */
	private static volatile int generation;
	/** Decoded and waiting for their upload (render thread, {@link #uploadSome}). */
	private static final java.util.Queue<Ready> READY = new java.util.concurrent.ConcurrentLinkedQueue<>();
	/** Upload time a frame may spend (ns): at least one texture a frame goes up, more while within it. */
	private static final long UPLOAD_BUDGET_NS = 2_000_000L;

	/** {@code mips}: the image's mip chain (its top level first), or null for a texture uploaded the vanilla way. */
	private record Ready(Identifier id, TextureContents contents, NativeImage[] mips, int generation) {
		void close() {
			if (contents != null) {
				contents.close();
			}
			for (int i = 1; mips != null && i < mips.length; i++) {
				mips[i].close();
			}
		}
	}

	private TextureStream() {
	}

	/** The texture once it's uploaded; until then null (and it starts loading). Render thread. */
	public static AbstractTexture get(Identifier id) {
		Boolean s = STATE.get(id);
		if (s == Boolean.TRUE) {
			return Minecraft.getInstance().getTextureManager().getTexture(id);
		}
		if (s == null) {
			request(id);
		}
		return null;
	}

	/** Start loading a texture ahead of its first draw (any thread). */
	public static void request(Identifier id) {
		if (STATE.putIfAbsent(id, Boolean.FALSE) != null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		int gen = generation;
		CompletableFuture.supplyAsync(() -> {
			try {
				TextureContents contents = fit(id, TextureContents.load(mc.getResourceManager(), id));
				return new Ready(id, contents, mips(id, contents.image()), gen);
			} catch (IOException e) {
				return new Ready(id, null, null, gen); // missing: getTexture will make the missing texture (cheap)
			}
		}, POOL).thenAccept(READY::add).exceptionally(t -> {
			STATE.put(id, Boolean.TRUE); // let getTexture report it the usual way
			return null;
		});
	}

	/**
	 * Start of each frame (render thread, no pass open): decoded textures uploaded, as many as fit in the frame's budget
	 * (at least one).
	 */
	public static void uploadSome() {
		long start = System.nanoTime();
		Minecraft mc = Minecraft.getInstance();
		Ready r;
		while ((r = READY.poll()) != null) {
			if (r.generation() != generation) {
				r.close();
				continue; // reloaded meanwhile: the next get() asks again
			}
			if (r.mips() != null) {
				mc.getTextureManager().register(r.id(), new MipTexture(r));
			} else if (r.contents() != null) {
				SimpleTexture t = new SimpleTexture(r.id());
				t.apply(r.contents()); // uploads, then closes the image
				mc.getTextureManager().register(r.id(), t);
			}
			STATE.put(r.id(), Boolean.TRUE);
			if (System.nanoTime() - start > UPLOAD_BUDGET_NS) {
				return;
			}
		}
	}

	/** Texture Quality changed: Counter-Craft's textures load again (at the new size) as they're next drawn. */
	public static void reloadAll() {
		generation++;
		STATE.keySet().removeIf(id -> id.getNamespace().equals(dev.countercraft.CounterCraft.MOD_ID));
	}

	/** A Counter-Craft texture larger than Texture Quality allows, scaled down (filtered); anything else as it is. */
	private static TextureContents fit(Identifier id, TextureContents c) {
		int max = dev.countercraft.client.options.CcOptions.textureQuality().maxSize;
		com.mojang.blaze3d.platform.NativeImage img = c.image();
		int w = img.getWidth();
		int h = img.getHeight();
		if (max <= 0 || !id.getNamespace().equals(dev.countercraft.CounterCraft.MOD_ID) || Math.max(w, h) <= max) {
			return c;
		}
		float s = max / (float) Math.max(w, h);
		com.mojang.blaze3d.platform.NativeImage small = new com.mojang.blaze3d.platform.NativeImage(Math.max(1, Math.round(w * s)),
				Math.max(1, Math.round(h * s)), false);
		img.resizeSubRectTo(0, 0, w, h, small);
		TextureContents out = new TextureContents(small, c.metadata());
		c.close();
		return out;
	}

	/**
	 * A Counter-Craft texture's mip chain, each level the one above halved (2 x 2 box): colour averaged in linear light,
	 * as CS2's own mips are, a roughness / metal or normal map ({@code _s} / {@code _n}) as the plain data it is. Null
	 * for anyone else's texture (vanilla's mob skins keep vanilla's look).
	 */
	private static NativeImage[] mips(Identifier id, NativeImage top) {
		if (!id.getNamespace().equals(dev.countercraft.CounterCraft.MOD_ID)) {
			return null;
		}
		boolean data = id.getPath().endsWith("_s.png") || id.getPath().endsWith("_n.png");
		// down to the short side's 1 px (Minecraft sizes a level as size >> level: a 2048 x 1024's 12th would be 1 x 0)
		NativeImage[] levels = new NativeImage[32 - Integer.numberOfLeadingZeros(Math.min(top.getWidth(), top.getHeight()))];
		levels[0] = top;
		for (int i = 1; i < levels.length; i++) {
			levels[i] = half(levels[i - 1], data);
		}
		return levels;
	}

	private static NativeImage half(NativeImage src, boolean data) {
		int sw = src.getWidth();
		int sh = src.getHeight();
		NativeImage dst = new NativeImage(sw >> 1, sh >> 1, false);
		for (int y = 0; y < dst.getHeight(); y++) {
			int y0 = Math.min(2 * y, sh - 1);
			int y1 = Math.min(2 * y + 1, sh - 1);
			for (int x = 0; x < dst.getWidth(); x++) {
				int x0 = Math.min(2 * x, sw - 1);
				int x1 = Math.min(2 * x + 1, sw - 1);
				dst.setPixel(x, y, average(src.getPixel(x0, y0), src.getPixel(x1, y0), src.getPixel(x0, y1), src.getPixel(x1, y1), data));
			}
		}
		return dst;
	}

	/** sRGB byte to linear light, and linear light (4096 steps) back. */
	private static final float[] TO_LINEAR = new float[256];
	private static final int[] TO_SRGB = new int[4096];

	static {
		for (int i = 0; i < 256; i++) {
			double c = i / 255.0;
			TO_LINEAR[i] = (float) (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
		}
		for (int i = 0; i < 4096; i++) {
			double l = i / 4095.0;
			TO_SRGB[i] = (int) Math.round(255 * (l <= 0.0031308 ? l * 12.92 : 1.055 * Math.pow(l, 1 / 2.4) - 0.055));
		}
	}

	private static int average(int a, int b, int c, int d, boolean data) {
		int out = ((a >>> 24) + (b >>> 24) + (c >>> 24) + (d >>> 24) + 2) >> 2 << 24; // alpha: top byte
		for (int shift = 0; shift < 24; shift += 8) {
			int ca = a >> shift & 255;
			int cb = b >> shift & 255;
			int cc = c >> shift & 255;
			int cd = d >> shift & 255;
			int v = data ? (ca + cb + cc + cd + 2) >> 2
					: TO_SRGB[(int) ((TO_LINEAR[ca] + TO_LINEAR[cb] + TO_LINEAR[cc] + TO_LINEAR[cd]) * (4095 / 4f) + 0.5f)];
			out |= v << shift;
		}
		return out;
	}

	/**
	 * A texture with its whole mip chain, sampled between the levels (trilinear). Minecraft uploads only a texture's top
	 * level and samples that whatever its size on screen: a CS2 texture's fine detail (Number K's nylon stocking, a
	 * vest's weave) then breaks up into speckles a few blocks off, where CS2, mipmapped, shows the cloth's average.
	 * Close up it's as before: texels as blocks unless the texture asks for blur.
	 */
	private static final class MipTexture extends AbstractTexture {
		MipTexture(Ready r) {
			NativeImage[] levels = r.mips();
			var device = RenderSystem.getDevice();
			texture = device.createTexture(r.id()::toString, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM,
					levels[0].getWidth(), levels[0].getHeight(), 1, levels.length);
			textureView = device.createTextureView(texture);
			var encoder = device.createCommandEncoder();
			for (int i = 0; i < levels.length; i++) {
				encoder.writeToTexture(texture, levels[i], i, 0, 0, 0);
			}
			AddressMode address = r.contents().clamp() ? AddressMode.CLAMP_TO_EDGE : AddressMode.REPEAT;
			sampler = RenderSystem.getSamplerCache().getSampler(address, address, FilterMode.LINEAR,
					r.contents().blur() ? FilterMode.LINEAR : FilterMode.NEAREST, true);
			r.close();
		}
	}
}
