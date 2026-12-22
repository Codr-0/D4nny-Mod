package com.codr.danny;

import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class ModEvents {

    private static final ResourceLocation EXTRA_HEARTS_ID =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "awakened_hearts");
    private static final String AWAKENED_ARMOR_TAG = "d4nny_awakened_armor";

    private static final double MINI_SHOCKWAVE_RADIUS = 9.0;
    private static final double MINI_SHOCKWAVE_PUSH = 1.6;

    private static final Map<UUID, Vec3> LAST_POS = new HashMap<>();
    private static final Map<UUID, Double> PLAYER_SPEED = new HashMap<>();
    private static final Map<UUID, Integer> SAFE_TICKS = new HashMap<>();

    public static void grantSafeTicks(UUID uuid, int ticks) {
        SAFE_TICKS.merge(uuid, ticks, Math::max);
    }

    public static void triggerSwordAwakening(ServerPlayer player) {
        if (BowAwakeningSequence.isActive(player.getUUID())) return;
        if (!player.getData(ModAttachments.EVER_AWAKENED.get())) {
            player.setData(ModAttachments.EVER_AWAKENED.get(), true);
            AwakeningSequence.start(player);
        } else {
            triggerMiniAwakening(player);
        }
    }

    public static void triggerBowAwakening(ServerPlayer player) {
        if (AwakeningSequence.isActive(player.getUUID())) return;
        if (!player.getData(ModAttachments.BOW_EVER_AWAKENED.get())) {
            player.setData(ModAttachments.BOW_EVER_AWAKENED.get(), true);
            BowAwakeningSequence.start(player);
        } else {
            triggerBowMiniAwakening(player);
        }
    }

    public static void triggerBowMiniAwakening(ServerPlayer player) {
        BowPowerDrainSequence.cancelAndClearDebuffs(player);

        player.setData(ModAttachments.BOW_AWAKENED.get(), true);
        player.setData(ModAttachments.BOW_EVER_AWAKENED.get(), true);
        if (player.level() instanceof ServerLevel level) {
            BowAwakeningSequence.enchantAllBowsInInventory(level, player);
            BowAwakeningSequence.equipAwakenedChainmail(level, player);
            player.clearFire();
            grantSafeTicks(player.getUUID(), 40);

            LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
            if (bolt != null) {
                bolt.moveTo(player.position());
                bolt.setVisualOnly(true);
                level.addFreshEntity(bolt);
            }

            SoundEvent witherSpawn = BuiltInRegistries.SOUND_EVENT.get(
                    ResourceLocation.fromNamespaceAndPath("minecraft", "entity.wither.spawn"));
            if (witherSpawn != null) {
                level.playSound(null, player.getX(), player.getY(), player.getZ(),
                        witherSpawn, SoundSource.PLAYERS, 1.15F, 1.05F);
            }

            TheSwordItem.carveSmallCrater(level, player.blockPosition().below(), BowAwakeningSequence.MINI_CRATER_RADIUS);
            spawnMiniShockwave(level, player, 7.0, 1.3);
        }
    }

    public static void triggerMiniAwakening(ServerPlayer player) {
        PowerDrainSequence.cancelAndClearDebuffs(player);

        player.setData(ModAttachments.AWAKENED.get(), true);
        player.setData(ModAttachments.EVER_AWAKENED.get(), true);
        applyExtraHearts(player, true);
        if (!hasItem(player, ModItems.THE_APPLE.get())) {
            giveTheApple(player);
        }
        equipAwakenedArmor(player);
        player.clearFire();
        grantSafeTicks(player.getUUID(), 40); // 2s grace against lightning/crater

        if (!(player.level() instanceof ServerLevel level)) return;

        // One visual-only lightning bolt (plays vanilla thunder on its own)
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(player.position());
            bolt.setVisualOnly(true);
            level.addFreshEntity(bolt);
        }

        // Wither spawn sound
        SoundEvent witherSpawn = BuiltInRegistries.SOUND_EVENT.get(
                ResourceLocation.fromNamespaceAndPath("minecraft", "entity.wither.spawn"));
        if (witherSpawn != null) {
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    witherSpawn, SoundSource.PLAYERS, 1.3F, 0.9F);
        }

        // Same crater size and safe-carving logic as the mega dash
        TheSwordItem.carveSmallCrater(level, player.blockPosition().below(), TheSwordItem.MEGA_CRATER_RADIUS);

        // Small shockwave blowing nearby mobs away (no floating, no cutscene)
        spawnMiniShockwave(level, player, MINI_SHOCKWAVE_RADIUS, MINI_SHOCKWAVE_PUSH);
    }

    private static void spawnMiniShockwave(ServerLevel level, ServerPlayer player, double radius, double pushStrength) {
        int ringPoints = 24;
        for (int i = 0; i < ringPoints; i++) {
            double angle = i * Math.PI * 2.0 / ringPoints;
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            level.sendParticles(ParticleTypes.CLOUD,
                    player.getX() + dx * 1.2, player.getY() + 0.4, player.getZ() + dz * 1.2,
                    0, dx, 0.05, dz, 0.65);
            if (i % 2 == 0) {
                level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                        player.getX() + dx * 1.2, player.getY() + 0.6, player.getZ() + dz * 1.2,
                        0, dx, 0.08, dz, 0.55);
            }
        }

        AABB box = player.getBoundingBox().inflate(radius, 4.0, radius);
        for (LivingEntity target : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (target == player || target.isSpectator() || player.isAlliedTo(target)) continue;
            if (target instanceof TamableAnimal tame
                    && tame.isTame()
                    && player.getUUID().equals(tame.getOwnerUUID())) {
                continue;
            }
            Vec3 diff = target.position().subtract(player.position());
            double dist = Math.max(0.5, diff.length());
            if (dist > radius) continue;

            double falloff = 1.0 - (dist / radius);
            Vec3 push = diff.normalize().scale(pushStrength * falloff);
            target.push(push.x, 0.35 + 0.35 * falloff, push.z);
            if (target instanceof ServerPlayer other) {
                other.connection.send(new ClientboundSetEntityMotionPacket(other));
            }
        }
    }

    public static void giveTheApple(ServerPlayer player) {
        ItemStack apple = new ItemStack(ModItems.THE_APPLE.get());
        if (!player.getInventory().add(apple)) {
            player.drop(apple, false);
        }
    }

    public static void removeAllApples(ServerPlayer player) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(ModItems.THE_APPLE.get())) {
                inv.setItem(i, ItemStack.EMPTY);
            }
        }
        if (player.containerMenu.getCarried().is(ModItems.THE_APPLE.get())) {
            player.containerMenu.setCarried(ItemStack.EMPTY);
        }
        player.containerMenu.broadcastChanges();
    }

    private static boolean hasItem(ServerPlayer player, Item item) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(item)) return true;
        }
        return player.containerMenu.getCarried().is(item);
    }

    public static void equipAwakenedArmor(ServerPlayer player) {
        Level level = player.level();
        equipArmorPiece(player, level, EquipmentSlot.HEAD, Items.DIAMOND_HELMET);
        equipArmorPiece(player, level, EquipmentSlot.CHEST, Items.DIAMOND_CHESTPLATE);
        equipArmorPiece(player, level, EquipmentSlot.LEGS, Items.DIAMOND_LEGGINGS);
        equipArmorPiece(player, level, EquipmentSlot.FEET, Items.DIAMOND_BOOTS);

        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.ARMOR_EQUIP_DIAMOND.value(), SoundSource.PLAYERS, 1.0F, 1.0F);
    }

    private static void equipArmorPiece(ServerPlayer player, Level level, EquipmentSlot slot, Item item) {
        // Don't delete whatever the player was already wearing (unless replacing awakened armor)
        ItemStack existing = player.getItemBySlot(slot);
        if (!existing.isEmpty()
                && !isAwakenedArmorPiece(level, existing)
                && !BowAwakeningSequence.isBowAwakenedArmorPiece(level, existing)) {
            if (!player.getInventory().add(existing.copy())) {
                player.drop(existing.copy(), false);
            }
        }

        ItemStack armor = new ItemStack(item);
        armor.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        armor.set(DataComponents.RARITY, Rarity.EPIC);

        CompoundTag tag = new CompoundTag();
        tag.putBoolean(AWAKENED_ARMOR_TAG, true);
        armor.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));

        var enchants = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        armor.enchant(enchants.getHolderOrThrow(Enchantments.BINDING_CURSE), 1);
        armor.enchant(enchants.getHolderOrThrow(Enchantments.PROTECTION), 10);
        armor.enchant(enchants.getHolderOrThrow(Enchantments.FIRE_PROTECTION), 4);
        armor.enchant(enchants.getHolderOrThrow(Enchantments.BLAST_PROTECTION), 4);
        armor.enchant(enchants.getHolderOrThrow(Enchantments.PROJECTILE_PROTECTION), 4);
        armor.enchant(enchants.getHolderOrThrow(Enchantments.THORNS), 5);
        armor.enchant(enchants.getHolderOrThrow(Enchantments.UNBREAKING), 3);
        armor.enchant(enchants.getHolderOrThrow(Enchantments.MENDING), 1);

        if (slot == EquipmentSlot.HEAD) {
            armor.enchant(enchants.getHolderOrThrow(Enchantments.RESPIRATION), 3);
            armor.enchant(enchants.getHolderOrThrow(Enchantments.AQUA_AFFINITY), 1);
        } else if (slot == EquipmentSlot.LEGS) {
            armor.enchant(enchants.getHolderOrThrow(Enchantments.SWIFT_SNEAK), 3);
        } else if (slot == EquipmentSlot.FEET) {
            armor.enchant(enchants.getHolderOrThrow(Enchantments.FEATHER_FALLING), 4);
            armor.enchant(enchants.getHolderOrThrow(Enchantments.DEPTH_STRIDER), 3);
            armor.enchant(enchants.getHolderOrThrow(Enchantments.SOUL_SPEED), 3);
        }

        player.setItemSlot(slot, armor);
    }

    public static boolean isAwakenedArmorPiece(Level level, ItemStack stack) {
        if (stack.isEmpty()) return false;
        CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        if (customData != null && customData.contains(AWAKENED_ARMOR_TAG)) {
            return true;
        }
        // Fallback so armor created in an older test world still shatters cleanly
        boolean isDiamondArmor = stack.is(Items.DIAMOND_HELMET)
                || stack.is(Items.DIAMOND_CHESTPLATE)
                || stack.is(Items.DIAMOND_LEGGINGS)
                || stack.is(Items.DIAMOND_BOOTS);
        if (!isDiamondArmor || !stack.has(DataComponents.UNBREAKABLE)) return false;
        var binding = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                .getHolderOrThrow(Enchantments.BINDING_CURSE);
        return stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY).getLevel(binding) > 0;
    }

    public static void applyExtraHearts(ServerPlayer player, boolean healToFull) {
        setExtraHeartsBonus(player, 20.0);
        if (healToFull) {
            player.setHealth(player.getMaxHealth());
        }
    }

    public static void setExtraHeartsBonus(ServerPlayer player, double bonusHealth) {
        AttributeInstance maxHealth = player.getAttribute(Attributes.MAX_HEALTH);
        if (maxHealth == null) return;
        maxHealth.addOrReplacePermanentModifier(new AttributeModifier(
                EXTRA_HEARTS_ID,
                bonusHealth,
                AttributeModifier.Operation.ADD_VALUE
        ));
        // Push the reduced MAX_HEALTH to the client immediately, before clamping current health
        player.connection.send(new ClientboundUpdateAttributesPacket(
                player.getId(), List.of(maxHealth)));
        if (player.getHealth() > player.getMaxHealth()) {
            player.setHealth(player.getMaxHealth());
        }
    }

    public static void removeExtraHearts(ServerPlayer player) {
        AttributeInstance maxHealth = player.getAttribute(Attributes.MAX_HEALTH);
        if (maxHealth == null) return;
        maxHealth.removeModifier(EXTRA_HEARTS_ID);
        player.connection.send(new ClientboundUpdateAttributesPacket(
                player.getId(), List.of(maxHealth)));
        if (player.getHealth() > player.getMaxHealth()) {
            player.setHealth(player.getMaxHealth());
        }
    }

    @SubscribeEvent
    public static void onItemToss(ItemTossEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player)) return;
        ItemStack tossed = event.getEntity().getItem();

        if (tossed.is(ModItems.THE_SWORD.get())) {
            if (AwakeningSequence.isActive(player.getUUID())) {
                if (player.getInventory().add(tossed.copy())) {
                    event.setCanceled(true);
                }
                return;
            }
            if (player.getData(ModAttachments.AWAKENED.get()) && !hasItem(player, ModItems.THE_SWORD.get())) {
                PowerDrainSequence.start(player);
            }
            return;
        }

        if (tossed.is(ModItems.THE_BOW.get())) {
            if (BowAwakeningSequence.isActive(player.getUUID())) {
                if (player.getInventory().add(tossed.copy())) {
                    event.setCanceled(true);
                }
                return;
            }
            if (player.getData(ModAttachments.BOW_AWAKENED.get()) && !hasItem(player, ModItems.THE_BOW.get())) {
                BowPowerDrainSequence.start(player);
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        AwakeningSequence.tick(player);
        PowerDrainSequence.tick(player);
        BowAwakeningSequence.tick(player);
        BowPowerDrainSequence.tick(player);

        UUID id = player.getUUID();

        // Block grabbing the_apple alone (Creative, /give, pickups, cursor drag)
        if (player.isAlive()
                && !AwakeningSequence.isActive(id)
                && hasItem(player, ModItems.THE_APPLE.get())
                && !isWorthyOfApple(player)) {
            removeAllApples(player);
            punishUnworthy(player, "you're not worthy");
        }

        // Drain power if the sword leaves the player's inventory by ANY means
        // (chests, barrels, hoppers, item frames, /clear, Creative delete, death, etc.)
        if (player.isAlive()
                && player.getData(ModAttachments.AWAKENED.get())
                && !AwakeningSequence.isActive(id)
                && !hasItem(player, ModItems.THE_SWORD.get())) {
            PowerDrainSequence.start(player);
        }
        if (player.isAlive()
                && player.getData(ModAttachments.BOW_AWAKENED.get())
                && !BowAwakeningSequence.isActive(id)
                && !hasItem(player, ModItems.THE_BOW.get())) {
            BowPowerDrainSequence.start(player);
        }

        // Track real position delta per tick (ignores teleports > 5 blocks/tick)
        Vec3 current = player.position();
        Vec3 prev = LAST_POS.put(id, current);
        if (prev != null) {
            double speed = current.distanceTo(prev);
            PLAYER_SPEED.put(id, speed > 5.0 ? 0.0 : speed);
        }

        // Countdown fall/blast protection timer (do NOT wipe fallDistance here)
        Integer safe = SAFE_TICKS.get(id);
        if (safe != null) {
            if (safe <= 1) {
                SAFE_TICKS.remove(id);
            } else {
                SAFE_TICKS.put(id, safe - 1);
            }
        }
    }

    @SubscribeEvent
    public static void onIncomingDamage(LivingIncomingDamageEvent event) {
        // In onIncomingDamage (step 1):
        if (event.getEntity() instanceof ServerPlayer player
                && (AwakeningSequence.isActive(player.getUUID())
                || BowAwakeningSequence.isActive(player.getUUID()))) {
            event.setCanceled(true);
            return;
        }

        // 2. Protect player during dash landings and awakening craters/drops
        if (event.getEntity() instanceof ServerPlayer player) {
            if (SAFE_TICKS.getOrDefault(player.getUUID(), 0) > 0) {
                var src = event.getSource();
                if (src.is(DamageTypes.FALL)
                        || src.is(DamageTypes.LIGHTNING_BOLT)
                        || src.is(DamageTypes.EXPLOSION)
                        || src.is(DamageTypes.PLAYER_EXPLOSION)) {
                    event.setCanceled(true);
                    return;
                }
            }
        }

        // 3. Speed-scaling + fall-bonus damage (Mace effect runs in TheSwordItem)
        if (event.getSource().getDirectEntity() instanceof ServerPlayer attacker
                && event.getSource().is(DamageTypes.PLAYER_ATTACK)
                && attacker.getMainHandItem().is(ModItems.THE_SWORD.get())) {

            double speed = PLAYER_SPEED.getOrDefault(attacker.getUUID(), 0.0);
            float fall = attacker.fallDistance;
            boolean fellEnough = TheSwordItem.canSmashAttack(attacker);

            float speedBonus = speed > 0.30
                    ? (float) (Math.max(0.0, speed - 0.25) * 26.0)
                    : 0.0F;
            float fallBonus = fellEnough
                    ? 2.5F + (fall - TheSwordItem.SMASH_ATTACK_FALL_THRESHOLD) * 2.5F
                    : 0.0F;

            float totalBonus = Math.min(45.0F, speedBonus + fallBonus);
            if (totalBonus > 0.0F) {
                event.setAmount(event.getAmount() + totalBonus);
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player
                && player.getData(ModAttachments.AWAKENED.get())) {
            applyExtraHearts(player, false);
        }
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            // In onPlayerRespawn:
            BowPowerDrainSequence.clearTracking(player.getUUID());
            PowerDrainSequence.clearTracking(player.getUUID());
            if (player.getData(ModAttachments.AWAKENED.get())) {
                applyExtraHearts(player, true);
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            // In onPlayerLoggedOut:
            AwakeningSequence.abort(player);
            PowerDrainSequence.finishImmediately(player);
            UNWORTHY_COOLDOWN.remove(player.getUUID());
            BowAwakeningSequence.abort(player);
            BowPowerDrainSequence.finishImmediately(player);
        }
    }

    private static final Map<UUID, Long> UNWORTHY_COOLDOWN = new HashMap<>();

    public static boolean isWorthyOfApple(ServerPlayer player) {
        return player.getData(ModAttachments.AWAKENED.get())
                || hasItem(player, ModItems.THE_SWORD.get());
    }

    public static void punishUnworthy(ServerPlayer player, String message) {
        long now = player.level().getGameTime();
        Long readyAt = UNWORTHY_COOLDOWN.get(player.getUUID());
        if (readyAt != null && now < readyAt) return;
        UNWORTHY_COOLDOWN.put(player.getUUID(), now + 40L);

        player.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.DARK_RED));
        player.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, 60, 0, false, false, false));
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.ELDER_GUARDIAN_CURSE, SoundSource.PLAYERS, 0.55F, 0.72F);
    }
}