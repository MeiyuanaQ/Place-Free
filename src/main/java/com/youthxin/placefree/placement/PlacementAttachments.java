package com.youthxin.placefree.placement;

import com.youthxin.placefree.placefree;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/**
 * Registers the chunk data attachment that owns a chunk's placement layer.
 */
public final class PlacementAttachments {
    private static final DeferredRegister<AttachmentType<?>> ATTACHMENT_TYPES =
            DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, placefree.MODID);

    public static final DeferredHolder<AttachmentType<?>, AttachmentType<PlacementStorage>> BLOCK_PLACEMENTS =
            ATTACHMENT_TYPES.register(
                    "block_placements",
                    () -> AttachmentType.builder(holder -> new PlacementStorage((ChunkAccess) holder))
                            .serialize(new PlacementStorageSerializer())
                            .sync(new PlacementSyncHandler())
                            .build());

    private PlacementAttachments() {
    }

    public static void register(IEventBus modBus) {
        ATTACHMENT_TYPES.register(modBus);
    }
}
