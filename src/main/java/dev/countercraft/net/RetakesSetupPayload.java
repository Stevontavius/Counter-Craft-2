package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import java.util.List;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server to client: Minecraft Retakes' setup, before the run starts (opens or updates the setup screen). {@code vote}:
 * players vote (multiplayer), or the one player chooses; {@code seconds} left to vote (-1: no limit); {@code tally}:
 * the votes so far, T and CT for each dimension (Overworld, Nether, End), then the start votes for each; how many of
 * {@code players} are ready.
 */
public record RetakesSetupPayload(boolean vote, int seconds, List<Integer> tally, int ready, int players) implements CustomPacketPayload {
	public static final Type<RetakesSetupPayload> TYPE = new Type<>(CounterCraft.id("retakes_setup"));
	public static final StreamCodec<ByteBuf, RetakesSetupPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.BOOL, RetakesSetupPayload::vote,
			ByteBufCodecs.VAR_INT, RetakesSetupPayload::seconds,
			ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list(16)), RetakesSetupPayload::tally,
			ByteBufCodecs.VAR_INT, RetakesSetupPayload::ready,
			ByteBufCodecs.VAR_INT, RetakesSetupPayload::players,
			RetakesSetupPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
