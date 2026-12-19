package com.youthxin.placefree.placement;

import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Runs the native openable-block algorithm without materializing a grid block. */
public final class PlacementInteraction {
    private static final ThreadLocal<Capture> CAPTURE = new ThreadLocal<>();

    private PlacementInteraction() {
    }

    /** The shared client/server classification; material permissions remain vanilla's decision. */
    public static boolean isOpenable(BlockState state) {
        return state.is(BlockTags.DOORS) || state.is(BlockTags.TRAPDOORS) || state.is(BlockTags.FENCE_GATES);
    }

    /**
     * Captures exactly one same-origin state replacement. All world writes, scheduled ticks and
     * game events reached by the native algorithm stay isolated from the co-located real world.
     */
    static Optional<Result> interact(
            ServerLevel level, ServerPlayer player, BlockPlacement target, BlockHitResult hit) {
        BlockState original = target.state();
        if (!isOpenable(original)) {
            return Optional.empty();
        }
        BlockPos origin = target.center().blockPos();
        BlockHitResult originHit = new BlockHitResult(
                hit.getLocation(), hit.getDirection(), origin, hit.isInside());
        try (Capture capture = new Capture(level, player, origin, original)) {
            InteractionResult action = original.useWithoutItem(level, player, originHit);
            return capture.finish(action)
                    .map(captured -> new Result(
                            replaceState(target, captured.state()), captured.sound()));
        }
    }

    static BlockPlacement replaceState(BlockPlacement target, BlockState state) {
        return new BlockPlacement(
                target.center(), state, target.transform(), target.rememberOutline());
    }

    /** Null means no active capture; otherwise the value is the isolated setBlock result. */
    @Nullable
    public static Boolean captureSetBlock(
            Level level, BlockPos pos, BlockState state, int flags, int recursionLeft) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return null;
        }
        if (capture.level != level
                || !capture.origin.equals(pos)
                || capture.originalState.getBlock() != state.getBlock()
                || state.isAir()
                || capture.capturedState != null) {
            capture.invalid = true;
            return false;
        }
        capture.capturedState = state;
        return true;
    }

    /** True suppresses a scheduled tick; false means ordinary world behavior must continue. */
    public static boolean captureScheduleTick(BlockPos pos) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return false;
        }
        capture.checkTarget(pos);
        return true;
    }

    /** True suppresses a game event; false means ordinary world behavior must continue. */
    public static boolean captureGameEvent(LevelAccessor level, Entity entity, Holder<GameEvent> event, BlockPos pos) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return false;
        }
        capture.checkTarget(level, pos);
        if (entity != capture.player) {
            capture.invalid = true;
        }
        return true;
    }

    /** Vec3 variant used by other LevelAccessor callers of the same native event mechanism. */
    public static boolean captureGameEvent(
            LevelAccessor level, Entity entity, Holder<GameEvent> event, Vec3 pos) {
        return captureGameEvent(level, entity, event, BlockPos.containing(pos));
    }

    /** Captures the native feedback for a post-commit, actor-only sound packet. */
    public static boolean captureSound(
            Level level,
            @Nullable Player player,
            BlockPos pos,
            SoundEvent sound,
            SoundSource source,
            float volume,
            float pitch) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return false;
        }
        capture.checkTarget(level, pos);
        if (player != capture.player || capture.capturedSound != null) {
            capture.invalid = true;
        } else {
            capture.capturedSound = new CapturedSound(pos.immutable(), sound, source, volume, pitch);
        }
        return true;
    }

    record Result(BlockPlacement placement, @Nullable CapturedSound sound) {
        void replaySound(ServerPlayer player) {
            if (this.sound != null) {
                this.sound.sendTo(player);
            }
        }
    }

    record CapturedSound(BlockPos pos, SoundEvent sound, SoundSource source, float volume, float pitch) {
        void sendTo(ServerPlayer player) {
            player.connection.send(new ClientboundSoundPacket(
                    BuiltInRegistries.SOUND_EVENT.wrapAsHolder(this.sound),
                    this.source,
                    this.pos.getX() + 0.5,
                    this.pos.getY() + 0.5,
                    this.pos.getZ() + 0.5,
                    this.volume,
                    this.pitch,
                    player.getRandom().nextLong()));
        }
    }

    record Captured(BlockState state, @Nullable CapturedSound sound) {
    }

    /** Thread-local because mixin callbacks and the native call share one server thread. */
    static final class Capture implements AutoCloseable {
        private final Level level;
        private final ServerPlayer player;
        private final BlockPos origin;
        private final BlockState originalState;
        private BlockState capturedState;
        private CapturedSound capturedSound;
        private boolean invalid;

        Capture(Level level, ServerPlayer player, BlockPos origin, BlockState originalState) {
            if (CAPTURE.get() != null) {
                throw new IllegalStateException("Nested placement interaction capture");
            }
            this.level = level;
            this.player = player;
            this.origin = origin.immutable();
            this.originalState = originalState;
            CAPTURE.set(this);
        }

        private void checkTarget(LevelAccessor callLevel, BlockPos pos) {
            if (this.level != callLevel) {
                this.invalid = true;
            }
            checkTarget(pos);
        }

        private void checkTarget(BlockPos pos) {
            if (!this.origin.equals(pos)) {
                this.invalid = true;
            }
        }

        Optional<Captured> finish(InteractionResult action) {
            if (this.invalid || this.capturedState == null || !action.consumesAction()) {
                return Optional.empty();
            }
            return Optional.of(new Captured(this.capturedState, this.capturedSound));
        }

        @Override
        public void close() {
            CAPTURE.remove();
        }
    }
}
