package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

/**
 * Server to clients: a knife swing hit a block (CS2's knife scuff on it, with Bullet Holes on): where on which face of
 * which block, the way the blade swept across it (a slash: along the swing; a stab: a short mark), and whether it was
 * a stab.
 */
public record KnifeMarkPayload(BlockPos pos, int face, Vec3 at, Vec3 sweep, boolean stab) implements CustomPacketPayload {
	public static final Type<KnifeMarkPayload> TYPE = new Type<>(CounterCraft.id("knife_mark"));
	public static final StreamCodec<FriendlyByteBuf, KnifeMarkPayload> CODEC = StreamCodec.of((buf, p) -> {
		buf.writeBlockPos(p.pos);
		buf.writeByte(p.face);
		buf.writeDouble(p.at.x);
		buf.writeDouble(p.at.y);
		buf.writeDouble(p.at.z);
		buf.writeFloat((float) p.sweep.x);
		buf.writeFloat((float) p.sweep.y);
		buf.writeFloat((float) p.sweep.z);
		buf.writeBoolean(p.stab);
	}, buf -> new KnifeMarkPayload(buf.readBlockPos(), buf.readByte(), new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()),
			new Vec3(buf.readFloat(), buf.readFloat(), buf.readFloat()), buf.readBoolean()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
