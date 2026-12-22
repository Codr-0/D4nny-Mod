package com.codr.danny;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.function.Consumer;

public record SuperSensePayload(int[] entityIds, int durationTicks) implements CustomPacketPayload {

    public static Consumer<SuperSensePayload> clientHandler;

    public static final Type<SuperSensePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "super_sense"));

    public static final StreamCodec<FriendlyByteBuf, SuperSensePayload> STREAM_CODEC =
            StreamCodec.of(SuperSensePayload::encode, SuperSensePayload::decode);

    private static void encode(FriendlyByteBuf buf, SuperSensePayload payload) {
        buf.writeVarIntArray(payload.entityIds);
        buf.writeVarInt(payload.durationTicks);
    }

    private static SuperSensePayload decode(FriendlyByteBuf buf) {
        int[] ids = buf.readVarIntArray();
        int duration = buf.readVarInt();
        return new SuperSensePayload(ids, duration);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(SuperSensePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (clientHandler != null) {
                clientHandler.accept(payload);
            }
        });
    }
}
