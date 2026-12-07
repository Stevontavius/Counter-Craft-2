package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import java.util.List;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Server to client: play the team intro (the players are lined up at the spot): the dimension's id, the team, the
 * camera's path ({@code from} to {@code to}, looking at {@code look}), and the lineup: each agent's entity id and its
 * player colour slot (as pings have it).
 */
public record RetakesIntroPayload(String dim, String team, Vec3 from, Vec3 to, Vec3 look, List<Integer> lineup, List<Integer> colors)
		implements CustomPacketPayload {
	public static final Type<RetakesIntroPayload> TYPE = new Type<>(CounterCraft.id("retakes_intro"));
	private static final StreamCodec<ByteBuf, Vec3> VEC = StreamCodec.composite(ByteBufCodecs.DOUBLE, Vec3::x, ByteBufCodecs.DOUBLE, Vec3::y,
			ByteBufCodecs.DOUBLE, Vec3::z, Vec3::new);
	public static final StreamCodec<ByteBuf, RetakesIntroPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.STRING_UTF8, RetakesIntroPayload::dim,
			ByteBufCodecs.STRING_UTF8, RetakesIntroPayload::team,
			VEC, RetakesIntroPayload::from,
			VEC, RetakesIntroPayload::to,
			VEC, RetakesIntroPayload::look,
			ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list(5)), RetakesIntroPayload::lineup,
			ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list(5)), RetakesIntroPayload::colors,
			RetakesIntroPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
