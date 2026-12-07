package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Server to clients: an HE grenade went off here, clearing the smoke within the radius (blocks) for a moment, as CS2's
 * do (each client's smoke volumes, SmokeVolumes#blast).
 */
public record SmokeBlastPayload(Vec3 at, float radius) implements CustomPacketPayload {
	public static final Type<SmokeBlastPayload> TYPE = new Type<>(CounterCraft.id("smoke_blast"));
	public static final StreamCodec<FriendlyByteBuf, SmokeBlastPayload> CODEC = StreamCodec.of((buf, p) -> {
		buf.writeDouble(p.at.x);
		buf.writeDouble(p.at.y);
		buf.writeDouble(p.at.z);
		buf.writeFloat(p.radius);
	}, buf -> new SmokeBlastPayload(new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()), buf.readFloat()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
