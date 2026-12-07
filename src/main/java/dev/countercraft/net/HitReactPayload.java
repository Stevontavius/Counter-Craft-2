package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Server to everyone near: a player was hit. Who, CS2's hit group there (Hitboxes: what flinches), where (world), the
 * way the hit was going (the bullet's direction, as long as the way it came; a mob's from it to them, one block), the CS damage, and {@link #BLOOD} when it
 * bleeds (a player's bullet or knife; a mob's hit only flinches). Clients flinch the player's agent and draw the blood.
 */
public record HitReactPayload(int victim, int group, Vec3 at, Vec3 dir, float damage, int flags) implements CustomPacketPayload {
	public static final int BLOOD = 1;

	public static final Type<HitReactPayload> TYPE = new Type<>(CounterCraft.id("hit_react"));
	public static final StreamCodec<FriendlyByteBuf, HitReactPayload> CODEC = StreamCodec.of((buf, p) -> {
		buf.writeVarInt(p.victim);
		buf.writeByte(p.group);
		buf.writeDouble(p.at.x);
		buf.writeDouble(p.at.y);
		buf.writeDouble(p.at.z);
		buf.writeFloat((float) p.dir.x);
		buf.writeFloat((float) p.dir.y);
		buf.writeFloat((float) p.dir.z);
		buf.writeFloat(p.damage);
		buf.writeByte(p.flags);
	}, buf -> new HitReactPayload(buf.readVarInt(), buf.readByte(), new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()),
			new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat()), buf.readFloat(), buf.readByte()));

	public boolean blood() {
		return (flags & BLOOD) != 0;
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
