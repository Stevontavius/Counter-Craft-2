package dev.countercraft.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Without improved transparency, what's drawn after the translucent terrain (translucent particles, and Counter-Craft
 * 2's blood: SubmitNodeCollectionMixin) is drawn after the clouds and the rain too, not before them: none of it writes
 * depth where it's faint, so the clouds behind it covered it. (With improved transparency it's all sorted as one.)
 */
@Mixin(LevelRenderer.class)
abstract class ClassicTransparencyMixin {
	@WrapOperation(method = "executeClassicTransparency", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeTranslucentAfterTerrain(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
	private void countercraft$notYet(final FeatureRenderDispatcher.PreparedFrame frame, final RenderPass pass, final Operation<Void> original) {
		// (drawn at the end instead, below)
	}

	@Inject(method = "executeClassicTransparency", at = @At("RETURN"))
	private void countercraft$afterClouds(final ChunkSectionsToRender sections, final FeatureRenderDispatcher.PreparedFrame frame, final RenderPass pass,
			final CallbackInfo ci) {
		frame.executeTranslucentAfterTerrain(pass);
	}
}
