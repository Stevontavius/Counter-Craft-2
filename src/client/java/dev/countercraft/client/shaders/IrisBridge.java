package dev.countercraft.client.shaders;

import dev.countercraft.CounterCraft;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.api.v0.IrisApi;

/**
 * The calls into Iris (only made when it's installed: {@link CcShaders} checks first, so this class never loads
 * without it). Iris's own config picks the pack and turns shaders on and off; a reload applies the change at once.
 */
final class IrisBridge {
	private IrisBridge() {
	}

	static void assignEntities(com.mojang.renderpearl.api.pipeline.RenderPipeline pipeline) {
		try {
			IrisApi.getInstance().assignPipeline(pipeline, net.irisshaders.iris.api.v0.IrisProgram.ENTITIES);
			// and in the sun's shadow map (agents and dropped guns cast shadows)
			IrisApi.getInstance().assignPipelineShadow(pipeline, net.irisshaders.iris.api.v0.IrisShadowProgram.SHADOW_ENTITIES);
		} catch (Throwable e) {
			CounterCraft.LOG.warn("[countercraft] pipeline not given to Iris: {}", e.toString());
		}
	}

	static void assignEmissive(com.mojang.renderpearl.api.pipeline.RenderPipeline pipeline) {
		try {
			IrisApi.getInstance().assignPipeline(pipeline, net.irisshaders.iris.api.v0.IrisProgram.EMISSIVE_ENTITIES);
		} catch (Throwable e) {
			CounterCraft.LOG.warn("[countercraft] pipeline not given to Iris: {}", e.toString());
		}
	}

	static boolean shadowPass() {
		try {
			return IrisApi.getInstance().isRenderingShadowPass();
		} catch (Throwable e) {
			return false;
		}
	}

	/** Iris is drawing the hand (its own hand pass: the bob and punch go into the projection, the items start at identity). */
	static boolean handPass() {
		try {
			return net.irisshaders.iris.pathways.HandRenderer.INSTANCE.isActive();
		} catch (Throwable e) {
			return false;
		}
	}

	static boolean packInUse() {
		try {
			return IrisApi.getInstance().isShaderPackInUse();
		} catch (Throwable e) {
			return false;
		}
	}

	static boolean ours() {
		try {
			return IrisApi.getInstance().getConfig().areShadersEnabled()
					&& CcShaders.PACK.equals(Iris.getIrisConfig().getShaderPackName().orElse(""));
		} catch (Throwable e) {
			return false;
		}
	}

	static String otherPack() {
		try {
			String name = Iris.getIrisConfig().getShaderPackName().orElse("");
			return IrisApi.getInstance().getConfig().areShadersEnabled() && !name.isEmpty() && !name.equals(CcShaders.PACK) ? name : null;
		} catch (Throwable e) {
			return null;
		}
	}

	static void enable(boolean on) {
		try {
			var config = Iris.getIrisConfig();
			if (on) {
				config.setShaderPackName(CcShaders.PACK);
			}
			config.setShadersEnabled(on);
			config.save();
			Iris.reload();
		} catch (Throwable e) {
			CounterCraft.LOG.warn("[countercraft] CC2 Shaders not switched {}: {}", on ? "on" : "off", e.toString());
		}
	}

	static void reload() {
		try {
			Iris.reload();
		} catch (Throwable e) {
			CounterCraft.LOG.warn("[countercraft] CC2 Shaders not reloaded: {}", e.toString());
		}
	}

	static String error() {
		try {
			return Iris.getStoredError().map(e -> e.getMessage() != null ? e.getMessage() : e.toString()).orElse(null);
		} catch (Throwable e) {
			return null;
		}
	}
}
