package com.codr.danny;

import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.Tiers;
import net.minecraft.world.item.component.Unbreakable;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

public class ModItems {

    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(D4nny.MODID);

    public static final DeferredItem<TheBowItem> THE_BOW = ITEMS.register(
            "the_bow",
            () -> new TheBowItem(new Item.Properties()
                    .durability(384)
                    .rarity(Rarity.EPIC)
                    .component(DataComponents.UNBREAKABLE, new Unbreakable(true)))
    );

    public static final DeferredItem<TheSwordItem> THE_SWORD = ITEMS.register("the_sword",
            () -> new TheSwordItem(new Item.Properties()
                    .stacksTo(1)
                    .rarity(Rarity.EPIC)
                    .component(DataComponents.UNBREAKABLE, new Unbreakable(true))
                    .attributes(SwordItem.createAttributes(Tiers.DIAMOND, 4, -2.4F)
                            .withModifierAdded(
                                    Attributes.MOVEMENT_SPEED,
                                    new AttributeModifier(
                                            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "sword_soul_speed"),
                                            0.0615,
                                            AttributeModifier.Operation.ADD_VALUE
                                    ),
                                    EquipmentSlotGroup.MAINHAND
                            ))));

    public static final DeferredItem<TheAppleItem> THE_APPLE = ITEMS.register("the_apple",
            () -> new TheAppleItem(new Item.Properties()
                    .stacksTo(1)
                    .rarity(Rarity.EPIC)
                    .component(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
                    .food(new FoodProperties.Builder()
                            .nutrition(4)
                            .saturationModifier(1.2F)
                            .alwaysEdible()
                            .build())));
}
