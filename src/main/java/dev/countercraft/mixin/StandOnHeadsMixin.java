package dev.countercraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Players can stand on each other's heads, as in CS2: the top of another player's hitbox is solid to a player coming
 * down onto it (a one-way platform: jumping up through it, or walking into them from the side, passes as before, since
 * Minecraft players don't collide). In the movement's own collision step, so CS and vanilla movement both land on it,
 * on the client and on the server alike (no "floating" kick).
 */
@Mixin(Entity.class)
abstract class StandOnHeadsMixin {
	/** How far below a head's top the feet may already be and still land on it (blocks): a step's rounding. */
	private static final double TOLERANCE = 0.05;

	@ModifyExpressionValue(method = "collide", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/level/Level;getEntityCollisions(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;"))
	private List<VoxelShape> countercraft$heads(final List<VoxelShape> shapes, @Local(argsOnly = true) final Vec3 movement) {
		Entity self = (Entity) (Object) this;
		if (!(self instanceof Player) || self.isSpectator() || movement.y > 0) {
			return shapes;
		}
		AABB box = self.getBoundingBox();
		List<Player> others = self.level().getEntitiesOfClass(Player.class, box.expandTowards(movement).inflate(0.05),
				p -> p != self && p.isAlive() && !p.isSpectator() && box.minY >= p.getBoundingBox().maxY - TOLERANCE);
		if (others.isEmpty()) {
			return shapes;
		}
		List<VoxelShape> out = new ArrayList<>(shapes);
		for (Player o : others) {
			AABB head = o.getBoundingBox();
			out.add(Shapes.create(head.minX, head.maxY - TOLERANCE, head.minZ, head.maxX, head.maxY, head.maxZ));
		}
		return out;
	}
}
