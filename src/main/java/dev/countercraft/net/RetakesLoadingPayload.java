package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server to client: Minecraft Retakes is finding the spot for this dimension's team intro (the loading screen): the
 * dimension's id, the team you play there, and how far along the search is (0..1).
 */
public record RetakesLoadingPayload(String dim, String team, float progress) implements CustomPacketPayload {
	public static final Type<RetakesLoadingPayload> TYPE = new Type<>(CounterCraft.id("retakes_loading"));
	public static final StreamCodec<ByteBuf, RetakesLoadingPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.STRING_UTF8, RetakesLoadingPayload::dim,
			ByteBufCodecs.STRING_UTF8, RetakesLoadingPayload::team,
			ByteBufCodecs.FLOAT, RetakesLoadingPayload::progress,
			RetakesLoadingPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
