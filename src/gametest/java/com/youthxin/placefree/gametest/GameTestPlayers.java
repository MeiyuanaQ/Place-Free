package com.youthxin.placefree.gametest;

import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;

/**
 * Mock players with vanilla-synced abilities. {@link GameTestHelper#makeMockPlayer} overrides
 * isCreative/isSpectator but never touches abilities, so mayBuild stays at its default true
 * (an adventure mock would pass the server placement gate) and instabuild stays false (a
 * creative mock would consume items). Applying the vanilla {@link GameType#updatePlayerAbilities}
 * keeps the mock faithful to a real login's mode sync.
 */
public final class GameTestPlayers {
    private GameTestPlayers() {
    }

    public static Player mock(GameTestHelper helper, GameType gameType) {
        Player player = helper.makeMockPlayer(gameType);
        gameType.updatePlayerAbilities(player.getAbilities());
        return player;
    }
}
