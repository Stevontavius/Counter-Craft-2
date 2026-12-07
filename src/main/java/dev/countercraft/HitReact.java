package dev.countercraft;

import dev.countercraft.gun.Hitboxes;
import dev.countercraft.net.HitReactPayload;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * How a hit player reacts, as CS2's do: their agent flinches the way the hit came (CS2's own flinch animations), and a
 * player's bullet or knife draws CS2's blood (clients: HitReactions). A mob's hit only flinches: no blood, and no
 * knockback (NoKnockbackMixin) and no red flash (Counter-Craft's rule, the flinch is instead).
 */
public final class HitReact {
	private HitReact() {
	}

	/**
	 * {@code victim} was hit at {@code at} (world), the hit going {@code dir} (as long as the way it came, blocks: CS2's
	 * blood thins out the further off the shooter is), for {@code csDamage} (CS2's).
	 */
	public static void send(ServerPlayer victim, int group, Vec3 at, Vec3 dir, float csDamage, boolean blood) {
		Vec3 d = dir.lengthSqr() < 1e-8 ? victim.getLookAngle().scale(-1) : dir;
		HitReactPayload p = new HitReactPayload(victim.getId(), group, at, d, csDamage, blood ? HitReactPayload.BLOOD : 0);
		if (ServerPlayNetworking.canSend(victim, HitReactPayload.TYPE)) {
			ServerPlayNetworking.send(victim, p);
		}
		for (ServerPlayer to : PlayerLookup.tracking(victim)) {
			if (to != victim && ServerPlayNetworking.canSend(to, HitReactPayload.TYPE)) {
				ServerPlayNetworking.send(to, p);
			}
		}
	}

	/** Damage a mob dealt a player (LivingEntityHurtMixin): a flinch from where it came, in the chest. */
	public static void byMob(ServerPlayer victim, DamageSource source, float amount) {
		if (!(source.getEntity() instanceof Mob mob) || source.getEntity() instanceof Player) {
			return;
		}
		Entity direct = source.getDirectEntity();
		Vec3 dir = direct != null && direct != mob && direct.getDeltaMovement().lengthSqr() > 1e-6 ? direct.getDeltaMovement()
				: victim.position().subtract(mob.position()).multiply(1, 0, 1);
		Vec3 chest = victim.position().add(0, victim.getBbHeight() * 0.7, 0);
		send(victim, Hitboxes.CHEST, chest, dir.lengthSqr() < 1e-8 ? dir : dir.normalize(), amount / dev.countercraft.gun.Ballistics.CS_TO_MC, false);
	}
}
