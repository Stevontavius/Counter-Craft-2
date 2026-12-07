package dev.countercraft.client.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.countercraft.CounterCraft;
import dev.countercraft.client.Experimental;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Create World's Game tab: with experimental features on (the -devcc launch flag: {@link Experimental}), its Game Mode button also offers
 * Minecraft Retakes (ALPHA), after Survival, Hardcore and Creative. Picking it makes a survival world with
 * Counter-Craft's {@code countercraft:retakes} game rule on ({@link CounterCraft#RETAKES}). The button takes the place of
 * Minecraft's, the same size, showing the same names and tips.
 */
@Mixin(targets = "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen$GameTab")
abstract class CreateWorldGameTabMixin {
	@Unique
	private static final Object countercraft$RETAKES = new Object();
	/** Our Game Mode buttons and their world's settings (Minecraft keeps the button it added: ours, see below). */
	@Unique
	private static final java.util.Map<CycleButton<?>, WorldCreationUiState> countercraft$OURS = new java.util.WeakHashMap<>();

	@ModifyArg(method = "<init>", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/gui/layouts/GridLayout$RowHelper;addChild(Lnet/minecraft/client/gui/layouts/LayoutElement;Lnet/minecraft/client/gui/layouts/LayoutSettings;)Lnet/minecraft/client/gui/layouts/LayoutElement;",
			ordinal = 1), index = 0)
	private LayoutElement countercraft$gameMode(final LayoutElement original, @Local(argsOnly = true) final CreateWorldScreen screen) {
		WorldCreationUiState ui = screen.getUiState();
		if (!(original instanceof CycleButton<?> vanilla)) {
			return original;
		}
		boolean retakes = ui.getGameRules().get(CounterCraft.RETAKES);
		if (!Experimental.on() && !retakes) {
			return original;
		}
		List<Object> values = new ArrayList<>(List.of(WorldCreationUiState.SelectedGameMode.SURVIVAL, WorldCreationUiState.SelectedGameMode.HARDCORE,
				WorldCreationUiState.SelectedGameMode.CREATIVE, countercraft$RETAKES));
		Object initial = retakes ? countercraft$RETAKES : ui.getGameMode();
		if (!values.contains(initial)) {
			return original; // (the debug world type: Minecraft's own button)
		}
		CycleButton<Object> button = CycleButton.<Object>builder(v -> v == countercraft$RETAKES ? Component.literal("Minecraft Retakes (ALPHA)")
				: ((WorldCreationUiState.SelectedGameMode) v).displayName, initial)
				.withValues(values)
				.withTooltip(v -> Tooltip.create(v == countercraft$RETAKES
						? Component.literal("Counter-Craft's PvE mode, in testing: survival rules, the C4 at its own blast (no crater)."
								+ " Its rounds come in a later update.")
						: ((WorldCreationUiState.SelectedGameMode) v).getInfo()))
				.create(vanilla.getX(), vanilla.getY(), vanilla.getWidth(), vanilla.getHeight(), Component.translatable("selectWorld.gameMode"),
						(b, v) -> {
							WorldCreationUiState state = screen.getUiState();
							boolean r = v == countercraft$RETAKES;
							state.getGameRules().set(CounterCraft.RETAKES, r, null);
							state.setGameMode(r ? WorldCreationUiState.SelectedGameMode.SURVIVAL : (WorldCreationUiState.SelectedGameMode) v);
						});
		countercraft$OURS.put(button, ui);
		return button;
	}

	/**
	 * Minecraft's Game tab sets its Game Mode button to the world's game mode whenever the settings change (its listener,
	 * lambda$new$3 in 26.3): on ours, a Minecraft Retakes world (survival underneath) stays showing Minecraft Retakes.
	 */
	@Redirect(method = "lambda$new$3", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/CycleButton;setValue(Ljava/lang/Object;)V"))
	@SuppressWarnings({"unchecked", "rawtypes"})
	private static void countercraft$keepRetakes(final CycleButton button, final Object value) {
		WorldCreationUiState ui = countercraft$OURS.get(button);
		button.setValue(ui != null && ui.getGameRules().get(CounterCraft.RETAKES) ? countercraft$RETAKES : value);
	}
}
