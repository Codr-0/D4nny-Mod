package com.codr.danny;

import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class PowerDrainSequence {

    private static final int TOTAL_SECONDS = 10;
    private static final int TICKS_PER_SECOND = 20;
    private static final int DEBUFF_DURATION = TOTAL_SECONDS * TICKS_PER_SECOND;
    private static final int DEBUFF_AMPLIFIER = 1; // 0 = level I, 1 = level II

    private static final double MAX_EXTRA_HEALTH = 20.0; // 10 hearts on the second row
    private static final EquipmentSlot[] ARMOR_BREAK_ORDER = {
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
    };

    private static final Map<UUID, Integer> ACTIVE_TICKS = new HashMap<>();

    public static boolean isActive(UUID playerId) {
        return ACTIVE_TICKS.containsKey(playerId);
    }

    public static void start(ServerPlayer player) {
        UUID id = player.getUUID();
        player.setData(ModAttachments.AWAKENED.get(), false);
        player.setData(ModAttachments.EVER_AWAKENED.get(), true);

        // Immediately strip "the apple" and Dolphin's Grace the moment the sword drops
        ModEvents.removeAllApples(player);
        player.removeEffect(MobEffects.DOLPHINS_GRACE);

        // Apply Weakness, Mining Fatigue, and Slowness for 10 seconds
        player.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, DEBUFF_DURATION, DEBUFF_AMPLIFIER, false, true, true));
        player.addEffect(new MobEffectInstance(MobEffects.DIG_SLOWDOWN, DEBUFF_DURATION, DEBUFF_AMPLIFIER, false, true, true));
        player.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, DEBUFF_DURATION, DEBUFF_AMPLIFIER, false, true, true));

        ACTIVE_TICKS.put(id, 0);
        PacketDistributor.sendToPlayer(player,
                new AwakeningFxPayload(AwakeningFxPayload.ACTION_SHIVER));
    }

    public static void tick(ServerPlayer player) {
        UUID id = player.getUUID();
        Integer current = ACTIVE_TICKS.get(id);
        if (current == null) return;
        if (!player.isAlive()) {
            ACTIVE_TICKS.remove(id);
            return;
        }
        if (!(player.level() instanceof ServerLevel level)) return;

        int next = current + 1;
        ACTIVE_TICKS.put(id, next);

        if (next % TICKS_PER_SECOND != 0) return;

        int second = next / TICKS_PER_SECOND;

        // Fake damage tick (exact camera tilt + red flash, bypasses armor/absorption & can't kill)
        player.connection.send(new ClientboundHurtAnimationPacket(player));
        playSound(level, player, "entity.player.hurt", 1.0F, 0.9F + level.random.nextFloat() * 0.2F);

        // Remove 1 heart (2.0 HP) from the second row each second
        double remainingBonus = MAX_EXTRA_HEALTH - (second * 2.0);
        if (remainingBonus > 0.0) {
            ModEvents.setExtraHeartsBonus(player, remainingBonus);
        } else {
            ModEvents.removeExtraHearts(player);
        }

        // Shatter awakened armor one piece per second: helmet -> chestplate -> leggings -> boots
        if (second >= 1 && second <= ARMOR_BREAK_ORDER.length) {
            breakAwakenedSlot(player, level, ARMOR_BREAK_ORDER[second - 1]);
        }

        if (second >= TOTAL_SECONDS) {
            ACTIVE_TICKS.remove(id);
        }
    }

    public static void cancelAndClearDebuffs(ServerPlayer player) {
        if (ACTIVE_TICKS.remove(player.getUUID()) != null) {
            player.removeEffect(MobEffects.WEAKNESS);
            player.removeEffect(MobEffects.DIG_SLOWDOWN);
            player.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
            PacketDistributor.sendToPlayer(player,
                    new AwakeningFxPayload(AwakeningFxPayload.ACTION_SHIVER_STOP));
        }
    }

    public static void clearTracking(UUID playerId) {
        ACTIVE_TICKS.remove(playerId);
    }

    public static void finishImmediately(ServerPlayer player) {
        if (ACTIVE_TICKS.remove(player.getUUID()) == null) return;
        ModEvents.removeExtraHearts(player);
        if (player.level() instanceof ServerLevel level) {
            for (EquipmentSlot slot : ARMOR_BREAK_ORDER) {
                ItemStack equipped = player.getItemBySlot(slot);
                if (ModEvents.isAwakenedArmorPiece(level, equipped)) {
                    player.setItemSlot(slot, ItemStack.EMPTY);
                }
            }
        }
    }

    private static void breakAwakenedSlot(ServerPlayer player, ServerLevel level, EquipmentSlot slot) {
        ItemStack stack = player.getItemBySlot(slot);
        if (!ModEvents.isAwakenedArmorPiece(level, stack)) return;

        double yOffset = switch (slot) {
            case HEAD -> 1.65;
            case CHEST -> 1.15;
            case LEGS -> 0.7;
            default -> 0.2;
        };

        level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, stack.copy()),
                player.getX(), player.getY() + yOffset, player.getZ(),
                18, 0.3, 0.15, 0.3, 0.12);
        playSound(level, player, "entity.item.break", 1.0F, 0.85F + level.random.nextFloat() * 0.25F);

        player.setItemSlot(slot, ItemStack.EMPTY);
    }

    private static void playSound(ServerLevel level, ServerPlayer player, String soundId, float volume, float pitch) {
        SoundEvent event = BuiltInRegistries.SOUND_EVENT.get(
                ResourceLocation.fromNamespaceAndPath("minecraft", soundId));
        if (event != null) {
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    event, SoundSource.PLAYERS, volume, pitch);
        }
    }
}