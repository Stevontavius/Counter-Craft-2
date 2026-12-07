// GPUs were made for this shit.
package dev.countercraft.client.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.countercraft.CounterCraft;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;

/**
 * Agents, held guns, ragdolls and dropped guns drawn on the GPU. Each mesh goes to the GPU once (vanilla's ENTITY vertex
 * layout, with the bone weights in Color and the bone indices in UV1); every frame only the pose goes up: one small
 * block per drawn thing (placement, light, overlay, up to 128 bone matrices), skinned in shaders/core/agent.vsh and
 * shaded by vanilla's own entity fragment shader, or lit the CS:GO way (agent_vm.fsh: the viewmodel, and agents and
 * their guns with Agent Shaders on). The CPU skinning and vertex streaming this replaces cost about a
 * millisecond per player per frame and several megabytes of vertex data; this costs a few microseconds and 6 KB.
 *
 * <p>Frame flow: entity submits queue draws ({@link #draw}) while the level renders; once every submit is in, vanilla
 * prepares its feature frame and the blocks are written ({@link #prepare}); vanilla's solid feature pass then draws
 * them inside its own render pass ({@link #execute}), so targets, depth and ordering are exactly vanilla's.</p>
 *
 * <p>Under CC2 Shaders the same draws go through the pack: drawn with the triangle twin of vanilla's entity pipeline
 * ({@link MeshTypes}: Iris draws it with the pack's entity programs, in the world, the hand and the shadow map), the pose
 * block bound to a binding point of its own (the pack's AgentSkin block set to it in each of Iris's programs: Iris binds
 * the uniform blocks it knows to fixed points by name, and would bind over any of those), and the pack's entity and
 * shadow vertex shaders skin our meshes from it (they know them by the marker in their light coordinates, where the bone
 * indices are). So agents get the pack's sun, shade and shadows at the GPU's
 * speed. Under another shader pack, which can't skin them, the CPU path draws (the pack shades it like any entity).</p>
 *
 * <p>Off (the CPU path draws instead) when the option is off, under another shader pack, outside the level render
 * (inventory and loadout previews), or for good after anything here fails.</p>
 */
public final class GpuAgents {
	private static final int MAX_BONES = 128;
	private static final net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId GPU_TOAST =
			new net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId(10000L);
	/** std140 AgentSkin: mat4 PoseMat, ivec4 LightOverlay, vec4 LensEye, LensCenter, LensNormal, EnvUp, vec4 Bones[MAX_BONES * 3]. */
	private static final int BLOCK_BYTES = 64 + 16 + 64 + MAX_BONES * 3 * 16;
	/** Poses per pass (agents, guns, and with GPU Environment Rendering the mobs too); past it, the CPU draws the rest. */
	private static final int MAX_BLOCKS = 512;
	/** Kept for the agents when mobs fill the pass. */
	private static final int AGENT_RESERVE = 32;

	/**
	 * The pipelines by kind ({@link Block#kind}): vanilla's entity cutout with our vertex shader (0), your own first-person
	 * legs (1: nothing within {@link #LEGS_NEAR_CLIP} of the camera), an aimed scope (2: the gun behind its eyepiece glass
	 * isn't drawn, CS2's lens shows the world there), and the same three lit the CS:GO way (3-5, agent_vm.fsh).
	 */
	private static final RenderPipeline[] PIPELINES = new RenderPipeline[7];
	/** The outline kind ({@link Block#kind}): Minecraft's glow (X-Ray, the Glowing effect) in the outline pass. */
	private static final int OUTLINE = 6;
	/**
	 * This frame's outline draws (the level pass only): queued with the rest, drawn in vanilla's outline pass (after the
	 * solid one) by {@link #executeOutline}, their textures kept for it. Skinned on the CPU, the outline cost ~8 ms an agent.
	 */
	private static final List<Draw> OUTLINES = new ArrayList<>();
	private static final java.util.Map<Identifier, AbstractTexture> OUTLINE_TEXTURES = new java.util.HashMap<>();
	private static boolean outlinesPrepared;
	private static GpuBuffer OUTLINE_POSES;
	private static GpuBufferSlice OUTLINE_TRANSFORMS;
	/** The pipelines compiled once (a failure turns the GPU path off). */
	private static boolean compiled;
	/** The viewmodel's maps when a material has none (the agents' gloves and sleeves): roughness 0.85, no metal, no AO; a flat normal. */
	public static final Identifier DEFAULT_SPEC = CounterCraft.id("textures/misc/vm_default_s.png");
	public static final Identifier FLAT_NORMAL = CounterCraft.id("textures/misc/vm_flat_n.png");
	/**
	 * Your first-person legs: nothing this close to the camera is drawn (blocks). Only a safety net now: the legs are
	 * moved back so their cut-off top is never in view ({@link #legsWarp}); CS2's own near plane for its legs layer
	 * (r_csgo_firstpersonlegs_nearz_offset) cut them open and showed the inside of the body.
	 */
	public static final float LEGS_NEAR_CLIP = 0.15f;
	/**
	 * Set around the submit of your first-person legs: {lean x, lean z, feet height, top height} (AgentClient.legsWarp,
	 * camera-relative world, blocks). The vertex shaders lean them back: nothing at the feet, the whole lean at the top,
	 * growing with the square of the height between (the shins stay upright, the thighs angle back). Null: as they are.
	 */
	public static float[] legsWarp;
	private static boolean failed;
	/**
	 * Pose buffers: a pool used round-robin, one per feature pass (the level, the hand, each menu preview), so no ring
	 * rotates twice in a frame. A MappableRingBuffer's rotate waits on its oldest buffer's fence: one ring shared by the
	 * level and hand passes went round in 1.5 frames and the CPU waited on the GPU (stutter).
	 */
	private static final MappableRingBuffer[] RINGS = new MappableRingBuffer[6];
	private static int nextRing;
	/** Each pass set's pose ring this frame (see {@link #QUEUES}). */
	private static final MappableRingBuffer[] RING_NOW = new MappableRingBuffer[2];
	private static int stride;

	/** A mesh's vertices on the GPU. */
	private record Mesh(GpuBuffer buffer) {
	}

	/** A triangle list on the GPU. */
	private record Indices(GpuBuffer buffer, int count) {
	}

	/** One pose: where to write it in this frame's block buffer. */
	public static final class Block {
		final float[] pose = new float[16];
		final float[] bones;
		final int boneCount;
		final int light;
		final int overlay;
		/** First-person legs: drawn with the near clip. */
		final boolean nearClip;
		/** A lens window (skinned space): eye xyz, centre xyz, radius, axis away from the eye xyz; or null. */
		final float[] lens;
		/** Lit the CS:GO way (the viewmodel), with the world's up in this space; or null (vanilla entity shading). */
		final float[] envUp;
		/** Minecraft's glow colour (RGB) for an outline block ({@link #outlineBlock}), else 0. */
		int outlineColor;
		/** First-person legs: their {@link #legsWarp}, or null. */
		final float[] warp;
		int offset = -1;

		Block(Matrix4f pose, float[] bones, int boneCount, int light, int overlay, boolean nearClip, float[] lens, float[] envUp) {
			pose.get(this.pose);
			this.bones = bones;
			this.boneCount = boneCount;
			this.light = light;
			this.overlay = overlay;
			this.nearClip = nearClip;
			this.lens = lens;
			this.envUp = envUp;
			this.warp = nearClip && legsWarp != null ? legsWarp.clone() : null;
		}

		/** Which pipeline draws it: 0 normal, 1 legs (near clip), 2 lens window, 3 lit, 4 lit with a lens window, 5 lit legs. */
		int kind() {
			if (outlineColor != 0) {
				return OUTLINE;
			}
			return envUp != null ? (lens != null ? 4 : nearClip ? 5 : 3) : nearClip ? 1 : lens != null ? 2 : 0;
		}
	}

	private record Draw(Mesh mesh, Indices indices, Identifier texture, Block block, Identifier spec, Identifier normal) {
	}

	/**
	 * Uploaded meshes by their position array, then by their bone indices and vertex layout: the same positions can go up
	 * skinned (a viewmodel) and rigid (the gun's third-person / dropped copy, no joints), and in vanilla's entity layout or
	 * a shader pack's (Iris widens the entity layout while a pack draws the level); those are different vertex buffers.
	 */
	private static final Map<float[], Map<MeshKey, Mesh>> MESHES = new IdentityHashMap<>();

	/** A mesh's bone indices (by identity, or {@link #RIGID}) and the vertex layout it went up in. */
	private record MeshKey(Object joints, com.mojang.renderpearl.api.vertex.VertexFormat format) {
	}
	private static final Object RIGID = new Object();
	private static final Map<int[], Indices> INDICES = new IdentityHashMap<>();
	/**
	 * The queued parts, their poses and whether they're prepared: one set for a shader pack's shadow pass, one for
	 * everything else. Iris draws its shadow map in the middle of the level's frame, between the level's submits and its
	 * draws; a single queue would go into the shadow map and leave the world empty.
	 */
	@SuppressWarnings("unchecked")
	private static final List<Draw>[] QUEUES = new List[] {new ArrayList<Draw>(), new ArrayList<Draw>()};
	@SuppressWarnings("unchecked")
	private static final List<Block>[] BLOCK_LISTS = new List[] {new ArrayList<Block>(), new ArrayList<Block>()};
	private static final boolean[] PREPARED = new boolean[2];

	/** Which set this moment's submits, prepare and draws use: 1 in a shader pack's shadow pass, else 0. */
	private static int pass() {
		return dev.countercraft.client.shaders.CcShaders.shadowPass() ? 1 : 0;
	}
	private static final GpuBufferSlice[] TRANSFORMS = new GpuBufferSlice[2];
	/** This frame's textures, loaded before the pass opens (loading one inside a render pass isn't allowed). */
	@SuppressWarnings("unchecked")
	private static final Map<Identifier, AbstractTexture>[] TEXTURE_MAPS = new Map[] {new java.util.HashMap<>(), new java.util.HashMap<>()};

	private GpuAgents() {
	}

	/**
	 * In GameRenderer.renderItemInHand (the first-person viewmodel's own pass, after the level: vanilla clears
	 * isRenderingLevel before it, but the pass prepares and runs its features the same way).
	 */
	public static boolean inHand;

	/** In a menu's agent preview (AgentPip): a picture-in-picture pass, prepared and run like the level's. */
	public static boolean inPip;

	private static boolean inPass() {
		return RenderSystem.isRenderingLevel || inHand || inPip;
	}

	/**
	 * A shader pack draws this pass: the world and the hand while one is in use. Not a menu's preview (inPip): that's
	 * drawn after the world, where Iris leaves pipelines to their own shaders, so it draws as without a pack (the pack's
	 * path there left the inventory's and the HUD's paperdoll empty).
	 */
	private static boolean packPass() {
		return dev.countercraft.client.shaders.CcShaders.packInUse() && !inPip;
	}

	/** Whether this submit should go through the GPU (else the caller draws on the CPU as before). */
	public static boolean active() {
		return dev.countercraft.client.options.CcOptions.gpuAgents() && ready(0);
	}

	/** As {@link #active}, for a mob (GPU Environment Rendering, its own option): room is kept for the agents. */
	public static boolean activeForMobs() {
		return ready(AGENT_RESERVE);
	}

	/** Whether GPU drawing broke for good this session (a shader that didn't compile, a failed draw). */
	public static boolean failed() {
		return failed;
	}

	private static boolean ready(int reserve) {
		if (failed || !inPass() || BLOCK_LISTS[pass()].size() >= MAX_BLOCKS - reserve) {
			return false;
		}
		if (packPass() && !dev.countercraft.client.shaders.CcShaders.enabled()) {
			return false; // another shader pack: the CPU path, which it shades like any entity (only CC2 Shaders skins our meshes)
		}
		if (!compiled) {
			try {
				for (int kind = 0; kind < PIPELINES.length; kind++) {
					if (RenderSystem.getCompiledPipelineNullable(pipeline(kind)) == null) {
						fail("the agent shader didn't compile", null);
						return false;
					}
				}
			} catch (Throwable t) {
				fail("the agent shader didn't compile", t);
				return false;
			}
			compiled = true;
		}
		return true;
	}

	private static RenderPipeline pipeline(int kind) {
		if (PIPELINES[kind] != null) {
			return PIPELINES[kind];
		}
		boolean lit = kind >= 3 && kind != OUTLINE;
		boolean legs = kind == 1 || kind == 5;
		boolean lens = kind == 2 || kind == 4;
		boolean outline = kind == OUTLINE;
		var b = RenderPipeline.builder()
				.withBindGroupLayout(BindGroupLayouts.GLOBALS)
				.withBindGroupLayout(BindGroupLayouts.PROJECTION)
				.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
				.withBindGroupLayout(BindGroupLayouts.FOG)
				.withBindGroupLayout(BindGroupLayouts.LIGHTING)
				.withBindGroupLayout(BindGroupLayouts.SAMPLER0)
				.withBindGroupLayout(BindGroupLayouts.SAMPLER2)
				.withBindGroupLayout(BindGroupLayouts.SAMPLER1)
				.withBindGroupLayout(BindGroupLayout.builder().withUniform("AgentSkin", UniformType.UNIFORM_BUFFER).build());
		if (lit) {
			b.withBindGroupLayout(BindGroupLayout.builder().withUniform("SpecSampler", UniformType.COMBINED_IMAGE_SAMPLER)
					.withUniform("NormalSampler", UniformType.COMBINED_IMAGE_SAMPLER).build());
		}
		String name = outline ? "pipeline/agent_outline" : (lit ? "pipeline/agent_vm" : "pipeline/agent") + (lens ? "_lens" : legs ? "_legs" : "");
		b.withLocation(CounterCraft.id(name))
				.withVertexShader(CounterCraft.id("core/agent"))
				// vanilla's own entity fragment shader, or ours (agent_legs.fsh: the same with the legs' near clip, the lens
				// window, the pack's light); the lit ones agent_vm.fsh; the outline agent_outline.fsh (the glow's colour)
				.withFragmentShader(outline ? CounterCraft.id("core/agent_outline") : lit ? CounterCraft.id("core/agent_vm")
						: legs || lens ? CounterCraft.id("core/agent_legs") : Identifier.withDefaultNamespace("core/entity"))
				.withVertexBinding(0, DefaultVertexFormat.ENTITY)
				.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
				.withDepthStencilState(DepthStencilState.DEFAULT)
				.withCull(false)
				.withColorTargetState(ColorTargetState.DEFAULT);
		if (outline) {
			// no depth test: the glow shows through walls (X-Ray), and with a shader pack the outline pass carries the
			// scene's depth (jittered by its anti-aliasing), which hid the outline behind the agent it outlines
			b.withDepthStencilState(java.util.Optional.empty());
		}
		if (!lit && !outline) {
			// vanilla's ENTITY_CUTOUT: the entity snippet, PER_FACE_LIGHTING, no culling, alpha cutout 0.1
			b.withShaderDefine("ALPHA_CUTOUT", 0.1f).withShaderDefine("PER_FACE_LIGHTING");
		}
		if (legs) {
			b.withShaderDefine("NEAR_CLIP", LEGS_NEAR_CLIP);
		}
		if (lens) {
			b.withShaderDefine("LENS");
		}
		PIPELINES[kind] = b.build();
		return PIPELINES[kind];
	}

	private static void fail(String why, Throwable t) {
		if (!failed) {
			failed = true;
			CounterCraft.LOG.warn("[countercraft] GPU agent rendering off ({}): players draw on the CPU", why, t);
			// tell the player (the Video tab's warning promises it); a toast, next frame (this may be mid render pass)
			Minecraft mc = Minecraft.getInstance();
			mc.execute(() -> net.minecraft.client.gui.components.toasts.SystemToast.add(mc.gui.toastManager(), GPU_TOAST,
					net.minecraft.network.chat.Component.literal("GPU rendering unavailable"),
					net.minecraft.network.chat.Component.literal("Switched to CPU rendering: " + why)));
		}
		for (int i = 0; i < 2; i++) {
			QUEUES[i].clear();
			BLOCK_LISTS[i].clear();
		}
		OUTLINES.clear();
		outlinesPrepared = false;
	}

	/** A pose for this frame: {@code pose} (mesh space to camera-relative world), {@code bones} 3x4 row-major each. */
	public static Block block(Matrix4f pose, float[] bones, int boneCount, int light, int overlay) {
		return block(pose, bones, boneCount, light, overlay, false);
	}

	/** As above; {@code nearClip}: your own first-person legs (see {@link #LEGS_NEAR_CLIP}). */
	public static Block block(Matrix4f pose, float[] bones, int boneCount, int light, int overlay, boolean nearClip) {
		return block(pose, bones, boneCount, light, overlay, nearClip, null);
	}

	/** As above, with a scope's lens window (see {@link Block#lens}). */
	public static Block block(Matrix4f pose, float[] bones, int boneCount, int light, int overlay, boolean nearClip, float[] lens) {
		return block(pose, bones, boneCount, light, overlay, nearClip, lens, null);
	}

	/** As above, lit the CS:GO way ({@link Block#envUp}: the world's up in the pose's output space; null: vanilla shading). */
	public static Block block(Matrix4f pose, float[] bones, int boneCount, int light, int overlay, boolean nearClip, float[] lens, float[] envUp) {
		if (boneCount > MAX_BONES) {
			return null;
		}
		Block b = new Block(pose, bones.clone(), boneCount, light, overlay, nearClip, lens == null ? null : lens.clone(), envUp);
		BLOCK_LISTS[pass()].add(b);
		return b;
	}

	/**
	 * The outline of what's drawn with {@code of} (the same pose and bones), in Minecraft's glow colour {@code argb}: its
	 * parts are queued again with this block ({@link #draw}) and drawn in the outline pass. Null where there's none.
	 */
	public static Block outlineBlock(Block of, int argb) {
		if (of == null || argb == 0 || pass() != 0) {
			return null;
		}
		Block b = new Block(new Matrix4f().set(of.pose), of.bones, of.boneCount, 0, 0, false, null, null);
		b.outlineColor = argb & 0xFFFFFF | 0x1000000; // (never 0: black is a colour too)
		BLOCK_LISTS[pass()].add(b);
		return b;
	}

	/** This frame has outlines to draw (vanilla only runs its outline pass when something has one). */
	public static boolean hasOutlines() {
		return outlinesPrepared && !OUTLINES.isEmpty();
	}

	/** Queue one mesh part: its vertices (by their position array), its triangles, its texture, with a pose. */
	public static void draw(float[] pos, float[] nrm, float[] uv, byte[] joints, byte[] weights, int vertexCount, int[] idx, Identifier texture,
			Block block) {
		draw(pos, nrm, uv, joints, weights, vertexCount, idx, texture, block, null, null);
	}

	/** As above, with the lit shader's roughness / metal / AO and normal maps (null: the defaults). */
	public static void draw(float[] pos, float[] nrm, float[] uv, byte[] joints, byte[] weights, int vertexCount, int[] idx, Identifier texture,
			Block block, Identifier spec, Identifier normal) {
		if (block == null || idx.length == 0 || failed) {
			return;
		}
		try {
			// (an outline: in the layout its own pipeline compiled with, which isn't the pack's when the pack draws the rest)
			var format = block.kind() == OUTLINE ? pipelineFormat(pipeline(OUTLINE)) : meshFormat();
			Mesh mesh = MESHES.computeIfAbsent(pos, k -> new java.util.HashMap<>())
					.computeIfAbsent(new MeshKey(joints == null || weights == null ? RIGID : joints, format),
							k -> upload(pos, nrm, uv, joints, weights, vertexCount, format));
			Indices ind = INDICES.computeIfAbsent(idx, GpuAgents::uploadIndices);
			(block.kind() == OUTLINE ? OUTLINES : QUEUES[pass()]).add(new Draw(mesh, ind, texture, block, spec != null ? spec : DEFAULT_SPEC,
					normal != null ? normal : FLAT_NORMAL));
		} catch (Throwable t) {
			fail("a mesh couldn't be uploaded", t);
		}
	}

	/**
	 * The vertex layout our meshes go up in now: vanilla's entity layout, or under CC2 Shaders the one Iris draws our
	 * pipeline with (it widens the entity layout with its own attributes while a pack draws the level).
	 */
	private static com.mojang.renderpearl.api.vertex.VertexFormat meshFormat() {
		if (packPass()
				&& RenderSystem.getCompiledPipelineNullable(MeshTypes.gpuPipeline()) instanceof com.mojang.renderpearl.frontend.FrontendRenderPipeline f
				&& !f.vertexFormats().isEmpty()) {
			return f.vertexFormats().getFirst();
		}
		return DefaultVertexFormat.ENTITY;
	}

	/** The vertex layout a pipeline compiled with (Iris may have widened it), or vanilla's entity layout. */
	private static com.mojang.renderpearl.api.vertex.VertexFormat pipelineFormat(RenderPipeline p) {
		return RenderSystem.getCompiledPipelineNullable(p) instanceof com.mojang.renderpearl.frontend.FrontendRenderPipeline f && !f.vertexFormats().isEmpty()
				? f.vertexFormats().getFirst() : DefaultVertexFormat.ENTITY;
	}

	private static int offset(com.mojang.renderpearl.api.vertex.VertexFormat format, String element) {
		return format.contains(element) ? format.getElement(element).offset() : -1;
	}

	/**
	 * A mesh's vertices in this layout, element by element (vanilla's entity elements; any others, a pack's, zero): the
	 * position, the bone weights in Color, the UV, nothing in UV1 (the overlay comes per draw), the bone indices in UV2 (7
	 * bits each, MAX_BONES 128, the top bit set: no vanilla light coordinate is negative, so CC2 Shaders' entity programs
	 * know our meshes by it; the light comes per draw), the normal.
	 */
	private static Mesh upload(float[] pos, float[] nrm, float[] uv, byte[] joints, byte[] weights, int n,
			com.mojang.renderpearl.api.vertex.VertexFormat format) {
		int stride = format.getVertexSize();
		int oPos = offset(format, "Position");
		int oColor = offset(format, "Color");
		int oUv = offset(format, "UV0");
		int oUv1 = offset(format, "UV1");
		int oUv2 = offset(format, "UV2");
		int oNormal = offset(format, "Normal");
		// a GC-managed direct buffer (zeroed): the backend may copy it after this returns
		ByteBuffer b = ByteBuffer.allocateDirect(n * stride).order(ByteOrder.nativeOrder());
		for (int v = 0; v < n; v++) {
			int at = v * stride;
			if (oPos >= 0) {
				b.putFloat(at + oPos, pos[v * 3]).putFloat(at + oPos + 4, pos[v * 3 + 1]).putFloat(at + oPos + 8, pos[v * 3 + 2]);
			}
			if (oColor >= 0) {
				for (int k = 0; k < 4; k++) {
					b.put(at + oColor + k, weights != null ? weights[v * 4 + k] : (byte) (k == 0 ? 255 : 0)); // rigid: all on bone 0
				}
			}
			if (oUv >= 0) {
				b.putFloat(at + oUv, uv[v * 2]).putFloat(at + oUv + 4, uv[v * 2 + 1]);
			}
			if (oUv1 >= 0) {
				b.putShort(at + oUv1, (short) 0).putShort(at + oUv1 + 2, (short) 0);
			}
			if (oUv2 >= 0) {
				int b0 = joints != null ? Byte.toUnsignedInt(joints[v * 4]) : 0;
				int b1 = joints != null ? Byte.toUnsignedInt(joints[v * 4 + 1]) : 0;
				int b2 = joints != null ? Byte.toUnsignedInt(joints[v * 4 + 2]) : 0;
				int b3 = joints != null ? Byte.toUnsignedInt(joints[v * 4 + 3]) : 0;
				b.putShort(at + oUv2, (short) (0x8000 | b0 & 127 | (b1 & 127) << 7)).putShort(at + oUv2 + 2, (short) (b2 & 127 | (b3 & 127) << 7));
			}
			if (oNormal >= 0) {
				b.put(at + oNormal, snorm(nrm[v * 3])).put(at + oNormal + 1, snorm(nrm[v * 3 + 1])).put(at + oNormal + 2, snorm(nrm[v * 3 + 2]));
			}
		}
		return new Mesh(RenderSystem.getDevice().createBuffer(() -> "countercraft agent mesh", GpuBuffer.USAGE_VERTEX, b));
	}

	private static Indices uploadIndices(int[] idx) {
		ByteBuffer b = ByteBuffer.allocateDirect(idx.length * 4).order(ByteOrder.nativeOrder());
		b.asIntBuffer().put(idx);
		return new Indices(RenderSystem.getDevice().createBuffer(() -> "countercraft agent indices", GpuBuffer.USAGE_INDEX, b), idx.length);
	}

	private static byte snorm(float f) {
		return (byte) Math.round(Math.max(-1f, Math.min(1f, f)) * 127f);
	}

	/** Vanilla prepared its feature frame (every submit is in): write this frame's poses, before any pass opens. */
	public static void prepare() {
		PREPARED[pass()] = false;
		if (QUEUES[pass()].isEmpty() || failed || !inPass()) {
			QUEUES[pass()].clear();
			BLOCK_LISTS[pass()].clear();
			return;
		}
		try {
			int slot = nextRing;
			nextRing = (nextRing + 1) % RINGS.length;
			if (RINGS[slot] == null) {
				int align = Math.max(16, RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment());
				stride = (BLOCK_BYTES + align - 1) / align * align;
				RINGS[slot] = new MappableRingBuffer(() -> "countercraft agent poses", GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, stride * MAX_BLOCKS);
			}
			RING_NOW[pass()] = RINGS[slot];
			RING_NOW[pass()].rotate();
			try (GpuBufferSlice.MappedView view = RING_NOW[pass()].currentBuffer().map(false, true)) {
				ByteBuffer data = view.data().order(ByteOrder.nativeOrder());
				for (int i = 0; i < BLOCK_LISTS[pass()].size(); i++) {
					Block b = BLOCK_LISTS[pass()].get(i);
					b.offset = i * stride;
					data.position(b.offset);
					for (float f : b.pose) {
						data.putFloat(f);
					}
					data.putInt(b.light & 0xFFFF).putInt(b.light >>> 16 & 0xFFFF).putInt(b.overlay & 0xFFFF).putInt(b.overlay >>> 16 & 0xFFFF);
					float[] l = b.lens;
					// LensEye.w: the legs' near clip (CC2 Shaders' entity program reads it; our own shaders have it as a define)
					float near = b.nearClip ? LEGS_NEAR_CLIP : 0f;
					if (l != null) {
						data.putFloat(l[0]).putFloat(l[1]).putFloat(l[2]).putFloat(near);
						data.putFloat(l[3]).putFloat(l[4]).putFloat(l[5]).putFloat(l[6]);
						data.putFloat(l[7]).putFloat(l[8]).putFloat(l[9]).putFloat(1f);
					} else if (b.warp != null) {
						// the legs' lean: LensCenter = lean x, z, feet height, top height; LensNormal.w -1 marks it
						data.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(near);
						data.putFloat(b.warp[0]).putFloat(b.warp[1]).putFloat(b.warp[2]).putFloat(b.warp[3]);
						data.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(-1f);
					} else {
						data.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(near);
						for (int k = 0; k < 8; k++) {
							data.putFloat(0f);
						}
					}
					float[] up = b.envUp;
					if (b.outlineColor != 0) {
						// an outline's EnvUp: its glow colour (agent_outline.fsh)
						int c = b.outlineColor;
						data.putFloat((c >> 16 & 255) / 255f).putFloat((c >> 8 & 255) / 255f).putFloat((c & 255) / 255f).putFloat(1f);
					} else {
						// w: the Pearlescence slider (agent_vm.fsh: Printstream's sheen, where a finish's spec map has it)
						data.putFloat(up != null ? up[0] : 0f).putFloat(up != null ? up[1] : 1f).putFloat(up != null ? up[2] : 0f)
								.putFloat(dev.countercraft.client.options.CcOptions.pearlescence());
					}
					for (int k = 0; k < b.boneCount * 12; k++) {
						data.putFloat(b.bones[k]);
					}
				}
			}
			// textures stream in off the render thread (TextureStream): a part whose texture isn't up yet waits a few
			// frames; a missing roughness / normal map draws with the defaults meanwhile
			TEXTURE_MAPS[pass()].clear();
			var tm = Minecraft.getInstance().getTextureManager();
			TEXTURE_MAPS[pass()].put(DEFAULT_SPEC, tm.getTexture(DEFAULT_SPEC));
			TEXTURE_MAPS[pass()].put(FLAT_NORMAL, tm.getTexture(FLAT_NORMAL));
			for (int i = 0; i < QUEUES[pass()].size(); i++) {
				Draw d = QUEUES[pass()].get(i);
				if (!TEXTURE_MAPS[pass()].containsKey(d.texture())) {
					AbstractTexture t = TextureStream.get(d.texture());
					if (t != null) {
						TEXTURE_MAPS[pass()].put(d.texture(), t);
					}
				}
				if (d.block().envUp != null) {
					Identifier sp = ready(d.spec()) ? d.spec() : DEFAULT_SPEC;
					Identifier nm = ready(d.normal()) ? d.normal() : FLAT_NORMAL;
					if (sp != d.spec() || nm != d.normal()) {
						QUEUES[pass()].set(i, new Draw(d.mesh(), d.indices(), d.texture(), d.block(), sp, nm));
					}
				}
			}
			QUEUES[pass()].removeIf(d -> !TEXTURE_MAPS[pass()].containsKey(d.texture()));
			TRANSFORMS[pass()] = RenderSystem.getDynamicUniforms().writeTransform(RenderSystem.getModelViewMatrixCopy());
			if (pass() == 0 && !outlinesPrepared && !OUTLINES.isEmpty()) {
				// the outlines (once a frame, with the level: under a shader pack a later preparation, the hand's, rotates
				// the pose ring and rewrites the transforms): their textures (whose alpha cuts the outline as the draw's
				// does), the poses and the transforms, kept for the outline pass after the solid one
				OUTLINE_TEXTURES.clear();
				for (Draw d : OUTLINES) {
					AbstractTexture t = TEXTURE_MAPS[0].get(d.texture());
					if (t != null) {
						OUTLINE_TEXTURES.put(d.texture(), t);
					}
				}
				OUTLINES.removeIf(d -> !OUTLINE_TEXTURES.containsKey(d.texture()));
				OUTLINE_POSES = RING_NOW[0].currentBuffer();
				OUTLINE_TRANSFORMS = TRANSFORMS[0];
				outlinesPrepared = !OUTLINES.isEmpty();
			}
			PREPARED[pass()] = true;
		} catch (Throwable t) {
			fail("the poses couldn't be written", t);
		}
	}

	private static boolean ready(Identifier id) {
		if (TEXTURE_MAPS[pass()].containsKey(id)) {
			return true;
		}
		AbstractTexture t = TextureStream.get(id);
		if (t != null) {
			TEXTURE_MAPS[pass()].put(id, t);
		}
		return t != null;
	}

	/** Vanilla's solid feature pass, after its own draws: draw the queue in it. */
	public static void execute(RenderPass pass) {
		if (!PREPARED[pass()] || QUEUES[pass()].isEmpty()) {
			return;
		}
		PREPARED[pass()] = false;
		if (packPass()) {
			executePack(pass);
			return;
		}
		boolean group = false;
		try {
			Minecraft mc = Minecraft.getInstance();
			pass.pushDebugGroup(() -> "countercraft agents");
			group = true;
			GpuBuffer poses = RING_NOW[pass()].currentBuffer();
			var linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			// everything else first, then your own legs with the near clip, then an aimed scope with its lens window, then
			// the lit ones (with and without a lens window, your own lit legs)
			var repeat = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR, true); // (between mip levels: TextureStream)
			for (int kind = 0; kind < 6; kind++) {
				final int k = kind;
				if (QUEUES[pass()].stream().noneMatch(d -> d.block().kind() == k)) {
					continue;
				}
				// looked up each frame (a cache hit): a resource reload compiles the shaders again and frees the old
				// pipelines, and drawing with a freed one crashed the graphics driver
				var cp = RenderSystem.getCompiledPipelineNullable(pipeline(kind));
				if (cp == null) {
					continue;
				}
				pass.setPipeline(cp);
				RenderSystem.bindDefaultUniforms(pass);
				pass.setUniform("DynamicTransforms", TRANSFORMS[pass()]);
				pass.setUniform("Sampler1", mc.gameRenderer.overlayTexture().getTextureView(), linear);
				pass.setUniform("Sampler2", mc.gameRenderer.lightmap(), linear);
				Identifier boundTexture = null;
				Identifier boundSpec = null;
				Identifier boundNormal = null;
				Block boundBlock = null;
				boolean lit = kind >= 3;
				for (Draw d : QUEUES[pass()]) {
					if (d.block().kind() != kind) {
						continue;
					}
					if (d.texture() != boundTexture) {
						AbstractTexture tex = TEXTURE_MAPS[pass()].get(d.texture());
						// lit, the albedo is sampled smoothly too (the viewmodel close up showed texels as blocks)
						pass.setUniform("Sampler0", tex.getTextureView(), lit ? repeat : tex.getSampler());
						boundTexture = d.texture();
					}
					if (lit && d.spec() != boundSpec) {
						pass.setUniform("SpecSampler", TEXTURE_MAPS[pass()].get(d.spec()).getTextureView(), repeat);
						boundSpec = d.spec();
					}
					if (lit && d.normal() != boundNormal) {
						pass.setUniform("NormalSampler", TEXTURE_MAPS[pass()].get(d.normal()).getTextureView(), repeat);
						boundNormal = d.normal();
					}
					if (d.block() != boundBlock) {
						pass.setUniform("AgentSkin", poses.slice(d.block().offset, BLOCK_BYTES));
						boundBlock = d.block();
					}
					pass.setVertexBuffer(0, d.mesh().buffer().slice());
					pass.setIndexBuffer(d.indices().buffer(), IndexType.INT);
					pass.drawIndexed(d.indices().count(), 1, 0, 0, 0);
				}
			}
		} catch (Throwable t) {
			fail("drawing failed", t);
		} finally {
			if (group) {
				pass.popDebugGroup(); // even after a failure: the pass must close clean
			}
			QUEUES[pass()].clear();
			BLOCK_LISTS[pass()].clear();
			TEXTURE_MAPS[pass()].clear();
		}
	}

	/**
	 * Vanilla's outline pass (after the solid one): this frame's outlines ({@link #outlineBlock}) into Minecraft's glow
	 * target, skinned here on the GPU like the rest (with or without a shader pack: the glow is vanilla's either way).
	 */
	public static void executeOutline(RenderPass pass) {
		if (!outlinesPrepared || OUTLINES.isEmpty() || OUTLINE_POSES == null) {
			OUTLINES.clear();
			outlinesPrepared = false;
			return;
		}
		boolean group = false;
		try {
			Minecraft mc = Minecraft.getInstance();
			var cp = RenderSystem.getCompiledPipelineNullable(pipeline(OUTLINE));
			if (cp == null) {
				return;
			}
			pass.pushDebugGroup(() -> "countercraft agent outlines");
			group = true;
			GpuBuffer poses = OUTLINE_POSES;
			var linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			pass.setPipeline(cp);
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("DynamicTransforms", OUTLINE_TRANSFORMS);
			pass.setUniform("Sampler1", mc.gameRenderer.overlayTexture().getTextureView(), linear);
			pass.setUniform("Sampler2", mc.gameRenderer.lightmap(), linear);
			Identifier boundTexture = null;
			Block boundBlock = null;
			for (Draw d : OUTLINES) {
				if (d.texture() != boundTexture) {
					AbstractTexture tex = OUTLINE_TEXTURES.get(d.texture());
					pass.setUniform("Sampler0", tex.getTextureView(), tex.getSampler());
					boundTexture = d.texture();
				}
				if (d.block() != boundBlock) {
					pass.setUniform("AgentSkin", poses.slice(d.block().offset, BLOCK_BYTES));
					boundBlock = d.block();
				}
				pass.setVertexBuffer(0, d.mesh().buffer().slice());
				pass.setIndexBuffer(d.indices().buffer(), IndexType.INT);
				pass.drawIndexed(d.indices().count(), 1, 0, 0, 0);
			}
		} catch (Throwable t) {
			fail("drawing outlines failed", t);
		} finally {
			if (group) {
				pass.popDebugGroup();
			}
			OUTLINES.clear();
			OUTLINE_TEXTURES.clear();
			outlinesPrepared = false;
		}
	}

	/** Iris programs whose AgentSkin block is set to {@link #POSE_BINDING} (by GL program id: a pack reload makes new ones). */
	/**
	 * Pack programs already given their blocks and samplers: the program objects themselves (weakly), not their GL ids,
	 * which a new pipeline (another dimension, a reload) reuses for programs that haven't been.
	 */
	private static final java.util.Set<Object> BOUND_PROGRAMS = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
	/** The uniform-buffer binding point the pose block goes to under CC2 Shaders: one nothing else uses (Iris's are 0-7). */
	private static final int POSE_BINDING = 12;

	/**
	 * Under CC2 Shaders: every queued part with the pack's entity program (Iris's, through {@link MeshTypes}' triangle
	 * pipeline), its pose block on {@link #POSE_BINDING} (bound here, straight before the draw: the GL backend draws as it's
	 * told). The pack skins, lights and shadows them (and clips the legs, cuts the lens window) itself.
	 */
	private static void executePack(RenderPass pass) {
		boolean group = false;
		try {
			Minecraft mc = Minecraft.getInstance();
			var cp = RenderSystem.getCompiledPipelineNullable(MeshTypes.gpuPipeline());
			if (cp == null) {
				return;
			}
			pass.pushDebugGroup(() -> "countercraft agents (CC2 Shaders)");
			group = true;
			bindPoseSlot(cp);
			pass.setPipeline(cp);
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("DynamicTransforms", TRANSFORMS[pass()]);
			var linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
			pass.setUniform("Sampler1", mc.gameRenderer.overlayTexture().getTextureView(), linear);
			pass.setUniform("Sampler2", mc.gameRenderer.lightmap(), linear);
			GpuBuffer poses = RING_NOW[pass()].currentBuffer();
			if (!(poses instanceof com.mojang.renderpearl.backend.opengl.GlBuffer gl)) {
				fail("CC2 Shaders needs OpenGL", null);
				return;
			}
			Identifier boundTexture = null;
			int boundSpec = -1;
			int boundNormal = -1;
			// the CS2 material's maps for the pack's own CS:GO-style shading (reflections, highlights, normal maps,
			// pearlescence): on texture units of their own, beside Iris's, with a repeating linear sampler
			int sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR, true) instanceof com.mojang.renderpearl.backend.opengl.GlSampler gs
					? gs.getId() : 0;
			org.lwjgl.opengl.GL33C.glBindSampler(SPEC_UNIT, sampler);
			org.lwjgl.opengl.GL33C.glBindSampler(NORMAL_UNIT, sampler);
			for (Draw d : QUEUES[pass()]) {
				if (d.texture() != boundTexture) {
					AbstractTexture tex = TEXTURE_MAPS[pass()].get(d.texture());
					pass.setUniform("Sampler0", tex.getTextureView(), tex.getSampler());
					boundTexture = d.texture();
				}
				// (Viewmodel / Agent Shaders off: the plain defaults, so the pack shades it plainly too)
				boolean lit = d.block().envUp != null;
				int spec = glTexture(TEXTURE_MAPS[pass()].get(lit ? d.spec() : DEFAULT_SPEC), TEXTURE_MAPS[pass()].get(DEFAULT_SPEC));
				int normal = glTexture(TEXTURE_MAPS[pass()].get(lit ? d.normal() : FLAT_NORMAL), TEXTURE_MAPS[pass()].get(FLAT_NORMAL));
				if (spec != boundSpec) {
					bindUnit(SPEC_UNIT, spec);
					boundSpec = spec;
				}
				if (normal != boundNormal) {
					bindUnit(NORMAL_UNIT, normal);
					boundNormal = normal;
				}
				org.lwjgl.opengl.GL33C.glBindBufferRange(org.lwjgl.opengl.GL33C.GL_UNIFORM_BUFFER, POSE_BINDING, gl.handle(), d.block().offset,
						BLOCK_BYTES);
				pass.setVertexBuffer(0, d.mesh().buffer().slice());
				pass.setIndexBuffer(d.indices().buffer(), IndexType.INT);
				pass.drawIndexed(d.indices().count(), 1, 0, 0, 0);
			}
		} catch (Throwable t) {
			fail("drawing failed under CC2 Shaders", t);
		} finally {
			if (group) {
				pass.popDebugGroup();
			}
			QUEUES[pass()].clear();
			BLOCK_LISTS[pass()].clear();
			TEXTURE_MAPS[pass()].clear();
		}
	}

	/** Texture units for the pack's material maps (cc_spec, cc_normal): past Iris's, within GL 3.3's guaranteed 48. */
	private static final int SPEC_UNIT = 40;
	private static final int NORMAL_UNIT = 41;

	private static int glTexture(AbstractTexture t, AbstractTexture fallback) {
		AbstractTexture use = t != null ? t : fallback;
		return use != null && use.getTextureView() instanceof com.mojang.renderpearl.backend.opengl.GlTextureView v ? v.glId() : 0;
	}

	/** A texture on a unit without touching the active unit Minecraft's GL state tracks. */
	public static void bindUnit(int unit, int texture) {
		if (org.lwjgl.opengl.GL.getCapabilities().OpenGL45) {
			org.lwjgl.opengl.GL45C.glBindTextureUnit(unit, texture);
			return;
		}
		int active = org.lwjgl.opengl.GL33C.glGetInteger(org.lwjgl.opengl.GL33C.GL_ACTIVE_TEXTURE);
		org.lwjgl.opengl.GL33C.glActiveTexture(org.lwjgl.opengl.GL33C.GL_TEXTURE0 + unit);
		org.lwjgl.opengl.GL33C.glBindTexture(org.lwjgl.opengl.GL33C.GL_TEXTURE_2D, texture);
		org.lwjgl.opengl.GL33C.glActiveTexture(active);
	}

	/** A sampler uniform of a pack program set to a unit (without binding the program, which Minecraft tracks). */
	public static void samplerUnit(int program, String name, int unit) {
		int loc = org.lwjgl.opengl.GL33C.glGetUniformLocation(program, name);
		if (loc < 0) {
			return;
		}
		if (org.lwjgl.opengl.GL.getCapabilities().OpenGL41) {
			org.lwjgl.opengl.GL41C.glProgramUniform1i(program, loc, unit);
			return;
		}
		int current = org.lwjgl.opengl.GL33C.glGetInteger(org.lwjgl.opengl.GL33C.GL_CURRENT_PROGRAM);
		org.lwjgl.opengl.GL33C.glUseProgram(program);
		org.lwjgl.opengl.GL33C.glUniform1i(loc, unit);
		org.lwjgl.opengl.GL33C.glUseProgram(current);
	}

	/** The pack program behind this pipeline: its AgentSkin block on {@link #POSE_BINDING} (once per program). */
	private static void bindPoseSlot(com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline cp) {
		if (!(cp instanceof com.mojang.renderpearl.frontend.FrontendRenderPipeline f)
				|| !(f.backendRenderPipeline() instanceof com.mojang.renderpearl.backend.opengl.GlRenderPipeline gl)) {
			return;
		}
		var program = gl.program();
		int id = program.getProgramId();
		if (!BOUND_PROGRAMS.add(program)) {
			return;
		}
		int block = org.lwjgl.opengl.GL33C.glGetUniformBlockIndex(id, "AgentSkin");
		if (block < 0) {
			CounterCraft.LOG.warn("[countercraft] CC2 Shaders' program {} has no AgentSkin block", program.getDebugLabel());
			return;
		}
		org.lwjgl.opengl.GL33C.glUniformBlockBinding(id, block, POSE_BINDING);
		samplerUnit(id, "cc_spec", SPEC_UNIT);
		samplerUnit(id, "cc_normal", NORMAL_UNIT);
	}

	/** Resources reloaded (new meshes) or the game is closing: free the GPU copies. */
	public static void clear() {
		for (Map<MeshKey, Mesh> byJoints : MESHES.values()) {
			for (Mesh m : byJoints.values()) {
				m.buffer().close();
			}
		}
		for (Indices i : INDICES.values()) {
			i.buffer().close();
		}
		MESHES.clear();
		INDICES.clear();
		for (int i = 0; i < 2; i++) {
			QUEUES[i].clear();
			BLOCK_LISTS[i].clear();
		}
	}
}
