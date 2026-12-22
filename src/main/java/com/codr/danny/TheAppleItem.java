package com.codr.danny;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

public class TheAppleItem extends Item {

    private static final int EFFECT_DURATION = 1200;    // 60 seconds (20 ticks/s)
    private static final int EAT_COOLDOWN_TICKS = 100;  // 5 seconds (set 0 for eat-bar only)

    public TheAppleItem(Properties properties) {
        super(properties);
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        if (!level.isClientSide && entity instanceof ServerPlayer player) {
            if (!ModEvents.isWorthyOfApple(player)) {
                ModEvents.removeAllApples(player);
                ModEvents.punishUnworthy(player, "you're not worthy");
                return ItemStack.EMPTY;
            }
            // Same hunger/saturation restore as a normal Golden Apple
            player.getFoodData().eat(4, 9.6F);
            // Same hunger/saturation restore as a normal Golden Apple
            player.getFoodData().eat(4, 9.6F);
            // 2 extra yellow hearts (Absorption I = 4 HP)
            player.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, EFFECT_DURATION, 0));
            // Resistance II, Strength I, Haste I, Fire Resistance, Regeneration I
            player.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, EFFECT_DURATION, 1));
            player.addEffect(new MobEffectInstance(MobEffects.DAMAGE_BOOST, EFFECT_DURATION, 0));
            player.addEffect(new MobEffectInstance(MobEffects.DIG_SPEED, EFFECT_DURATION, 0));
            player.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, EFFECT_DURATION, 0));
            player.addEffect(new MobEffectInstance(MobEffects.REGENERATION, EFFECT_DURATION, 0));

            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.PLAYER_BURP, SoundSource.PLAYERS, 0.5F,
                    level.random.nextFloat() * 0.1F + 0.9F);

            if (EAT_COOLDOWN_TICKS > 0) {
                player.getCooldowns().addCooldown(this, EAT_COOLDOWN_TICKS);
            }
        }

        // Return the exact stack unchanged so it never runs out
        return stack;
    }
}
