package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import dev.countercraft.gun.FireArea;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Server to clients: a molotov / incendiary's fire (GrenadeEntity {@code entity}): the cells of ground it burns on, when
 * each lights, and which have gone out (smoke over them). Sent when it bursts, when cells go out, and to a player who
 * comes into range of it (so their flames burn where the server's do).
 */
public record FireAreaPayload(int entity, List<FireArea.Cell> cells, boolean[] out) implements CustomPacketPayload {
	public static final Type<FireAreaPayload> TYPE = new Type<>(CounterCraft.id("fire_area"));
	public static final StreamCodec<FriendlyByteBuf, FireAreaPayload> CODEC = StreamCodec.of((buf, p) -> {
		buf.writeVarInt(p.entity);
		buf.writeVarInt(p.cells.size());
		for (FireArea.Cell c : p.cells) {
			buf.writeVarInt(c.x());
			buf.writeVarInt(c.z());
			buf.writeFloat(c.y());
			buf.writeByte(c.lightsAt());
		}
		for (int i = 0; i < p.cells.size(); i += 8) {
			int b = 0;
			for (int k = 0; k < 8 && i + k < p.cells.size(); k++) {
				b |= p.out[i + k] ? 1 << k : 0;
			}
			buf.writeByte(b);
		}
	}, buf -> {
		int entity = buf.readVarInt();
		int n = Math.min(4096, buf.readVarInt());
		List<FireArea.Cell> cells = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			cells.add(new FireArea.Cell(buf.readVarInt(), buf.readVarInt(), buf.readFloat(), buf.readUnsignedByte()));
		}
		boolean[] out = new boolean[n];
		for (int i = 0; i < n; i += 8) {
			int b = buf.readUnsignedByte();
			for (int k = 0; k < 8 && i + k < n; k++) {
				out[i + k] = (b >> k & 1) != 0;
			}
		}
		return new FireAreaPayload(entity, cells, out);
	});

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
