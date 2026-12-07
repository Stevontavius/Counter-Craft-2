package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import java.util.List;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client to server: a player's picks on Minecraft Retakes' setup screen: each dimension's team ("t", "ct", "" none yet),
 * the dimension to start in (0 Overworld, 1 Nether, 2 End; -1 none yet), and whether they're ready (single player:
 * Start).
 */
public record RetakesVotePayload(List<String> teams, int start, boolean ready) implements CustomPacketPayload {
	public static final Type<RetakesVotePayload> TYPE = new Type<>(CounterCraft.id("retakes_vote"));
	public static final StreamCodec<ByteBuf, RetakesVotePayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.stringUtf8(4).apply(ByteBufCodecs.list(3)), RetakesVotePayload::teams,
			ByteBufCodecs.VAR_INT, RetakesVotePayload::start,
			ByteBufCodecs.BOOL, RetakesVotePayload::ready,
			RetakesVotePayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
