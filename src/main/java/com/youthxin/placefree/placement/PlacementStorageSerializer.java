package com.youthxin.placefree.placement;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.attachment.IAttachmentHolder;
import net.neoforged.neoforge.attachment.IAttachmentSerializer;

/**
 * Chunk-NBT codec for the placement layer: one compound per placement holding the fixed-point
 * center, the content (a vanilla block state or an item stack, whose count is the placement
 * count) and, when non-identity, the rotation/scale transform. Real entries carry a
 * "rememberOutline" key only when the marker is set; remembered outlines use the same content
 * shape plus "outline" and "remembered" keys, while temporary outlines never reach disk. An
 * empty layer (no real placements, no remembered outlines) writes nothing, so the attachment key
 * disappears once the last placement is broken. Every entry carries "posVersion" 2 for its
 * 1/64 center; unversioned legacy entries are migrated from 1/16 on read. Block content fields
 * otherwise keep the pre-13 tag shape.
 */
public final class PlacementStorageSerializer implements IAttachmentSerializer<ListTag, PlacementStorage> {
    private static final int POSITION_FORMAT_VERSION = 2;

    @Override
    public PlacementStorage read(IAttachmentHolder holder, ListTag tag, HolderLookup.Provider provider) {
        PlacementStorage storage = new PlacementStorage((ChunkAccess) holder);
        for (Tag entry : tag) {
            CompoundTag compound = (CompoundTag) entry;
            Placement placement = readPlacement(compound, provider);
            if (placement == null) {
                continue;
            }
            if (compound.getBoolean("outline")) {
                // Only remembered outlines are written; absent keys on old saves read as plain
                // real placements.
                storage.addOutline(new PlacementOutline(placement, true));
            } else {
                storage.add(placement);
            }
        }
        return storage;
    }

    /** Read a 1/64 center, migrating entries from the unversioned legacy 1/16 format. */
    private static PlacementPos readCenter(CompoundTag compound) {
        int x = compound.getInt("x");
        int y = compound.getInt("y");
        int z = compound.getInt("z");
        if (compound.getInt("posVersion") < POSITION_FORMAT_VERSION) {
            // Missing version zero denotes the legacy 1/16 grid; version 2 is 1/64.
            x *= 4;
            y *= 4;
            z *= 4;
        }
        return new PlacementPos(x, y, z);
    }

    /**
     * Shared content parse for real and outline entries: center, state or item/geometry,
     * transform and the remembered-outline marker. Null when a saved item stack fails to parse
     * or a block state is air, including unknown blocks left behind by removed mods.
     */
    @Nullable
    private static Placement readPlacement(CompoundTag compound, HolderLookup.Provider provider) {
        PlacementPos center = readCenter(compound);
        PlacementTransform transform = readTransform(compound);
        boolean rememberOutline = compound.getBoolean("rememberOutline");
        if (compound.contains("item", Tag.TAG_COMPOUND)) {
            CompoundTag itemTag = compound.getCompound("item");
            ItemStack stack = ItemStack.parseOptional(provider, itemTag);
            if (stack.isEmpty()) {
                return null;
            }
            // Legacy saves may carry a "mount" compound; it is ignored — the stored
            // center is the plain authority and the record loads as a static placement.
            return new ItemPlacement(center, stack, transform, readGeometry(compound), rememberOutline);
        }
        BlockState state = NbtUtils.readBlockState(
                provider.lookupOrThrow(Registries.BLOCK), compound.getCompound("state"));
        if (state.isAir()) {
            return null;
        }
        CompoundTag blockEntityData = compound.contains("blockEntity", Tag.TAG_COMPOUND)
                ? compound.getCompound("blockEntity")
                : null;
        return new BlockPlacement(center, state, transform, rememberOutline, blockEntityData);
    }

    @Override
    public ListTag write(PlacementStorage storage, HolderLookup.Provider provider) {
        List<Placement> placements = storage.placements();
        List<PlacementOutline> remembered = new ArrayList<>();
        for (PlacementOutline outline : storage.outlines()) {
            if (outline.remembered()) {
                remembered.add(outline);
            }
        }
        if (placements.isEmpty() && remembered.isEmpty()) {
            return null;
        }
        ListTag tag = new ListTag();
        for (Placement placement : placements) {
            CompoundTag compound = writePlacement(placement, provider);
            if (compound != null) {
                tag.add(compound);
            }
        }
        for (PlacementOutline outline : remembered) {
            CompoundTag compound = writePlacement(outline.content(), provider);
            if (compound != null) {
                compound.putBoolean("outline", true);
                compound.putBoolean("remembered", true);
                tag.add(compound);
            }
        }
        return tag.isEmpty() ? null : tag;
    }

    /** One entry's content tags, shared by real placements and remembered outlines. */
    @Nullable
    private static CompoundTag writePlacement(Placement placement, HolderLookup.Provider provider) {
        CompoundTag compound = new CompoundTag();
        compound.putInt("posVersion", POSITION_FORMAT_VERSION);
        compound.putInt("x", placement.center().x());
        compound.putInt("y", placement.center().y());
        compound.putInt("z", placement.center().z());
        if (placement instanceof BlockPlacement block) {
            if (block.state().isAir()) {
                return null;
            }
            compound.put("state", NbtUtils.writeBlockState(block.state()));
            CompoundTag blockEntityData = block.blockEntityData();
            if (blockEntityData != null) {
                compound.put("blockEntity", blockEntityData);
            }
        } else if (placement instanceof ItemPlacement item) {
            compound.put("item", item.stack().save(provider));
            writeGeometry(compound, item.geometry());
        }
        writeTransform(compound, placement.transform());
        if (placement.rememberOutline()) {
            compound.putBoolean("rememberOutline", true);
        }
        return compound;
    }

    /**
     * Transform tags: identity rotation omits its tags and scale 1 omits its tag, so pre-08
     * saves stay byte-identical.
     */
    static void writeTransform(CompoundTag compound, PlacementTransform transform) {
        if (!transform.rotation().isIdentity()) {
            compound.putFloat("rotationX", transform.rotation().x());
            compound.putFloat("rotationY", transform.rotation().y());
            compound.putFloat("rotationZ", transform.rotation().z());
        }
        if (transform.scale() != 1.0F) {
            compound.putFloat("scale", transform.scale());
        }
    }

    /**
     * Optional measured item geometry and its pick-quad grid: absent for legacy boxes and for
     * item-form BlockItems placed before the snapshot existed, so old saves load unchanged. An
     * absent quad list reads as an empty legacy grid, and an absent revision reads as
     * {@link ItemGeometry#LEGACY_REVISION} (and writes no key). Invalid floats, malformed quads,
     * unsupported revisions or too many quads are sanitized back to "no snapshot" at the read boundary.
     */
    static void writeGeometry(CompoundTag compound, @Nullable ItemGeometry geometry) {
        if (geometry == null) {
            return;
        }
        CompoundTag tag = new CompoundTag();
        tag.putFloat("x", (float) geometry.halfExtents().x);
        tag.putFloat("y", (float) geometry.halfExtents().y);
        tag.putFloat("z", (float) geometry.halfExtents().z);
        tag.putFloat("unit", geometry.unit());
        if (geometry.revision() != ItemGeometry.LEGACY_REVISION) {
            tag.putInt("revision", geometry.revision());
        }
        if (!geometry.pickQuads().isEmpty()) {
            ListTag quads = new ListTag();
            for (ItemGeometry.PickQuad quad : geometry.pickQuads()) {
                CompoundTag quadTag = new CompoundTag();
                putQuadVec(quadTag, "a", quad.a());
                putQuadVec(quadTag, "b", quad.b());
                putQuadVec(quadTag, "c", quad.c());
                putQuadVec(quadTag, "d", quad.d());
                quads.add(quadTag);
            }
            tag.put("pickQuads", quads);
        }
        compound.put("geometry", tag);
    }

    private static void putQuadVec(CompoundTag quadTag, String prefix, Vec3 v) {
        quadTag.putFloat(prefix + "x", (float) v.x);
        quadTag.putFloat(prefix + "y", (float) v.y);
        quadTag.putFloat(prefix + "z", (float) v.z);
    }

    @Nullable
    static ItemGeometry readGeometry(CompoundTag compound) {
        if (!compound.contains("geometry", Tag.TAG_COMPOUND)) {
            return null;
        }
        CompoundTag tag = compound.getCompound("geometry");
        List<ItemGeometry.PickQuad> quads = new ArrayList<>();
        if (tag.contains("pickQuads")) {
            if (!(tag.get("pickQuads") instanceof ListTag quadTags)) {
                return null;
            }
            if (quadTags.size() > ItemGeometry.MAX_PICK_QUADS) {
                return null;
            }
            for (int i = 0; i < quadTags.size(); i++) {
                if (!(quadTags.get(i) instanceof CompoundTag quadTag)) {
                    return null;
                }
                Vec3 a = readQuadVec(quadTag, "a");
                Vec3 b = readQuadVec(quadTag, "b");
                Vec3 c = readQuadVec(quadTag, "c");
                Vec3 d = readQuadVec(quadTag, "d");
                if (a == null || b == null || c == null || d == null) {
                    return null;
                }
                quads.add(new ItemGeometry.PickQuad(a, b, c, d));
            }
        }
        return ItemGeometry.sanitize(new ItemGeometry(
                new Vec3(tag.getFloat("x"), tag.getFloat("y"), tag.getFloat("z")),
                tag.getFloat("unit"), quads, tag.getInt("revision")));
    }

    @Nullable
    private static Vec3 readQuadVec(CompoundTag quadTag, String prefix) {
        if (!quadTag.contains(prefix + "x", Tag.TAG_FLOAT)
                || !quadTag.contains(prefix + "y", Tag.TAG_FLOAT)
                || !quadTag.contains(prefix + "z", Tag.TAG_FLOAT)) {
            return null;
        }
        return new Vec3(
                quadTag.getFloat(prefix + "x"),
                quadTag.getFloat(prefix + "y"),
                quadTag.getFloat(prefix + "z"));
    }

    static PlacementTransform readTransform(CompoundTag compound) {
        // Absent rotation tags read as 0 (identity); absent scale defaults to 1 so pre-08
        // saves (center+state only) stay loadable.
        return new PlacementTransform(
                new PlacementRotation(
                        compound.getFloat("rotationX"),
                        compound.getFloat("rotationY"),
                        compound.getFloat("rotationZ")),
                compound.contains("scale", Tag.TAG_FLOAT) ? compound.getFloat("scale") : 1.0F);
    }
}
