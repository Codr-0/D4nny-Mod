package com.codr.danny;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public class ModEntities {

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(BuiltInRegistries.ENTITY_TYPE, D4nny.MODID);

    public static final DeferredHolder<EntityType<?>, EntityType<D4nnyEntity>> D4NNY =
            ENTITY_TYPES.register("d4nny", () -> EntityType.Builder.of(D4nnyEntity::new, MobCategory.MISC)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(10)
                    .build("d4nny"));

    public static final DeferredHolder<EntityType<?>, EntityType<Ryl3yEntity>> RYL3Y =
            ENTITY_TYPES.register("ryl3y", () -> EntityType.Builder.of(Ryl3yEntity::new, MobCategory.MISC)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(10)
                    .build("ryl3y"));

    public static void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(D4NNY.get(), D4nnyEntity.createAttributes().build());
        event.put(ModEntities.RYL3Y.get(), Ryl3yEntity.createAttributes().build());
        event.put(N0AH.get(), N0ahEntity.createAttributes().build());
    }

    public static final DeferredHolder<EntityType<?>, EntityType<N0ahEntity>> N0AH =
            ENTITY_TYPES.register("n0ah", () -> EntityType.Builder.of(N0ahEntity::new, MobCategory.MISC)
                    .sized(0.6F, 1.8F)
                    .clientTrackingRange(12)
                    .build("n0ah"));
}
