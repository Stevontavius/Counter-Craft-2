package dev.countercraft.client.hud;

import dev.countercraft.Combat;
import dev.countercraft.client.loadout.CsUi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * CS2-style vitals in place of Minecraft's health, armor and food bars: bottom left, an icon and a percentage each.
 *
 * <ul>
 * <li>Health: Minecraft's heart sprite in its current state, like the vanilla bar (poisoned, withered, frozen,
 * hardcore, blinking after damage); health as % of max (CS2 HP: 100 HP is 20 health); absorption adds a golden
 * "+N%". With a planted C4 in reach, a red "-N%": what its blast would take now; if that's lethal, the heart becomes
 * the warning triangle (⚠, as the Zeus-in-water warning's) and both flash with the bomb's beeps (full on each beep,
 * fading until the next; its last seconds, hard on and off).</li>
 * <li>Armor: CS2 kevlar shows an iron chestplate, kevlar + helmet adds an iron helmet over it, with the CS2 armor value.
 * Without kevlar, the Minecraft armor being worn shows instead (its chestplate / helmet, armor points as % of 20);
 * with neither, a faded chestplate and 0%.</li>
 * <li>Hunger: the drumstick (the hunger effect turns it green, like vanilla) and food as % of 20.</li>
 * <li>Experience (in place of Minecraft's bar and level number over the hotbar): a bottle o' enchanting, the level in
 * Minecraft's experience green and its progress to the next level as a bar under it.</li>
 * <li>Oxygen (when vanilla would show the bubbles: underwater or still catching breath): a bubble and air as %. At 0%
 * the bubble pops (vanilla's bursting bubble), then becomes the warning triangle (⚠, the C4 warning's), and it and
 * the 0% flash red.</li>
 * </ul>
 * Hidden where vanilla hides these bars (creative, spectator); hunger gives way to a ridden mount's health.
 */
public final class VitalsHud {
	private static final ItemStack CHEST = new ItemStack(Items.IRON_CHESTPLATE);
	private static final ItemStack HELMET = new ItemStack(Items.IRON_HELMET);
	private static final ItemStack BOTTLE = new ItemStack(Items.EXPERIENCE_BOTTLE);
	/** Minecraft's experience green (its level number's). */
	private static final int XP_GREEN = 0xFF80FF20;
	/** CS2 HUD sizes at 1080p (panorama px): icon box, text size, gap between the three groups. */
	private static final float ICON = 40f;
	private static final float TEXT = 28f;
	private static final float MARGIN = 24f;

	private VitalsHud() {
	}

	public static void draw(GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer p = mc.player;
		if (p == null || mc.gameMode == null || !mc.gameMode.canHurtPlayer()) {
			return;
		}
		int h = g.guiHeight();
		float k = CsUi.k(h);
		float icon = ICON * k;
		float x = MARGIN * k;
		float y = h - MARGIN * k - icon;
		HudSpace.mark(HudSpace.Panel.VITALS, y, y + icon);
		float textY = y + (icon - TEXT * k * 0.8f) / 2;

		// health
		boolean hardcore = mc.level != null && mc.level.getLevelData().isHardcore();
		boolean blink = p.hurtTime > 0 && (p.hurtTime / 3) % 2 == 1;
		// in a planted C4's reach at all: what its shockwave would take if it went off now (the server's, walls and all).
		// The heart becomes the warning sign, in that damage's colour (red once it kills, then orange, yellow, lime and
		// cyan as it falls: the blast debug map's), and it and the damage flash with the beeps
		var preview = p.getAttached(dev.countercraft.gun.PlantedC4.PREVIEW);
		float blast = preview != null ? preview.damage() : 0f;
		boolean lethal = blast > 0f && blast >= p.getHealth() + p.getAbsorptionAmount();
		int warn = lethal ? 0xFF2A2A : dev.countercraft.client.BlastDebug.color(blast, p.getMaxHealth()) & 0xFFFFFF;
		// the flash keeps time with the bomb closest to going off (its beeps)
		float flash = 1f;
		int soonest = Integer.MAX_VALUE;
		for (dev.countercraft.gun.PlantedC4 bomb : p.level().getEntitiesOfClass(dev.countercraft.gun.PlantedC4.class,
				p.getBoundingBox().inflate(dev.countercraft.gun.PlantedC4.BLAST_RADIUS * dev.countercraft.gun.PlantedC4.SURVIVAL_SCALE))) {
			if (bomb.fuseAtBeep() < soonest) {
				soonest = bomb.fuseAtBeep();
				flash = bomb.warningFlash();
			}
		}
		if (blast > 0f) {
			// the warning triangle of the Zeus-in-water and GPU warnings, plain (no bold, no shadow), in the heart's place
			CsUi.text(g, "⚠", x + icon / 2, y + icon * 0.05f, ICON * 1.1f, h, Math.round(flash * 255) << 24 | warn, 0, false);
		} else {
			// vanilla layers the heart over its container (the outline)
			sprite(g, Identifier.withDefaultNamespace("hud/heart/container" + (hardcore ? "_hardcore" : "") + (blink ? "_blinking" : "")), x, y, icon);
			sprite(g, heart(p, hardcore, blink), x, y, icon);
		}
		x += icon + 10 * k;
		String hp = pct(p.getHealth() / p.getMaxHealth());
		CsUi.text(g, hp, x, textY, TEXT, h, 0xFFFFFFFF, -1);
		x += CsUi.textWidth(hp, TEXT, h);
		if (p.getAbsorptionAmount() > 0) {
			String abs = " +" + pct(p.getAbsorptionAmount() / p.getMaxHealth());
			CsUi.text(g, abs, x, textY, TEXT, h, 0xFFFFD83A, -1);
			x += CsUi.textWidth(abs, TEXT, h);
		}
		if (blast > 0f) {
			String dmg = " -" + pct(Math.min(blast, p.getHealth() + p.getAbsorptionAmount()) / p.getMaxHealth());
			CsUi.text(g, dmg, x, textY, TEXT, h, Math.round(Math.max(0.35f, flash) * 255) << 24 | warn, -1);
			x += CsUi.textWidth(dmg, TEXT, h);
		}
		x += 40 * k;

		// armor
		Combat.Kevlar kev = p.getAttached(Combat.KEVLAR);
		String armor;
		if (kev != null && kev.armor() > 0) {
			item(g, CHEST, x, y, icon, 1f);
			if (kev.helmet()) {
				item(g, HELMET, x + icon * 0.15f, y - icon * 0.38f, icon * 0.7f, 1f);
			}
			armor = kev.armor() + "%";
		} else {
			ItemStack chest = p.getItemBySlot(EquipmentSlot.CHEST);
			ItemStack head = p.getItemBySlot(EquipmentSlot.HEAD);
			int points = p.getArmorValue();
			boolean worn = points > 0;
			item(g, worn && !chest.isEmpty() ? chest : CHEST, x, y, icon, worn ? 1f : 0.35f);
			if (worn && !head.isEmpty()) {
				item(g, head, x + icon * 0.15f, y - icon * 0.38f, icon * 0.7f, 1f);
			}
			armor = pct(points / 20f);
		}
		x += icon + 10 * k;
		CsUi.text(g, armor, x, textY, TEXT, h, 0xFFFFFFFF, -1);
		x += CsUi.textWidth(armor, TEXT, h) + 40 * k;

		// hunger (a ridden mount's health takes its place, like vanilla)
		if (!(p.getVehicle() instanceof LivingEntity mount && mount.showVehicleHealth())) {
			boolean hungry = p.hasEffect(MobEffects.HUNGER);
			sprite(g, Identifier.withDefaultNamespace(hungry ? "hud/food_empty_hunger" : "hud/food_empty"), x, y, icon);
			sprite(g, Identifier.withDefaultNamespace(hungry ? "hud/food_full_hunger" : "hud/food_full"), x, y, icon);
			x += icon + 10 * k;
			String food = pct(p.getFoodData().getFoodLevel() / 20f);
			CsUi.text(g, food, x, textY, TEXT, h, 0xFFFFFFFF, -1);
			x += CsUi.textWidth(food, TEXT, h) + 40 * k;
		}

		// experience
		if (showsExperience(mc)) {
			item(g, BOTTLE, x, y, icon, 1f);
			x += icon + 10 * k;
			String level = Integer.toString(p.experienceLevel);
			CsUi.text(g, level, x, textY - 4 * k, TEXT, h, XP_GREEN, -1);
			float bar = Math.max(CsUi.textWidth(level, TEXT, h), 40 * k);
			int bx = Math.round(x), by = Math.round(y + icon - 5 * k), bh = Math.max(2, Math.round(4 * k));
			g.fill(bx, by, Math.round(x + bar), by + bh, 0xA0000000);
			g.fill(bx, by, Math.round(x + bar * Math.clamp(p.experienceProgress, 0f, 1f)), by + bh, XP_GREEN);
			x += bar + 30 * k;
		}

		// oxygen
		int air = p.getAirSupply();
		int maxAir = p.getMaxAirSupply();
		if (p.isEyeInFluid(net.minecraft.tags.FluidTags.WATER) || air < maxAir) {
			long now = System.nanoTime();
			if (air > 0) {
				emptySince = -1;
				sprite(g, Identifier.withDefaultNamespace("hud/air"), x, y, icon);
				x += icon + 10 * k;
				CsUi.text(g, pct(Math.max(0, air) / (float) maxAir), x, textY, TEXT, h, 0xFFFFFFFF, -1);
			} else {
				if (emptySince < 0) {
					emptySince = now;
				}
				double t = (now - emptySince) / 1e9;
				if (t < POP_SECONDS) {
					// the bubble pops: vanilla's bursting bubble, growing as it bursts
					float s = icon * (1f + (float) (t / POP_SECONDS) * 0.3f);
					sprite(g, Identifier.withDefaultNamespace("hud/air_bursting"), x - (s - icon) / 2, y - (s - icon) / 2, s);
				}
				// it and the 0%, flashing red (fading in and out twice a second)
				float pulse = 0.25f + 0.75f * (float) (0.5 + 0.5 * Math.cos(t * Math.PI * 4));
				if (t >= POP_SECONDS) {
					CsUi.text(g, "⚠", x + icon / 2, y + icon * 0.05f, ICON * 1.1f, h, Math.round(pulse * 255) << 24 | 0xFF3030, 0, false);
				}
				x += icon + 10 * k;
				CsUi.text(g, "0%", x, textY, TEXT, h, Math.round(pulse * 255) << 24 | 0xFF3030, -1);
			}
		} else {
			emptySince = -1;
		}
	}

	/** The vitals show your experience now (Minecraft's experience bar and level number give way to them). */
	public static boolean showsExperience(Minecraft mc) {
		return mc.player != null && mc.gameMode != null && mc.gameMode.canHurtPlayer() && mc.gameMode.hasExperience();
	}

	/** When the air ran out (-1: it hasn't), for the bubble's pop and the flashing 0%. */
	private static long emptySince = -1;
	private static final double POP_SECONDS = 0.3;

	private static String pct(float f) {
		return Math.max(0, Math.round(f * 100f)) + "%";
	}

	/** The vanilla heart sprite for the player's state (Hud.HeartType's order: poison, wither, frozen; hardcore). */
	private static Identifier heart(LocalPlayer p, boolean hardcore, boolean blink) {
		String type = p.hasEffect(MobEffects.POISON) ? "poisoned_" : p.hasEffect(MobEffects.WITHER) ? "withered_" : p.isFullyFrozen() ? "frozen_" : "";
		return Identifier.withDefaultNamespace("hud/heart/" + type + (hardcore ? "hardcore_" : "") + "full" + (blink ? "_blinking" : ""));
	}

	/** A 9 x 9 HUD sprite scaled into a square. */
	public static void sprite(GuiGraphicsExtractor g, Identifier sprite, float x, float y, float size) {
		var pose = g.pose();
		pose.pushMatrix();
		pose.translate(x, y);
		pose.scale(size / 9f, size / 9f);
		g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, 0, 0, 9, 9);
		pose.popMatrix();
	}

	/** An item icon scaled into a square (alpha < 1: faded, drawn as a grey ghost). */
	public static void item(GuiGraphicsExtractor g, ItemStack stack, float x, float y, float size, float alpha) {
		var pose = g.pose();
		pose.pushMatrix();
		pose.translate(x, y);
		pose.scale(size / 16f, size / 16f);
		g.item(stack, 0, 0);
		pose.popMatrix();
		if (alpha < 1f) {
			// item rendering ignores tint: fade it with the background colour over it
			g.fill((int) x, (int) y, (int) (x + size), (int) (y + size), Math.round((1f - alpha) * 160) << 24);
		}
	}
}
