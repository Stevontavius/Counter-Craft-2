package dev.countercraft.client.gpu;

import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.mixin.RenderTypeAccessor;
import dev.countercraft.client.shaders.CcShaders;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.resources.Identifier;

/**
 * Counter-Craft 2's own render types: its effects' (additive flashes and tracers, bullet-hole decals), and the entity
 * render type Counter-Craft 2's own meshes draw with on the CPU (agents, guns, the viewmodel: FastMesh).
 * Normally Minecraft's entityCutout. With a shader pack in use, its triangle twin: Iris gives every quad one flat normal
 * (worked out from its corners) but keeps a triangle's own, so CS2's rounded meshes (arms, gloves, guns), drawn as
 * quads with a corner repeated, came out faceted under shaders. The twin is the same pipeline drawing triangles, and Iris
 * shades it as an entity ({@code assignPipeline}).
 */
public final class MeshTypes {
	private static RenderPipeline cutoutTriangles;
	private static RenderPipeline gpuTriangles;
	private static final Map<Identifier, RenderType> CUTOUT = new HashMap<>();
	private static final Map<Identifier, RenderType> ADDITIVE_TYPES = new HashMap<>();
	private static final Map<Identifier, RenderType> DECAL_TYPES = new HashMap<>();
	private static final Map<Identifier, RenderType> SMOKE_TYPES = new HashMap<>();
	private static final Map<Identifier, RenderType> BLOOD_TYPES = new HashMap<>();
	private static final java.util.Set<RenderType> AFTER_TERRAIN = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
	private static RenderPipeline smoke;
	private static RenderPipeline blood;
	private static RenderPipeline additive;
	private static RenderPipeline decal;

	private MeshTypes() {
	}

	/** Minecraft's entity cutout pipeline, drawing triangles (everything else the same; {@code formats}: its vertex layout, or null: its own). */
	private static final class TrianglePipeline extends RenderPipeline {
		TrianglePipeline(RenderPipeline from, String path, VertexFormat[] formats) {
			super(CounterCraft.id(path), from.getShaders(), from.getShaderDefines(), from.getBindGroupLayouts(),
					from.getColorTargetStates().toArray(new ColorTargetState[0]), from.getDepthStencilState(), from.getPolygonMode(), from.isCull(),
					formats != null ? formats : from.getVertexFormatBindings().toArray(new VertexFormat[0]), PrimitiveTopology.TRIANGLES,
					from.pushConstantSize(), from.getSortKey());
		}
	}

	/** One of Minecraft's pipelines with another depth state, and maybe other shaders (everything else the same). */
	private static final class DepthPipeline extends RenderPipeline {
		DepthPipeline(RenderPipeline from, String path, com.mojang.renderpearl.api.pipeline.DepthStencilState depth) {
			this(from, path, depth, from.getShaders());
		}

		DepthPipeline(RenderPipeline from, String path, com.mojang.renderpearl.api.pipeline.DepthStencilState depth,
				Map<com.mojang.renderpearl.api.pipeline.ShaderType, Identifier> shaders) {
			super(CounterCraft.id(path), shaders, from.getShaderDefines(), from.getBindGroupLayouts(),
					from.getColorTargetStates().toArray(new ColorTargetState[0]), depth, from.getPolygonMode(), from.isCull(),
					from.getVertexFormatBindings().toArray(new VertexFormat[0]), from.getPrimitiveTopology(), from.pushConstantSize(), from.getSortKey());
		}
	}

	/**
	 * {@code from} drawing without writing depth (tested as before), {@code bias}: pulled toward the camera by that many
	 * depth steps (a decal on a block face; 26.3's depth is reversed, so positive pulls nearer, like vanilla's text offset).
	 */
	public static RenderPipeline noDepthWrite(RenderPipeline from, String path, float bias) {
		var d = from.getDepthStencilState();
		return new DepthPipeline(from, path, new com.mojang.renderpearl.api.pipeline.DepthStencilState(d.depthTest(), false,
				bias != 0f ? 1f : d.depthBiasScaleFactor(), bias != 0f ? bias : d.depthBiasConstant()));
	}

	/** Client init, with Iris: the twins made and handed to it as entity programs. */
	public static void init() {
		CcShaders.assignEntityPipeline(cutoutPipeline());
		CcShaders.assignEntityPipeline(gpuPipeline());
		// glowing: a pack's emissive program (CC2 Shaders: HDR, into its bloom)
		CcShaders.assignEmissivePipeline(additivePipeline());
		CcShaders.assignEntityPipeline(decalPipeline());
		CcShaders.assignEntityPipeline(smokePipeline());
		CcShaders.assignEntityPipeline(bloodPipeline());
	}

	/**
	 * The smoke pipeline with Counter-Craft 2's blood shaders (core/cc_blood: CS2's flipbook crossfade and erosion; see
	 * BloodFx). With a shader pack, the pack's entity program draws it instead.
	 */
	private static RenderPipeline bloodPipeline() {
		if (blood == null) {
			var d = RenderPipelines.ENTITY_TRANSLUCENT.getDepthStencilState();
			Identifier shader = CounterCraft.id("core/cc_blood");
			blood = new DepthPipeline(RenderPipelines.ENTITY_TRANSLUCENT, "pipeline/blood",
					new com.mojang.renderpearl.api.pipeline.DepthStencilState(d.depthTest(), false, d.depthBiasScaleFactor(), d.depthBiasConstant()),
					Map.of(com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX, shader, com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, shader));
		}
		return blood;
	}

	/** CS2's blood (see {@link #bloodPipeline}), drawn after the water (see {@link #afterTerrain}). */
	public static RenderType blood(Identifier texture) {
		return BLOOD_TYPES.computeIfAbsent(texture, t -> drawnAfterTerrain(RenderTypeAccessor.countercraft$create("countercraft_blood",
				RenderSetup.builder(bloodPipeline()).withTexture("Sampler0", t).useLightmap().useOverlay().sortOnUpload().createRenderSetup())));
	}

	private static RenderType drawnAfterTerrain(RenderType type) {
		AFTER_TERRAIN.add(type);
		return type;
	}

	/**
	 * Drawn after the translucent terrain, with the translucent particles (SubmitNodeCollectionMixin), not with the
	 * translucent entities before it: blood writes no depth, so water drawn after it covered it (and without improved
	 * transparency, after the clouds and the rain too: ClassicTransparencyMixin).
	 */
	public static boolean afterTerrain(RenderType type) {
		return AFTER_TERRAIN.contains(type);
	}

	/** Vanilla's translucent entity pipeline, no depth writes: smoke (the AWP's trail), seen through itself. */
	private static RenderPipeline smokePipeline() {
		if (smoke == null) {
			smoke = noDepthWrite(RenderPipelines.ENTITY_TRANSLUCENT, "pipeline/smoke", 0f);
		}
		return smoke;
	}

	/** Blended, lit smoke (see {@link #smokePipeline}). */
	public static RenderType smoke(Identifier texture) {
		return SMOKE_TYPES.computeIfAbsent(texture, t -> RenderTypeAccessor.countercraft$create("countercraft_smoke",
				RenderSetup.builder(smokePipeline()).withTexture("Sampler0", t).useLightmap().useOverlay().sortOnUpload().createRenderSetup()));
	}

	/**
	 * Vanilla's additive pipeline (the energy swirl's) without depth writes: muzzle flashes, sparks and tracers. Writing
	 * depth, each whole quad (its black corners too) hid what draws after it, clouds, water and particles, so the sky
	 * showed through them in a square.
	 */
	private static RenderPipeline additivePipeline() {
		if (additive == null) {
			additive = noDepthWrite(RenderPipelines.ENERGY_SWIRL, "pipeline/additive_no_depth", 0f);
		}
		return additive;
	}

	/** Vanilla's translucent entity pipeline, no depth writes, pulled in front of the face it lies on: bullet holes. */
	private static RenderPipeline decalPipeline() {
		if (decal == null) {
			decal = noDepthWrite(RenderPipelines.ENTITY_TRANSLUCENT, "pipeline/decal", 10f);
		}
		return decal;
	}

	/** Additive, full bright, no depth writes (colour carries the brightness; see {@link #additivePipeline}). */
	public static RenderType additive(Identifier texture) {
		return ADDITIVE_TYPES.computeIfAbsent(texture, t -> RenderTypeAccessor.countercraft$create("countercraft_additive",
				RenderSetup.builder(additivePipeline()).withTexture("Sampler0", t).useLightmap().useOverlay().sortOnUpload().createRenderSetup()));
	}

	/** A decal on a block face: blended, lit, drawn over the face (see {@link #decalPipeline}). */
	public static RenderType decal(Identifier texture) {
		return DECAL_TYPES.computeIfAbsent(texture, t -> RenderTypeAccessor.countercraft$create("countercraft_decal",
				RenderSetup.builder(decalPipeline()).withTexture("Sampler0", t).useLightmap().useOverlay().sortOnUpload().createRenderSetup()));
	}

	/**
	 * The same twin with vanilla's plain entity vertex layout, for Counter-Craft 2's meshes on the GPU under CC2 Shaders
	 * (GpuAgents): uploaded once in that layout, while Iris widens vanilla's entity pipelines to its own (tangents, ids).
	 */
	static RenderPipeline gpuPipeline() {
		if (gpuTriangles == null) {
			gpuTriangles = new TrianglePipeline(RenderPipelines.ENTITY_CUTOUT, "pipeline/entity_cutout_triangles_gpu",
					new VertexFormat[] {com.mojang.blaze3d.vertex.DefaultVertexFormat.ENTITY});
		}
		return gpuTriangles;
	}

	/** The triangle twin of vanilla's entity cutout pipeline (an Iris entity program under a pack). */
	static RenderPipeline cutoutPipeline() {
		if (cutoutTriangles == null) {
			cutoutTriangles = new TrianglePipeline(RenderPipelines.ENTITY_CUTOUT, "pipeline/entity_cutout_triangles", null);
		}
		return cutoutTriangles;
	}

	/**
	 * The render type for a mesh with this texture: triangles while a shader pack draws the world, else Minecraft's (and in
	 * a menu's preview, drawn after the world: as without a pack).
	 */
	public static RenderType cutout(Identifier texture) {
		if (!CcShaders.packInUse() || GpuAgents.inPip) {
			return RenderTypes.entityCutout(texture);
		}
		return CUTOUT.computeIfAbsent(texture, t -> RenderTypeAccessor.countercraft$create("countercraft_entity_cutout_triangles",
				RenderSetup.builder(cutoutPipeline()).withTexture("Sampler0", t).useLightmap().useOverlay().affectsCrumbling().createRenderSetup()));
	}
}
