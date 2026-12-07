package dev.countercraft.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.countercraft.client.hud.NameTags;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Players' name tags in CS2's style ({@link NameTags}); everything else's stays Minecraft's. */
@Mixin(EntityRenderer.class)
abstract class EntityRendererNameMixin {
	@Inject(method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V",
			at = @At("HEAD"), cancellable = true)
	private void countercraft$cs2Tag(final EntityRenderState state, final PoseStack poseStack, final SubmitNodeCollector collector,
			final CameraRenderState camera, final int offset, final CallbackInfo ci) {
		if (NameTags.submit(state, poseStack, collector, camera, offset)) {
			ci.cancel();
		}
	}
}
