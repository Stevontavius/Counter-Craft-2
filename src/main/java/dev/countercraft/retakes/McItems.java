package dev.countercraft.retakes;

import dev.countercraft.CounterCraft;
import dev.countercraft.ModComponents;
import dev.countercraft.team.Economy;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.item.enchantment.Enchantments;

/**
 * Minecraft Retakes' "Minecraft Items" buy tab (the user's list and prices, 2026-10-21). The usable ones (and the shield)
 * go in the Minecraft hotbar and are held through the CS hotbar's key 6 ({@link dev.countercraft.team.CsInventory.Data#mcHeld});
 * the totem goes in the off-hand, where Minecraft's own rule saves you with it. What's bought is marked
 * ({@link ModComponents#MC_ITEM}): only that can be held this way (not what's looted), and it's lost on death and in a new
 * dimension, as CS2's weapons are.
 */
public final class McItems {
	/** One item for sale: at most {@code max} carried; {@code special}: the tab's second column. */
	public record Offer(String id, String name, int price, int max, boolean special, String note) {
	}

	public static final String TOTEM = "mc_totem";
	public static final List<Offer> OFFERS = List.of(
			new Offer("mc_magic_pickaxe", "Magic Pickaxe", 200, 1, false, "Efficiency III, also an axe, shovel and hoe"),
			new Offer("mc_golden_apple", "Golden Apple", 1500, Integer.MAX_VALUE, false, "Regeneration and Absorption"),
			new Offer("mc_healing_potion", "Splash Potion of Healing", 2000, Integer.MAX_VALUE, false, "Heals you and those near"),
			new Offer("mc_ender_pearl", "Ender Pearl", 650, 6, false, "Carry up to 6"),
			new Offer("mc_wind_charge", "Wind Charge", 500, 2, false, "Carry up to 2"),
			new Offer("mc_shield", "Shield", 4500, 1, true, "Key 6 to hold, right-click to block"),
			new Offer(TOTEM, "Totem of Undying", 6500, 1, true, "In the off-hand: saves you from one death"));

	private McItems() {
	}

	/** The offer with this buy menu id, or null. */
	public static Offer offer(String id) {
		for (Offer o : OFFERS) {
			if (o.id().equals(id)) {
				return o;
			}
		}
		return null;
	}

	/** The item as it's sold (marked as bought). */
	public static ItemStack stack(Offer o, HolderLookup.Provider registries) {
		ItemStack s = switch (o.id()) {
			case "mc_magic_pickaxe" -> pickaxe(registries);
			case "mc_golden_apple" -> new ItemStack(Items.GOLDEN_APPLE);
			case "mc_healing_potion" -> PotionContents.createItemStack(Items.SPLASH_POTION, Potions.HEALING);
			case "mc_ender_pearl" -> new ItemStack(Items.ENDER_PEARL);
			case "mc_wind_charge" -> new ItemStack(Items.WIND_CHARGE);
			case "mc_shield" -> new ItemStack(Items.SHIELD);
			default -> new ItemStack(Items.TOTEM_OF_UNDYING);
		};
		s.set(ModComponents.MC_ITEM, true);
		return s;
	}

	/** A diamond pickaxe that mines what an axe, shovel and hoe do as well, with Efficiency III (tier: our choice). */
	private static ItemStack pickaxe(HolderLookup.Provider registries) {
		ItemStack s = new ItemStack(Items.DIAMOND_PICKAXE);
		var blocks = registries.lookupOrThrow(Registries.BLOCK);
		float speed = 8f; // (a diamond tool's)
		s.set(DataComponents.TOOL, new Tool(List.of(Tool.Rule.deniesDrops(blocks.getOrThrow(BlockTags.INCORRECT_FOR_DIAMOND_TOOL)),
				Tool.Rule.minesAndDrops(blocks.getOrThrow(BlockTags.MINEABLE_WITH_PICKAXE), speed),
				Tool.Rule.minesAndDrops(blocks.getOrThrow(BlockTags.MINEABLE_WITH_AXE), speed),
				Tool.Rule.minesAndDrops(blocks.getOrThrow(BlockTags.MINEABLE_WITH_SHOVEL), speed),
				Tool.Rule.minesAndDrops(blocks.getOrThrow(BlockTags.MINEABLE_WITH_HOE), speed)), 1f, 1, true));
		s.enchant(registries.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.EFFICIENCY), 3);
		s.set(DataComponents.ITEM_NAME, Component.literal("Magic Pickaxe"));
		return s;
	}

	/** Bought from the tab. */
	public static boolean bought(ItemStack s) {
		return Boolean.TRUE.equals(s.get(ModComponents.MC_ITEM));
	}

	/** A bought item key 6 can hold (all but the totem, which works from the off-hand). */
	public static boolean holdable(ItemStack s) {
		return bought(s) && !s.is(Items.TOTEM_OF_UNDYING);
	}

	/** How many of this offer's item the player carries (bought ones only). */
	public static int carried(Player p, Offer o) {
		Item item = stack(o, p.registryAccess()).getItem();
		int n = 0;
		Inventory inv = p.getInventory();
		for (int i = 0; i < inv.getContainerSize(); i++) {
			ItemStack s = inv.getItem(i);
			if (bought(s) && s.is(item)) {
				n += s.getCount();
			}
		}
		return n;
	}

	/** At its limit already. */
	public static boolean full(Player p, Offer o) {
		return carried(p, o) >= o.max();
	}

	/** The buy: paid for, into the hotbar (the totem: the off-hand); refused when it's full, or at the item's limit. */
	public static void buy(ServerPlayer p, Offer o) {
		if (!Economy.canAfford(p, o.price()) || full(p, o) || !give(p, stack(o, p.registryAccess()), TOTEM.equals(o.id()))) {
			p.level().playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.VILLAGER_NO, SoundSource.PLAYERS, 0.3f, 1.4f);
			return;
		}
		Economy.spend(p, o.price());
		p.level().playSound(null, p.getX(), p.getY(), p.getZ(), SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS, 0.4f, 1.2f);
	}

	private static boolean give(ServerPlayer p, ItemStack s, boolean offhand) {
		Inventory inv = p.getInventory();
		if (offhand) {
			ItemStack old = inv.getItem(Inventory.SLOT_OFFHAND);
			inv.setItem(Inventory.SLOT_OFFHAND, s);
			if (!old.isEmpty() && !inv.add(old)) {
				p.drop(old, false, net.minecraft.util.Prediction.SERVER_ONLY); // (whatever was there makes room)
			}
			return true;
		}
		for (int i = 0; i < Inventory.getSelectionSize(); i++) {
			ItemStack have = inv.getItem(i);
			if (ItemStack.isSameItemSameComponents(have, s) && have.getCount() < have.getMaxStackSize()) {
				have.grow(1);
				return true;
			}
		}
		for (int i = 0; i < Inventory.getSelectionSize(); i++) {
			if (inv.getItem(i).isEmpty()) {
				inv.setItem(i, s);
				return true;
			}
		}
		return false;
	}

	/** Death, or a new dimension: everything bought from the tab goes. */
	public static void strip(ServerPlayer p) {
		Inventory inv = p.getInventory();
		for (int i = 0; i < inv.getContainerSize(); i++) {
			if (bought(inv.getItem(i))) {
				inv.setItem(i, ItemStack.EMPTY);
			}
		}
	}

	/** Freeze time: no ender pearl or wind charge (they'd carry you off the spawn). */
	public static void init() {
		net.fabricmc.fabric.api.event.player.UseItemCallback.EVENT.register((player, level, hand) -> {
			ItemStack s = player.getItemInHand(hand);
			if (player instanceof ServerPlayer sp && (s.is(Items.ENDER_PEARL) || s.is(Items.WIND_CHARGE)) && CounterCraft.retakes(sp.level())
					&& Match.inFreeze(sp)) {
				return net.minecraft.world.InteractionResult.FAIL;
			}
			return net.minecraft.world.InteractionResult.PASS;
		});
	}
}
