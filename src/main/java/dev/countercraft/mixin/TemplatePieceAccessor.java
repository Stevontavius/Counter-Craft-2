package dev.countercraft.mixin;

import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A structure piece's template name (an end city's "ship"): Minecraft Retakes finds its bomb site by it. */
@Mixin(TemplateStructurePiece.class)
public interface TemplatePieceAccessor {
	@Accessor("templateName")
	String countercraft$templateName();
}
