package dev.countercraft.client.mixin;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** GPU Environment Rendering reads a render type's texture. */
@Mixin(RenderType.class)
public interface RenderTypeAccessor {
	@Accessor("state")
	RenderSetup countercraft$state();

	/** A new render type (MeshTypes' triangle twin of entityCutout). */
	@org.spongepowered.asm.mixin.gen.Invoker("create")
	static RenderType countercraft$create(String name, RenderSetup setup) {
		throw new AssertionError();
	}
}
