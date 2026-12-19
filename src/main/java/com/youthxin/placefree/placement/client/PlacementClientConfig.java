package com.youthxin.placefree.placement.client;

import com.youthxin.placefree.placement.PlacementForm;
import java.util.Optional;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * The client-persistent BlockItem form state (spec Q24, issue 14): one global value shared by
 * every BlockItem, stored in {@code config/placefree-client.toml} through a NeoForge CLIENT
 * config, so it survives restarts. Only Alt+X in free-placement mode changes it; the
 * free-placement session lifecycle never resets it. {@link FormConfig#build()} is the factory
 * seam: the runtime holds one instance, tests build fresh instances over the same file to
 * simulate a restart.
 */
public final class PlacementClientConfig {
    private static final FormConfig CONFIG = FormConfig.build();

    private PlacementClientConfig() {
    }

    /** The spec registered with FML as a CLIENT config. */
    public static ModConfigSpec spec() {
        return CONFIG.spec();
    }

    public static PlacementForm blockItemForm() {
        return CONFIG.blockItemForm().get();
    }

    /**
     * The Alt+X switch decision (placement-feedback, switch-actionbar): only an active
     * free-placement session switches the form. Returns the form to switch to and announce,
     * or empty for a no-op press that must produce no feedback. Pure over its inputs — no
     * config access — so the reaction gate is unit-testable headless. The held item never
     * enters the decision: apple, block, or empty hand all switch the one global state.
     */
    public static Optional<PlacementForm> switchDecision(boolean sessionActive, PlacementForm current) {
        return sessionActive ? Optional.of(current.toggled()) : Optional.empty();
    }

    /**
     * The switch sound trigger (placement-feedback, switch-sound): a real switch plays
     * exactly one restrained click, a no-op press plays nothing. Derived from the same
     * switch decision ({@link #switchDecision}), so the sound only ever follows an actual
     * state change — never a parallel gate that could fire on a rejected press. Pure over
     * the decision — no Minecraft types — so the trigger and its restraint are unit-testable
     * headless; the runtime maps the trigger to {@code SoundEvents.UI_BUTTON_CLICK} and
     * plays it once.
     */
    public static <T> Optional<SwitchSound> switchSound(Optional<T> decision) {
        return decision.isPresent() ? Optional.of(SWITCH_SOUND) : Optional.empty();
    }

    /** One restrained switch click: volume well below full so the toggle stays subtle. */
    public record SwitchSound(float volume, float pitch) {
    }

    private static final SwitchSound SWITCH_SOUND = new SwitchSound(0.25F, 1.0F);

    /** Alt+X write side: store the switched form and write it through to the config file immediately. */
    public static void setBlockItemForm(PlacementForm form) {
        ModConfigSpec.EnumValue<PlacementForm> value = CONFIG.blockItemForm();
        value.set(form);
        value.save();
    }

    /** The effective form for a held stack: non-BlockItems are always ITEM (spec Q24). */
    public static PlacementForm formFor(ItemStack stack) {
        return PlacementForm.forItem(stack.getItem() instanceof BlockItem, blockItemForm());
    }

    /** One spec plus its values; a fresh instance reads whatever the file currently holds. */
    public record FormConfig(
            ModConfigSpec spec,
            ModConfigSpec.EnumValue<PlacementForm> blockItemForm) {
        public static FormConfig build() {
            ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
            ModConfigSpec.EnumValue<PlacementForm> value = builder
                    .comment(
                            "BlockItem placement form (spec Q24): BLOCK or ITEM.",
                            "One global state shared by every BlockItem, changed only by Alt+X in",
                            "free-placement mode; persists across restarts. Non-BlockItems are always ITEM.")
                    .defineEnum("blockItemForm", PlacementForm.BLOCK);
            return new FormConfig(builder.build(), value);
        }
    }
}
