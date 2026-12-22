package com.codr.danny;

import com.mojang.serialization.Codec;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

import java.util.function.Supplier;

public class ModAttachments {

    public static final DeferredRegister<AttachmentType<?>> ATTACHMENT_TYPES =
            DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES, D4nny.MODID);

    public static final Supplier<AttachmentType<Boolean>> AWAKENED =
            ATTACHMENT_TYPES.register("awakened", () -> AttachmentType.builder(() -> false)
                    .serialize(Codec.BOOL)
                    .copyOnDeath()
                    .build());

    public static final Supplier<AttachmentType<Boolean>> EVER_AWAKENED =
            ATTACHMENT_TYPES.register("ever_awakened", () -> AttachmentType.builder(() -> false)
                    .serialize(Codec.BOOL)
                    .copyOnDeath()
                    .build());

    public static final Supplier<AttachmentType<Boolean>> FULL_NETHERITE_REACHED =
            ATTACHMENT_TYPES.register("full_netherite_reached", () -> AttachmentType.builder(() -> false)
                    .serialize(Codec.BOOL)
                    .copyOnDeath()
                    .build());

    public static final Supplier<AttachmentType<Boolean>> MACE_OBTAINED =
            ATTACHMENT_TYPES.register("mace_obtained", () -> AttachmentType.builder(() -> false)
                    .serialize(Codec.BOOL)
                    .copyOnDeath()
                    .build());

    public static final Supplier<AttachmentType<Boolean>> DANNY_TRIGGERED =
            ATTACHMENT_TYPES.register("danny_triggered", () -> AttachmentType.builder(() -> false)
                    .serialize(Codec.BOOL)
                    .copyOnDeath()
                    .build());

    public static final Supplier<AttachmentType<Boolean>> AWAITING_FIGHT_REPLY =
            ATTACHMENT_TYPES.register("awaiting_fight_reply", () -> AttachmentType.builder(() -> false)
                    .serialize(Codec.BOOL)
                    .copyOnDeath()
                    .build());

    public static final Supplier<AttachmentType<Long>> FIGHT_DUE_DAY_TIME =
            ATTACHMENT_TYPES.register("fight_due_day_time", () -> AttachmentType.builder(() -> -1L)
                    .serialize(Codec.LONG)
                    .copyOnDeath()
                    .build());

    public static final Supplier<AttachmentType<Boolean>> BOW_AWAKENED =
            ATTACHMENT_TYPES.register("bow_awakened", () -> AttachmentType.builder(() -> false)
                    .serialize(Codec.BOOL)
                    .copyOnDeath()
                    .build());

    public static final Supplier<AttachmentType<Boolean>> BOW_EVER_AWAKENED =
            ATTACHMENT_TYPES.register("bow_ever_awakened", () -> AttachmentType.builder(() -> false)
                    .serialize(Codec.BOOL)
                    .copyOnDeath()
                    .build());

}
