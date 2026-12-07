package dev.countercraft.client.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What a buffer draws (quads, triangles): FastMesh writes a triangle as three corners or as a quad to match. */
@Mixin(BufferBuilder.class)
public interface BufferBuilderAccessor {
	@Accessor("primitiveTopology")
	PrimitiveTopology countercraft$topology();
}
