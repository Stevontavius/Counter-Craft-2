package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import dev.countercraft.waypoint.Waypoint;
import io.netty.buffer.ByteBuf;
import java.util.List;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server to client: every waypoint in the world, whether waypoints are on here (not in Minecraft Retakes) and whether you may edit anyone's (an operator) or only your own.
 */
public record WaypointsPayload(boolean enabled, boolean op, List<Waypoint> waypoints) implements CustomPacketPayload {
	public static final Type<WaypointsPayload> TYPE = new Type<>(CounterCraft.id("waypoints"));
	public static final StreamCodec<ByteBuf, WaypointsPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.BOOL, WaypointsPayload::enabled, ByteBufCodecs.BOOL, WaypointsPayload::op,
			Waypoint.STREAM_CODEC.apply(ByteBufCodecs.list(512)), WaypointsPayload::waypoints, WaypointsPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
