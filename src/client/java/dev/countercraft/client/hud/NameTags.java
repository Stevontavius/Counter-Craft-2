package dev.countercraft.client.hud;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.countercraft.team.Teams;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.player.Player;

/**
 * Players' name tags, CS2-styled (the overhead team ID: a pip over the head with the name above it): the name in the
 * player's team colour (T gold, CT blue) with a drop shadow and no grey box, a small pip in the same colour under it
 * pointing at the head, both always bright, and the scoreboard's line under the name if there is one. Minecraft decides
 * when a player has one, as ever (within 64 blocks, not invisible, the team rules); as Minecraft's, it shows faintly
 * through walls unless the player is sneaking. Near, it's Minecraft's size; further off it keeps its size on the screen,
 * as CS2's does. Minecraft's font. Named mobs keep Minecraft's own tag.
 */
public final class NameTags {
	/** Minecraft's name tag pixel (blocks). */
	private static final float PX = 0.025f;
	/** Past this far (blocks), the tag keeps the size it has on the screen here. */
	private static final double KEEP_SIZE_FROM = 12;
	/** The pip's tip this far above Minecraft's name tag attachment (blocks: just over the head). */
	private static final float LIFT = 0.2f;
	/** The faint copy through walls (alpha). */
	private static final int SEE_THROUGH_ALPHA = 0x60;

	private NameTags() {
	}

	/** In place of Minecraft's name tag (EntityRendererNameMixin); false: not a player's, Minecraft draws it. */
	public static boolean submit(EntityRenderState state, PoseStack ps, SubmitNodeCollector collector, CameraRenderState camera, int offset) {
		if (!(state instanceof AvatarRenderState avatar) || state.nameTag == null || state.nameTagAttachment == null) {
			return false;
		}
		if (dev.countercraft.client.retakes.TeamIntroScreen.active()) {
			return true; // a team intro names the lineup itself
		}
		Minecraft mc = Minecraft.getInstance();
		int color = mc.level != null && mc.level.getEntity(avatar.id) instanceof Player p ? Teams.color(p) & 0xFFFFFF : 0xFFFFFF;
		Font font = mc.font;
		float s = PX * (float) Math.max(1.0, Math.sqrt(state.distanceToCameraSq) / KEEP_SIZE_FROM);
		int light = LightCoordsUtil.FULL_BRIGHT;
		ps.pushPose();
		ps.translate(state.nameTagAttachment.x, state.nameTagAttachment.y + LIFT, state.nameTagAttachment.z);
		ps.rotate(camera.orientation);
		ps.scale(s, -s, s);
		// laid out upward from the pip's tip (y 0, text pixels, y down): the pip, the score line, the name
		float y = offset;
		for (Font.DisplayMode mode : state.isDiscrete ? new Font.DisplayMode[] {Font.DisplayMode.NORMAL}
				: new Font.DisplayMode[] {Font.DisplayMode.SEE_THROUGH, Font.DisplayMode.NORMAL}) {
			boolean faint = mode == Font.DisplayMode.SEE_THROUGH;
			int c = (faint ? SEE_THROUGH_ALPHA : 0xFF) << 24 | color;
			// the pip: a small triangle pointing down, 7 pixels wide and 4 tall
			for (int row = 0; row < 4; row++) {
				float half = 3.5f - row;
				collector.submitTextBackground(ps, -half, y - 4 + row, half, y - 3 + row, c, mode, light);
			}
			float line = y - 4 - 2 - font.lineHeight;
			if (state.scoreText != null) {
				collector.submitText(ps, -font.width(state.scoreText) / 2f, line, state.scoreText.getVisualOrderText(), !faint, mode, light,
						(faint ? SEE_THROUGH_ALPHA : 0xFF) << 24 | 0xFFFFFF, 0, 0);
				line -= font.lineHeight + 1;
			}
			collector.submitText(ps, -font.width(state.nameTag) / 2f, line, state.nameTag.getVisualOrderText(), !faint, mode, light, c, 0, 0);
		}
		ps.popPose();
		return true;
	}
}
