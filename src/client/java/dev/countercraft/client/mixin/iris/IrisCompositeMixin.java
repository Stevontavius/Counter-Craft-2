package dev.countercraft.client.mixin.iris;

import dev.countercraft.client.shaders.PackSmoke;
import java.lang.reflect.Field;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Before a shader pack's composite passes draw: smoke grenades' clouds' texture for CC2 Shaders' composite (PackSmoke),
 * bound for each pass's program. Applied only with Iris installed (IrisMixinPlugin).
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.CompositeRenderer", remap = false)
abstract class IrisCompositeMixin {
	@Shadow(remap = false)
	@Final
	private com.google.common.collect.ImmutableList<?> passes;

	/** Pass.program (Pass is Iris's package-private class). */
	private static Field program;

	@Inject(method = "renderAll", at = @At("HEAD"), remap = false)
	private void countercraft$smoke(final CallbackInfo ci) {
		int[] ids = new int[passes.size()];
		for (int i = 0; i < ids.length; i++) {
			Object pass = passes.get(i);
			try {
				if (program == null) {
					program = pass.getClass().getDeclaredField("program");
					program.setAccessible(true);
				}
				Object p = program.get(pass);
				ids[i] = p instanceof net.irisshaders.iris.gl.program.Program prog ? prog.getProgramId() : 0;
			} catch (ReflectiveOperationException | RuntimeException e) {
				ids[i] = 0; // (a compute-only pass: no program)
			}
		}
		PackSmoke.bind(ids);
	}
}
