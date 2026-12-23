package com.codr.danny;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class BossSummonRituals {

    // ===== Config toggles (flip to false if you prefer item consumption instead of refund) =====
    public static final boolean REFUND_RYL3Y_ITEMS = true;
    public static final boolean REFUND_DANNY_ITEMS = true;
    public static final boolean REFUND_NOAH_ITEMS = true;

    // ===== NBT & Dynamic Scaling IDs =====
    public static final String DANNY_BOW_SCALED_NBT = "d4nny_bow_scaled";
    private static final String RYL3Y_HINT_SENT_NBT = "d4nny_ryl3y_hint_sent";
    private static final String ITEM_CLAIMED_NBT = "d4nny_ritual_claimed";

    private static final ResourceLocation DANNY_BOW_HP_MOD =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "danny_bow_scale_hp");
    private static final ResourceLocation DANNY_BOW_DMG_MOD =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "d4nny_bow_scale_dmg");
    private static final ResourceLocation DANNY_BOW_SPEED_MOD =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "danny_bow_scale_speed");
    private static final ResourceLocation DANNY_BOW_ARMOR_MOD =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "danny_bow_scale_armor");
    private static final ResourceLocation DANNY_BOW_TOUGHNESS_MOD =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "danny_bow_scale_toughness");

    // ===== Tuning =====
    private static final int SCAN_INTERVAL_TICKS = 5;
    private static final int HINT_INTERVAL_TICKS = 40;
    private static final double PLAYER_SCAN_RADIUS = 24.0;
    private static final double CLUSTER_HORIZ_SQ = 1.25 * 1.25;
    private static final double CLUSTER_VERT = 1.05;
    private static final double DUPLICATE_BOSS_RADIUS = 64.0;
    private static final double FX_RADIUS = 64.0;
    private static final double NOAH_FX_RADIUS = 96.0;

    private static final int RYL3Y_CHARGE_TICKS = 20;      // 1.0s
    private static final int RYL3Y_SPEAK_TICK = 40;        // 1.0s after lightning
    private static final int RYL3Y_BATTLE_TICK = 90;       // 3.5s entrance before fake-hit protection lifts

    private static final int DANNY_CHARGE_TICKS = 20;      // 1.0s

    private static final int NOAH_SILENCE_START = 40;      // 2.0s vortex buildup
    private static final int NOAH_STRIKE_TICK = 55;        // 0.75s dead silence
    private static final int NOAH_SPEAK_TICK = 85;         // 1.5s after strike
    private static final int NOAH_LAND_TICK = 112;
    private static final int NOAH_RELEASE_TICK = 130;      // 6.5s total intense arrival

    private static int tickCounter = 0;
    private static final List<ActiveRitual> ACTIVE_RITUALS = new ArrayList<>();

    private enum RitualType {
        RYL3Y,
        DANNY,
        NOAH
    }

    private static class ActiveRitual {
        final ResourceKey<Level> dimension;
        final RitualType type;
        final Vec3 anchor;
        final UUID summonerId;
        final List<ItemStack> refundItems;
        final boolean refundEnabled;

        UUID spawnedBossId = null;
        int ticks = 0;
        boolean summoned = false;
        boolean spoke = false;
        boolean released = false;

        ActiveRitual(ResourceKey<Level> dimension, RitualType type, Vec3 anchor,
                     UUID summonerId, List<ItemStack> refundItems, boolean refundEnabled) {
            this.dimension = dimension;
            this.type = type;
            this.anchor = anchor;
            this.summonerId = summonerId;
            this.refundItems = refundItems;
            this.refundEnabled = refundEnabled;
        }
    }

    private record MatchedCluster(Vec3 anchor, UUID ownerId, ItemEntity[] entities) {}

    // ===== Public Scaling API for D4nny_ AI =====

    public static boolean isDannyBowScaled(D4nnyEntity danny) {
        return danny != null && danny.getPersistentData().getBoolean(DANNY_BOW_SCALED_NBT);
    }

    /** Use inside D4nnyPhase1AI / D4nnyPhase2AI custom swing math so scripted hits also scale up. */
    public static float getDannyDamageMultiplier(D4nnyEntity danny) {
        return isDannyBowScaled(danny) ? 1.35F : 1.0F;
    }

    public static void applyDannyBowScaling(D4nnyEntity danny) {
        danny.getPersistentData().putBoolean(DANNY_BOW_SCALED_NBT, true);
        addOrReplaceMod(danny.getAttribute(Attributes.MAX_HEALTH),
                DANNY_BOW_HP_MOD, 20.0, AttributeModifier.Operation.ADD_VALUE);
        addOrReplaceMod(danny.getAttribute(Attributes.ATTACK_DAMAGE),
                DANNY_BOW_DMG_MOD, 4.0, AttributeModifier.Operation.ADD_VALUE);
        addOrReplaceMod(danny.getAttribute(Attributes.MOVEMENT_SPEED),
                DANNY_BOW_SPEED_MOD, 0.035, AttributeModifier.Operation.ADD_VALUE);
        addOrReplaceMod(danny.getAttribute(Attributes.ARMOR),
                DANNY_BOW_ARMOR_MOD, 4.0, AttributeModifier.Operation.ADD_VALUE);
        addOrReplaceMod(danny.getAttribute(Attributes.ARMOR_TOUGHNESS),
                DANNY_BOW_TOUGHNESS_MOD, 2.0, AttributeModifier.Operation.ADD_VALUE);
        danny.setHealth(danny.getMaxHealth());
    }

    private static void addOrReplaceMod(AttributeInstance attr, ResourceLocation id,
                                        double amount, AttributeModifier.Operation op) {
        if (attr == null) return;
        attr.removeModifier(id);
        attr.addPermanentModifier(new AttributeModifier(id, amount, op));
    }

    // ===== NeoForge Events =====

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        ACTIVE_RITUALS.clear();
        tickCounter = 0;
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;

        // Tick ongoing rituals every tick
        tickActiveRituals(level);

        // Scan only on Overworld tick counter to keep timing steady across dimensions
        if (level.dimension().equals(Level.OVERWORLD)) {
            tickCounter++;
        }

        if (tickCounter % HINT_INTERVAL_TICKS == 0) {
            checkRyl3yProgressionHints(level);
        }

        if (tickCounter % SCAN_INTERVAL_TICKS == 0) {
            scanForDropRituals(level);
        }
    }

    // ===== Progression Hint (Ryl3y_ Iron Setup) =====

    private static void checkRyl3yProgressionHints(ServerLevel level) {
        for (ServerPlayer player : level.players()) {
            if (player.isSpectator() || !player.isAlive()) continue;
            if (player.getPersistentData().getBoolean(RYL3Y_HINT_SENT_NBT)) continue;
            if (playerOwnsItem(player, ModItems.THE_BOW.get())) {
                player.getPersistentData().putBoolean(RYL3Y_HINT_SENT_NBT, true);
                continue;
            }
            if (hasMostlyCompleteIronSetup(player)) {
                player.getPersistentData().putBoolean(RYL3Y_HINT_SENT_NBT, true);
                BossCombatCore.playSound(level, player.position(),
                        "entity.lightning_bolt.thunder", SoundSource.WEATHER, 0.35F, 1.4F);
                player.sendSystemMessage(Component.literal(
                                "Something watches your iron gear... drop an Iron Sword, Shield, and Fishing Rod onto the same block to issue a challenge.")
                        .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
            }
        }
    }

    private static boolean hasMostlyCompleteIronSetup(ServerPlayer player) {
        if (!playerOwnsItem(player, Items.IRON_SWORD)) return false;
        if (!playerOwnsItem(player, Items.SHIELD)) return false;
        if (!playerOwnsItem(player, Items.FISHING_ROD)) return false;

        int ironArmorCount = 0;
        if (playerOwnsItem(player, Items.IRON_HELMET)) ironArmorCount++;
        if (playerOwnsItem(player, Items.IRON_CHESTPLATE)) ironArmorCount++;
        if (playerOwnsItem(player, Items.IRON_LEGGINGS)) ironArmorCount++;
        if (playerOwnsItem(player, Items.IRON_BOOTS)) ironArmorCount++;
        return ironArmorCount >= 3;
    }

    // ===== Drop Ritual Scanner =====

    private static void scanForDropRituals(ServerLevel level) {
        List<ServerPlayer> players = level.players();
        if (players.isEmpty()) return;

        for (ServerPlayer player : players) {
            if (player.isSpectator() || !player.isAlive()) continue;
            AABB box = player.getBoundingBox().inflate(PLAYER_SCAN_RADIUS);
            List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, box,
                    it -> it.isAlive()
                            && !it.getItem().isEmpty()
                            && !it.getPersistentData().getBoolean(ITEM_CLAIMED_NBT)
                            && (it.onGround() || it.getAge() >= 20));
            if (items.size() < 3) continue;

            if (tryStartRitual(level, player, items, RitualType.NOAH,
                    Items.NETHER_STAR, Items.DRAGON_EGG, Items.TOTEM_OF_UNDYING, REFUND_NOAH_ITEMS)) {
                return;
            }
            if (tryStartRitual(level, player, items, RitualType.DANNY,
                    Items.MACE, Items.SHIELD, Items.DIAMOND_CHESTPLATE, REFUND_DANNY_ITEMS)) {
                return;
            }
            if (tryStartRitual(level, player, items, RitualType.RYL3Y,
                    Items.IRON_SWORD, Items.SHIELD, Items.FISHING_ROD, REFUND_RYL3Y_ITEMS)) {
                return;
            }
        }
    }

    private static boolean tryStartRitual(ServerLevel level, ServerPlayer fallbackPlayer,
                                          List<ItemEntity> items, RitualType type,
                                          Item itemA, Item itemB, Item itemC,
                                          boolean refundEnabled) {
        MatchedCluster cluster = findCluster(items, itemA, itemB, itemC);
        if (cluster == null) return false;

        if (isRitualActiveNear(level, type, cluster.anchor())) {
            return false;
        }
        if (isBossAlreadyAliveNear(level, type, cluster.anchor())) {
            fallbackPlayer.displayClientMessage(
                    Component.literal("This challenger is already here.").withStyle(ChatFormatting.RED), true);
            return false;
        }

        UUID summonerId = cluster.ownerId() != null ? cluster.ownerId() : fallbackPlayer.getUUID();
        List<ItemStack> saved = new ArrayList<>(3);
        for (ItemEntity ie : cluster.entities()) {
            ie.getPersistentData().putBoolean(ITEM_CLAIMED_NBT, true);
            ItemStack stack = ie.getItem();
            saved.add(stack.copyWithCount(1));
            if (stack.getCount() <= 1) {
                ie.discard();
            } else {
                stack.shrink(1);
                ie.setItem(stack);
                ie.getPersistentData().remove(ITEM_CLAIMED_NBT);
            }
        }

        ACTIVE_RITUALS.add(new ActiveRitual(level.dimension(), type, cluster.anchor(),
                summonerId, saved, refundEnabled));
        return true;
    }

    private static MatchedCluster findCluster(List<ItemEntity> items, Item itemA, Item itemB, Item itemC) {
        for (ItemEntity a : items) {
            if (!a.getItem().is(itemA)) continue;
            for (ItemEntity b : items) {
                if (b == a || !b.getItem().is(itemB)) continue;
                if (!withinSameBlock(a.position(), b.position())) continue;
                for (ItemEntity c : items) {
                    if (c == a || c == b || !c.getItem().is(itemC)) continue;
                    if (!withinSameBlock(a.position(), c.position())) continue;
                    if (!withinSameBlock(b.position(), c.position())) continue;

                    double cx = (a.getX() + b.getX() + c.getX()) / 3.0;
                    double cy = Math.min(a.getY(), Math.min(b.getY(), c.getY()));
                    double cz = (a.getZ() + b.getZ() + c.getZ()) / 3.0;
                    BlockPos bp = BlockPos.containing(cx, cy + 0.05, cz);
                    Vec3 anchor = new Vec3(bp.getX() + 0.5, cy, bp.getZ() + 0.5);

                    UUID owner = null;
                    if (a.getOwner() instanceof ServerPlayer sp) owner = sp.getUUID();
                    else if (b.getOwner() instanceof ServerPlayer sp) owner = sp.getUUID();
                    else if (c.getOwner() instanceof ServerPlayer sp) owner = sp.getUUID();

                    return new MatchedCluster(anchor, owner, new ItemEntity[]{a, b, c});
                }
            }
        }
        return null;
    }

    private static boolean withinSameBlock(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        double dy = Math.abs(a.y - b.y);
        return (dx * dx + dz * dz) <= CLUSTER_HORIZ_SQ && dy <= CLUSTER_VERT;
    }

    private static boolean isRitualActiveNear(ServerLevel level, RitualType type, Vec3 pos) {
        double maxSq = DUPLICATE_BOSS_RADIUS * DUPLICATE_BOSS_RADIUS;
        for (ActiveRitual r : ACTIVE_RITUALS) {
            if (r.dimension.equals(level.dimension()) && r.type == type && r.anchor.distanceToSqr(pos) <= maxSq) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBossAlreadyAliveNear(ServerLevel level, RitualType type, Vec3 pos) {
        AABB box = new AABB(pos, pos).inflate(DUPLICATE_BOSS_RADIUS);
        return switch (type) {
            case RYL3Y -> !level.getEntitiesOfClass(Ryl3yEntity.class, box, Ryl3yEntity::isAlive).isEmpty();
            case DANNY -> !level.getEntitiesOfClass(D4nnyEntity.class, box,
                    d -> d.isAlive() && !D4nnyFinale.isFinaleActor(d)).isEmpty();
            case NOAH -> !level.getEntitiesOfClass(N0ahEntity.class, box, N0ahEntity::isAlive).isEmpty();
        };
    }

    // ===== Active Ritual Execution =====

    private static void tickActiveRituals(ServerLevel level) {
        if (ACTIVE_RITUALS.isEmpty()) return;

        Iterator<ActiveRitual> it = ACTIVE_RITUALS.iterator();
        while (it.hasNext()) {
            ActiveRitual r = it.next();
            if (!r.dimension.equals(level.dimension())) continue;

            boolean done = switch (r.type) {
                case RYL3Y -> tickRyl3yRitual(level, r);
                case DANNY -> tickDannyRitual(level, r);
                case NOAH -> tickNoahRitual(level, r);
            };

            if (done) {
                it.remove();
            } else {
                r.ticks++;
            }
        }
    }

    // --- 1. Ryl3y_ Challenge ---

    private static boolean tickRyl3yRitual(ServerLevel level, ActiveRitual r) {
        ServerPlayer summoner = level.getServer().getPlayerList().getPlayer(r.summonerId);

        if (r.ticks < RYL3Y_CHARGE_TICKS) {
            if (r.ticks == 0) {
                BossCombatCore.playSound(level, r.anchor, "item.trident.return", SoundSource.HOSTILE, 0.9F, 1.15F);
            }
            double angle = r.ticks * 0.65;
            double rad = 1.6 * (1.0 - (r.ticks / (double) RYL3Y_CHARGE_TICKS));
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    r.anchor.x + Math.cos(angle) * rad, r.anchor.y + 0.35 + r.ticks * 0.06,
                    r.anchor.z + Math.sin(angle) * rad, 2, 0.05, 0.05, 0.05, 0.02);
            level.sendParticles(ParticleTypes.CLOUD,
                    r.anchor.x, r.anchor.y + 0.2, r.anchor.z, 2, 0.35, 0.1, 0.35, 0.02);
            return false;
        }

        if (!r.summoned) {
            r.summoned = true;
            spawnVisualLightning(level, r.anchor);
            BossCombatCore.playSound(level, r.anchor, "entity.player.attack.crit", SoundSource.HOSTILE, 1.1F, 0.9F);
            level.sendParticles(ParticleTypes.CRIT, r.anchor.x, r.anchor.y + 1.0, r.anchor.z,
                    32, 0.6, 0.8, 0.6, 0.25);
            level.sendParticles(ParticleTypes.CLOUD, r.anchor.x, r.anchor.y + 0.3, r.anchor.z,
                    22, 0.7, 0.25, 0.7, 0.1);

            PacketDistributor.sendToPlayersNear(level, null, r.anchor.x, r.anchor.y, r.anchor.z, FX_RADIUS,
                    new AwakeningFxPayload(AwakeningFxPayload.ACTION_RYL3Y_SPAWN));

            Ryl3yEntity ryl3y = ModEntities.RYL3Y.get().create(level);
            if (ryl3y != null) {
                ryl3y.moveTo(r.anchor.x, r.anchor.y, r.anchor.z, 0.0F, 0.0F);
                ryl3y.setPersistenceRequired();
                // Task 1.4: Fake-hit protection active until Ryl3y_ fully enters battle mode
                BossCombatCore.setEntranceProtected(ryl3y, true);
                if (summoner != null && summoner.level() == level) {
                    lookAt(ryl3y, summoner);
                }
                level.addFreshEntity(ryl3y);
                r.spawnedBossId = ryl3y.getUUID();
                FakePlayerTabPresence.join(level, FakePlayerTabPresence.RYL3Y);
                spawnShockwave(level, r.anchor, ryl3y, 8.5, 1.25, 0.28, false);
            }

            if (r.refundEnabled) {
                refundItems(level, summoner, r.anchor, r.refundItems);
            }
            return false;
        }

        Ryl3yEntity ryl3y = findEntity(level, r.spawnedBossId, Ryl3yEntity.class);
        if (ryl3y != null && ryl3y.isAlive() && summoner != null && summoner.level() == level) {
            ryl3y.getNavigation().stop();
            lookAt(ryl3y, summoner);
        }

        if (!r.spoke && r.ticks == RYL3Y_SPEAK_TICK) {
            r.spoke = true;
            sayLine(level, r.anchor, FakePlayerTabPresence.RYL3Y, "have you come to challenge me?", FX_RADIUS);
        }

        if (r.ticks >= RYL3Y_BATTLE_TICK) {
            if (ryl3y != null && ryl3y.isAlive()) {
                // Entrance complete — drop fake-hit protection and hand off to Ryl3y_ AI (Step 3)
                BossCombatCore.setEntranceProtected(ryl3y, false);
                if (r.ticks >= RYL3Y_BATTLE_TICK) {
                    if (ryl3y != null && ryl3y.isAlive()) {
                        BossCombatCore.setEntranceProtected(ryl3y, false);
                        Ryl3yCombatAI.startFight(level, ryl3y, summoner);
                    }
                    return true;
                }
            }
            return true;
        }
        return false;
    }

    // --- 2. D4nny_ Challenge ---

    private static boolean tickDannyRitual(ServerLevel level, ActiveRitual r) {
        ServerPlayer summoner = level.getServer().getPlayerList().getPlayer(r.summonerId);

        if (r.ticks < DANNY_CHARGE_TICKS) {
            if (r.ticks == 0) {
                BossCombatCore.playSound(level, r.anchor, "block.respawn_anchor.charge", SoundSource.HOSTILE, 0.9F, 0.85F);
            }
            level.sendParticles(ParticleTypes.PORTAL,
                    r.anchor.x, r.anchor.y + 0.6, r.anchor.z, 5, 0.45, 0.4, 0.45, 0.2);
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    r.anchor.x, r.anchor.y + 0.35 + r.ticks * 0.05, r.anchor.z, 3, 0.35, 0.2, 0.35, 0.05);
            return false;
        }

        if (!r.summoned) {
            r.summoned = true;
            D4nnyEntity danny = ModEntities.D4NNY.get().create(level);
            if (danny != null) {
                danny.moveTo(r.anchor.x, r.anchor.y, r.anchor.z, 0.0F, 0.0F);
                danny.setPersistenceRequired();
                danny.getPersistentData().putBoolean(D4nnySpawnRitual.PROGRESSION_SPAWN_TAG, true);
                BossCombatCore.setEntranceProtected(danny, true);

                // Dynamic Scaling: if player already owns the_bow, buff D4nny_ cleanly
                if (summoner != null && playerOwnsItem(summoner, ModItems.THE_BOW.get())) {
                    applyDannyBowScaling(danny);
                }

                if (summoner != null && summoner.level() == level) {
                    lookAt(danny, summoner);
                }
                // D4nnySpawnRitual.onEntityJoinLevel picks this up for his lightning/portal/stare intro
                level.addFreshEntity(danny);
                r.spawnedBossId = danny.getUUID();
            }

            if (r.refundEnabled) {
                refundItems(level, summoner, r.anchor, r.refundItems);
            }
            return true;
        }
        return true;
    }

    // --- 3. N0ah_ Challenge (Massive Entrance Sequence) ---

    private static boolean tickNoahRitual(ServerLevel level, ActiveRitual r) {
        ServerPlayer summoner = level.getServer().getPlayerList().getPlayer(r.summonerId);

        // Phase 1: Intense converging vortex buildup
        if (r.ticks < NOAH_SILENCE_START) {
            if (r.ticks == 0) {
                PacketDistributor.sendToPlayersNear(level, null, r.anchor.x, r.anchor.y, r.anchor.z, NOAH_FX_RADIUS,
                        new AwakeningFxPayload(AwakeningFxPayload.ACTION_NOAH_BUILDUP));
                BossCombatCore.playSound(level, r.anchor, "block.end_portal_frame.fill", SoundSource.HOSTILE, 1.5F, 0.5F);
                BossCombatCore.playSound(level, r.anchor, "entity.evoker.prepare_summon", SoundSource.HOSTILE, 1.6F, 0.55F);
            }
            if (r.ticks % 8 == 0) {
                float pitch = 0.5F + (r.ticks / (float) NOAH_SILENCE_START) * 0.65F;
                BossCombatCore.playSound(level, r.anchor, "block.respawn_anchor.charge", SoundSource.HOSTILE, 1.2F, pitch);
            }

            double progress = r.ticks / (double) NOAH_SILENCE_START;
            double radius = Mth.lerp(progress, 5.5, 0.6);
            for (int arm = 0; arm < 3; arm++) {
                double angle = r.ticks * 0.42 + arm * (Math.PI * 2.0 / 3.0);
                double px = r.anchor.x + Math.cos(angle) * radius;
                double pz = r.anchor.z + Math.sin(angle) * radius;
                double py = r.anchor.y + 0.3 + progress * 4.0 + Math.sin(r.ticks * 0.3 + arm) * 0.6;
                level.sendParticles(ParticleTypes.REVERSE_PORTAL, px, py, pz, 4, 0.12, 0.12, 0.12, 0.08);
                level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, px, py, pz, 2, 0.08, 0.08, 0.08, 0.03);
            }
            level.sendParticles(ParticleTypes.PORTAL, r.anchor.x, r.anchor.y + 1.5, r.anchor.z,
                    12, 1.4, 2.2, 1.4, 0.6);
            level.sendParticles(ParticleTypes.ENCHANT, r.anchor.x, r.anchor.y + 0.8, r.anchor.z,
                    8, 2.8, 0.4, 2.8, 0.25);

            if (r.ticks % 4 == 0) {
                spawnRing(level, r.anchor.add(0.0, 0.15, 0.0), 1.5 + progress * 10.0, 24,
                        ParticleTypes.ELECTRIC_SPARK, 0.05);
            }
            return false;
        }

        // Phase 2: Dead silence tension pause + vertical End Rod pillar
        if (r.ticks < NOAH_STRIKE_TICK) {
            if (r.ticks == NOAH_SILENCE_START) {
                PacketDistributor.sendToPlayersNear(level, null, r.anchor.x, r.anchor.y, r.anchor.z, NOAH_FX_RADIUS,
                        new AwakeningFxPayload(AwakeningFxPayload.ACTION_SILENCE));
            }
            if (r.ticks == NOAH_SILENCE_START + 6) {
                BossCombatCore.playSound(level, r.anchor, "entity.warden.heartbeat", SoundSource.HOSTILE, 1.8F, 0.65F);
            }
            for (int y = 0; y <= 36; y += 3) {
                level.sendParticles(ParticleTypes.END_ROD,
                        r.anchor.x, r.anchor.y + y, r.anchor.z, 1, 0.04, 0.4, 0.04, 0.01);
            }
            return false;
        }

        // Phase 3: Cataclysmic Arrival Strike
        if (!r.summoned) {
            r.summoned = true;
            PacketDistributor.sendToPlayersNear(level, null, r.anchor.x, r.anchor.y, r.anchor.z, NOAH_FX_RADIUS,
                    new AwakeningFxPayload(AwakeningFxPayload.ACTION_NOAH_STRIKE));

            // 3 stacked center bolts + ring of 8 outer bolts
            for (int i = 0; i < 3; i++) {
                spawnVisualLightning(level, r.anchor);
            }
            for (int i = 0; i < 8; i++) {
                double angle = i * (Math.PI * 2.0 / 8.0);
                spawnVisualLightning(level, r.anchor.add(Math.cos(angle) * 7.0, 0.0, Math.sin(angle) * 7.0));
            }

            BossCombatCore.playSound(level, r.anchor, "entity.wither.spawn", SoundSource.HOSTILE, 2.0F, 0.55F);
            BossCombatCore.playSound(level, r.anchor, "entity.ender_dragon.growl", SoundSource.HOSTILE, 2.0F, 0.6F);
            BossCombatCore.playSound(level, r.anchor, "block.end_portal.spawn", SoundSource.HOSTILE, 2.0F, 0.7F);
            BossCombatCore.playSound(level, r.anchor, "entity.warden.sonic_boom", SoundSource.HOSTILE, 1.8F, 0.7F);
            BossCombatCore.playSound(level, r.anchor, "entity.generic.explode", SoundSource.HOSTILE, 1.8F, 0.6F);

            level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, r.anchor.x, r.anchor.y + 1.5, r.anchor.z,
                    4, 1.2, 1.2, 1.2, 0.0);
            level.sendParticles(ParticleTypes.SONIC_BOOM, r.anchor.x, r.anchor.y + 1.6, r.anchor.z,
                    3, 0.6, 0.6, 0.6, 0.0);
            level.sendParticles(ParticleTypes.FLASH, r.anchor.x, r.anchor.y + 2.0, r.anchor.z,
                    3, 0.3, 0.3, 0.3, 0.0);
            level.sendParticles(ParticleTypes.END_ROD, r.anchor.x, r.anchor.y + 1.5, r.anchor.z,
                    90, 1.8, 3.5, 1.8, 0.45);
            level.sendParticles(ParticleTypes.DRAGON_BREATH, r.anchor.x, r.anchor.y + 0.8, r.anchor.z,
                    80, 2.2, 0.8, 2.2, 0.15);

            N0ahEntity noah = ModEntities.N0AH.get().create(level);
            if (noah != null) {
                noah.moveTo(r.anchor.x, r.anchor.y + 2.6, r.anchor.z, 0.0F, 0.0F);
                noah.setNoGravity(true);
                noah.setPersistenceRequired();
                noah.equipSilenceNetheriteArmor(level);
                BossCombatCore.setEntranceProtected(noah, true);
                if (summoner != null && summoner.level() == level) {
                    lookAt(noah, summoner);
                }
                level.addFreshEntity(noah);
                r.spawnedBossId = noah.getUUID();
                FakePlayerTabPresence.join(level, FakePlayerTabPresence.N0AH);
                spawnShockwave(level, r.anchor, noah, 18.0, 2.2, 0.55, true);
            }

            if (r.refundEnabled) {
                refundItems(level, summoner, r.anchor, r.refundItems);
            }
            return false;
        }

        // Phase 4: Hovering sovereign aura, aftershock lightning & descent
        N0ahEntity noah = findEntity(level, r.spawnedBossId, N0ahEntity.class);
        if (noah != null && noah.isAlive()) {
            if (summoner != null && summoner.level() == level) {
                lookAt(noah, summoner);
            }
            if (r.ticks < NOAH_LAND_TICK) {
                double frac = (r.ticks - NOAH_STRIKE_TICK) / (double) (NOAH_LAND_TICK - NOAH_STRIKE_TICK);
                double targetY = r.anchor.y + Mth.lerp(Math.max(0.0, (frac - 0.55) / 0.45), 2.6, 0.0);
                noah.setPos(r.anchor.x, targetY, r.anchor.z);
                noah.setDeltaMovement(Vec3.ZERO);
                spawnRing(level, noah.position().add(0.0, 0.4, 0.0), 2.2, 16, ParticleTypes.END_ROD, 0.02);
                spawnRing(level, noah.position().add(0.0, 1.2, 0.0), 1.6, 12, ParticleTypes.REVERSE_PORTAL, 0.08);
            } else {
                noah.setNoGravity(false);
            }
        }

        if (r.ticks == NOAH_STRIKE_TICK + 16 || r.ticks == NOAH_STRIKE_TICK + 32 || r.ticks == NOAH_STRIKE_TICK + 48) {
            double angle = level.random.nextDouble() * Math.PI * 2.0;
            double dist = 5.5 + level.random.nextDouble() * 5.0;
            spawnVisualLightning(level, r.anchor.add(Math.cos(angle) * dist, 0.0, Math.sin(angle) * dist));
            PacketDistributor.sendToPlayersNear(level, null, r.anchor.x, r.anchor.y, r.anchor.z, NOAH_FX_RADIUS,
                    new AwakeningFxPayload(AwakeningFxPayload.ACTION_NOAH_AFTERSHOCK));
        }

        if (!r.spoke && r.ticks == NOAH_SPEAK_TICK) {
            r.spoke = true;
            sayLine(level, r.anchor, FakePlayerTabPresence.N0AH, "...who dares disturb the silence?", NOAH_FX_RADIUS);
        }

        if (!r.released && r.ticks >= NOAH_RELEASE_TICK) {
            r.released = true;
            if (noah != null && noah.isAlive()) {
                noah.setNoGravity(false);
                // Keep BossCombatCore fake-hit protection active until N0ah_'s boss fight AI is implemented
            }
            PacketDistributor.sendToPlayersNear(level, null, r.anchor.x, r.anchor.y, r.anchor.z, NOAH_FX_RADIUS,
                    new AwakeningFxPayload(AwakeningFxPayload.ACTION_NOAH_RELEASE));
            BossCombatCore.playSound(level, r.anchor, "entity.warden.sonic_boom", SoundSource.HOSTILE, 1.3F, 0.85F);
            spawnRing(level, r.anchor.add(0.0, 0.5, 0.0), 4.0, 36, ParticleTypes.END_ROD, 0.4);
            return true;
        }
        return false;
    }

    // ===== Helpers =====

    private static void refundItems(ServerLevel level, ServerPlayer player, Vec3 fallbackPos, List<ItemStack> items) {
        for (ItemStack stack : items) {
            if (stack.isEmpty()) continue;
            ItemStack copy = stack.copy();
            if (player != null && player.isAlive()) {
                boolean added = player.getInventory().add(copy);
                if (!added && !copy.isEmpty()) {
                    ItemEntity drop = player.drop(copy, false);
                    if (drop != null) drop.setNoPickUpDelay();
                }
            } else {
                ItemEntity drop = new ItemEntity(level, fallbackPos.x, fallbackPos.y + 0.5, fallbackPos.z, copy);
                drop.setNoPickUpDelay();
                level.addFreshEntity(drop);
            }
        }
    }

    private static boolean playerOwnsItem(ServerPlayer player, Item item) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).is(item)) return true;
        }
        return player.containerMenu.getCarried().is(item);
    }

    private static void spawnVisualLightning(ServerLevel level, Vec3 pos) {
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(pos);
            bolt.setVisualOnly(true);
            level.addFreshEntity(bolt);
        }
    }

    private static void spawnRing(ServerLevel level, Vec3 center, double radius, int points,
                                  net.minecraft.core.particles.SimpleParticleType type, double speed) {
        for (int i = 0; i < points; i++) {
            double angle = i * (Math.PI * 2.0 / points);
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            level.sendParticles(type, center.x + dx * radius, center.y, center.z + dz * radius,
                    0, dx, 0.03, dz, speed);
        }
    }

    private static void spawnShockwave(ServerLevel level, Vec3 center, Entity exclude,
                                       double radius, double pushStrength, double baseVert, boolean heavy) {
        int ringPoints = heavy ? 44 : 28;
        for (int i = 0; i < ringPoints; i++) {
            double angle = i * (Math.PI * 2.0 / ringPoints);
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            level.sendParticles(heavy ? ParticleTypes.END_ROD : ParticleTypes.CLOUD,
                    center.x + dx * 1.1, center.y + 0.35, center.z + dz * 1.1,
                    0, dx, 0.05, dz, heavy ? 1.15 : 0.72);
            if (i % 2 == 0) {
                level.sendParticles(heavy ? ParticleTypes.REVERSE_PORTAL : ParticleTypes.ELECTRIC_SPARK,
                        center.x + dx * 1.1, center.y + 0.55, center.z + dz * 1.1,
                        0, dx, 0.08, dz, heavy ? 0.95 : 0.6);
            }
        }

        AABB box = new AABB(center, center).inflate(radius, 5.0, radius);
        for (LivingEntity target : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (target == exclude || target.isSpectator()) continue;
            Vec3 diff = target.position().subtract(center);
            double dist = Math.max(0.5, diff.length());
            if (dist > radius) continue;

            double falloff = 1.0 - (dist / radius);
            Vec3 dir = BossCombatCore.flatDir(center, target.position());
            Vec3 push = dir.scale(pushStrength * falloff);
            target.push(push.x, baseVert + 0.25 * falloff, push.z);
            if (target instanceof ServerPlayer player) {
                player.connection.send(new ClientboundSetEntityMotionPacket(player));
            }
        }
    }

    private static <T extends Entity> T findEntity(ServerLevel level, UUID id, Class<T> type) {
        if (id == null) return null;
        Entity e = level.getEntity(id);
        return type.isInstance(e) ? type.cast(e) : null;
    }

    private static void lookAt(LivingEntity mob, Entity target) {
        double dx = target.getX() - mob.getX();
        double dy = target.getEyeY() - mob.getEyeY();
        double dz = target.getZ() - mob.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float pitch = (float) (-(Math.atan2(dy, horiz) * (180.0 / Math.PI)));
        mob.setYRot(yaw);
        mob.setYHeadRot(yaw);
        mob.yBodyRot = yaw;
        mob.setXRot(pitch);
    }

    private static void sayLine(ServerLevel level, Vec3 pos, String speaker, String line, double radius) {
        Component msg = Component.literal("<" + speaker + "> " + line);
        double maxDistSq = radius * radius;
        for (ServerPlayer player : level.getPlayers(p -> p.distanceToSqr(pos) <= maxDistSq)) {
            player.sendSystemMessage(msg);
        }
    }
}