package com.codr.danny;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record ModAbilityPayload(int slot, boolean pressed) implements CustomPacketPayload {

    public static final Type<ModAbilityPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "mod_ability"));

    public static final StreamCodec<ByteBuf, ModAbilityPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT,
            ModAbilityPayload::slot,
            ByteBufCodecs.BOOL,
            ModAbilityPayload::pressed,
            ModAbilityPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(ModAbilityPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                ModAbilityRouter.handle(player, payload.slot(), payload.pressed());
            }
        });
    }
}