package com.youthxin.placefree.placement.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.youthxin.placefree.placement.PlacementForm;
import com.youthxin.placefree.placement.PlacementRotation;
import com.youthxin.placefree.placement.PlacementTransform;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Issue 14 persistent form state (spec Q24): the CLIENT config spec defaults to BLOCK, reads a
 * stored form back through a fresh spec instance over the same toml file (the restart boundary),
 * corrects an invalid stored value to the default, and is never touched by the free-placement
 * session lifecycle. Also covers the placement-feedback Alt+X switch decision: a pure gate that
 * switches and names the target form only while the session is active.
 *
 * <p>FML owns the runtime file load/save; headless tests drive the spec's own correct/read path
 * over a real {@link CommentedFileConfig}. The write side mirrors {@code ConfigValue.set}: the
 * enum value goes into the backing config, then the file is saved. The actual Alt+X write and
 * the in-game restart are confirmed by the Windows acceptance.
 */
class PlacementClientConfigTest {
    @TempDir
    Path dir;

    private Path file() {
        return this.dir.resolve("placefree-client.toml");
    }

    /** The restart read path: load the file, correct it against the spec, read the form value. */
    private static PlacementForm read(PlacementClientConfig.FormConfig config, CommentedFileConfig file) {
        file.load();
        config.spec().correct(file);
        return config.blockItemForm()
                .getRaw(file, config.blockItemForm().getPath(), config.blockItemForm()::getDefault);
    }

    @Test
    void firstRunDefaultsToBlockForm() {
        PlacementClientConfig.FormConfig config = PlacementClientConfig.FormConfig.build();
        try (CommentedFileConfig file = CommentedFileConfig.builder(this.file()).sync().build()) {
            assertEquals(PlacementForm.BLOCK, read(config, file));
        }
    }

    @Test
    void storedFormSurvivesARestartInBothDirections() {
        Path path = this.file();
        PlacementClientConfig.FormConfig first = PlacementClientConfig.FormConfig.build();
        try (CommentedFileConfig file = CommentedFileConfig.builder(path).sync().build()) {
            assertEquals(PlacementForm.BLOCK, read(first, file));
            file.set("blockItemForm", PlacementForm.ITEM);
            file.save();
        }

        // Restart: a fresh spec instance reads the same file.
        PlacementClientConfig.FormConfig second = PlacementClientConfig.FormConfig.build();
        try (CommentedFileConfig file = CommentedFileConfig.builder(path).sync().build()) {
            assertEquals(PlacementForm.ITEM, read(second, file));
            file.set("blockItemForm", PlacementForm.BLOCK);
            file.save();
        }

        PlacementClientConfig.FormConfig third = PlacementClientConfig.FormConfig.build();
        try (CommentedFileConfig file = CommentedFileConfig.builder(path).sync().build()) {
            assertEquals(PlacementForm.BLOCK, read(third, file));
        }
    }

    @Test
    void invalidStoredValueCorrectsToTheBlockDefault() {
        Path path = this.file();
        try (CommentedFileConfig file = CommentedFileConfig.builder(path).sync().build()) {
            file.set("blockItemForm", "SIDEWAYS");
            file.save();
        }
        PlacementClientConfig.FormConfig config = PlacementClientConfig.FormConfig.build();
        try (CommentedFileConfig file = CommentedFileConfig.builder(path).sync().build()) {
            assertEquals(PlacementForm.BLOCK, read(config, file));
        }
    }

    @Test
    void sessionLifecycleNeverResetsTheStoredForm() {
        Path path = this.file();
        PlacementClientConfig.FormConfig config = PlacementClientConfig.FormConfig.build();
        try (CommentedFileConfig file = CommentedFileConfig.builder(path).sync().build()) {
            read(config, file);
            file.set("blockItemForm", PlacementForm.ITEM);
            file.save();
        }

        // Enter, adjust, release, re-enter: the form state lives in the config, not the session.
        FreePlacementSession session = new FreePlacementSession();
        session.setKeyHeld(true, PlacementTransform.IDENTITY);
        session.setTransform(new PlacementTransform(new PlacementRotation(15.0F, 0.0F, 0.0F), 1.0F));
        session.setKeyHeld(false, PlacementTransform.IDENTITY);
        session.setKeyHeld(true, PlacementTransform.IDENTITY);
        session.setKeyHeld(false, PlacementTransform.IDENTITY);

        try (CommentedFileConfig file = CommentedFileConfig.builder(path).sync().build()) {
            assertEquals(PlacementForm.ITEM, read(config, file));
        }
    }

    // placement-feedback (switch-actionbar): the Alt+X state-handler decision. It is a pure gate
    // over the session and the current form; the held item (apple / block / empty hand) never
    // enters it, so every legal press switches the one global form and announces the same target.

    @Test
    void activeSessionSwitchesAndNamesTheTargetForm() {
        assertEquals(Optional.of(PlacementForm.ITEM),
                PlacementClientConfig.switchDecision(true, PlacementForm.BLOCK));
        assertEquals(Optional.of(PlacementForm.BLOCK),
                PlacementClientConfig.switchDecision(true, PlacementForm.ITEM));
    }

    @Test
    void inactiveSessionProducesNoSwitchAndNoFeedback() {
        assertEquals(Optional.empty(), PlacementClientConfig.switchDecision(false, PlacementForm.BLOCK));
        assertEquals(Optional.empty(), PlacementClientConfig.switchDecision(false, PlacementForm.ITEM));
    }

    // placement-feedback (switch-sound): the Alt+X sound trigger follows the same switch decision,
    // so a real switch plays exactly one restrained click and a no-op press plays nothing. The
    // runtime maps the trigger to UI_BUTTON_CLICK and plays it once; the actual audio is confirmed
    // by the Windows acceptance.

    @Test
    void validSwitchTriggersOneRestrainedSound() {
        for (PlacementForm form : PlacementForm.values()) {
            Optional<PlacementClientConfig.SwitchSound> sound =
                    PlacementClientConfig.switchSound(Optional.of(form));
            assertTrue(sound.isPresent(), "a real switch must trigger exactly one click");
            assertTrue(sound.get().volume() > 0.0F && sound.get().volume() < 1.0F,
                    "the switch click must stay restrained, below full volume");
        }
    }

    @Test
    void invalidSwitchTriggersNoSound() {
        assertEquals(Optional.empty(), PlacementClientConfig.switchSound(Optional.empty()));
    }
}
