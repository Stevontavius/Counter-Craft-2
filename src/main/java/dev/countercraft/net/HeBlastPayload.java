package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Server to clients: an HE grenade went off here (in water, or not), for its blast (HeBlastFx): sent to everyone within
 * {@link #RANGE} blocks, further than Minecraft's own particles carry, so an explosion across the map still shows.
 */
public record HeBlastPayload(Vec3 at, boolean wet) implements CustomPacketPayload {
	public static final double RANGE = 256;
	public static final Type<HeBlastPayload> TYPE = new Type<>(CounterCraft.id("he_blast"));
	public static final StreamCodec<FriendlyByteBuf, HeBlastPayload> CODEC = StreamCodec.of((buf, p) -> {
		buf.writeDouble(p.at.x);
		buf.writeDouble(p.at.y);
		buf.writeDouble(p.at.z);
		buf.writeBoolean(p.wet);
	}, buf -> new HeBlastPayload(new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()), buf.readBoolean()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
