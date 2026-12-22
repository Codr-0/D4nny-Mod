package com.codr.danny;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

public class TheBowItem extends BowItem {

    public TheBowItem(Properties properties) {
        super(properties);
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slotId, boolean isSelected) {
        if (level.isClientSide || !(entity instanceof ServerPlayer player)) return;

        // First bow stays unenchanted until the awakening boom; later bare copies auto-enchant
        if (!stack.isEnchanted() && player.getData(ModAttachments.BOW_EVER_AWAKENED.get())) {
            BowAwakeningSequence.applyOpBowEnchants(stack, level);
        }

        // One-time full awakening on first pickup, mini-awakening when picked back up later
        if (!player.getData(ModAttachments.BOW_AWAKENED.get())) {
            ModEvents.triggerBowAwakening(player);
        }
    }
}