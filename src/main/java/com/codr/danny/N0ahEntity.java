package com.codr.danny;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.armortrim.TrimMaterials;
import net.minecraft.world.item.armortrim.TrimPatterns;
import net.minecraft.world.level.Level;

public class N0ahEntity extends PathfinderMob {

    public N0ahEntity(EntityType<? extends PathfinderMob> entityType, Level level) {
        super(entityType, level);
        this.setCustomName(Component.literal(FakePlayerTabPresence.N0AH));
        this.setCustomNameVisible(true);
        this.setPersistenceRequired();
    }

    @Override
    protected void registerGoals() {
        // Basic float goal only while N0ah_'s full boss AI is deferred
        this.goalSelector.addGoal(0, new FloatGoal(this));
    }

    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return false;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 120.0)
                .add(Attributes.MOVEMENT_SPEED, 0.32)
                .add(Attributes.ATTACK_DAMAGE, 12.0)
                .add(Attributes.ARMOR, 14.0)
                .add(Attributes.ARMOR_TOUGHNESS, 6.0)
                .add(Attributes.FOLLOW_RANGE, 64.0);
    }

    public void equipSilenceNetheriteArmor(ServerLevel level) {
        BossCombatCore.equipNoDrop(this, EquipmentSlot.HEAD, createTrimmedPiece(level, Items.NETHERITE_HELMET));
        BossCombatCore.equipNoDrop(this, EquipmentSlot.CHEST, createTrimmedPiece(level, Items.NETHERITE_CHESTPLATE));
        BossCombatCore.equipNoDrop(this, EquipmentSlot.LEGS, createTrimmedPiece(level, Items.NETHERITE_LEGGINGS));
        BossCombatCore.equipNoDrop(this, EquipmentSlot.FEET, createTrimmedPiece(level, Items.NETHERITE_BOOTS));
    }

    public static ItemStack createTrimmedPiece(ServerLevel level, Item armorItem) {
        ItemStack stack = new ItemStack(armorItem);
        var pattern = level.registryAccess().registryOrThrow(Registries.TRIM_PATTERN).getHolder(TrimPatterns.SILENCE);
        var material = level.registryAccess().registryOrThrow(Registries.TRIM_MATERIAL).getHolder(TrimMaterials.QUARTZ);
        if (pattern.isPresent() && material.isPresent()) {
            stack.set(DataComponents.TRIM, new ArmorTrim(material.get(), pattern.get()));
        }
        return stack;
    }
}