package dev.countercraft.retakes;

import dev.countercraft.CounterCraft;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;

/**
 * Where a dimension's Minecraft Retakes match is played: its point of interest, the Overworld's pillager outpost, the
 * Nether's bastion or the End's end city, the one nearest the way in. Found behind the loading screen, a step a tick:
 * located (Minecraft's own /locate search), its chunks loaded, then copied a column at a time (every block and block
 * entity in and just around it, and the creatures in it, so each round puts it back as it was: {@link #restore}) and
 * looked over:
 * <ul>
 * <li>the bomb site, around a chest in its key room (our pick): the outpost's watchtower top, the bastion's chest
 * nearest its middle; the end city's is its house's ground floor (its chests are up the towers, too far for a round);</li>
 * <li>where mobs can stand in it (their spawns) and, in the outpost, the hostages' places (the watchtower's top and
 * bottom floors);</li>
 * <li>the team's spawn: a flat open place outside it (an end city's house) on the side they come from
 * ({@link LineupSpot}, the intro's search), the next side round if that has none.</li>
 * </ul>
 * All of it is saved with the world ({@link #file}), so a match goes on after a restart with the structure as it first was.
 */
final class Poi {
	enum Kind {
		OUTPOST(BuiltinStructures.PILLAGER_OUTPOST, "Pillager Outpost"),
		BASTION(BuiltinStructures.BASTION_REMNANT, "Bastion Remnant"),
		END_CITY(BuiltinStructures.END_CITY, "End City");

		final ResourceKey<Structure> structure;
		final String title;

		Kind(ResourceKey<Structure> structure, String title) {
			this.structure = structure;
			this.title = title;
		}

		static Kind of(ResourceKey<Level> dim) {
			return dim == Level.NETHER ? BASTION : dim == Level.END ? END_CITY : OUTPOST;
		}
	}

	/** How far /locate looks (chunks; its own default). */
	private static final int LOCATE_RADIUS = 100;
	/** Blocks copied round the structure's box (sideways; below and above: 2 and 4). */
	private static final int PAD = 3;
	/** Columns copied per tick. */
	private static final int COLUMNS_PER_TICK = 160;
	/** Cells put back per tick ({@link #restore}). */
	private static final int RESTORE_PER_TICK = 60000;
	/** The team's spawn search starts this far out from the structure's box. */
	private static final int SPAWN_OUT = 10;

	private enum Step { LOCATE, LOAD, COPY, SPAWN, READY, FAILED }

	final ServerLevel level;
	final Kind kind;
	/** Where it's looked for from (the dimension's way in). */
	private final BlockPos from;
	private Step step = Step.LOCATE;
	private ChunkPos startChunk;
	private StructureStart start;
	BoundingBox box;
	private BoundingBox region;
	private int xs;
	private int ys;
	private int zs;
	private final List<BlockState> palette = new ArrayList<>();
	private final Map<BlockState, Integer> paletteIndex = new HashMap<>();
	private int[] cells;
	private final Map<BlockPos, CompoundTag> blockEntities = new HashMap<>();
	private final List<CompoundTag> fixtures = new ArrayList<>();
	private int column;
	private int waited;
	private int restoreAt = -1;

	/** The bomb site's chest, the site, where a retake's bomb lies, the hostages' places, the team's spawn. */
	BlockPos anchor;
	AABB site;
	BlockPos bombSpot;
	final List<BlockPos> hostages = new ArrayList<>();
	LineupSpot.Spot spawn;
	/** Places a mob can stand in the structure (feet), built from the copy. */
	final List<BlockPos> floors = new ArrayList<>();
	private LineupSpot search;
	private int searchTry;

	Poi(ServerLevel level, BlockPos from, ChunkPos known) {
		this.level = level;
		this.kind = Kind.of(level.dimension());
		this.from = from;
		this.startChunk = known;
		if (known != null && load()) {
			step = Step.READY;
		}
	}

	boolean ready() {
		return step == Step.READY;
	}

	boolean failed() {
		return step == Step.FAILED;
	}

	ChunkPos startChunk() {
		return startChunk;
	}

	/** How far along (the loading screen's bar). */
	float progress() {
		return switch (step) {
			case LOCATE -> 0.02f;
			case LOAD -> 0.05f + 0.15f * Math.min(1f, waited / 100f);
			case COPY -> 0.2f + 0.6f * column / Math.max(1f, xs * zs);
			case SPAWN -> 0.8f + 0.2f * (searchTry + (search == null ? 0f : search.progress())) / 4f;
			case READY, FAILED -> 1f;
		};
	}

	/** Keep its chunks loaded (a portal ticket times out by itself: this every few seconds while it's used). */
	void keepLoaded() {
		if (box == null) {
			return;
		}
		BlockPos c = box.getCenter();
		int r = (Math.max(box.getXSpan(), box.getZSpan()) / 2 + PAD + 15 >> 4) + 1;
		level.getChunkSource().addTicketWithRadius(TicketType.PORTAL, ChunkPos.containing(c), r);
	}

	/** One tick of finding it; true once it's ready (or failed: nowhere to play). */
	boolean step() {
		switch (step) {
			case LOCATE -> locate();
			case LOAD -> {
				if (waited++ % 100 == 0) {
					keepLoaded();
				}
				if (loaded()) {
					step = Step.COPY;
				} else if (waited > 1200) {
					fail("its chunks didn't load");
				}
			}
			case COPY -> copy();
			case SPAWN -> findSpawn();
			default -> {
			}
		}
		return step == Step.READY || step == Step.FAILED;
	}

	private void fail(String why) {
		CounterCraft.LOG.warn("[countercraft] Minecraft Retakes: no {} to play at in {}: {}", kind.title, level.dimension().identifier(), why);
		step = Step.FAILED;
	}

	private void locate() {
		Holder<Structure> structure = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(kind.structure);
		if (startChunk == null) {
			var found = level.getChunkSource().getGenerator().findNearestMapStructure(level, HolderSet.direct(structure), from, LOCATE_RADIUS, false);
			if (found == null) {
				fail("none within " + LOCATE_RADIUS + " chunks");
				return;
			}
			startChunk = ChunkPos.containing(found.getFirst());
		}
		start = level.getChunk(startChunk.x(), startChunk.z(), ChunkStatus.STRUCTURE_STARTS).getStartForStructure(structure.value());
		if (start == null || !start.isValid()) {
			fail("its start isn't at " + startChunk);
			return;
		}
		box = start.getBoundingBox();
		region = new BoundingBox(box.minX() - PAD, Math.max(level.getMinY(), box.minY() - 2), box.minZ() - PAD,
				box.maxX() + PAD, Math.min(level.getMaxY(), box.maxY() + 4), box.maxZ() + PAD);
		xs = region.getXSpan();
		ys = region.getYSpan();
		zs = region.getZSpan();
		cells = new int[xs * ys * zs];
		CounterCraft.LOG.info("[countercraft] Minecraft Retakes: {} at {} ({} x {} x {})", kind.title, box.getCenter().toShortString(),
				box.getXSpan(), box.getYSpan(), box.getZSpan());
		step = Step.LOAD;
	}

	/** Its chunks are loaded, their creatures too (Minecraft loads a chunk's entities after the chunk itself). */
	private boolean loaded() {
		for (int cx = region.minX() >> 4; cx <= region.maxX() >> 4; cx++) {
			for (int cz = region.minZ() >> 4; cz <= region.maxZ() >> 4; cz++) {
				if (level.getChunkSource().getChunkNow(cx, cz) == null || !level.areEntitiesLoaded(ChunkPos.pack(cx, cz))) {
					return false;
				}
			}
		}
		return true;
	}

	private int index(int x, int y, int z) {
		return ((x - region.minX()) * zs + (z - region.minZ())) * ys + (y - region.minY());
	}

	private BlockState at(int x, int y, int z) {
		if (!region.isInside(x, y, z)) {
			return Blocks.AIR.defaultBlockState();
		}
		return palette.get(cells[index(x, y, z)]);
	}

	private int paletteOf(BlockState s) {
		return paletteIndex.computeIfAbsent(s, k -> {
			palette.add(k);
			return palette.size() - 1;
		});
	}

	/** A few columns of the copy a tick; then the creatures in it, and a look over it. */
	private void copy() {
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int n = 0; n < COLUMNS_PER_TICK && column < xs * zs; n++, column++) {
			int x = region.minX() + column / zs;
			int z = region.minZ() + column % zs;
			LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
			if (chunk == null) {
				keepLoaded();
				return; // (unloaded meanwhile: it'll be back)
			}
			for (int y = region.minY(); y <= region.maxY(); y++) {
				p.set(x, y, z);
				BlockState s = chunk.getBlockState(p);
				cells[index(x, y, z)] = paletteOf(s);
				if (s.hasBlockEntity()) {
					BlockEntity be = chunk.getBlockEntity(p);
					if (be != null) {
						blockEntities.put(p.immutable(), be.saveWithFullMetadata(level.registryAccess()));
					}
				}
			}
		}
		if (column < xs * zs) {
			return;
		}
		for (Entity e : level.getEntities((Entity) null, AABB.of(box).inflate(1), Poi::fixture)) {
			TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
			if (e.saveAsPassenger(out)) {
				fixtures.add(out.buildResult());
			}
		}
		lookOver();
		CounterCraft.LOG.info("[countercraft] Minecraft Retakes: {} copied ({} blocks, {} block entities, {} creatures), its bomb site at {}", kind.title,
				cells.length, blockEntities.size(), fixtures.size(), anchor.toShortString());
		step = Step.SPAWN;
	}

	/** Left behind by a round: items, experience, arrows and the like, CS2's dropped weapons, grenades and bombs. */
	static boolean clutter(Entity e) {
		return e instanceof net.minecraft.world.entity.item.ItemEntity || e instanceof net.minecraft.world.entity.ExperienceOrb
				|| e instanceof net.minecraft.world.entity.projectile.Projectile || e instanceof dev.countercraft.gun.DroppedWeaponEntity
				|| e instanceof dev.countercraft.gun.PlantedC4 || e instanceof dev.countercraft.gun.GrenadeEntity;
	}

	/** Part of the structure as it was found (its mobs, golems, item frames...): not players, their pets or clutter. */
	static boolean fixture(Entity e) {
		return e.isAlive() && !(e instanceof Player) && !clutter(e) && !(e instanceof net.minecraft.world.entity.OwnableEntity o && o.getOwnerReference() != null);
	}

	private boolean solid(BlockState s, BlockPos p) {
		return s.getFluidState().isEmpty() && s.isFaceSturdy(level, p, Direction.UP) && !s.is(Blocks.MAGMA_BLOCK) && !s.is(Blocks.CAMPFIRE)
				&& !s.is(Blocks.SOUL_CAMPFIRE) && !s.is(net.minecraft.tags.BlockTags.LEAVES);
	}

	private boolean clear(BlockState s, BlockPos p) {
		return s.getFluidState().isEmpty() && s.getCollisionShape(level, p).isEmpty() && !s.is(Blocks.FIRE) && !s.is(Blocks.SOUL_FIRE)
				&& !s.is(Blocks.COBWEB) && !s.is(Blocks.NETHER_PORTAL) && !s.is(Blocks.END_PORTAL) && !s.is(Blocks.END_GATEWAY);
	}

	/**
	 * Places to stand, the bomb site, the hostages' places: from the copy. Not where the structure's own creatures are
	 * (an end city's shulkers sit on its floors: a bomb under one couldn't be defused).
	 */
	private void lookOver() {
		floors.clear();
		java.util.Set<BlockPos> taken = new java.util.HashSet<>();
		for (CompoundTag f : fixtures) {
			f.read("Pos", net.minecraft.world.phys.Vec3.CODEC).ifPresent(v -> {
				BlockPos b = BlockPos.containing(v);
				taken.add(b);
				taken.add(b.above());
				taken.add(b.below());
			});
		}
		List<BlockPos> chests = new ArrayList<>();
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int x = box.minX(); x <= box.maxX(); x++) {
			for (int z = box.minZ(); z <= box.maxZ(); z++) {
				for (int y = box.minY(); y <= box.maxY(); y++) {
					BlockState s = at(x, y, z);
					if (s.is(Blocks.CHEST) || s.is(Blocks.TRAPPED_CHEST) || s.is(Blocks.BARREL)) {
						chests.add(new BlockPos(x, y, z));
					}
					if (clear(s, p.set(x, y, z)) && clear(at(x, y + 1, z), p.set(x, y + 1, z)) && solid(at(x, y - 1, z), p.set(x, y - 1, z))
							&& !taken.contains(p.set(x, y, z))) {
						floors.add(new BlockPos(x, y, z));
					}
				}
			}
		}
		if (start == null) {
			bombSpot(); // (loaded from the save: the rest came with it)
			return;
		}
		BoundingBox key = keyPiece();
		BlockPos centre = (key != null ? key : box).getCenter();
		List<BlockPos> inKey = key == null ? chests : chests.stream().filter(key::isInside).toList();
		if (inKey.isEmpty()) {
			inKey = chests;
		}
		Comparator<BlockPos> byCentre = Comparator.comparingDouble(c -> Math.hypot(c.getX() - centre.getX(), c.getZ() - centre.getZ())
				+ 0.5 * Math.abs(c.getY() - centre.getY()));
		if (kind == Kind.END_CITY && key != null) {
			// the house's ground floor, its middle (no chest there: they're up the towers, too far to climb in a round)
			BoundingBox house = key;
			anchor = floors.stream().filter(house::isInside).min(Comparator.comparingDouble(f -> Math.hypot(f.getX() - centre.getX(), f.getZ() - centre.getZ())
					+ 4.0 * (f.getY() - house.minY()))).orElse(null);
		} else {
			anchor = kind == Kind.OUTPOST || kind == Kind.END_CITY
					? inKey.stream().max(Comparator.comparingInt(BlockPos::getY)).orElse(null)
					: inKey.stream().min(byCentre).orElse(null);
		}
		if (anchor == null) {
			anchor = floors.stream().min(Comparator.comparingDouble(f -> f.distSqr(centre))).orElse(centre);
		}
		site = Match.siteBox(anchor);
		BlockPos a = anchor;
		bombSpot();
		hostages.clear();
		if (kind == Kind.OUTPOST) {
			// the watchtower's top floor (by its chest, not out on the roof) and its bottom one
			BoundingBox tower = key != null ? key : box;
			List<BlockPos> in = floors.stream().filter(tower::isInside).sorted(Comparator.comparingInt(BlockPos::getY)).toList();
			if (!in.isEmpty()) {
				BlockPos top = in.stream().filter(f -> !f.equals(a)).min(Comparator.comparingDouble(f -> f.distSqr(a))).orElse(in.getLast());
				hostages.add(top);
				in.stream().filter(f -> f.getY() < top.getY() - 2 || f.distSqr(top) > 16).findFirst().ifPresent(hostages::add);
			}
		}
	}

	/** Where a retake's bomb lies: the site's free floor nearest its chest. */
	private void bombSpot() {
		BlockPos a = anchor;
		bombSpot = floors.stream().filter(f -> site.contains(f.getX() + 0.5, f.getY() + 0.1, f.getZ() + 0.5))
				.min(Comparator.comparingDouble(f -> f.distSqr(a))).orElse(anchor.above());
	}

	/** The structure's key piece (its bomb site's room), or null: the outpost's watchtower, the end city's house. */
	private BoundingBox keyPiece() {
		for (StructurePiece piece : start.getPieces()) {
			if (kind == Kind.OUTPOST && piece instanceof PoolElementStructurePiece pe && pe.getElement().toString().contains("watchtower")) {
				return piece.getBoundingBox();
			}
			if (kind == Kind.END_CITY && piece instanceof dev.countercraft.mixin.TemplatePieceAccessor t && "base_floor".equals(t.countercraft$templateName())) {
				return piece.getBoundingBox();
			}
		}
		return null;
	}

	/** The team's spawn: outside, on the side toward where they come from (then round the other sides). */
	private void findSpawn() {
		if (search == null) {
			BoundingBox around = spawnAround();
			BlockPos c = around.getCenter();
			double dx = from.getX() - c.getX();
			double dz = from.getZ() - c.getZ();
			double len = Math.hypot(dx, dz);
			double ux = len < 1 ? 1 : dx / len;
			double uz = len < 1 ? 0 : dz / len;
			// the next side round each try
			for (int t = 0; t < searchTry; t++) {
				double r = ux;
				ux = -uz;
				uz = r;
			}
			double out = Math.max(around.getXSpan(), around.getZSpan()) / 2.0 + SPAWN_OUT;
			int ox = (int) Math.round(c.getX() + ux * out);
			int oz = (int) Math.round(c.getZ() + uz * out);
			// at the height of the structure's floors on that side
			int oy = floors.stream().min(Comparator.comparingDouble(f -> Math.hypot(f.getX() - ox, f.getZ() - oz))).map(BlockPos::getY)
					.orElse(box.minY() + 1);
			search = new LineupSpot(level, new BlockPos(ox, oy, oz), around.inflatedBy(2));
		}
		if (!search.step()) {
			return;
		}
		spawn = search.result();
		search = null;
		if (spawn == null && ++searchTry < 4) {
			return;
		}
		if (spawn == null) {
			// nowhere flat outside: the structure's floor nearest its edge that way
			BlockPos f = floors.stream().min(Comparator.comparingInt(b -> Math.min(Math.min(b.getX() - box.minX(), box.maxX() - b.getX()),
					Math.min(b.getZ() - box.minZ(), box.maxZ() - b.getZ())))).orElse(box.getCenter());
			spawn = new LineupSpot.Spot(f, 1, 0);
		}
		save();
		step = Step.READY;
	}

	/**
	 * What the team spawns outside of: the whole structure, but an end city's house (its towers and bridges reach far
	 * out: outside all of it the house was a long way off).
	 */
	private BoundingBox spawnAround() {
		if (kind == Kind.END_CITY && start != null) {
			BoundingBox house = keyPiece();
			if (house != null) {
				return house;
			}
		}
		return box;
	}

	// ---------------------------------------------------------------- rounds

	/** Start putting it back as it was copied (a round's start): {@link #restoreStep} does it. */
	void beginRestore() {
		restoreAt = cells == null ? -1 : 0;
	}

	/** Some of the putting back; true once it's all back (blocks, then the block entities: chests filled again). */
	boolean restoreStep() {
		if (restoreAt < 0) {
			return true;
		}
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		int end = Math.min(cells.length, restoreAt + RESTORE_PER_TICK);
		int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
		for (int i = restoreAt; i < end; i++) {
			int y = region.minY() + i % ys;
			int col = i / ys;
			int x = region.minX() + col / zs;
			int z = region.minZ() + col % zs;
			p.set(x, y, z);
			BlockState want = palette.get(cells[i]);
			if (level.getBlockState(p) != want) {
				level.setBlock(p, want, flags);
			}
		}
		restoreAt = end;
		if (restoreAt < cells.length) {
			return false;
		}
		for (Map.Entry<BlockPos, CompoundTag> e : blockEntities.entrySet()) {
			BlockState s = level.getBlockState(e.getKey());
			BlockEntity be = BlockEntity.loadStatic(e.getKey(), s, e.getValue(), level.registryAccess());
			if (be != null) {
				level.removeBlockEntity(e.getKey());
				level.setBlockEntity(be);
				level.sendBlockUpdated(e.getKey(), s, s, Block.UPDATE_ALL);
			}
		}
		restoreAt = -1;
		return true;
	}

	/** Its creatures as they were when it was copied (fresh ones each round: new ids). */
	List<Entity> spawnFixtures() {
		List<Entity> out = new ArrayList<>();
		for (CompoundTag tag : fixtures) {
			Entity e = EntityType.loadEntityRecursive(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), tag), level,
					EntitySpawnReason.LOAD, x -> x);
			if (e != null) {
				e.setUUID(java.util.UUID.randomUUID());
				if (level.addFreshEntity(e)) {
					out.add(e);
				}
			}
		}
		return out;
	}

	/** The area its rounds clear out (the copy's, a little wider). */
	AABB area() {
		return AABB.of(region).inflate(8);
	}

	boolean inSite(net.minecraft.world.phys.Vec3 at) {
		return site != null && site.contains(at);
	}

	// ---------------------------------------------------------------- saved with the world

	private Path file() {
		String dim = level.dimension().identifier().getPath();
		return level.getServer().getWorldPath(LevelResource.ROOT).resolve("data").resolve("countercraft_retakes_" + dim + ".nbt");
	}

	private static int[] ints(BlockPos p) {
		return new int[] {p.getX(), p.getY(), p.getZ()};
	}

	private static BlockPos pos(int[] a) {
		return new BlockPos(a[0], a[1], a[2]);
	}

	private void save() {
		CompoundTag t = new CompoundTag();
		t.putString("kind", kind.name());
		t.putInt("start_x", startChunk.x());
		t.putInt("start_z", startChunk.z());
		t.putIntArray("box", new int[] {box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ()});
		t.putIntArray("region", new int[] {region.minX(), region.minY(), region.minZ(), region.maxX(), region.maxY(), region.maxZ()});
		ListTag pal = new ListTag();
		palette.forEach(s -> pal.add(NbtUtils.writeBlockState(s)));
		t.put("palette", pal);
		t.putIntArray("cells", cells);
		ListTag bes = new ListTag();
		blockEntities.forEach((p, tag) -> {
			CompoundTag b = new CompoundTag();
			b.putIntArray("pos", ints(p));
			b.put("data", tag);
			bes.add(b);
		});
		t.put("block_entities", bes);
		ListTag fix = new ListTag();
		fix.addAll(fixtures);
		t.put("fixtures", fix);
		t.putIntArray("anchor", ints(anchor));
		ListTag hs = new ListTag();
		hostages.forEach(h -> hs.add(new IntArrayTag(ints(h))));
		t.put("hostages", hs);
		t.putIntArray("spawn", new int[] {spawn.feet().getX(), spawn.feet().getY(), spawn.feet().getZ(), spawn.fx(), spawn.fz()});
		try {
			Files.createDirectories(file().getParent());
			NbtIo.writeCompressed(t, file());
		} catch (java.io.IOException e) {
			CounterCraft.LOG.warn("[countercraft] Minecraft Retakes: couldn't save the {}'s copy: {}", kind.title, e.toString());
		}
	}

	/** The copy saved with the world for this structure; false if there's none (or it's another one's). */
	private boolean load() {
		Path f = file();
		if (!Files.exists(f)) {
			return false;
		}
		try {
			CompoundTag t = NbtIo.readCompressed(f, NbtAccounter.unlimitedHeap());
			if (!kind.name().equals(t.getStringOr("kind", "")) || t.getIntOr("start_x", 0) != startChunk.x() || t.getIntOr("start_z", 0) != startChunk.z()) {
				return false;
			}
			int[] b = t.getIntArray("box").orElseThrow();
			box = new BoundingBox(b[0], b[1], b[2], b[3], b[4], b[5]);
			int[] r = t.getIntArray("region").orElseThrow();
			region = new BoundingBox(r[0], r[1], r[2], r[3], r[4], r[5]);
			xs = region.getXSpan();
			ys = region.getYSpan();
			zs = region.getZSpan();
			var blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
			for (Tag s : t.getListOrEmpty("palette")) {
				paletteOf(NbtUtils.readBlockState(blocks, (CompoundTag) s));
			}
			cells = t.getIntArray("cells").orElseThrow();
			for (Tag e : t.getListOrEmpty("block_entities")) {
				CompoundTag c = (CompoundTag) e;
				blockEntities.put(pos(c.getIntArray("pos").orElseThrow()), c.getCompoundOrEmpty("data"));
			}
			for (Tag e : t.getListOrEmpty("fixtures")) {
				fixtures.add((CompoundTag) e);
			}
			anchor = pos(t.getIntArray("anchor").orElseThrow());
			for (Tag h : t.getListOrEmpty("hostages")) {
				hostages.add(pos(((IntArrayTag) h).getAsIntArray()));
			}
			int[] s = t.getIntArray("spawn").orElseThrow();
			spawn = new LineupSpot.Spot(new BlockPos(s[0], s[1], s[2]), s[3], s[4]);
			site = Match.siteBox(anchor);
			lookOver();
			return cells.length == xs * ys * zs;
		} catch (Exception e) {
			CounterCraft.LOG.warn("[countercraft] Minecraft Retakes: couldn't read the {}'s copy: {}", kind.title, e.toString());
			return false;
		}
	}
}
