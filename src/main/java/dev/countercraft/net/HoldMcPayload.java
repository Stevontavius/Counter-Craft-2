package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Client to server: key 6 holds the bought Minecraft item in this hotbar slot over the CS slot (-1: back to the CS slot). */
public record HoldMcPayload(int slot) implements CustomPacketPayload {
	public static final Type<HoldMcPayload> TYPE = new Type<>(CounterCraft.id("hold_mc"));
	public static final StreamCodec<ByteBuf, HoldMcPayload> CODEC = ByteBufCodecs.VAR_INT.map(v -> new HoldMcPayload(v - 1), p -> p.slot() + 1)
			.cast();

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
