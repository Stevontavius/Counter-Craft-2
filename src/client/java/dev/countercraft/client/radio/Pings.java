package dev.countercraft.client.radio;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.loadout.CsUi;
import dev.countercraft.gun.CsWeapon;
import dev.countercraft.gun.DroppedWeaponEntity;
import dev.countercraft.gun.FireArea;
import dev.countercraft.gun.GrenadeEntity;
import dev.countercraft.gun.PlantedC4;
import dev.countercraft.net.PingPayload;
import dev.countercraft.net.PingPayload.Kind;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * CS2's player ping (mouse 3, {@code player_ping}), for survival: marks what you look at for everyone in your dimension,
 * as far as you can see, in your player colour, with CS2's ping arrow (drawn through walls) and ground rings
 * (playerping textures) and the UI.PlayerPing sound. Pinging again within half a second makes it urgent (red,
 * UI.PlayerPingUrgent). One ping per player; a new one replaces it.
 * <p>
 * Above the arrow, what it's on, with its icon, and how far: a weapon on the ground (with its finish), an item, a chest
 * (barrel, ender chest, shulker box, a chest minecart or boat), a portal, a grenade (in the air, its smoke or its fire),
 * the bomb, a creature (hostile ones in red), a player, an ore or a workstation; anything else is a place. A ping on
 * something that moves follows it, and ends once it's gone (picked up, burnt out). Every ping shows on the compass too,
 * pinned to its end when it's behind you. Small or far things are a little bigger to the ping than they look.
 * <p>
 * Approximated (flagged): how long a ping stays (5 s) and the player colours (CS2's five teammate colours, by eye).
 * The labels, the compass and the aim assist are Counter-Craft's own: CS2's ping marks a place and nothing else.
 */
public final class Pings {
	private static final double LIFE = 5.0;
	private static final double DOUBLE_TAP = 0.5;
	/** A ping on something that's gone (picked up, burnt out) fades out over this (s). */
	private static final double GONE_FADE = 0.4;
	/** Within this many blocks a followed entity that vanishes is gone, not just out of the client's tracking range. */
	private static final double GONE_RANGE = 40;
	/** A smoke cloud, to the ping: a sphere this big round the grenade, this far up. */
	private static final double SMOKE_RADIUS = 2.6;
	private static final double SMOKE_UP = 1.0;
	private static final int[] COLORS = {0xFFF2C63D, 0xFFA05CF2, 0xFF3FC15A, 0xFF4BA3F2, 0xFFF28B2E};

	/** A player colour slot's colour (0..4, as the server numbers them). */
	public static int color(int slot) {
		return COLORS[Math.floorMod(slot, COLORS.length)];
	}
	private static final int URGENT = 0xFFF23D3D;
	/** Label colour of something dangerous (a hostile mob, a live grenade, a fire, the bomb). */
	private static final int DANGER = 0xFFFF6A5C;
	private static final Identifier ARROW = CounterCraft.id("textures/fx/ping_arrow.png");
	private static final Identifier ARROW_OUTLINE = CounterCraft.id("textures/fx/ping_arrow_outline.png");
	private static final Identifier RING = CounterCraft.id("textures/fx/ping_ring.png");

	private static final class Ping {
		final ClientLevel level;
		final int color;
		final long born;
		final Kind kind;
		final int entity;
		final String subject;
		Vec3 pos;
		/** How tall what it follows is (the arrow points at its top). */
		float height;
		boolean seen;
		long goneAt;

		Ping(ClientLevel level, Vec3 pos, int color, long born, Kind kind, int entity, String subject) {
			this.level = level;
			this.pos = pos;
			this.color = color;
			this.born = born;
			this.kind = kind;
			this.entity = entity;
			this.subject = subject;
		}
	}

	/** A ping on the compass: where, and its colour. */
	public record Mark(double x, double z, int color) {
	}

	private record Target(Kind kind, Vec3 at, int entity, String subject) {
	}

	private static final Map<Integer, Ping> PINGS = new HashMap<>();
	private static long lastPing;

	private Pings() {
	}

	/** Start of client tick: the ping key (it shares mouse 3 with pick block, which is skipped when it pings). */
	public static void startTick(Minecraft mc) {
		boolean pressed = false;
		while (RadioWheel.PING.consumeClick()) {
			pressed = true;
		}
		if (pressed && mc.player != null && mc.gui.screen() == null) {
			while (mc.options.keyPickItem.consumeClick()) {
				// the ping takes mouse 3
			}
			long now = System.nanoTime();
			boolean urgent = (now - lastPing) / 1e9 < DOUBLE_TAP;
			lastPing = now;
			pingHere(mc, urgent);
		}
	}

	/** How far a ping reaches: as far as you can see (the render distance), at least 256 blocks. */
	private static double range(Minecraft mc) {
		return Math.max(256, (mc.options.getEffectiveRenderDistance() + 1) * 16.0);
	}

	/** What a ping was on, for a waypoint there (holding the ping key: WaypointClient): where, a name and an icon. */
	public record Spot(Vec3 at, String name, String icon) {
	}

	private static Spot lastSpot;

	/** The last ping's spot (null: it found nothing). */
	public static Spot lastSpot() {
		return lastSpot;
	}

	/** Ping what the crosshair is on. */
	static void pingHere(Minecraft mc, boolean urgent) {
		if (mc.player == null || mc.level == null) {
			return;
		}
		Target t = target(mc);
		lastSpot = t == null ? null : spot(mc, t);
		if (!ClientPlayNetworking.canSend(PingPayload.TYPE)) {
			return;
		}
		if (t == null) {
			CounterCraft.LOG.info("[countercraft] ping: nothing under the crosshair within {} blocks", Math.round(range(mc)));
			return;
		}
		ClientPlayNetworking.send(new PingPayload(0, 0, t.at().x, t.at().y, t.at().z, urgent, t.kind().ordinal(), t.entity(), t.subject()));
	}

	/** What's under the crosshair: the nearest pingable thing before the block it hits, else that block (or null: sky). */
	private static Target target(Minecraft mc) {
		LocalPlayer me = mc.player;
		Vec3 eye = me.getEyePosition();
		Vec3 dir = me.getViewVector(1f);
		double range = range(mc);
		BlockHitResult block = mc.level.clip(new ClipContext(eye, eye.add(dir.scale(range)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, me));
		boolean hitBlock = block.getType() != HitResult.Type.MISS;
		Entity best = null;
		double bestT = hitBlock ? block.getLocation().distanceTo(eye) : range;
		for (Entity e : mc.level.entitiesForRendering()) {
			if (e == me || e == me.getVehicle() || !pingable(e)) {
				continue;
			}
			double t = along(e, eye, dir, bestT);
			if (t >= 0 && t < bestT) {
				best = e;
				bestT = t;
			}
		}
		if (best != null) {
			return of(best);
		}
		if (!hitBlock) {
			return null;
		}
		Vec3 at = block.getLocation();
		// on a molotov's fire
		AABB spot = new AABB(at, at).inflate(0.25);
		for (Entity e : mc.level.entitiesForRendering()) {
			if (e instanceof GrenadeEntity g && g.state() == GrenadeEntity.BURNING) {
				FireArea f = g.fireArea();
				if (f != null && f.touches(spot, g.stateAge(), 0.25)) {
					return new Target(Kind.FIRE, at, g.getId(), g.kind());
				}
			}
		}
		BlockPos pos = block.getBlockPos();
		BlockState st = mc.level.getBlockState(pos);
		Kind kind = blockKind(mc.level, pos, st);
		if (kind == Kind.LOCATION) {
			return new Target(kind, at, -1, "");
		}
		// on top of the block (its middle for a portal, where you looked)
		Vec3 mark = at;
		if (kind != Kind.PORTAL) {
			VoxelShape shape = st.getShape(mc.level, pos);
			mark = new Vec3(pos.getX() + 0.5, pos.getY() + (shape.isEmpty() ? 1.0 : shape.max(Direction.Axis.Y)), pos.getZ() + 0.5);
		}
		return new Target(kind, mark, -1, BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString());
	}

	/** A waypoint's name and icon for what a ping is on. */
	private static Spot spot(Minecraft mc, Target t) {
		Identifier id = Identifier.tryParse(t.subject());
		Entity e = t.entity() >= 0 ? mc.level.getEntity(t.entity()) : null;
		String name = "Waypoint";
		String icon = dev.countercraft.waypoint.Waypoint.DEFAULT_ICON;
		switch (t.kind()) {
			case WEAPON, ITEM -> {
				ItemStack s = e instanceof DroppedWeaponEntity w ? w.getItem() : e instanceof ItemEntity i ? i.getItem()
						: e instanceof ItemFrame f ? f.getItem() : stack(id);
				name = s.getHoverName().getString();
				String kf = s.getItem() instanceof CsWeapon w ? CsUi.knifeAsset(w.weaponId()) : null;
				icon = kf != null && dev.countercraft.client.hud.KillFeed.iconSize(kf) != null ? "kf:" + kf : "item:" + itemId(s);
			}
			case CONTAINER, BLOCK -> {
				Block b = id != null && BuiltInRegistries.BLOCK.containsKey(id) ? BuiltInRegistries.BLOCK.getValue(id) : null;
				ItemStack s = b != null ? new ItemStack(b.asItem()) : stack(id);
				name = b != null ? b.getName().getString() : s.getHoverName().getString();
				icon = s.isEmpty() ? "wp:chest" : "item:" + itemId(s);
			}
			case PORTAL -> {
				name = id != null && BuiltInRegistries.BLOCK.containsKey(id) ? BuiltInRegistries.BLOCK.getValue(id).getName().getString() : "Portal";
				icon = "wp:portal";
			}
			case GRENADE -> {
				var def = dev.countercraft.gun.Guns.GRENADES.get(t.subject());
				name = def != null ? def.name() : "Grenade";
				icon = "kf:" + t.subject();
			}
			case SMOKE -> {
				name = "Smoke";
				icon = "kf:smokegrenade";
			}
			case FIRE -> {
				name = "Fire";
				icon = "kf:inferno";
			}
			case BOMB -> {
				name = "Bomb";
				icon = "kf:c4";
			}
			case ENEMY, CREATURE -> {
				if (id != null && BuiltInRegistries.ENTITY_TYPE.containsKey(id)) {
					name = e != null && e.hasCustomName() ? e.getCustomName().getString() : BuiltInRegistries.ENTITY_TYPE.getValue(id).getDescription().getString();
					icon = "mob:" + id;
				}
			}
			case PLAYER -> {
				name = e instanceof Player pl ? pl.getName().getString() : "Player";
				icon = "wp:flag";
			}
			default -> {
			}
		}
		return new Spot(t.at(), name, icon);
	}

	private static boolean pingable(Entity e) {
		if (e.isSpectator() || e.isInvisible() || e.isRemoved()) {
			return false;
		}
		return e instanceof DroppedWeaponEntity || e instanceof ItemEntity || e instanceof GrenadeEntity || e instanceof PlantedC4
				|| e instanceof ContainerEntity || e instanceof ItemFrame f && !f.getItem().isEmpty()
				|| e instanceof LivingEntity l && l.isAlive() && !(e instanceof ArmorStand);
	}

	/**
	 * How far along the line it is, or -1 if the line misses it: its box, a little bigger the further off (an item 60
	 * blocks away is a few pixels); a smoke, the cloud round it (a burning grenade is pinged by its fire on the ground).
	 * Not what you're inside.
	 */
	private static double along(Entity e, Vec3 eye, Vec3 dir, double max) {
		if (e instanceof GrenadeEntity g && g.state() == GrenadeEntity.BURNING) {
			return -1;
		}
		if (e instanceof GrenadeEntity g && g.state() == GrenadeEntity.SMOKING) {
			Vec3 c = g.position().add(0, SMOKE_UP, 0).subtract(eye);
			double t = c.dot(dir);
			double d2 = c.lengthSqr() - t * t;
			double r2 = SMOKE_RADIUS * SMOKE_RADIUS;
			if (d2 > r2 || c.lengthSqr() < r2) {
				return -1;
			}
			double in = t - Math.sqrt(r2 - d2);
			return in >= 0 && in < max ? in : -1;
		}
		double ahead = e.position().subtract(eye).dot(dir);
		AABB box = e.getBoundingBox().inflate(Math.min(1.0, 0.1 + 0.01 * Math.max(0, ahead)));
		if (box.contains(eye)) {
			return -1;
		}
		return box.clip(eye, eye.add(dir.scale(max))).map(p -> p.distanceTo(eye)).orElse(-1.0);
	}

	private static Target of(Entity e) {
		if (e instanceof DroppedWeaponEntity w) {
			return new Target(Kind.WEAPON, w.position(), w.getId(), itemId(w.getItem()));
		}
		if (e instanceof ItemEntity i) {
			ItemStack s = i.getItem();
			return new Target(s.getItem() instanceof CsWeapon ? Kind.WEAPON : Kind.ITEM, i.position(), i.getId(), itemId(s));
		}
		if (e instanceof ItemFrame f) {
			return new Target(Kind.ITEM, f.position(), f.getId(), itemId(f.getItem()));
		}
		if (e instanceof GrenadeEntity g) {
			return new Target(g.state() == GrenadeEntity.SMOKING ? Kind.SMOKE : Kind.GRENADE, g.position(), g.getId(), g.kind());
		}
		if (e instanceof PlantedC4 c) {
			return new Target(Kind.BOMB, c.position(), c.getId(), "");
		}
		if (e instanceof Player p) {
			return new Target(Kind.PLAYER, p.position(), p.getId(), "");
		}
		if (e instanceof ContainerEntity) {
			ItemStack pick = e.getPickResult();
			return new Target(Kind.CONTAINER, e.position(), e.getId(), pick == null ? "minecraft:chest" : itemId(pick));
		}
		return new Target(e instanceof Enemy ? Kind.ENEMY : Kind.CREATURE, e.position(), e.getId(), BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString());
	}

	/** A block worth naming: a portal, a container, an ore, a workstation or anything else with a block entity. */
	private static Kind blockKind(ClientLevel level, BlockPos pos, BlockState st) {
		if (st.is(Blocks.NETHER_PORTAL) || st.is(Blocks.END_PORTAL) || st.is(Blocks.END_GATEWAY) || st.is(Blocks.END_PORTAL_FRAME)) {
			return Kind.PORTAL;
		}
		Block b = st.getBlock();
		if (b instanceof ChestBlock || b instanceof BarrelBlock || b instanceof EnderChestBlock || b instanceof ShulkerBoxBlock) {
			return Kind.CONTAINER;
		}
		if (st.is(net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags.ORES) || st.hasBlockEntity()) {
			return Kind.BLOCK;
		}
		try {
			return st.getMenuProvider(level, pos) != null ? Kind.BLOCK : Kind.LOCATION; // crafting table, anvil, stonecutter...
		} catch (RuntimeException e) {
			return Kind.LOCATION;
		}
	}

	private static String itemId(ItemStack s) {
		return BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
	}

	public static void onPing(PingPayload p) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return;
		}
		Kind kind = Kind.of(p.kind());
		CounterCraft.LOG.debug("[countercraft] ping from {}: {} {} at {} {} {}", p.player(), kind, p.subject(), p.x(), p.y(), p.z());
		int color = p.urgent() ? URGENT : COLORS[Math.floorMod(p.color(), COLORS.length)];
		PINGS.put(p.player(), new Ping(mc.level, new Vec3(p.x(), p.y(), p.z()), color, System.nanoTime(), kind, p.entity(), p.subject()));
		boolean alarm = p.urgent() || danger(kind);
		mc.getSoundManager().play(new SimpleSoundInstance(CounterCraft.id(alarm ? "ui.playerpingurgent" : "ui.playerping"),
				SoundSource.UI, 1f, 1f, RandomSource.create(), false, 0, SoundInstance.Attenuation.NONE, 0, 0, 0, true));
	}

	private static boolean danger(Kind k) {
		return k == Kind.ENEMY || k == Kind.GRENADE || k == Kind.FIRE || k == Kind.BOMB;
	}

	/** Where it is now: what it follows, while this client has it (then where it was last). */
	private static void follow(Ping p, Minecraft mc, float partial, long now) {
		if (p.entity < 0 || p.goneAt != 0) {
			return;
		}
		Entity e = p.level.getEntity(p.entity);
		boolean still = e != null && !e.isRemoved() && (!(e instanceof LivingEntity l) || l.isAlive())
				&& (p.kind != Kind.FIRE || e instanceof GrenadeEntity g && g.state() == GrenadeEntity.BURNING);
		if (still) {
			p.seen = true;
			p.pos = e.getPosition(partial);
			p.height = e instanceof LivingEntity || e instanceof ContainerEntity ? e.getBbHeight() : 0f;
		} else if (p.seen && p.pos.distanceTo(mc.gameRenderer.mainCamera().position()) < GONE_RANGE) {
			p.goneAt = now; // picked up, gone off, killed (further off it may only have left this client's range)
		}
	}

	private static float fade(Ping p, long now) {
		double age = (now - p.born) / 1e9;
		float f = (float) Math.min(1.0, (LIFE - age) / 0.5);
		if (p.goneAt != 0) {
			f = Math.min(f, (float) (1.0 - (now - p.goneAt) / 1e9 / GONE_FADE));
		}
		return f;
	}

	/** The arrow's half-size (blocks): about the same size on screen at any distance. */
	private static float arrowSize(double dist) {
		return Math.max(0.6f, (float) dist * 0.06f);
	}

	public static void submit(LevelRenderContext ctx) {
		if (PINGS.isEmpty() || !dev.countercraft.client.GunHud.drawHud || dev.countercraft.client.shaders.CcShaders.shadowPass()) {
			return; // cl_drawhud 0 hides pings with the rest of the HUD (and they cast no shadow in the shaders' shadow map)
		}
		Minecraft mc = Minecraft.getInstance();
		Camera cam = mc.gameRenderer.mainCamera();
		Vec3 eye = cam.position();
		Vector3fc lv = cam.leftVector();
		Vector3fc uv = cam.upVector();
		Vector3f right = new Vector3f(-lv.x(), -lv.y(), -lv.z());
		Vector3f up = new Vector3f(uv.x(), uv.y(), uv.z());
		long now = System.nanoTime();
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		PINGS.values().removeIf(p -> p.level != mc.level || fade(p, now) <= 0f);
		PoseStack ps = ctx.poseStack();
		for (Ping p : PINGS.values()) {
			follow(p, mc, partial, now);
			double age = (now - p.born) / 1e9;
			float fade = fade(p, now);
			Vec3 rel = p.pos.subtract(eye);
			float dist = (float) rel.length();
			// the arrow (CS2's playerping_arrow: a tall pointer) with its tip on the spot (on top of what it follows), in
			// the player's colour with the white outline layer, about the same size on screen at any distance, through walls
			float s = arrowSize(dist);
			float ax = (float) rel.x;
			float ay = (float) rel.y + p.height + s;
			float az = (float) rel.z;
			int col = (Math.round(255 * fade) << 24) | (p.color & 0xFFFFFF);
			int white = (Math.round(255 * fade) << 24) | 0xFFFFFF;
			ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.textSeeThrough(ARROW), (pose, vc) -> {
				quad(pose, vc, ax, ay, az, right, up, s, col);
			});
			ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.textSeeThrough(ARROW_OUTLINE), (pose, vc) -> {
				quad(pose, vc, ax, ay, az, right, up, s, white);
			});
			// ground rings: grow 0 -> full over 0.9 s, fading, once a second (CS2's player_ping_ground_rings)
			float t = (float) (age % 1.0) / 0.9f;
			if (t <= 1f) {
				float rr = 0.15f + 0.6f * t;
				int ringCol = (Math.round(255 * fade * (1f - t)) << 24) | (p.color & 0xFFFFFF);
				float gx = (float) rel.x;
				float gy = (float) rel.y + 0.02f;
				float gz = (float) rel.z;
				ctx.submitNodeCollector().submitCustomGeometry(ps, RenderTypes.textSeeThrough(RING), (pose, vc) -> {
					flat(pose, vc, gx, gy, gz, rr, ringCol);
				});
			}
		}
	}

	/** Label sizes (CS2 panorama px at 1080p): name, distance, icon, padding, the colour bar. */
	private static final float TEXT = 20;
	private static final float SMALL = 16;
	private static final float ICON = 36;
	private static final float PAD = 7;
	/** The arrow texture's top 17% is empty: the label sits on what shows (fraction of the quad's height from the tip). */
	private static final float ARROW_TOP = 0.83f;
	private static final float BAR = 3;

	/**
	 * HUD: each ping's name, icon and distance just above its arrow (in front of you; the compass has the rest). Not
	 * while the chat wheel is open: they'd show through it.
	 */
	public static void hud(GuiGraphicsExtractor g) {
		if (PINGS.isEmpty() || !dev.countercraft.client.GunHud.drawHud || RadioWheel.isOpen()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		Vec3 eye = mc.gameRenderer.mainCamera().position();
		int sw = g.guiWidth();
		int sh = g.guiHeight();
		float k = CsUi.k(sh);
		long now = System.nanoTime();
		for (Ping p : PINGS.values()) {
			if (p.level != mc.level) {
				continue;
			}
			float fade = fade(p, now);
			double dist = p.pos.distanceTo(eye);
			float[] at = toScreen(p.pos.add(0, p.height + 2 * arrowSize(dist) * ARROW_TOP, 0), sw, sh);
			if (at != null) {
				label(g, p, at[0], at[1] - 4 * k, dist, fade, sh, k);
			}
		}
	}

	/** Where a point in the world shows on the GUI ({@code sw} x {@code sh}), or null when it's behind the camera. */
	public static float[] toScreen(Vec3 world, int sw, int sh) {
		Camera cam = Minecraft.getInstance().gameRenderer.mainCamera();
		Vec3 rel = world.subtract(cam.position());
		Vector3fc fw = cam.forwardVector();
		Vector3fc lv = cam.leftVector();
		Vector3fc uv = cam.upVector();
		double z = rel.x * fw.x() + rel.y * fw.y() + rel.z * fw.z();
		if (z < 0.05) {
			return null;
		}
		double tan = Math.tan(Math.toRadians(cam.getFov() / 2.0));
		double x = -(rel.x * lv.x() + rel.y * lv.y() + rel.z * lv.z());
		double y = rel.x * uv.x() + rel.y * uv.y() + rel.z * uv.z();
		return new float[] {(float) (sw / 2.0 * (1 + x / (z * tan * sw / sh))), (float) (sh / 2.0 * (1 - y / (z * tan)))};
	}

	/**
	 * The world point under a GUI position (the camera's view through it), or null when that's sky. Picking a waypoint's
	 * place with the mouse while a screen is open.
	 */
	public static Vec3 underScreen(double gx, double gy, int sw, int sh) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level == null) {
			return null;
		}
		Camera cam = mc.gameRenderer.mainCamera();
		double tan = Math.tan(Math.toRadians(cam.getFov() / 2.0));
		double nx = (gx / sw * 2 - 1) * tan * sw / sh;
		double ny = (1 - gy / sh * 2) * tan;
		Vector3fc fw = cam.forwardVector();
		Vector3fc lv = cam.leftVector();
		Vector3fc uv = cam.upVector();
		Vec3 dir = new Vec3(fw.x() - lv.x() * nx + uv.x() * ny, fw.y() - lv.y() * nx + uv.y() * ny, fw.z() - lv.z() * nx + uv.z() * ny).normalize();
		Vec3 eye = cam.position();
		BlockHitResult hit = mc.level.clip(new ClipContext(eye, eye.add(dir.scale(range(mc))), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE,
				mc.player));
		return hit.getType() == HitResult.Type.MISS ? null : hit.getLocation();
	}

	private static void label(GuiGraphicsExtractor g, Ping p, float cx, float bottom, double dist, float fade, int sh, float k) {
		Minecraft mc = Minecraft.getInstance();
		Entity live = p.entity >= 0 && p.goneAt == 0 ? p.level.getEntity(p.entity) : null;
		String name = "";
		int nameColor = 0xFFFFFFFF;
		ItemStack item = ItemStack.EMPTY;
		net.minecraft.client.renderer.texture.TextureAtlasSprite sprite = null; // a block's own texture
		String icon = null; // a kill feed icon (white silhouette)
		Identifier wheel = null; // a chat wheel icon
		Identifier id = Identifier.tryParse(p.subject);
		switch (p.kind) {
			case WEAPON -> {
				ItemStack s = live instanceof DroppedWeaponEntity w ? w.getItem() : live instanceof ItemEntity i ? i.getItem() : stack(id);
				var n = dev.countercraft.client.WeaponNames.name(s, s.getHoverName().getString());
				name = n != null ? n.getString() : s.getHoverName().getString();
				if (n != null && n.getStyle().getColor() != null) {
					nameColor = 0xFF000000 | n.getStyle().getColor().getValue();
				}
				if (s.getItem() instanceof CsWeapon w) {
					icon = CsUi.knifeAsset(w.weaponId());
				}
				item = s;
			}
			case ITEM -> {
				item = live instanceof ItemEntity i ? i.getItem() : live instanceof ItemFrame f ? f.getItem() : stack(id);
				name = item.getHoverName().getString() + (item.getCount() > 1 ? " ×" + item.getCount() : "");
			}
			case CONTAINER, BLOCK, PORTAL -> {
				Block b = id != null && BuiltInRegistries.BLOCK.containsKey(id) ? BuiltInRegistries.BLOCK.getValue(id) : null;
				if (b != null) {
					name = b.getName().getString();
					item = new ItemStack(b.asItem());
					if (b == Blocks.NETHER_PORTAL) {
						// the portal's own swirl (it has no item)
						sprite = mc.getModelManager().getBlockStateModelSet().getParticleMaterial(b.defaultBlockState()).sprite();
					} else if (item.isEmpty()) {
						item = new ItemStack(Items.ENDER_EYE); // the End's portal and gateway
					}
				} else {
					item = stack(id);
					name = item.getHoverName().getString();
				}
			}
			case GRENADE -> {
				String kind = live instanceof GrenadeEntity gr ? gr.kind() : p.subject;
				var def = dev.countercraft.gun.Guns.GRENADES.get(kind);
				name = def != null ? def.name() : "Grenade";
				icon = kind;
				nameColor = "decoy".equals(kind) || "smokegrenade".equals(kind) ? 0xFFFFFFFF : DANGER;
				if (live instanceof GrenadeEntity gr && gr.state() == GrenadeEntity.SMOKING) {
					name = "Smoke";
					nameColor = 0xFFFFFFFF;
				}
			}
			case SMOKE -> {
				name = "Smoke";
				icon = "smokegrenade";
			}
			case FIRE -> {
				name = "Fire";
				icon = "inferno";
				nameColor = DANGER;
			}
			case BOMB -> {
				name = "Bomb";
				icon = "c4";
				nameColor = DANGER;
			}
			case ENEMY, CREATURE -> {
				EntityType<?> type = id != null && BuiltInRegistries.ENTITY_TYPE.containsKey(id) ? BuiltInRegistries.ENTITY_TYPE.getValue(id) : null;
				name = live != null && live.hasCustomName() ? live.getCustomName().getString() : type != null ? type.getDescription().getString() : "";
				if (type != null) {
					item = SpawnEggItem.byId(type).map(h -> new ItemStack(h.value())).orElse(ItemStack.EMPTY);
				}
				if (item.isEmpty() && p.kind == Kind.ENEMY) {
					wheel = CounterCraft.id("textures/hud/chatwheel/chatwheel_enemyspotted.png");
				}
				if (p.kind == Kind.ENEMY) {
					nameColor = DANGER;
				}
			}
			case PLAYER -> name = live instanceof Player pl ? pl.getName().getString() : p.subject;
			default -> {
			}
		}
		String far = Math.round(dist) + " m";
		float tw = name.isEmpty() ? 0 : CsUi.textWidth(name, TEXT, sh);
		float dw = CsUi.textWidth(far, SMALL, sh);
		float gap = name.isEmpty() ? 0 : 7 * k;
		float h = (TEXT + PAD * 2) * k;
		float w = BAR * k + PAD * k * 2 + tw + gap + dw;
		float x0 = cx - w / 2;
		float y0 = bottom - h;
		int a = Math.round(255 * fade);
		g.fill(Math.round(x0), Math.round(y0), Math.round(x0 + w), Math.round(bottom), Math.round(0xB0 * fade) << 24);
		g.fill(Math.round(x0), Math.round(y0), Math.round(x0 + BAR * k), Math.round(bottom), a << 24 | (p.color & 0xFFFFFF));
		float tx = x0 + BAR * k + PAD * k;
		if (!name.isEmpty()) {
			CsUi.text(g, name, tx, y0 + PAD * k, TEXT, sh, a << 24 | (nameColor & 0xFFFFFF), -1);
		}
		CsUi.text(g, far, tx + tw + gap, y0 + PAD * k + (TEXT - SMALL) * k * 0.6f, SMALL, sh, a << 24 | 0xB4B4B4, -1);
		// the icon above it
		float is = ICON * k;
		float iy = y0 - 4 * k - is;
		int[] size = icon == null ? null : dev.countercraft.client.hud.KillFeed.iconSize(icon);
		if (size != null) {
			float iw = is * size[0] / size[1];
			CsUi.image(g, CounterCraft.id("textures/hud/killfeed/" + icon + ".png"), cx - iw / 2, iy, iw, is, size[0], size[1], a << 24 | 0xFFFFFF);
		} else if (sprite != null) {
			var pose = g.pose();
			pose.pushMatrix();
			pose.translate(cx - is / 2, iy);
			pose.scale(is / 16f, is / 16f);
			g.blitSprite(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, sprite, 0, 0, 16, 16, a << 24 | 0xFFFFFF);
			pose.popMatrix();
		} else if (wheel != null) {
			CsUi.image(g, wheel, cx - is / 2, iy, is, is, 64, 64, a << 24 | (nameColor & 0xFFFFFF));
		} else if (!item.isEmpty() && fade > 0.5f) {
			dev.countercraft.client.hud.VitalsHud.item(g, item, cx - is / 2, iy, is, 1f); // (items don't fade: gone near the end)
		}
	}

	private static ItemStack stack(Identifier id) {
		return id != null && BuiltInRegistries.ITEM.containsKey(id) ? new ItemStack(BuiltInRegistries.ITEM.getValue(id)) : ItemStack.EMPTY;
	}

	/** The pings in this dimension, for the compass. */
	public static List<Mark> marks() {
		Minecraft mc = Minecraft.getInstance();
		List<Mark> out = new ArrayList<>(PINGS.size());
		for (Ping p : PINGS.values()) {
			if (p.level == mc.level && p.goneAt == 0) {
				out.add(new Mark(p.pos.x, p.pos.z, p.color));
			}
		}
		return out;
	}

	private static void quad(PoseStack.Pose p, VertexConsumer vc, float x, float y, float z, Vector3f right, Vector3f up, float h, int col) {
		v(p, vc, x - right.x * h - up.x * h, y - right.y * h - up.y * h, z - right.z * h - up.z * h, 0, 1, col);
		v(p, vc, x + right.x * h - up.x * h, y + right.y * h - up.y * h, z + right.z * h - up.z * h, 1, 1, col);
		v(p, vc, x + right.x * h + up.x * h, y + right.y * h + up.y * h, z + right.z * h + up.z * h, 1, 0, col);
		v(p, vc, x - right.x * h + up.x * h, y - right.y * h + up.y * h, z - right.z * h + up.z * h, 0, 0, col);
		// and the other winding (the see-through text pipeline culls back faces)
		v(p, vc, x - right.x * h + up.x * h, y - right.y * h + up.y * h, z - right.z * h + up.z * h, 0, 0, col);
		v(p, vc, x + right.x * h + up.x * h, y + right.y * h + up.y * h, z + right.z * h + up.z * h, 1, 0, col);
		v(p, vc, x + right.x * h - up.x * h, y + right.y * h - up.y * h, z + right.z * h - up.z * h, 1, 1, col);
		v(p, vc, x - right.x * h - up.x * h, y - right.y * h - up.y * h, z - right.z * h - up.z * h, 0, 1, col);
	}

	private static void flat(PoseStack.Pose p, VertexConsumer vc, float x, float y, float z, float r, int col) {
		v(p, vc, x - r, y, z - r, 0, 0, col);
		v(p, vc, x - r, y, z + r, 0, 1, col);
		v(p, vc, x + r, y, z + r, 1, 1, col);
		v(p, vc, x + r, y, z - r, 1, 0, col);
		v(p, vc, x + r, y, z - r, 1, 0, col);
		v(p, vc, x + r, y, z + r, 1, 1, col);
		v(p, vc, x - r, y, z + r, 0, 1, col);
		v(p, vc, x - r, y, z - r, 0, 0, col);
	}

	private static void v(PoseStack.Pose p, VertexConsumer vc, float x, float y, float z, float u, float vv, int col) {
		vc.addVertex(p, x, y, z).setColor(col).setUv(u, vv).setLight(LightCoordsUtil.FULL_BRIGHT);
	}

	public static void clear() {
		PINGS.clear();
	}
}
