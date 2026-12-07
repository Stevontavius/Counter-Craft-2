package dev.countercraft.client.steam;

import dev.countercraft.client.loadout.LoadoutConfig;
import dev.countercraft.client.skins.SkinsConfig;
import dev.countercraft.client.skins.SteamGrabber;
import net.minecraft.client.Minecraft;

/**
 * The linked Steam account's inventory, copied into Counter-Craft: done automatically when you link, and again by Load
 * from Steam, which replaces the copy so skins sold or traded away since are gone and new ones are in (what was pasted
 * stays: SkinsConfig.setOwned).
 */
public final class LinkedInventory {
	private LinkedInventory() {
	}

	private static String limited() {
		return "Steam is limiting how often your connection can read inventories. Nothing was changed: try again in "
				+ Math.max(1, (SteamGrabber.limitedSeconds() + 59) / 60) + " min (or use Tradable items and Paste now).";
	}

	/** Copy the linked account's public CS2 inventory ({@code reset}: forget the old copy first). */
	public static void copy(boolean reset) {
		String id = SteamLinkClient.steamId();
		if (id == null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (SteamGrabber.limitedSeconds() > 0) {
			SteamLinkClient.setMessage(limited());
			return;
		}
		SteamLinkClient.setMessage("Reading your CS2 inventory from Steam...");
		SteamGrabber.fetch(id).whenComplete((p, err) -> mc.execute(() -> {
			if (err != null || p == null) {
				Throwable c = err != null && err.getCause() != null ? err.getCause() : err;
				SteamLinkClient.setMessage(c instanceof SteamGrabber.PrivateProfileException
						? "Your Steam profile is private: make it public to copy your inventory."
						: "Couldn't read your inventory from Steam" + (c != null ? " (" + c.getMessage() + ")" : "") + ". Try again in a minute.");
				return;
			}
			if (p.inventoryPrivate()) {
				SteamLinkClient.setMessage("Your CS2 inventory is private: make it public on Steam, or add it with Tradable items and Paste.");
				return;
			}
			if (p.note() != null) {
				// not read: what's unlocked stays as it was (an unread inventory isn't an empty one)
				SteamLinkClient.setMessage(SteamGrabber.RATE_LIMITED.equals(p.note()) ? limited()
						: "Couldn't read your inventory from Steam (" + p.note() + "). Nothing was changed: try again in a minute.");
				return;
			}
			var unlocks = SteamGrabber.unlocks(p.items());
			SkinsConfig.setOwned(unlocks, p.name(), p.id64());
			LoadoutConfig.unequipUnowned(); // anything sold or traded away comes off
			LoadoutConfig.sync();
			SteamLinkClient.setMessage((reset ? "Inventory refreshed: " : "Inventory copied: ") + unlocks.size() + " items from " + p.name() + " unlocked. "
					+ dev.countercraft.steam.SteamInventory.TRADE_PROTECTED);
		}));
	}
}
