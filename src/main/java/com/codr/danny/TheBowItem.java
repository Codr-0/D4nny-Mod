package com.codr.danny;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.util.Unit;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.Level;

import java.util.List;

public class TheBowItem extends BowItem {

    public TheBowItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (AwakeningSequence.isActive(player.getUUID())
                || BowAwakeningSequence.isActive(player.getUUID())) {
            return InteractionResultHolder.pass(stack);
        }
        // Arrowless firing: always begin drawing even with 0 arrows in inventory
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseTicks) {
        if (level.isClientSide || !(entity instanceof ServerPlayer player)) return;
        if (!player.getData(ModAttachments.BOW_AWAKENED.get())) return;
        if (BowAbilityManager.isSliceArmed(player)) return;
        if (!(level instanceof ServerLevel serverLevel)) return;

        int charge = this.getUseDuration(stack, entity) - remainingUseTicks;
        if (charge == BowAbilityManager.EXPLOSIVE_CHARGE_TICKS) {
            serverLevel.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.PLAYERS, 1.1F, 1.55F);
            serverLevel.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.TNT_PRIMED, SoundSource.PLAYERS, 0.75F, 1.25F);
            serverLevel.sendParticles(ParticleTypes.FLAME,
                    player.getX(), player.getY() + 1.2, player.getZ(), 10, 0.3, 0.25, 0.3, 0.04);
            serverLevel.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    player.getX(), player.getY() + 1.2, player.getZ(), 8, 0.3, 0.25, 0.3, 0.06);
            player.displayClientMessage(Component.literal("Explosive arrow ready"), true);
        } else if (charge > BowAbilityManager.EXPLOSIVE_CHARGE_TICKS && charge % 4 == 0) {
            // Ongoing cue past vanilla's 1.0s bow-pull animation
            serverLevel.sendParticles(ParticleTypes.FLAME,
                    player.getX(), player.getY() + 1.15, player.getZ(), 2, 0.22, 0.2, 0.22, 0.01);
            serverLevel.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    player.getX(), player.getY() + 1.15, player.getZ(), 2, 0.25, 0.2, 0.25, 0.03);
        }
    }

    @Override
    public void releaseUsing(ItemStack stack, Level level, LivingEntity entityLiving, int timeLeft) {
        if (!(entityLiving instanceof Player player)) return;
        if (AwakeningSequence.isActive(player.getUUID())
                || BowAwakeningSequence.isActive(player.getUUID())) {
            return;
        }

        int charge = this.getUseDuration(stack, player) - timeLeft;
        float power = getPowerForTime(charge);
        if (power < 0.1F) return;

        boolean awakened = player instanceof ServerPlayer sp
                && sp.getData(ModAttachments.BOW_AWAKENED.get());

        // Awakened bow always fires infinite Harming II arrows; unawakened uses plain intangible arrow
        ItemStack ammoToFire;
        if (awakened) {
            ammoToFire = new ItemStack(Items.TIPPED_ARROW);
            ammoToFire.set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.STRONG_HARMING));
            ammoToFire.set(DataComponents.INTANGIBLE_PROJECTILE, Unit.INSTANCE);
        } else {
            ammoToFire = new ItemStack(Items.ARROW);
            ammoToFire.set(DataComponents.INTANGIBLE_PROJECTILE, Unit.INSTANCE);
        }

        if (level instanceof ServerLevel serverLevel) {
            boolean fireSlice = awakened && BowAbilityManager.isSliceArmed((ServerPlayer) player);
            boolean fireExplosive = awakened && !fireSlice
                    && charge >= BowAbilityManager.EXPLOSIVE_CHARGE_TICKS;

            BowAbilityManager.ShotMode mode = fireSlice
                    ? BowAbilityManager.ShotMode.SLICE
                    : (fireExplosive ? BowAbilityManager.ShotMode.EXPLOSIVE : BowAbilityManager.ShotMode.NONE);

            BowAbilityManager.setPendingShotState(mode, awakened && !fireSlice);
            try {
                this.shoot(serverLevel, player, player.getUsedItemHand(), stack,
                        List.of(ammoToFire), power * 3.0F, 1.0F, power == 1.0F, null);
            } finally {
                BowAbilityManager.clearPendingShotState();
            }

            if (fireSlice) {
                BowAbilityManager.consumeSliceArmed((ServerPlayer) player);
                serverLevel.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 0.7F, 1.65F);
            } else if (fireExplosive) {
                serverLevel.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.FIRECHARGE_USE, SoundSource.PLAYERS, 0.9F, 0.85F);
            }
        }

        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.ARROW_SHOOT, SoundSource.PLAYERS, 1.0F,
                1.0F / (level.getRandom().nextFloat() * 0.4F + 1.2F) + power * 0.5F);
        player.awardStat(Stats.ITEM_USED.get(this));
    }

    @Override
    protected Projectile createProjectile(Level level, LivingEntity shooter, ItemStack weapon,
                                          ItemStack ammo, boolean isCrit) {
        Projectile proj = super.createProjectile(level, shooter, weapon, ammo, isCrit);
        if (proj instanceof AbstractArrow arrow && shooter instanceof ServerPlayer sp) {
            if (ammo.has(DataComponents.INTANGIBLE_PROJECTILE)) {
                arrow.pickup = AbstractArrow.Pickup.CREATIVE_ONLY;
            }
            BowAbilityManager.applyPendingShotTag(arrow, sp);
        }
        return proj;
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slotId, boolean isSelected) {
        if (level.isClientSide || !(entity instanceof ServerPlayer player)) return;

        // First bow stays unenchanted until the awakening boom finishes
        if (!stack.isEnchanted()
                && player.getData(ModAttachments.BOW_EVER_AWAKENED.get())
                && !BowAwakeningSequence.isActive(player.getUUID())) {
            BowAwakeningSequence.applyOpBowEnchants(stack, level);
        }

        boolean awakened = player.getData(ModAttachments.BOW_AWAKENED.get());
        if (!awakened) {
            ModEvents.triggerBowAwakening(player);
            return;
        }

        // Passive Jump Boost I while held in mainhand or offhand (never clobbers stronger Jump Boost)
        boolean holding = isSelected || player.getOffhandItem() == stack;
        if (holding) {
            MobEffectInstance current = player.getEffect(MobEffects.JUMP);
            if (current == null || current.getDuration() <= 25) {
                player.addEffect(new MobEffectInstance(MobEffects.JUMP, 40, 0, true, false, true));
            }
        }
    }
}