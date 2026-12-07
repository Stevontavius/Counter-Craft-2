package dev.countercraft.net;

import dev.countercraft.CounterCraft;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Client to server: the C4 debug view turned on or off (its key): planted bombs' blast maps (BlastMapPayload) or not. */
public record BlastDebugPayload(boolean on) implements CustomPacketPayload {
	public static final Type<BlastDebugPayload> TYPE = new Type<>(CounterCraft.id("blast_debug"));
	public static final StreamCodec<ByteBuf, BlastDebugPayload> CODEC = ByteBufCodecs.BOOL.map(BlastDebugPayload::new, BlastDebugPayload::on);

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}
}
