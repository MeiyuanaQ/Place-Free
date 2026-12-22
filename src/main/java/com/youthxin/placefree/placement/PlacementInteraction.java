package com.youthxin.placefree.placement;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;

/** Runs native block interactions without materializing a grid block. */
public final class PlacementInteraction {
    private static final ThreadLocal<Capture> CAPTURE = new ThreadLocal<>();

    private PlacementInteraction() {
    }

    /** Cross-block replacement cannot carry the old block's entity snapshot into the new block. */
    static BlockPlacement replaceState(BlockPlacement target, BlockState state) {
        return target.state().getBlock() == state.getBlock()
                ? target.withState(state)
                : new BlockPlacement(target.center(), state, target.transform(), target.rememberOutline());
    }

    /**
     * Returns the virtual state at the captured origin, or null when the ordinary world should be
     * read. The pre-write original state is returned until the first captured write, then the
     * latest captured state. Fluid reads derive from that state's {@code getFluidState()}.
     */
    @Nullable
    public static BlockState captureBlockState(Level level, BlockPos pos) {
        Capture capture = CAPTURE.get();
        if (capture == null || capture.level != level || !capture.origin.equals(pos)) {
            return null;
        }
        return capture.capturedState != null ? capture.capturedState : capture.originalState;
    }

    /** Null means no active capture; otherwise the value is the isolated setBlock result. */
    @Nullable
    public static Boolean captureSetBlock(
            Level level, BlockPos pos, BlockState state, int flags, int recursionLeft) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return null;
        }
        if (capture.invalid) {
            return false;
        }
        if (capture.level != level || !capture.origin.equals(pos) || state.hasBlockEntity()) {
            capture.invalid = true;
            return false;
        }
        capture.capturedState = state;
        return true;
    }

    /** Scheduled ticks have no persistent virtual scheduler; suppress one and fail the transaction. */
    public static boolean captureScheduleTick(BlockPos pos) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return false;
        }
        capture.checkTarget(pos);
        capture.invalid = true;
        return true;
    }

    /** True suppresses a game event; false means ordinary world behavior must continue. */
    public static boolean captureGameEvent(
            LevelAccessor level, Entity entity, Holder<GameEvent> event, Vec3 pos) {
        return captureGameEvent(level, event, pos, new GameEvent.Context(entity, null));
    }

    /** Concrete Level hook: retain the native event context while moving its position. */
    public static boolean captureGameEvent(
            LevelAccessor level, Holder<GameEvent> event, Vec3 pos, GameEvent.Context context) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return false;
        }
        capture.checkTarget(level, BlockPos.containing(pos));
        Entity entity = context.sourceEntity();
        if (entity != null && entity != capture.player) {
            capture.invalid = true;
        }
        if (!capture.invalid) {
            capture.capturedGameEvents.add(
                    new CapturedGameEvent(event, capture.toWorld(pos), context));
        }
        return true;
    }

    /** BlockPos variant used by native callers of the same event mechanism. */
    public static boolean captureGameEvent(
            LevelAccessor level, Entity entity, Holder<GameEvent> event, BlockPos pos) {
        return captureGameEvent(level, entity, event, Vec3.atCenterOf(pos));
    }

    /** Unsupported world side effects are suppressed before they reach the co-located real world. */
    public static boolean captureUnsupportedSideEffect(LevelAccessor level, BlockPos pos) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return false;
        }
        capture.checkTarget(level, pos);
        capture.invalid = true;
        return true;
    }

    /**
     * Item drops join the transaction; every other entity spawn is unsupported and fails closed.
     * Null means no capture. A captured item entity is accepted at its original player/world
     * position, while an entity created inside the virtual origin is moved into placement space.
     */
    @Nullable
    public static Boolean captureEntity(LevelAccessor level, Entity entity) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return null;
        }
        if (capture.invalid || capture.level != level || !(entity instanceof ItemEntity)) {
            capture.invalid = true;
            return false;
        }
        if (BlockPos.containing(entity.position()).equals(capture.origin)
                && (capture.player == null
                        || entity.getX() != capture.player.getX()
                        || entity.getY() != capture.player.getEyeY() - 0.3
                        || entity.getZ() != capture.player.getZ())) {
            entity.setPos(capture.toWorld(entity.position()));
            entity.setDeltaMovement(capture.shape.toWorldDirection(entity.getDeltaMovement()));
        }
        capture.capturedEntities.add(entity);
        return true;
    }

    /** Unit-test convenience for the concrete Holder-based server sound path. */
    public static boolean captureSound(
            Level level,
            @Nullable Player player,
            BlockPos pos,
            SoundEvent sound,
            SoundSource source,
            float volume,
            float pitch) {
        return captureSound(
                level,
                player,
                Vec3.atCenterOf(pos),
                BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound),
                source,
                volume,
                pitch,
                0L);
    }

    /** Captures a direct seeded sound for post-commit replay at its transformed world position. */
    public static boolean captureSound(
            Level level,
            @Nullable Player player,
            Vec3 pos,
            Holder<SoundEvent> sound,
            SoundSource source,
            float volume,
            float pitch,
            long seed) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return false;
        }
        capture.checkTarget(level, BlockPos.containing(pos));
        if (player != null && player != capture.player) {
            capture.invalid = true;
        }
        if (!capture.invalid) {
            capture.capturedSounds.add(new CapturedSound(
                    capture.toWorld(pos), sound, source, volume, pitch, seed, player != null));
        }
        return true;
    }

    /**
     * Maps client-predicted feedback into placement space. Null means no active capture; a
     * Feedback with a null position means the effect must be suppressed because it escaped the
     * virtual origin or used another actor. Velocity rotates with the placement but is not scaled.
     */
    @Nullable
    public static Feedback predictParticle(Level level, Vec3 pos, Vec3 velocity) {
        return predictFeedback(level, null, pos, velocity);
    }

    /** Positional direct seeded sounds follow the same client prediction transform as particles. */
    @Nullable
    public static Feedback predictSound(Level level, @Nullable Player player, Vec3 pos) {
        return predictFeedback(level, player, pos, Vec3.ZERO);
    }

    @Nullable
    private static Feedback predictFeedback(
            Level level, @Nullable Player player, Vec3 pos, Vec3 velocity) {
        Capture capture = CAPTURE.get();
        if (capture == null) {
            return null;
        }
        capture.checkTarget(level, BlockPos.containing(pos));
        if (player != null && player != capture.player) {
            capture.invalid = true;
        }
        if (capture.invalid) {
            return new Feedback(null, null);
        }
        return new Feedback(capture.toWorld(pos), capture.shape.toWorldDirection(velocity));
    }

    /** A transformed client effect, or two nulls when an active capture rejected it. */
    public record Feedback(@Nullable Vec3 pos, @Nullable Vec3 velocity) {
    }

    record CapturedSound(
            Vec3 pos,
            Holder<SoundEvent> sound,
            SoundSource source,
            float volume,
            float pitch,
            long seed,
            boolean excludeActor) {
        void replay(ServerLevel level, ServerPlayer actor) {
            level.playSeededSound(
                    this.excludeActor ? actor : null,
                    this.pos.x,
                    this.pos.y,
                    this.pos.z,
                    this.sound,
                    this.source,
                    this.volume,
                    this.pitch,
                    this.seed);
        }
    }

    record CapturedGameEvent(Holder<GameEvent> event, Vec3 pos, GameEvent.Context context) {
        void replay(ServerLevel level) {
            level.gameEvent(this.event, this.pos, this.context);
        }
    }

    /** A null state means a consuming native action without a persistent state change. */
    public record Captured(
            @Nullable BlockState state,
            List<CapturedSound> sounds,
            List<Entity> entities,
            List<CapturedGameEvent> gameEvents) {
    }

    /** A null placement is a committed air state and therefore deletes the stored record. */
    record Result(
            @Nullable BlockPlacement placement,
            List<CapturedSound> sounds,
            List<Entity> entities,
            List<CapturedGameEvent> gameEvents) {
        void replayEffects(ServerLevel level, ServerPlayer player) {
            for (Entity entity : this.entities) {
                level.addFreshEntity(entity);
            }
            for (CapturedSound sound : this.sounds) {
                sound.replay(level, player);
            }
            for (CapturedGameEvent event : this.gameEvents) {
                event.replay(level);
            }
        }
    }

    /** Thread-local because mixin callbacks and the native call share one client or server thread. */
    public static final class Capture implements AutoCloseable {
        private final Level level;
        private final Player player;
        private final BlockPos origin;
        private final BlockState originalState;
        private final PlacementShape shape;
        private final List<Entity> capturedEntities = new ArrayList<>();
        private final List<CapturedSound> capturedSounds = new ArrayList<>();
        private final List<CapturedGameEvent> capturedGameEvents = new ArrayList<>();
        private BlockState capturedState;
        private boolean invalid;

        public Capture(Level level, Player player, BlockPos origin, BlockState originalState) {
            this(level, player, origin, originalState, identityShape(origin));
        }

        public Capture(
                Level level, Player player, BlockPos origin, BlockState originalState, PlacementShape shape) {
            if (CAPTURE.get() != null) {
                throw new IllegalStateException("Nested placement interaction capture");
            }
            this.level = level;
            this.player = player;
            this.origin = origin.immutable();
            this.originalState = originalState;
            this.shape = shape;
            CAPTURE.set(this);
        }

        private static PlacementShape identityShape(BlockPos origin) {
            return PlacementShape.of(
                    new PlacementPos(
                            origin.getX() * PlacementPos.UNITS_PER_BLOCK + PlacementPos.UNITS_PER_BLOCK / 2,
                            origin.getY() * PlacementPos.UNITS_PER_BLOCK + PlacementPos.UNITS_PER_BLOCK / 2,
                            origin.getZ() * PlacementPos.UNITS_PER_BLOCK + PlacementPos.UNITS_PER_BLOCK / 2),
                    PlacementTransform.IDENTITY,
                    PlacementShape.LocalBox.UNIT_CUBE);
        }

        private Vec3 toWorld(Vec3 originPoint) {
            Vec3 localPoint = originPoint.subtract(this.origin.getX(), this.origin.getY(), this.origin.getZ());
            return this.shape.toBlockWorld(localPoint);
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

        public boolean isInvalid() {
            return this.invalid;
        }

        /** Whether a non-consuming action touched state or feedback and therefore needs item rollback. */
        public boolean hasActivity() {
            return this.capturedState != null
                    || !this.capturedSounds.isEmpty()
                    || !this.capturedEntities.isEmpty()
                    || !this.capturedGameEvents.isEmpty();
        }

        public Optional<Captured> finish(InteractionResult action) {
            if (this.invalid || !action.consumesAction()) {
                return Optional.empty();
            }
            BlockState changed = this.capturedState != this.originalState ? this.capturedState : null;
            return Optional.of(new Captured(
                    changed,
                    List.copyOf(this.capturedSounds),
                    List.copyOf(this.capturedEntities),
                    List.copyOf(this.capturedGameEvents)));
        }

        @Override
        public void close() {
            CAPTURE.remove();
        }
    }
}
