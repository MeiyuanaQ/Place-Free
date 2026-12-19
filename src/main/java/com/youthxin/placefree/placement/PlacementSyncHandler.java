package com.youthxin.placefree.placement;

import com.youthxin.placefree.placement.client.ClientPlacementHandler;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.neoforged.neoforge.attachment.AttachmentSyncHandler;
import net.neoforged.neoforge.attachment.IAttachmentHolder;

/**
 * NeoForge attachment sync for the placement layer. Both the initial chunk sync and every
 * authoritative full-layer resend ({@code LevelChunk.syncData}) carry the whole layer in the
 * shared {@link PlacementCodec} form: a varint placement count, one record per placement, then a
 * varint outline count and one record per outline (temporary outlines included, owner UUID in
 * tow). NeoForge itself frames the has-attachment boolean and the attachment type ids.
 */
final class PlacementSyncHandler implements AttachmentSyncHandler<PlacementStorage> {
    @Override
    public void write(RegistryFriendlyByteBuf buf, PlacementStorage attachment, boolean initialSync) {
        List<Placement> placements = attachment.placements();
        buf.writeVarInt(placements.size());
        for (Placement placement : placements) {
            PlacementCodec.write(buf, placement);
        }
        List<PlacementOutline> outlines = attachment.outlines();
        buf.writeVarInt(outlines.size());
        for (PlacementOutline outline : outlines) {
            PlacementCodec.writeOutline(buf, outline);
        }
    }

    @Override
    public PlacementStorage read(
            IAttachmentHolder holder, RegistryFriendlyByteBuf buf, @Nullable PlacementStorage previousValue) {
        int size = buf.readVarInt();
        List<Placement> placements = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            placements.add(PlacementCodec.read(buf));
        }
        int outlineCount = buf.readVarInt();
        List<PlacementOutline> outlines = new ArrayList<>(outlineCount);
        for (int i = 0; i < outlineCount; i++) {
            outlines.add(PlacementCodec.readOutline(buf));
        }
        ChunkAccess chunk = (ChunkAccess) holder;
        PlacementStorage storage = new PlacementStorage(chunk, placements, outlines);
        // NeoForge installs the returned storage only after read returns, but the snapshot side
        // effects reconcile against the chunk's installed layer, so install it up front.
        // Client-side setData never syncs (chunk sync is server-only), and NeoForge's later
        // install of the same instance is idempotent.
        chunk.setData(PlacementAttachments.BLOCK_PLACEMENTS.get(), storage);
        ClientPlacementHandler.receiveSnapshot(previousValue, storage);
        return storage;
    }
}
