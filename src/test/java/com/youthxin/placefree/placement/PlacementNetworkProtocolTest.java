package com.youthxin.placefree.placement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.youthxin.placefree.placefree;
import com.youthxin.placefree.testsupport.NeoForgeTestBootstrap;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import net.neoforged.neoforgespi.language.IModInfo;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Payload protocol compatibility: bumping the mod metadata version must not change the wire
 * protocol version, which stays pinned to 1.3.0 so clients still handshake with
 * 1.3.0 servers.
 */
class PlacementNetworkProtocolTest {
    @BeforeAll
    static void bootstrap() {
        NeoForgeTestBootstrap.bootstrap();
    }

    @Test
    void modConstructorRegistersFixedProtocolVersionDespiteMetadataVersionBump() {
        List<Consumer<Event>> listeners = new ArrayList<>();
        IEventBus modEventBus = (IEventBus) Proxy.newProxyInstance(
                IEventBus.class.getClassLoader(),
                new Class<?>[]{IEventBus.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("addListener") && args != null) {
                        for (Object arg : args) {
                            if (arg instanceof Consumer<?> consumer) {
                                @SuppressWarnings("unchecked")
                                Consumer<Event> cast = (Consumer<Event>) consumer;
                                listeners.add(cast);
                            }
                        }
                    }
                    return null;
                });

        IModInfo modInfo = (IModInfo) Proxy.newProxyInstance(
                IModInfo.class.getClassLoader(),
                new Class<?>[]{IModInfo.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getModId" -> placefree.MODID;
                    case "getVersion" -> new DefaultArtifactVersion("9.9.9");
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        ModContainer modContainer = new ModContainer(modInfo) {
            @Override
            public IEventBus getEventBus() {
                return modEventBus;
            }
        };

        new placefree(modEventBus, modContainer);

        RecordingPayloadHandlersEvent event = new RecordingPayloadHandlersEvent();
        for (Consumer<Event> listener : listeners) {
            try {
                listener.accept(event);
            } catch (ClassCastException otherEventType) {
                // DeferredRegister listeners expect RegisterEvent rather than payload handlers.
            }
        }

        assertEquals(List.of("1.3.0"), event.versions);
        assertEquals(Set.of(
                PlacementRequestPayload.TYPE,
                PlacementPlacedPayload.TYPE,
                BreakPlacementPayload.TYPE,
                PlacementTransformPayload.TYPE,
                PlacementTransformRejectedPayload.TYPE,
                PlacementRestoreRequestPayload.TYPE,
                PlacementOutlineClearRequestPayload.TYPE,
                PlacementRetrieveRequestPayload.TYPE,
                PlacementBrokenPayload.TYPE,
                PlacementGeometryUpgradePayload.TYPE), Set.copyOf(event.payloadTypes));
    }

    @Test
    void protocolConstantMatchesPayloadReleaseVersion() {
        assertEquals("1.3.0", placefree.PAYLOAD_PROTOCOL_VERSION);
        assertTrue(new DefaultArtifactVersion("1.3.0")
                .equals(new DefaultArtifactVersion(placefree.PAYLOAD_PROTOCOL_VERSION)));
    }

    private static final class RecordingPayloadHandlersEvent extends RegisterPayloadHandlersEvent {
        final List<String> versions = new ArrayList<>();
        final List<CustomPacketPayload.Type<?>> payloadTypes = new ArrayList<>();

        @Override
        public PayloadRegistrar registrar(String version) {
            versions.add(version);
            return new PayloadRegistrar(version) {
                @Override
                public <T extends CustomPacketPayload> PayloadRegistrar playToServer(
                        CustomPacketPayload.Type<T> type,
                        StreamCodec<? super RegistryFriendlyByteBuf, T> reader,
                        IPayloadHandler<T> handler) {
                    payloadTypes.add(type);
                    return this;
                }

                @Override
                public <T extends CustomPacketPayload> PayloadRegistrar playToClient(
                        CustomPacketPayload.Type<T> type,
                        StreamCodec<? super RegistryFriendlyByteBuf, T> reader,
                        IPayloadHandler<T> handler) {
                    payloadTypes.add(type);
                    return this;
                }
            };
        }
    }
}
