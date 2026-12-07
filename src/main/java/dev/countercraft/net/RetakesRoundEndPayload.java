package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server to client: a Minecraft Retakes round is over. {@code won}: the players won it; {@code winner}: the side that
 * did ("t" / "ct": the mobs are the other side); {@code reason}: how (Match.BOMBED...); {@code over}: it took the
 * dimension ({@code toWin} round wins).
 */
public record RetakesRoundEndPayload(boolean won, String winner, int reason, boolean over) implements CustomPacketPayload {
	public static final Type<RetakesRoundEndPayload> TYPE = new Type<>(CounterCraft.id("retakes_round_end"));
	public static final StreamCodec<ByteBuf, RetakesRoundEndPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.BOOL, RetakesRoundEndPayload::won,
			ByteBufCodecs.stringUtf8(8), RetakesRoundEndPayload::winner,
			ByteBufCodecs.VAR_INT, RetakesRoundEndPayload::reason,
			ByteBufCodecs.BOOL, RetakesRoundEndPayload::over,
			RetakesRoundEndPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
