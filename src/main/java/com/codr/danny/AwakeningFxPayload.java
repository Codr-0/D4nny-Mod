package com.codr.danny;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.function.IntConsumer;

public record AwakeningFxPayload(int action) implements CustomPacketPayload {

    public static final int ACTION_PICKUP = 0;
    public static final int ACTION_FAKEOUT = 1;
    public static final int ACTION_SILENCE = 2;
    public static final int ACTION_STRIKE = 3;
    public static final int ACTION_RELEASE = 4;
    public static final int ACTION_LANDING = 5;
    public static final int ACTION_RESET = 6;
    public static final int ACTION_MEGA_DASH = 7;
    public static final int ACTION_SHIVER = 8;
    public static final int ACTION_SHIVER_STOP = 9;
    public static final int ACTION_DANNY_SPAWN = 10;
    public static final int ACTION_BOW_PICKUP = 11;
    public static final int ACTION_BOW_ARROW_IMPACT = 12;
    public static final int ACTION_BOW_BOOM = 13;
    public static final int ACTION_RYL3Y_SPAWN = 14;
    public static final int ACTION_NOAH_BUILDUP = 15;
    public static final int ACTION_NOAH_STRIKE = 16;
    public static final int ACTION_NOAH_AFTERSHOCK = 17;
    public static final int ACTION_NOAH_RELEASE = 18;

    public static final Type<AwakeningFxPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "awakening_fx"));

    public static final StreamCodec<ByteBuf, AwakeningFxPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT,
            AwakeningFxPayload::action,
            AwakeningFxPayload::new
    );

    public static volatile IntConsumer clientHandler;

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        final PayloadRegistrar registrar = event.registrar("1");
        registrar.playToClient(AwakeningFxPayload.TYPE, AwakeningFxPayload.STREAM_CODEC, AwakeningFxPayload::handle);
        registrar.playToClient(SuperSensePayload.TYPE, SuperSensePayload.STREAM_CODEC, SuperSensePayload::handle);
        registrar.playToServer(ModAbilityPayload.TYPE, ModAbilityPayload.STREAM_CODEC, ModAbilityPayload::handle);
    }

    private static void handle(AwakeningFxPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            IntConsumer handler = clientHandler;
            if (handler != null) {
                handler.accept(payload.action());
            }
        });
    }
}