package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * A ping (CS2 player_ping). Client to server: where the player pinged, whether it's urgent (pinged twice quickly), and
 * what it's on: {@code kind} (an ordinal of the client's Pings.Kind: a location, a weapon, a chest...), the entity it
 * follows ({@code entity}, -1: none) and {@code subject}, a registry id each client names it by (the weapon, item, block
 * or creature: "minecraft:chest"; a grenade's CS2 name; the server fills in a player's name). Server to clients: the
 * same, plus who pinged ({@code player} entity id, 0 from a client) and their colour slot.
 */
public record PingPayload(int player, int color, double x, double y, double z, boolean urgent, int kind, int entity, String subject)
		implements CustomPacketPayload {
	public static final Type<PingPayload> TYPE = new Type<>(CounterCraft.id("ping"));
	public static final StreamCodec<ByteBuf, PingPayload> CODEC = StreamCodec.of((buf, p) -> {
		ByteBufCodecs.VAR_INT.encode(buf, p.player);
		ByteBufCodecs.VAR_INT.encode(buf, p.color);
		buf.writeDouble(p.x);
		buf.writeDouble(p.y);
		buf.writeDouble(p.z);
		buf.writeBoolean(p.urgent);
		buf.writeByte(p.kind);
		ByteBufCodecs.VAR_INT.encode(buf, p.entity);
		ByteBufCodecs.STRING_UTF8.encode(buf, p.subject);
	}, buf -> new PingPayload(ByteBufCodecs.VAR_INT.decode(buf), ByteBufCodecs.VAR_INT.decode(buf), buf.readDouble(), buf.readDouble(), buf.readDouble(),
			buf.readBoolean(), buf.readByte(), ByteBufCodecs.VAR_INT.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf)));

	/** What a ping is on (its {@code kind}): how every client labels and draws it. */
	public enum Kind {
		LOCATION, WEAPON, ITEM, CONTAINER, PORTAL, GRENADE, SMOKE, FIRE, BOMB, ENEMY, CREATURE, PLAYER, BLOCK;

		public static Kind of(int ordinal) {
			return ordinal >= 0 && ordinal < values().length ? values()[ordinal] : LOCATION;
		}
	}

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
