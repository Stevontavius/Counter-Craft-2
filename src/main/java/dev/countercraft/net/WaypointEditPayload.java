package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import dev.countercraft.waypoint.Waypoint;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client to server: save a waypoint (a new one, or a change to one of yours: same id) or delete it. The server checks
 * it and fills in the owner of a new one.
 */
public record WaypointEditPayload(boolean delete, Waypoint waypoint) implements CustomPacketPayload {
	public static final Type<WaypointEditPayload> TYPE = new Type<>(CounterCraft.id("waypoint_edit"));
	public static final StreamCodec<ByteBuf, WaypointEditPayload> CODEC = StreamCodec.composite(
			ByteBufCodecs.BOOL, WaypointEditPayload::delete, Waypoint.STREAM_CODEC, WaypointEditPayload::waypoint, WaypointEditPayload::new);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
