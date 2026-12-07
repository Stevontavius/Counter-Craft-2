package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server to client, every tick while it goes on: the player is picking up a hostage, this far along (0..1; -1: they
 * stopped, 1: done), taking {@code seconds} in all (CS2's 4, 1 with a kit). The progress bar is the defuse's.
 */
public record RetakesPickupPayload(float progress, float seconds, boolean kit) implements CustomPacketPayload {
	public static final Type<RetakesPickupPayload> TYPE = new Type<>(CounterCraft.id("retakes_pickup"));
	public static final StreamCodec<ByteBuf, RetakesPickupPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.FLOAT, RetakesPickupPayload::progress,
			ByteBufCodecs.FLOAT, RetakesPickupPayload::seconds,
			ByteBufCodecs.BOOL, RetakesPickupPayload::kit,
			RetakesPickupPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
