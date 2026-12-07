package dev.countercraft.waypoint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * A waypoint: who made it, its name, icon and colour, and where (a dimension and a point). The icon
 * is a string the clients draw by: {@code wp:house} (Counter-Craft's own icons), {@code cs:chatwheel_sitea} (CS2's chat
 * wheel icons), {@code kf:ak47} (CS2's kill feed icons), {@code item:minecraft:chest} (any item or block),
 * {@code mob:minecraft:zombie} (a mob's face).
 */
public record Waypoint(UUID id, UUID owner, String ownerName, String name, String icon, int color, String dim, double x, double y, double z) {
	public static final Codec<Waypoint> CODEC = RecordCodecBuilder.create(i -> i.group(
			UUIDUtil.CODEC.fieldOf("id").forGetter(Waypoint::id),
			UUIDUtil.CODEC.fieldOf("owner").forGetter(Waypoint::owner),
			Codec.STRING.fieldOf("owner_name").forGetter(Waypoint::ownerName),
			Codec.STRING.fieldOf("name").forGetter(Waypoint::name),
			Codec.STRING.fieldOf("icon").forGetter(Waypoint::icon),
			Codec.INT.fieldOf("color").forGetter(Waypoint::color),
			Codec.STRING.fieldOf("dim").forGetter(Waypoint::dim),
			Codec.DOUBLE.fieldOf("x").forGetter(Waypoint::x),
			Codec.DOUBLE.fieldOf("y").forGetter(Waypoint::y),
			Codec.DOUBLE.fieldOf("z").forGetter(Waypoint::z)).apply(i, Waypoint::new));

	public static final StreamCodec<ByteBuf, Waypoint> STREAM_CODEC = StreamCodec.of((buf, w) -> {
		UUIDUtil.STREAM_CODEC.encode(buf, w.id);
		UUIDUtil.STREAM_CODEC.encode(buf, w.owner);
		ByteBufCodecs.STRING_UTF8.encode(buf, w.ownerName);
		ByteBufCodecs.STRING_UTF8.encode(buf, w.name);
		ByteBufCodecs.STRING_UTF8.encode(buf, w.icon);
		buf.writeInt(w.color);
		ByteBufCodecs.STRING_UTF8.encode(buf, w.dim);
		buf.writeDouble(w.x);
		buf.writeDouble(w.y);
		buf.writeDouble(w.z);
	}, buf -> new Waypoint(UUIDUtil.STREAM_CODEC.decode(buf), UUIDUtil.STREAM_CODEC.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf),
			ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf), buf.readInt(), ByteBufCodecs.STRING_UTF8.decode(buf),
			buf.readDouble(), buf.readDouble(), buf.readDouble()));

	/** Longest name a waypoint takes. */
	public static final int NAME_MAX = 32;
	/** The icon a waypoint gets when none was picked. */
	public static final String DEFAULT_ICON = "wp:pin";

	public Waypoint withPos(String dim, double x, double y, double z) {
		return new Waypoint(id, owner, ownerName, name, icon, color, dim, x, y, z);
	}
}
