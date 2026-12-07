package dev.countercraft.team;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.countercraft.CounterCraft;
import dev.countercraft.gun.GrenadeItem;
import dev.countercraft.gun.GunItem;
import dev.countercraft.gun.KnifeItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentSyncPredicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * The CS2 side of a player's inventory: 9 slots (CS2's weapon slots: 0 primary, 1 pistol, 2 knife, 3-6 grenades,
 * 7 Zeus, 8 the C4) beside the Minecraft inventory, and whether the player is in CS mode. The inventory screens show
 * them all but the knife's (the C4's slot is key 5, with the Zeus). In CS mode the hand holds the selected
 * CS slot instead of the hotbar (see the Inventory mixin): number keys / scroll pick CS slots, CS2's weapon list
 * replaces the hotbar. The knife slot always holds the team's knife (set by the loadout, never moved by hand).
 *
 * <p>Saved on the player and synced to that player's client. Guns change their stacks in place every shot (ammo,
 * next shot time), so the server re-syncs whenever a slot's contents change ({@link #tick}).</p>
 */
public final class CsInventory {
	public static final int PRIMARY = 0;
	public static final int SECONDARY = 1;
	public static final int KNIFE = 2;
	public static final int GRENADE0 = 3;
	public static final int GRENADES = 4;
	public static final int ZEUS = 7;
	public static final int C4 = 8;
	public static final int SIZE = 9;
	/** The slots the inventory screens show (all of them: the C4's too, to put a crafted C4 in to plant it). */
	public static final int MENU_SLOTS = 9;

	/** The slots and the mode. Mutable on purpose: stacks are changed in place like the vanilla inventory's. */
	public static final class Data {
		public final List<ItemStack> items;
		public boolean csMode;
		/** The Minecraft hotbar slot to return to when leaving CS mode. */
		public int mcSelected;
		/**
		 * Minecraft Retakes' key 6: the Minecraft hotbar slot whose bought item is in hand over the selected CS slot
		 * ({@link dev.countercraft.retakes.McItems}), or -1.
		 */
		public int mcHeld;

		public Data(List<ItemStack> items, boolean csMode, int mcSelected, int mcHeld) {
			this.items = new ArrayList<>(items);
			while (this.items.size() < SIZE) {
				this.items.add(ItemStack.EMPTY);
			}
			this.csMode = csMode;
			this.mcSelected = mcSelected;
			this.mcHeld = mcHeld;
		}

		public Data copy() {
			List<ItemStack> c = new ArrayList<>(SIZE);
			for (ItemStack s : items) {
				c.add(s.copy());
			}
			return new Data(c, csMode, mcSelected, mcHeld);
		}

		public ItemStack get(int slot) {
			return slot >= 0 && slot < SIZE ? items.get(slot) : ItemStack.EMPTY;
		}
	}

	private static final Codec<Data> CODEC = RecordCodecBuilder.create(i -> i.group(
			ItemStack.OPTIONAL_CODEC.listOf().fieldOf("items").forGetter(d -> d.items),
			Codec.BOOL.fieldOf("cs_mode").forGetter(d -> d.csMode),
			Codec.INT.optionalFieldOf("mc_selected", 0).forGetter(d -> d.mcSelected),
			Codec.INT.optionalFieldOf("mc_held", -1).forGetter(d -> d.mcHeld)).apply(i, Data::new));

	private static final StreamCodec<RegistryFriendlyByteBuf, Data> STREAM_CODEC = StreamCodec.composite(
			ItemStack.OPTIONAL_LIST_STREAM_CODEC, d -> d.items,
			ByteBufCodecs.BOOL, d -> d.csMode,
			ByteBufCodecs.VAR_INT, d -> d.mcSelected,
			ByteBufCodecs.VAR_INT.map(v -> v - 1, v -> v + 1), d -> d.mcHeld,
			Data::new);

	public static final AttachmentType<Data> DATA = AttachmentRegistry.<Data>builder()
			.persistent(CODEC)
			.copyOnDeath()
			.syncWith(STREAM_CODEC, AttachmentSyncPredicate.targetOnly())
			.buildAndRegister(CounterCraft.id("cs_inventory"));

	/** Last synced contents per player (to notice in-place changes). */
	private static final Map<UUID, Integer> SYNCED = new ConcurrentHashMap<>();

	private CsInventory() {
	}

	public static void init() {
	}

	/** Minecraft's keep_inventory game rule is on where this player is. */
	public static boolean keepsInventory(ServerPlayer p) {
		return p.level().getGameRules().get(net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY);
	}

	/** The player's CS slots (created empty if missing). */
	public static Data of(Player p) {
		Data d = p.getAttached(DATA);
		if (d == null) {
			d = new Data(List.of(), false, 0, -1);
			if (!p.level().isClientSide()) {
				p.setAttached(DATA, d); // the client waits for the server's copy
			}
		}
		return d;
	}

	/** In CS mode (the hand holds the selected CS slot). */
	public static boolean active(Player p) {
		Data d = p.getAttached(DATA);
		return d != null && d.csMode;
	}

	/** In CS mode with a bought Minecraft item in hand (key 6): the Minecraft hotbar slot it's in, else -1. */
	public static int mcHeld(Player p) {
		Data d = p.getAttached(DATA);
		return d != null && d.csMode && d.mcHeld >= 0 && d.mcHeld < net.minecraft.world.entity.player.Inventory.getSelectionSize() ? d.mcHeld : -1;
	}

	/** The CS slot in hand: the selected one, unless a Minecraft item is held over it (-1). */
	public static int heldSlot(Player p) {
		return mcHeld(p) >= 0 ? -1 : p.getInventory().getSelectedSlot();
	}

	/** Key 6 (or back to the CS slot: -1): hold the bought item in that Minecraft hotbar slot, if it's one. */
	public static void holdMc(ServerPlayer p, int slot) {
		Data d = of(p);
		boolean ok = slot >= 0 && slot < net.minecraft.world.entity.player.Inventory.getSelectionSize()
				&& dev.countercraft.retakes.McItems.holdable(p.getInventory().getItem(slot));
		d.mcHeld = d.csMode && ok ? slot : -1;
		markDirty(p); // (re-synced either way: the client predicted it)
	}

	/** Which CS slot an item belongs in, or -1. Grenades: the first of 3-6. */
	public static int slotFor(ItemStack stack) {
		if (stack.getItem() instanceof GunItem g) {
			return switch (g.spec().slot()) {
				case "primary" -> PRIMARY;
				case "secondary" -> SECONDARY;
				default -> ZEUS;
			};
		}
		if (stack.getItem() instanceof GrenadeItem) {
			return GRENADE0;
		}
		if (stack.getItem() instanceof KnifeItem) {
			return KNIFE;
		}
		if (stack.getItem() instanceof dev.countercraft.gun.C4Item) {
			return C4;
		}
		return -1;
	}

	/**
	 * A grenade's own CS slot, the one the inventory's hint icon shows (CS2's grenade order): 3 HE, 4 flashbangs, 5 smoke,
	 * 6 molotov / incendiary; -1 for the decoy, which has none and takes a free one (the molotov's first), moving aside
	 * for any grenade whose own slot it's in.
	 */
	public static int grenadeHome(ItemStack stack) {
		if (!(stack.getItem() instanceof GrenadeItem g)) {
			return -1;
		}
		return switch (g.weaponId()) {
			case "hegrenade" -> GRENADE0;
			case "flashbang" -> GRENADE0 + 1;
			case "smokegrenade" -> GRENADE0 + 2;
			case "molotov", "incgrenade" -> GRENADE0 + 3;
			default -> -1;
		};
	}

	/**
	 * Each grenade into its own slot ({@link #grenadeHome}); the decoy, and a second fire grenade (a molotov picked up
	 * beside an incendiary), into the free ones, the molotov's first. Returns the slot each old slot's grenade went to
	 * (indexed from GRENADE0; -1: it was empty), or null if nothing moved.
	 */
	static int[] sortGrenades(Data d) {
		ItemStack[] now = new ItemStack[GRENADES];
		ItemStack[] sorted = new ItemStack[GRENADES];
		int[] moved = new int[GRENADES];
		java.util.Arrays.fill(moved, -1);
		java.util.List<Integer> loose = new java.util.ArrayList<>();
		for (int i = 0; i < GRENADES; i++) {
			now[i] = d.get(GRENADE0 + i);
		}
		for (int i = 0; i < GRENADES; i++) {
			if (now[i].isEmpty()) {
				continue;
			}
			int home = grenadeHome(now[i]);
			if (home >= 0 && sorted[home - GRENADE0] == null) {
				sorted[home - GRENADE0] = now[i];
				moved[i] = home - GRENADE0;
			} else {
				loose.add(i);
			}
		}
		for (int i : loose) {
			for (int k = GRENADES - 1; k >= 0; k--) {
				if (sorted[k] == null) {
					sorted[k] = now[i];
					moved[i] = k;
					break;
				}
			}
		}
		boolean changed = false;
		for (int k = 0; k < GRENADES; k++) {
			ItemStack s = sorted[k] == null ? ItemStack.EMPTY : sorted[k];
			if (s != now[k]) {
				changed = true;
			}
			d.items.set(GRENADE0 + k, s);
		}
		return changed ? moved : null;
	}

	/** Whether a player may put this stack in CS slot {@code slot} by hand (the knife slot is locked; a grenade: its own slot). */
	public static boolean mayPlace(int slot, ItemStack stack) {
		int want = slotFor(stack);
		if (want < 0 || slot == KNIFE) {
			return false;
		}
		if (want == GRENADE0) {
			int home = grenadeHome(stack);
			return home >= 0 ? slot == home : slot >= GRENADE0 && slot < GRENADE0 + GRENADES;
		}
		return want == slot;
	}

	/** The team's default knife (CS2: knife_t / knife_ct). */
	public static ItemStack knifeFor(String team) {
		KnifeItem k = CounterCraft.KNIVES.get(Teams.CT.equals(team) ? "knife_ct" : "knife_t");
		return k == null ? ItemStack.EMPTY : new ItemStack(k);
	}

	/** The player's knife: the loadout's knife and finish for their team, else the team's default. */
	public static ItemStack knifeFor(Player p) {
		Cosmetics.Side side = Cosmetics.of(p);
		KnifeItem k = side.knife().isEmpty() ? null : CounterCraft.KNIVES.get(side.knife());
		if (k == null) {
			return knifeFor(Teams.of(p));
		}
		ItemStack s = new ItemStack(k);
		if (side.knifeSkin() > 0) {
			s.set(dev.countercraft.ModComponents.SKIN, side.knifeSkin());
		}
		return s;
	}

	/** Put the player's knife in the knife slot. */
	public static void refreshKnife(Player p) {
		Data d = of(p);
		ItemStack want = knifeFor(p);
		ItemStack have = d.get(KNIFE);
		if (!ItemStack.isSameItem(have, want) || !java.util.Objects.equals(have.get(dev.countercraft.ModComponents.SKIN),
				want.get(dev.countercraft.ModComponents.SKIN))) {
			d.items.set(KNIFE, want);
			markDirty(p);
		}
	}

	public static void markDirty(Player p) {
		SYNCED.remove(p.getUUID());
	}

	/** Switch between CS mode and the Minecraft hotbar (in Minecraft Retakes there's no Minecraft hotbar: CS mode stays). */
	public static void toggle(ServerPlayer p) {
		Data d = of(p);
		if (d.csMode && CounterCraft.retakes(p.level())) {
			return;
		}
		refreshKnife(p);
		var inv = p.getInventory();
		if (d.csMode) {
			d.csMode = false;
			d.mcHeld = -1;
			inv.setSelectedSlot(Math.max(0, Math.min(8, d.mcSelected)));
		} else {
			d.mcSelected = inv.getSelectedSlot();
			d.csMode = true;
			int sel = !d.get(PRIMARY).isEmpty() ? PRIMARY : !d.get(SECONDARY).isEmpty() ? SECONDARY : KNIFE;
			inv.setSelectedSlot(sel);
		}
		p.setAttached(DATA, d.copy());
		SYNCED.put(p.getUUID(), signature(d));
		p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket(inv.getSelectedSlot()));
	}

	/** Into CS mode if not in it (Minecraft Retakes: nothing but CS2's weapons in hand). */
	public static void csModeOn(ServerPlayer p) {
		if (!active(p)) {
			toggle(p);
		}
	}

	/** End of server tick: re-sync players whose CS slots changed (in place or not). */
	public static void tick(MinecraftServer server) {
		for (ServerPlayer p : server.getPlayerList().getPlayers()) {
			HotbarRule.sweep(p); // CS weapons never stay in the hotbar / off-hand
			Data d = p.getAttached(DATA);
			if (d == null) {
				continue;
			}
			int[] moved = sortGrenades(d);
			if (moved != null && d.csMode) {
				int held = p.getInventory().getSelectedSlot() - GRENADE0;
				if (held >= 0 && held < GRENADES && moved[held] >= 0 && moved[held] != held) {
					// the grenade in hand moved to its own slot: the hand goes with it
					p.getInventory().setSelectedSlot(GRENADE0 + moved[held]);
					p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket(GRENADE0 + moved[held]));
				}
			}
			if (d.mcHeld >= 0 && !dev.countercraft.retakes.McItems.holdable(p.getInventory().getItem(Math.min(d.mcHeld, 8)))) {
				d.mcHeld = -1; // eaten, thrown or gone: back to the CS slot under it
			}
			// CS slots aren't in the vanilla inventory: tick their items here (reload completion, rezoom, Zeus recharge)
			int sel = heldSlot(p);
			for (int i = 0; i < SIZE; i++) {
				ItemStack st = d.get(i);
				if (!st.isEmpty()) {
					st.inventoryTick(p.level(), p, d.csMode && i == sel ? net.minecraft.world.entity.EquipmentSlot.MAINHAND : null);
				}
			}
			int sig = signature(d);
			Integer last = SYNCED.get(p.getUUID());
			if (last == null || last != sig) {
				SYNCED.put(p.getUUID(), sig);
				p.setAttached(DATA, d.copy());
			}
		}
	}

	public static void forget(UUID player) {
		SYNCED.remove(player);
	}

	private static int signature(Data d) {
		int h = d.csMode ? 1 : 0;
		for (ItemStack s : d.items) {
			h = h * 31 + ItemStack.hashItemAndComponents(s) * 7 + s.getCount();
		}
		return (h * 31 + d.mcSelected) * 31 + d.mcHeld;
	}

	/** Creative inventory: put a stack in (or clear) a CS slot, if it belongs there. Never the knife slot. */
	public static void creativeSet(ServerPlayer p, int slot, ItemStack stack) {
		if (!p.isCreative() || slot < 0 || slot >= SIZE || slot == KNIFE) {
			return;
		}
		if (!stack.isEmpty() && !mayPlace(slot, stack)) {
			markDirty(p); // re-sync so the client drops its prediction
			return;
		}
		ItemStack s = stack.copy();
		if (s.getCount() > 1) {
			s.setCount(1);
		}
		of(p).items.set(slot, s);
		markDirty(p);
	}

	/**
	 * Death, CS2 competitive (gamemode_competitive.cfg): mp_death_drop_gun 1 drops the best gun (primary, else pistol),
	 * mp_death_drop_grenade 2 the grenade in hand, else the best (most expensive); mp_death_drop_taser drops the Zeus
	 * (engine default, not verified). Everything else is lost; the knife stays (it's the loadout's). With Minecraft's
	 * keep_inventory on, nothing drops: the CS slots are kept like the rest of the inventory (but in Minecraft Retakes,
	 * which keeps Minecraft's items that way, CS2's weapons still drop).
	 */
	public static void onDeath(ServerPlayer p) {
		Data d = p.getAttached(DATA);
		if (d == null || keepsInventory(p) && !CounterCraft.retakes(p.level())) {
			return; // (Minecraft Retakes keeps Minecraft's items, CS2's weapons drop as CS2 has them)
		}
		if (CounterCraft.retakes(p.level())) {
			dev.countercraft.retakes.McItems.strip(p); // (what the Minecraft Items tab sold is lost, as CS2's weapons are)
		}
		int sel = heldSlot(p);
		d.mcHeld = -1;
		int gun = !d.get(PRIMARY).isEmpty() ? PRIMARY : !d.get(SECONDARY).isEmpty() ? SECONDARY : -1;
		int nade = -1;
		if (d.csMode && sel >= GRENADE0 && sel < GRENADE0 + GRENADES && !d.get(sel).isEmpty()) {
			nade = sel;
		} else {
			int best = -1;
			for (int i = GRENADE0; i < GRENADE0 + GRENADES; i++) {
				int price = d.get(i).getItem() instanceof GrenadeItem g && dev.countercraft.gun.Guns.GRENADES.containsKey(g.weaponId())
						? dev.countercraft.gun.Guns.GRENADES.get(g.weaponId()).price() : -1;
				if (!d.get(i).isEmpty() && price > best) {
					best = price;
					nade = i;
				}
			}
		}
		for (int i = 0; i < SIZE; i++) {
			if (i == KNIFE || d.get(i).isEmpty()) {
				continue;
			}
			if (i == gun || i == ZEUS || i == C4) { // (CS2 drops the bomb too)
				CsDrop.fall(p, d.get(i));
			} else if (i == nade) {
				CsDrop.fall(p, d.get(i).copyWithCount(1));
			}
			d.items.set(i, ItemStack.EMPTY);
		}
		markDirty(p);
	}

	/**
	 * One C4 at a time: whether the player has one already (in the inventory, its CS slot or on the cursor), not
	 * counting {@code a} or {@code b} (the stack being moved, the one it swaps with).
	 */
	public static boolean hasC4(Player p, ItemStack a, ItemStack b) {
		net.minecraft.world.entity.player.Inventory inv = p.getInventory();
		for (int i = 0; i < inv.getContainerSize(); i++) {
			if (otherC4(inv.getItem(i), a, b)) {
				return true;
			}
		}
		Data d = p.getAttached(DATA);
		return d != null && otherC4(d.get(C4), a, b) || otherC4(p.containerMenu.getCarried(), a, b);
	}

	/** One C4 per container too (a chest, a hopper; a player's inventory: {@link #hasC4}), besides {@code a} and {@code b}. */
	public static boolean holdsC4(net.minecraft.world.Container c, ItemStack a, ItemStack b) {
		if (c instanceof net.minecraft.world.entity.player.Inventory inv) {
			return hasC4(inv.player, a, b);
		}
		for (int i = 0; i < c.getContainerSize(); i++) {
			if (otherC4(c.getItem(i), a, b)) {
				return true;
			}
		}
		return false;
	}

	private static boolean otherC4(ItemStack s, ItemStack a, ItemStack b) {
		return s != a && s != b && s.getItem() instanceof dev.countercraft.gun.C4Item;
	}

	/** Whether {@code stack} fits a free CS slot without swapping anything out (grenades: within CS2's carry limits). */
	public static boolean fits(Player p, ItemStack stack) {
		Data d = of(p);
		int slot = slotFor(stack);
		if (slot < 0 || slot == KNIFE) {
			return false;
		}
		if (slot != GRENADE0) {
			return d.get(slot).isEmpty() && !(slot == C4 && hasC4(p, stack, ItemStack.EMPTY));
		}
		int same = 0;
		int free = 0;
		for (int i = GRENADE0; i < GRENADE0 + GRENADES; i++) {
			if (ItemStack.isSameItem(d.get(i), stack)) {
				same += d.get(i).getCount();
			} else if (d.get(i).isEmpty()) {
				free++;
			}
		}
		boolean flash = stack.getItem() instanceof GrenadeItem g && "flashbang".equals(g.weaponId());
		return same + stack.getCount() <= (flash ? 2 : 1) && (free > 0 || flash && same == 1);
	}

	/** Put a stack into its free CS slot (a second flashbang joins the first). False if it doesn't fit. */
	public static boolean put(ServerPlayer p, ItemStack stack) {
		if (!fits(p, stack)) {
			return false;
		}
		Data d = of(p);
		int slot = slotFor(stack);
		if (slot == GRENADE0) {
			for (int i = GRENADE0; i < GRENADE0 + GRENADES; i++) {
				if (ItemStack.isSameItem(d.get(i), stack)) {
					d.get(i).grow(stack.getCount());
					markDirty(p);
					return true;
				}
			}
			for (int i = GRENADE0; i < GRENADE0 + GRENADES; i++) {
				if (d.get(i).isEmpty()) {
					d.items.set(i, stack);
					sortGrenades(d); // (into its own slot)
					markDirty(p);
					return true;
				}
			}
			return false;
		}
		d.items.set(slot, stack);
		markDirty(p);
		return true;
	}

	/** The CS slot holding an item like {@code stack}, or -1. */
	public static int slotOf(Player p, ItemStack stack) {
		Data d = of(p);
		for (int i = 0; i < SIZE; i++) {
			if (ItemStack.isSameItem(d.get(i), stack)) {
				return i;
			}
		}
		return -1;
	}

	/** After dropping the weapon in hand: switch to the best one left (primary, pistol, knife), like CS2. */
	public static void selectBest(ServerPlayer p) {
		Data d = of(p);
		int sel = !d.get(PRIMARY).isEmpty() ? PRIMARY : !d.get(SECONDARY).isEmpty() ? SECONDARY : KNIFE;
		p.getInventory().setSelectedSlot(sel);
		p.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket(sel));
	}

	/**
	 * Give a stack to its CS slot: a weapon replaces (drops) the one there, grenades take the first free grenade slot
	 * within CS2's limits (one of each, two flashbangs). False if it doesn't fit.
	 */
	public static boolean give(ServerPlayer p, ItemStack stack) {
		Data d = of(p);
		int slot = slotFor(stack);
		if (slot < 0 || slot == KNIFE) {
			return false;
		}
		if (slot == GRENADE0) {
			int same = 0;
			int free = -1;
			for (int i = GRENADE0; i < GRENADE0 + GRENADES; i++) {
				if (ItemStack.isSameItem(d.get(i), stack)) {
					same += d.get(i).getCount();
				} else if (d.get(i).isEmpty() && free < 0) {
					free = i;
				}
			}
			boolean flash = stack.getItem() instanceof GrenadeItem g && "flashbang".equals(g.weaponId());
			if (same >= (flash ? 2 : 1) || free < 0) {
				return false;
			}
			ItemStack flashes = ItemStack.EMPTY;
			for (int i = GRENADE0; i < GRENADE0 + GRENADES && flash; i++) {
				if (ItemStack.isSameItem(d.get(i), stack)) {
					flashes = d.get(i);
				}
			}
			if (!flashes.isEmpty()) {
				flashes.grow(stack.getCount()); // a second flashbang joins the first, in its slot
			} else {
				d.items.set(free, stack);
				sortGrenades(d); // (into its own slot)
			}
		} else {
			ItemStack old = d.get(slot);
			if (ItemStack.isSameItem(old, stack) || slot == C4 && hasC4(p, stack, ItemStack.EMPTY)) {
				return false;
			}
			if (!old.isEmpty()) {
				CsDrop.toss(p, old); // CS2: buying over a weapon drops the old one
			}
			d.items.set(slot, stack);
		}
		markDirty(p);
		return true;
	}
}
