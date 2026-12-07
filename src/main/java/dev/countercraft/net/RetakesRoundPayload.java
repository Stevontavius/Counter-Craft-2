package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server to client: a Minecraft Retakes match's round, on each change and every second. {@code numbers}: the phase
 * (Match.FREEZE...), ticks left in it (the freeze, or the round's clock), buy time left (ticks), the round, the team's
 * round wins and losses, the wins that take the dimension, the objective (Match.BOMB...). {@code team}: the players'
 * side here. {@code site}: the bomb site's anchor (Match.siteBox round it; in a hostage round, where the hostages are
 * held); {@code rescue}: the hostage rescue zone's middle.
 */
public record RetakesRoundPayload(List<Integer> numbers, String team, String dim, BlockPos site, BlockPos rescue) implements CustomPacketPayload {
	public static final Type<RetakesRoundPayload> TYPE = new Type<>(CounterCraft.id("retakes_round"));
	public static final StreamCodec<ByteBuf, RetakesRoundPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list(16)), RetakesRoundPayload::numbers,
			ByteBufCodecs.stringUtf8(8), RetakesRoundPayload::team,
			ByteBufCodecs.stringUtf8(64), RetakesRoundPayload::dim,
			BlockPos.STREAM_CODEC, RetakesRoundPayload::site,
			BlockPos.STREAM_CODEC, RetakesRoundPayload::rescue,
			RetakesRoundPayload::new);

	public int phase() {
		return numbers.get(0);
	}

	public int left() {
		return numbers.get(1);
	}

	public int buyLeft() {
		return numbers.get(2);
	}

	public int round() {
		return numbers.get(3);
	}

	public int wins() {
		return numbers.get(4);
	}

	public int losses() {
		return numbers.get(5);
	}

	public int toWin() {
		return numbers.get(6);
	}

	public int objective() {
		return numbers.get(7);
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
