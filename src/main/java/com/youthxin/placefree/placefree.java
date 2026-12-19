package com.youthxin.placefree;

import com.youthxin.placefree.placement.PlacementAttachments;
import com.youthxin.placefree.placement.PlacementNetwork;
import com.youthxin.placefree.placement.PlacementService;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

// The value here should match an entry in the META-INF/neoforge.mods.toml file
@Mod(placefree.MODID)
public class placefree {
    public static final String MODID = "placefree";

    public placefree(IEventBus modEventBus, ModContainer modContainer) {
        // Register the chunk attachment that stores free-placed blocks
        PlacementAttachments.register(modEventBus);
        // The payload protocol version comes from the mod metadata (gradle.properties
        // mod_version), so a version bump never edits a second Java constant.
        modEventBus.addListener((RegisterPayloadHandlersEvent event) ->
                PlacementNetwork.register(event, modContainer.getModInfo().getVersion().toString()));
        // A logout mid-break must not leave a stale survival break session behind.
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class,
                event -> PlacementService.abortBreaking(event.getEntity()));
    }
}
