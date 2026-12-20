package com.youthxin.placefree.placement;

import io.netty.buffer.ByteBuf;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * One wire form for both placement kinds: fixed-point center (varints), transform, the
 * remembered-outline marker, then a kind flag and the content (block state id or the full item
 * stack, whose count is the placement count). Every S2C path and the chunk snapshot share it, so
 * block and item placements can never drift in field order. Outlines wrap the same content form
 * with their persistence kind.
 */
public final class PlacementCodec {
    private static final StreamCodec<ByteBuf, Optional<CompoundTag>> OPTIONAL_BLOCK_ENTITY =
            ByteBufCodecs.optional(ByteBufCodecs.COMPOUND_TAG);

    private PlacementCodec() {
    }

    public static void write(RegistryFriendlyByteBuf buffer, Placement placement) {
        buffer.writeVarInt(placement.center().x());
        buffer.writeVarInt(placement.center().y());
        buffer.writeVarInt(placement.center().z());
        placement.transform().write(buffer);
        buffer.writeBoolean(placement.rememberOutline());
        if (placement instanceof BlockPlacement block) {
            buffer.writeBoolean(false);
            buffer.writeVarInt(Block.getId(block.state()));
            OPTIONAL_BLOCK_ENTITY.encode(buffer, Optional.ofNullable(block.blockEntityData()));
        } else if (placement instanceof ItemPlacement item) {
            buffer.writeBoolean(true);
            ItemStack.STREAM_CODEC.encode(buffer, item.stack());
            ItemGeometry geometry = item.geometry();
            buffer.writeBoolean(geometry != null);
            if (geometry != null) {
                geometry.write(buffer);
            }
        } else {
            throw new IllegalArgumentException("Unknown placement kind: " + placement);
        }
    }

    public static Placement read(RegistryFriendlyByteBuf buffer) {
        PlacementPos center = new PlacementPos(
                buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt());
        PlacementTransform transform = PlacementTransform.read(buffer);
        boolean rememberOutline = buffer.readBoolean();
        if (buffer.readBoolean()) {
            ItemStack stack = ItemStack.STREAM_CODEC.decode(buffer);
            if (stack.isEmpty()) {
                throw new IllegalArgumentException("Empty item placement stack on the wire");
            }
            ItemGeometry geometry = buffer.readBoolean() ? ItemGeometry.read(buffer) : null;
            return new ItemPlacement(center, stack, transform, geometry, rememberOutline);
        }
        BlockState state = Block.stateById(buffer.readVarInt());
        CompoundTag blockEntityData = OPTIONAL_BLOCK_ENTITY.decode(buffer).orElse(null);
        return new BlockPlacement(center, state, transform, rememberOutline, blockEntityData);
    }

    /** One outline: the shared content form, then the remembered flag. */
    public static void writeOutline(RegistryFriendlyByteBuf buffer, PlacementOutline outline) {
        write(buffer, outline.content());
        buffer.writeBoolean(outline.remembered());
    }

    public static PlacementOutline readOutline(RegistryFriendlyByteBuf buffer) {
        Placement content = read(buffer);
        boolean remembered = buffer.readBoolean();
        return new PlacementOutline(content, remembered);
    }
}
