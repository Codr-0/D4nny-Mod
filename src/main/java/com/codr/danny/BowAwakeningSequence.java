package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class BowAwakeningSequence {

    public static final String BOW_AWAKENED_ARMOR_TAG = "d4nny_bow_awakened_armor";
    public static final int MINI_CRATER_RADIUS = 2;

    // Timeline milestones (20 ticks = 1 second; total ~7.7s + ~1.4s afterglow)
    private static final int TICK_RAIN_START = 50;      // 2.5s storm buildup ends -> arrow rain starts
    private static final int TICK_RAIN_STOP_SPAWN = 114;// 3.2s of rain; stops spawning before charge-up
    private static final int TICK_FAKEOUT = 122;        // 1.0s sonic charge + converging hand arcs
    private static final int TICK_SILENCE = 142;        // 0.6s dead silence inhale
    private static final int TICK_BOOM = 154;           // climax boom + OP bow enchants + OP chainmail

    // Arrow rain tuning
    private static final double RAIN_MIN_RADIUS = 2.8;
    private static final double RAIN_MAX_RADIUS = 11.5;
    private static final long THUNDER_MIN_GAP_TICKS = 5L;
    private static final long SHAKE_MIN_GAP_TICKS = 3L;

    // Crater & afterglow tuning (intentionally smaller than sword's 12 / 5 so progression escalates)
    private static final int CRATER_RADIUS = 8;
    private static final double CRATER_MAX_DEPTH = 3.0;
    private static final int MAX_FLYING_BLOCKS = 22;
    private static final int POST_BOOM_BOLT_TICKS = 16;
    private static final int POST_BOOM_GLOW_TICKS = 28;

    private static final Map<UUID, State> ACTIVE = new HashMap<>();
    private static final Map<UUID, UUID> ARROW_OWNERS = new HashMap<>();

    private static class State {
        int ticks = 0;
        boolean boomed = false;
        int postBoomTicks = 0;
        int auraStep = 0;
        long lastThunderTick = -100L;
        long lastShakeTick = -100L;
        BlockPos origin;
        final Set<UUID> trackedArrows = new HashSet<>();
        final Set<UUID> stuckArrows = new HashSet<>();

        State(BlockPos origin) {
            this.origin = origin;
        }
    }

    public static boolean isActive(UUID playerId) {
        State s = ACTIVE.get(playerId);
        return s != null && !s.boomed;
    }

    // ===== Arrow Impact & Shutdown Listeners =====

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        ACTIVE.clear();
        ARROW_OWNERS.clear();
    }

    @SubscribeEvent
    public static void onProjectileImpact(ProjectileImpactEvent event) {
        if (!(event.getProjectile() instanceof AbstractArrow arrow)) return;
        if (!(arrow.level() instanceof ServerLevel level)) return;

        UUID arrowId = arrow.getUUID();
        UUID ownerId = ARROW_OWNERS.get(arrowId);
        if (ownerId == null) return;

        HitResult hit = event.getRayTraceResult();

        // Keep arrows harmless to players, pets, and mobs so they pass straight down to the ground
        if (hit instanceof EntityHitResult) {
            event.setCanceled(true);
            return;
        }

        if (hit.getType() != HitResult.Type.BLOCK) return;

        ARROW_OWNERS.remove(arrowId);
        State s = ACTIVE.get(ownerId);
        // Never let a late arrow break the dead-silence window or linger after the boom
        if (s == null || s.boomed || s.ticks >= TICK_SILENCE) {
            arrow.discard();
            return;
        }

        s.trackedArrows.remove(arrowId);
        s.stuckArrows.add(arrowId);

        Vec3 impactPos = hit.getLocation();
        long gameTime = level.getGameTime();
        boolean playThunder = (gameTime - s.lastThunderTick) >= THUNDER_MIN_GAP_TICKS;
        if (playThunder) {
            s.lastThunderTick = gameTime;
        }

        spawnVisualBolt(level, impactPos, !playThunder);

        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                impactPos.x, impactPos.y + 0.15, impactPos.z,
                6, 0.25, 0.15, 0.25, 0.08);
        level.sendParticles(ParticleTypes.CLOUD,
                impactPos.x, impactPos.y + 0.15, impactPos.z,
                2, 0.2, 0.1, 0.2, 0.03);

        ServerPlayer owner = level.getServer().getPlayerList().getPlayer(ownerId);
        if (owner != null && (gameTime - s.lastShakeTick) >= SHAKE_MIN_GAP_TICKS) {
            s.lastShakeTick = gameTime;
            sendFx(owner, AwakeningFxPayload.ACTION_BOW_ARROW_IMPACT);
        }
    }

    // ===== Lifecycle (driven from ModEvents) =====

    public static void start(ServerPlayer player) {
        UUID id = player.getUUID();
        if (ACTIVE.containsKey(id)) return;
        if (!(player.level() instanceof ServerLevel level)) return;

        player.setData(ModAttachments.BOW_AWAKENED.get(), true);
        player.setData(ModAttachments.BOW_EVER_AWAKENED.get(), true);
        ACTIVE.put(id, new State(player.blockPosition()));

        sendFx(player, AwakeningFxPayload.ACTION_BOW_PICKUP);
        level.setWeatherParameters(0, 500, true, true);
        player.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, TICK_BOOM + 10, 5, false, false, false));
        player.clearFire();

        playSound(level, player.position(), "block.end_portal.spawn", SoundSource.PLAYERS, 1.25F, 0.58F);
        playSound(level, player.position(), "item.crossbow.loading_start", SoundSource.PLAYERS, 1.1F, 0.65F);
    }

    public static void abort(ServerPlayer player) {
        State s = ACTIVE.remove(player.getUUID());
        if (s == null) return;

        if (player.level() instanceof ServerLevel level) {
            cleanupArrows(level, s);
        } else {
            s.trackedArrows.forEach(ARROW_OWNERS::remove);
            s.trackedArrows.clear();
            s.stuckArrows.clear();
        }
        // If player disconnected before the boom hit, let re-login trigger a mini-awakening for their gear
        if (!s.boomed) {
            player.setData(ModAttachments.BOW_AWAKENED.get(), false);
        }
        player.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
        sendFx(player, AwakeningFxPayload.ACTION_RESET);
    }

    public static void tick(ServerPlayer player) {
        State s = ACTIVE.get(player.getUUID());
        if (s == null) return;
        if (!(player.level() instanceof ServerLevel level)) return;

        int t = s.ticks++;
        player.fallDistance = 0.0F;

        // Post-boom expanding lightning rings + hand spark fade
        if (s.boomed) {
            s.postBoomTicks++;
            spawnBowAuraParticles(level, player);
            if (s.postBoomTicks <= POST_BOOM_BOLT_TICKS && s.postBoomTicks % 4 == 0) {
                spawnExpandingAuraBolts(level, s.origin, ++s.auraStep);
            }
            if (s.postBoomTicks >= Math.max(POST_BOOM_GLOW_TICKS, POST_BOOM_BOLT_TICKS)) {
                ACTIVE.remove(player.getUUID());
            }
            return;
        }

        // STAGE 1: Storm Buildup (ticks 0..49)
        if (t < TICK_RAIN_START) {
            clampHorizontal(player, 0.15);
            spawnBuildupParticles(level, player, s.origin, t / (float) TICK_RAIN_START);
            if (t == 1) {
                playSound(level, player.position(), "block.portal.trigger", SoundSource.PLAYERS, 0.9F, 0.72F);
            } else if (t == 22) {
                playSound(level, player.position(), "entity.arrow.shoot", SoundSource.PLAYERS, 0.7F, 0.55F);
            }
            return;
        }

        // STAGE 2: Rain of Arrows + Lightning on Impact (ticks 50..121)
        if (t < TICK_FAKEOUT) {
            clampHorizontal(player, 0.10);
            int rainTick = t - TICK_RAIN_START;

            if (t < TICK_RAIN_STOP_SPAWN && rainTick % 2 == 0) {
                int volley = rainTick >= 28 ? 2 : 1;
                for (int i = 0; i < volley; i++) {
                    spawnRainArrow(level, player, s);
                }
                if (rainTick % 6 == 0) {
                    playSound(level, player.position().add(0.0, 10.0, 0.0),
                            "entity.arrow.shoot", SoundSource.PLAYERS, 0.9F,
                            0.75F + level.random.nextFloat() * 0.35F);
                }
            }

            if (rainTick % 3 == 0) {
                spawnOverheadCanopy(level, s.origin, rainTick);
            }
            return;
        }

        // STAGE 3: Fake-out Charge + Dead Silence (ticks 122..141 charge, ticks 142..153 dead silence)
        if (t < TICK_BOOM) {
            clampHorizontal(player, 0.06);
            if (t == TICK_FAKEOUT) {
                sendFx(player, AwakeningFxPayload.ACTION_FAKEOUT);
                playSound(level, player.position(), "block.bell.resonate", SoundSource.PLAYERS, 1.3F, 0.75F);
            } else if (t == TICK_SILENCE) {
                // Vanish still-falling arrows so silence stays dead quiet; stuck ground arrows survive until boom
                clearTrackedArrows(level, s);
                sendFx(player, AwakeningFxPayload.ACTION_SILENCE);
            }
            if (t < TICK_SILENCE) {
                spawnInwardChargeParticles(level, player);
                if (t % 3 == 0) {
                    spawnHandChargeArcs(level, player);
                }
            }
            return;
        }

        // STAGE 4: Climax Boom + Rewards (tick 154)
        s.boomed = true;
        s.postBoomTicks = 0;
        s.origin = player.blockPosition();
        player.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
        cleanupArrows(level, s);

        sendFx(player, AwakeningFxPayload.ACTION_BOW_BOOM);
        level.setWeatherParameters(6000, 0, false, false);

        enchantAllBowsInInventory(level, player);
        equipAwakenedChainmail(level, player);
        ModEvents.grantSafeTicks(player.getUUID(), 100); // 5s fall/blast/lightning safety net

        carveBowlCrater(level, s.origin.below(), CRATER_RADIUS, CRATER_MAX_DEPTH);
        spawnVisualBolt(level, player.position(), false);
        spawnBoltRing(level, player.position(), 6.5, 8);

        playSound(level, player.position(), "entity.generic.explode", SoundSource.PLAYERS, 2.0F, 0.72F);
        playSound(level, player.position(), "entity.lightning_bolt.thunder", SoundSource.PLAYERS, 2.0F, 0.92F);
        playSound(level, player.position(), "entity.wither.spawn", SoundSource.PLAYERS, 1.25F, 1.05F);
        playSound(level, player.position(), "entity.ender_dragon.growl", SoundSource.PLAYERS, 1.15F, 1.15F);

        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER,
                player.getX(), player.getY() + 0.6, player.getZ(),
                4, 2.2, 0.5, 2.2, 0.0);
        releaseShockwave(level, player, 13.5, 1.9);
    }

    // ===== Arrow Rain Helpers =====

    private static void spawnRainArrow(ServerLevel level, ServerPlayer player, State s) {
        var rand = level.random;
        double angle = rand.nextDouble() * Math.PI * 2.0;
        double dist = RAIN_MIN_RADIUS + rand.nextDouble() * (RAIN_MAX_RADIUS - RAIN_MIN_RADIUS);

        double tx = player.getX() + Math.cos(angle) * dist;
        double tz = player.getZ() + Math.sin(angle) * dist;
        double sy = findArrowSpawnY(level, (int) Math.floor(tx), (int) Math.floor(tz), player.blockPosition().getY());

        Arrow arrow = EntityType.ARROW.create(level);
        if (arrow == null) return;

        arrow.setPos(tx, sy, tz);
        arrow.setBaseDamage(0.0);
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED;
        arrow.setCritArrow(true);

        double vx = (rand.nextDouble() - 0.5) * 0.10;
        double vz = (rand.nextDouble() - 0.5) * 0.10;
        arrow.shoot(vx, -1.0, vz, 1.9F + rand.nextFloat() * 0.4F, 1.2F);

        level.addFreshEntity(arrow);
        s.trackedArrows.add(arrow.getUUID());
        ARROW_OWNERS.put(arrow.getUUID(), player.getUUID());
    }

    /** Stays beneath roofs/cave ceilings when indoors, or high overhead in open sky. */
    private static double findArrowSpawnY(ServerLevel level, int x, int z, int baseY) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, baseY + 2, z);
        for (int dy = 2; dy <= 22; dy++) {
            cursor.setY(baseY + dy);
            BlockState state = level.getBlockState(cursor);
            if (!state.getCollisionShape(level, cursor).isEmpty()) {
                return Math.max(baseY + 2.2, (baseY + dy) - 0.8);
            }
        }
        return baseY + 19.0 + level.random.nextDouble() * 4.5;
    }

    private static void clearTrackedArrows(ServerLevel level, State s) {
        for (UUID arrowId : s.trackedArrows) {
            ARROW_OWNERS.remove(arrowId);
            Entity e = level.getEntity(arrowId);
            if (e != null) e.discard();
        }
        s.trackedArrows.clear();
    }

    private static void cleanupArrows(ServerLevel level, State s) {
        clearTrackedArrows(level, s);
        for (UUID arrowId : s.stuckArrows) {
            Entity e = level.getEntity(arrowId);
            if (e != null) e.discard();
        }
        s.stuckArrows.clear();
    }

    // ===== OP Rewards (Bow + Curse-of-Binding Chainmail) =====

    public static void enchantAllBowsInInventory(ServerLevel level, ServerPlayer player) {
        for (ItemStack stack : player.getInventory().items) {
            if (stack.is(ModItems.THE_BOW.get())) applyOpBowEnchants(stack, level);
        }
        for (ItemStack stack : player.getInventory().offhand) {
            if (stack.is(ModItems.THE_BOW.get())) applyOpBowEnchants(stack, level);
        }
        ItemStack carried = player.containerMenu.getCarried();
        if (carried.is(ModItems.THE_BOW.get())) {
            applyOpBowEnchants(carried, level);
        }
    }

    public static void applyOpBowEnchants(ItemStack bow, Level level) {
        var enchants = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        bow.enchant(enchants.getHolderOrThrow(Enchantments.POWER), 7);
        bow.enchant(enchants.getHolderOrThrow(Enchantments.PUNCH), 3);
        bow.enchant(enchants.getHolderOrThrow(Enchantments.FLAME), 1);
        bow.enchant(enchants.getHolderOrThrow(Enchantments.INFINITY), 1);
        bow.enchant(enchants.getHolderOrThrow(Enchantments.UNBREAKING), 3);
        bow.enchant(enchants.getHolderOrThrow(Enchantments.MENDING), 1);
    }

    public static void equipAwakenedChainmail(ServerLevel level, ServerPlayer player) {
        boolean equippedAny = false;
        equippedAny |= equipSafely(player, level, EquipmentSlot.HEAD,
                createOpChainmailPiece(level, EquipmentSlot.HEAD, 3.0, 2.0));
        equippedAny |= equipSafely(player, level, EquipmentSlot.CHEST,
                createOpChainmailPiece(level, EquipmentSlot.CHEST, 8.0, 2.0));
        equippedAny |= equipSafely(player, level, EquipmentSlot.LEGS,
                createOpChainmailPiece(level, EquipmentSlot.LEGS, 6.0, 2.0));
        equippedAny |= equipSafely(player, level, EquipmentSlot.FEET,
                createOpChainmailPiece(level, EquipmentSlot.FEET, 3.0, 2.0));

        if (equippedAny) {
            playSound(level, player.position(), "item.armor.equip_chain", SoundSource.PLAYERS, 1.35F, 0.9F);
        }
    }

    private static ItemStack createOpChainmailPiece(ServerLevel level, EquipmentSlot slot,
                                                    double armorValue, double toughnessValue) {
        ItemStack stack = switch (slot) {
            case HEAD -> new ItemStack(Items.CHAINMAIL_HELMET);
            case CHEST -> new ItemStack(Items.CHAINMAIL_CHESTPLATE);
            case LEGS -> new ItemStack(Items.CHAINMAIL_LEGGINGS);
            case FEET -> new ItemStack(Items.CHAINMAIL_BOOTS);
            default -> ItemStack.EMPTY;
        };
        if (stack.isEmpty()) return stack;

        EquipmentSlotGroup group = switch (slot) {
            case HEAD -> EquipmentSlotGroup.HEAD;
            case CHEST -> EquipmentSlotGroup.CHEST;
            case LEGS -> EquipmentSlotGroup.LEGS;
            case FEET -> EquipmentSlotGroup.FEET;
            default -> EquipmentSlotGroup.ARMOR;
        };
        String suffix = slot.getName();

        ItemAttributeModifiers modifiers = ItemAttributeModifiers.builder()
                .add(Attributes.ARMOR,
                        new AttributeModifier(
                                ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "chainmail_armor_" + suffix),
                                armorValue,
                                AttributeModifier.Operation.ADD_VALUE),
                        group)
                .add(Attributes.ARMOR_TOUGHNESS,
                        new AttributeModifier(
                                ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "chainmail_toughness_" + suffix),
                                toughnessValue,
                                AttributeModifier.Operation.ADD_VALUE),
                        group)
                .build();

        stack.set(DataComponents.ATTRIBUTE_MODIFIERS, modifiers);
        stack.set(DataComponents.UNBREAKABLE, new Unbreakable(true));
        stack.set(DataComponents.RARITY, Rarity.EPIC);

        CompoundTag tag = new CompoundTag();
        tag.putBoolean(BOW_AWAKENED_ARMOR_TAG, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));

        var enchants = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.BINDING_CURSE), 1);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.PROTECTION), 5);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.FIRE_PROTECTION), 4);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.BLAST_PROTECTION), 4);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.PROJECTILE_PROTECTION), 4);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.THORNS), 3);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.UNBREAKING), 3);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.MENDING), 1);

        switch (slot) {
            case HEAD -> {
                stack.enchant(enchants.getHolderOrThrow(Enchantments.RESPIRATION), 3);
                stack.enchant(enchants.getHolderOrThrow(Enchantments.AQUA_AFFINITY), 1);
            }
            case LEGS -> stack.enchant(enchants.getHolderOrThrow(Enchantments.SWIFT_SNEAK), 3);
            case FEET -> {
                stack.enchant(enchants.getHolderOrThrow(Enchantments.FEATHER_FALLING), 4);
                stack.enchant(enchants.getHolderOrThrow(Enchantments.DEPTH_STRIDER), 3);
            }
            default -> {}
        }

        return stack;
    }

    public static boolean isBowAwakenedArmorPiece(Level level, ItemStack stack) {
        if (stack.isEmpty()) return false;
        CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        if (customData != null && customData.contains(BOW_AWAKENED_ARMOR_TAG)) {
            return true;
        }
        // Fallback for un-tagged chainmail from earlier test worlds
        boolean isChainmail = stack.is(Items.CHAINMAIL_HELMET)
                || stack.is(Items.CHAINMAIL_CHESTPLATE)
                || stack.is(Items.CHAINMAIL_LEGGINGS)
                || stack.is(Items.CHAINMAIL_BOOTS);
        if (!isChainmail || !stack.has(DataComponents.UNBREAKABLE)) return false;
        var binding = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                .getHolderOrThrow(Enchantments.BINDING_CURSE);
        return stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY).getLevel(binding) > 0;
    }

    private static boolean equipSafely(ServerPlayer player, ServerLevel level,
                                       EquipmentSlot slot, ItemStack newPiece) {
        ItemStack old = player.getItemBySlot(slot);
        // Never downgrade the sword's awakened diamond armor into chainmail
        if (ModEvents.isAwakenedArmorPiece(level, old)) {
            return false;
        }
        // Preserve normal player gear; silently replace old bow-awakened chainmail
        if (!old.isEmpty() && !isBowAwakenedArmorPiece(level, old)) {
            if (!player.getInventory().add(old.copy())) {
                player.drop(old.copy(), false);
            }
        }
        player.setItemSlot(slot, newPiece);
        return true;
    }

    // ===== Visuals, Crater & Helpers =====

    private static void clampHorizontal(ServerPlayer player, double multiplier) {
        Vec3 v = player.getDeltaMovement();
        player.setDeltaMovement(v.x * multiplier, v.y, v.z * multiplier);
        player.hurtMarked = true;
    }

    private static void spawnBuildupParticles(ServerLevel level, ServerPlayer player, BlockPos origin, float progress) {
        BlockState ground = level.getBlockState(player.getOnPos());
        int count = 2 + (int) (progress * 6);
        double radius = 1.8 + (1.0 - progress) * 2.5;
        var rand = level.random;

        for (int i = 0; i < count; i++) {
            double angle = rand.nextDouble() * Math.PI * 2.0;
            double dist = 0.7 + rand.nextDouble() * radius;
            double px = player.getX() + Math.cos(angle) * dist;
            double pz = player.getZ() + Math.sin(angle) * dist;
            double py = player.getY() + 0.12;
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK, px, py, pz,
                    0, 0.0, 0.58 + progress * 0.75, 0.0, 0.25);

            if (!ground.isAir() && i % 2 == 0) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, ground),
                        px, py, pz, 0, 0.0, 0.45 + progress * 0.85, 0.0, 0.18);
            }
        }

        double ringY = origin.getY() + 14.0;
        double baseAngle = progress * Math.PI * 4.0;
        for (int i = 0; i < 6; i++) {
            double a = baseAngle + (i * Math.PI * 2.0 / 6.0);
            level.sendParticles(ParticleTypes.CLOUD,
                    origin.getX() + 0.5 + Math.cos(a) * 6.5, ringY, origin.getZ() + 0.5 + Math.sin(a) * 6.5,
                    1, 0.35, 0.15, 0.35, 0.02);
        }
    }

    private static void spawnOverheadCanopy(ServerLevel level, BlockPos origin, int rainTick) {
        double ringY = origin.getY() + 15.0;
        double baseAngle = rainTick * 0.22;
        for (int i = 0; i < 8; i++) {
            double a = baseAngle + (i * Math.PI * 2.0 / 8.0);
            double r = 5.5 + (i % 2) * 3.8;
            level.sendParticles(ParticleTypes.CLOUD,
                    origin.getX() + 0.5 + Math.cos(a) * r, ringY, origin.getZ() + 0.5 + Math.sin(a) * r,
                    1, 0.45, 0.2, 0.45, 0.02);
        }
    }

    private static void spawnInwardChargeParticles(ServerLevel level, ServerPlayer player) {
        var rand = level.random;
        double cy = player.getY() + 1.1;
        for (int i = 0; i < 7; i++) {
            double angle = rand.nextDouble() * Math.PI * 2.0;
            double dist = 3.6;
            double px = player.getX() + Math.cos(angle) * dist;
            double pz = player.getZ() + Math.sin(angle) * dist;
            double py = cy + (rand.nextDouble() - 0.5) * 2.2;
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    px, py, pz, 0,
                    player.getX() - px, cy - py, player.getZ() - pz, 0.2);
        }
    }

    private static void spawnHandChargeArcs(ServerLevel level, ServerPlayer player) {
        double yawRad = Math.toRadians(player.getYRot());
        double handX = player.getX() - Math.cos(yawRad) * 0.45;
        double handY = player.getY() + 1.0;
        double handZ = player.getZ() - Math.sin(yawRad) * 0.45;
        var rand = level.random;

        for (int arc = 0; arc < 2; arc++) {
            double a = rand.nextDouble() * Math.PI * 2.0;
            double dist = 3.2 + rand.nextDouble() * 1.8;
            double sx = handX + Math.cos(a) * dist;
            double sy = handY + (rand.nextDouble() - 0.3) * 3.0;
            double sz = handZ + Math.sin(a) * dist;

            int steps = 7;
            for (int step = 0; step <= steps; step++) {
                double f = step / (double) steps;
                double jx = (step == steps) ? 0 : (rand.nextDouble() - 0.5) * 0.35;
                double jy = (step == steps) ? 0 : (rand.nextDouble() - 0.5) * 0.35;
                double jz = (step == steps) ? 0 : (rand.nextDouble() - 0.5) * 0.35;
                level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                        sx + (handX - sx) * f + jx,
                        sy + (handY - sy) * f + jy,
                        sz + (handZ - sz) * f + jz,
                        1, 0.0, 0.0, 0.0, 0.0);
            }
        }
    }

    private static void spawnBowAuraParticles(ServerLevel level, ServerPlayer player) {
        double yawRad = Math.toRadians(player.getYRot());
        double handX = player.getX() - Math.cos(yawRad) * 0.45;
        double handY = player.getY() + 1.0;
        double handZ = player.getZ() - Math.sin(yawRad) * 0.45;
        level.sendParticles(ParticleTypes.END_ROD, handX, handY, handZ, 1, 0.25, 0.3, 0.25, 0.03);
        level.sendParticles(ParticleTypes.CRIT, handX, handY, handZ, 2, 0.25, 0.3, 0.25, 0.06);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, handX, handY, handZ, 3, 0.3, 0.35, 0.3, 0.08);
    }

    private static void carveBowlCrater(ServerLevel level, BlockPos center, int radius, double maxDepth) {
        List<BlockPos> debrisCandidates = new ArrayList<>();
        int maxY = center.getY() + 3;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                double wobble = Math.sin(dx * 0.9) * Math.cos(dz * 0.7) * 0.75;
                double dist = Math.sqrt(dx * dx + dz * dz) + wobble;
                if (dist > radius) continue;

                double norm = Math.max(0.0, dist / radius);
                int bowlDepth = (int) Math.round(maxDepth * (1.0 - norm * norm));
                int floorY = center.getY() - bowlDepth;

                for (int y = floorY + 1; y <= maxY; y++) {
                    BlockPos pos = new BlockPos(center.getX() + dx, y, center.getZ() + dz);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getDestroySpeed(level, pos) < 0) continue;
                    if (state.is(BlockTags.ALL_SIGNS)) continue;
                    if (level.getBlockEntity(pos) != null) continue;

                    if (y >= center.getY() - 1
                            && state.getFluidState().isEmpty()
                            && state.isSolidRender(level, pos)
                            && dist > 1.2 && dist < radius - 0.8) {
                        debrisCandidates.add(pos);
                    } else {
                        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    }
                }

                BlockPos floorPos = new BlockPos(center.getX() + dx, floorY, center.getZ() + dz);
                BlockState floorState = level.getBlockState(floorPos);
                if (floorState.is(Blocks.GRASS_BLOCK) || floorState.is(Blocks.DIRT)) {
                    if (norm < 0.45) {
                        level.setBlockAndUpdate(floorPos,
                                (level.random.nextBoolean() ? Blocks.COBBLESTONE : Blocks.GRAVEL).defaultBlockState());
                    } else if (norm < 0.85) {
                        level.setBlockAndUpdate(floorPos, Blocks.COARSE_DIRT.defaultBlockState());
                    }
                }
            }
        }

        Collections.shuffle(debrisCandidates, new java.util.Random(level.random.nextLong()));
        int launched = 0;
        for (BlockPos pos : debrisCandidates) {
            BlockState state = level.getBlockState(pos);
            if (launched < MAX_FLYING_BLOCKS && !state.isAir()) {
                FallingBlockEntity falling = FallingBlockEntity.fall(level, pos, state);
                falling.disableDrop();
                Vec3 out = new Vec3(pos.getX() - center.getX(), 0.0, pos.getZ() - center.getZ()).normalize();
                double speed = 0.26 + level.random.nextDouble() * 0.32;
                double up = 0.58 + level.random.nextDouble() * 0.48;
                falling.setDeltaMovement(out.x * speed, up, out.z * speed);
                falling.hurtMarked = true;
                launched++;
            } else {
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            }
        }
    }

    private static void releaseShockwave(ServerLevel level, ServerPlayer player, double radius, double pushStrength) {
        int ringPoints = 32;
        for (int i = 0; i < ringPoints; i++) {
            double angle = i * Math.PI * 2.0 / ringPoints;
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            level.sendParticles(ParticleTypes.CLOUD,
                    player.getX() + dx * 1.5, player.getY() + 0.5, player.getZ() + dz * 1.5,
                    0, dx, 0.05, dz, 0.9);
            if (i % 2 == 0) {
                level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                        player.getX() + dx * 1.6, player.getY() + 0.6, player.getZ() + dz * 1.6,
                        0, dx, 0.08, dz, 0.85);
            }
        }

        AABB box = player.getBoundingBox().inflate(radius, 4.5, radius);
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
            target.push(push.x, 0.42 + 0.35 * falloff, push.z);
            if (target instanceof ServerPlayer other) {
                other.connection.send(new ClientboundSetEntityMotionPacket(other));
            }
        }
    }

    private static void spawnVisualBolt(ServerLevel level, Vec3 pos, boolean silent) {
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(pos);
            bolt.setVisualOnly(true);
            bolt.setSilent(silent);
            level.addFreshEntity(bolt);
        }
    }

    private static void spawnBoltRing(ServerLevel level, Vec3 center, double radius, int count) {
        for (int i = 0; i < count; i++) {
            double angle = i * Math.PI * 2.0 / count;
            spawnVisualBolt(level, new Vec3(
                    center.x + Math.cos(angle) * radius,
                    center.y,
                    center.z + Math.sin(angle) * radius
            ), i > 1);
        }
    }

    private static void spawnExpandingAuraBolts(ServerLevel level, BlockPos origin, int step) {
        double radius = Math.min(15.0, 5.5 + step * 2.0);
        Vec3 center = new Vec3(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
        for (int i = 0; i < 2; i++) {
            double angle = level.random.nextDouble() * Math.PI * 2.0;
            spawnVisualBolt(level, new Vec3(
                    center.x + Math.cos(angle) * radius,
                    center.y,
                    center.z + Math.sin(angle) * radius
            ), step > 1 || i > 0);
        }
    }

    private static void playSound(ServerLevel level, Vec3 pos, String soundId,
                                  SoundSource source, float volume, float pitch) {
        SoundEvent event = BuiltInRegistries.SOUND_EVENT.get(
                ResourceLocation.fromNamespaceAndPath("minecraft", soundId));
        if (event != null) {
            level.playSound(null, pos.x, pos.y, pos.z, event, source, volume, pitch);
        }
    }

    private static void sendFx(ServerPlayer player, int action) {
        PacketDistributor.sendToPlayer(player, new AwakeningFxPayload(action));
    }
}