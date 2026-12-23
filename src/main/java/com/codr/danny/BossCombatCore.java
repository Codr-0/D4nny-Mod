package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

@EventBusSubscriber(modid = D4nny.MODID)
public class BossCombatCore {

    // ===== Fake-hit entrance protection NBT =====
    public static final String ENTRANCE_PROTECTED_NBT = "d4nny_boss_entrance_protected";

    // ===== Rotation / movement tuning =====
    public static final float HEAD_TURN_FAST = 34.0F;
    public static final float HEAD_TURN_NORMAL = 24.0F;
    public static final float PITCH_TURN_SPEED = 18.0F;
    public static final float MAX_HEAD_TWIST_DEG = 68.0F;
    public static final float BODY_FOLLOW_SPEED = 6.5F;
    public static final float BODY_RUN_TURN_SPEED = 12.0F;
    public static final double DEFAULT_WATER_SWIM_SPEED = 0.25;

    // ===== Fixed break-time defaults (20 ticks = 1.0s) =====
    public static final int BREAK_TICKS_STANDARD = 20; // 1.0s
    public static final int BREAK_TICKS_FAST = 10;     // 0.5s

    // ===== MLG water bucket tuning =====
    public static final float MLG_TRIGGER_FALL_DIST = 4.0F;
    public static final double MLG_AIM_RANGE = 8.5;
    public static final int MLG_PICKUP_DELAY_TICKS = 5;
    public static final int MLG_POST_PICKUP_TICKS = 2;
    public static final int MLG_COOLDOWN_TICKS = 14;

    // ===== Cobweb clearing tuning =====
    public static final int COBWEB_REACT_TICKS = 3;
    public static final int COBWEB_WATER_HOLD_TICKS = 6;
    public static final int COBWEB_COOLDOWN_TICKS = 12;

    // ===== Pickaxe / Axe break-out tuning =====
    public static final int ENCLOSED_STUCK_TICKS = 12;
    public static final int WALL_STUCK_TICKS = 28;
    public static final int BREAK_MAX_BLOCKS_BURST = 4;
    public static final int BREAK_OUT_COOLDOWN_TICKS = 26;

    // ===== Fast bridging / pillaring tuning =====
    public static final double BRIDGE_TRIGGER_MIN_DIST = 2.8;
    public static final double BRIDGE_DROP_DEPTH = 3.0;
    public static final int BRIDGE_MAX_BLOCKS_BURST = 24;
    public static final int BRIDGE_MAX_TICKS = 160;
    public static final int BRIDGE_COOLDOWN_TICKS = 18;
    public static final int BRIDGE_CEILING_FAIL_COOLDOWN = 40;
    public static final double BRIDGE_SPEED = 0.29;
    public static final double PILLAR_MAX_HORIZ_DIST = 16.0;
    public static final int PILLAR_JUMP_TIMEOUT_TICKS = 12;

    private static final Map<UUID, RegisteredBoss> ACTIVE_BOSSES = new HashMap<>();

    private record RegisteredBoss(BossProfile profile, UtilitySession session) {}

    public enum UtilityMode {
        NONE,
        MLG_WATER,
        CLEAR_COBWEB,
        BREAK_OUT,
        BRIDGE_PILLAR
    }

    public static class BossProfile {
        public final Block[] signatureBlocks;
        public final int breakTicksPhase1;
        public final int breakTicksPhase2;
        public final Item pickaxeItem;
        public final Item axeItem;
        public final int placeIntervalTicks;
        public final double pillarJumpVelocity;
        public final double pillarMinDeltaY;
        public final boolean bridgeEnabled;
        public final double waterSwimSpeed;
        public final SoundSource soundSource;
        public final Consumer<Mob> restoreWeapon;
        /** True when the boss's own controller handles LivingFallEvent & LivingDamageEvent.Post. */
        public final boolean externalEvents;

        public BossProfile(Block[] signatureBlocks,
                           int breakTicksPhase1,
                           int breakTicksPhase2,
                           Item pickaxeItem,
                           Item axeItem,
                           int placeIntervalTicks,
                           double pillarJumpVelocity,
                           double pillarMinDeltaY,
                           boolean bridgeEnabled,
                           double waterSwimSpeed,
                           SoundSource soundSource,
                           Consumer<Mob> restoreWeapon,
                           boolean externalEvents) {
            this.signatureBlocks = (signatureBlocks == null || signatureBlocks.length == 0)
                    ? new Block[]{Blocks.COBBLESTONE}
                    : signatureBlocks;
            this.breakTicksPhase1 = Math.max(1, breakTicksPhase1);
            this.breakTicksPhase2 = Math.max(1, breakTicksPhase2);
            this.pickaxeItem = pickaxeItem;
            this.axeItem = axeItem;
            this.placeIntervalTicks = Math.max(1, placeIntervalTicks);
            this.pillarJumpVelocity = pillarJumpVelocity;
            this.pillarMinDeltaY = pillarMinDeltaY;
            this.bridgeEnabled = bridgeEnabled;
            this.waterSwimSpeed = waterSwimSpeed;
            this.soundSource = soundSource;
            this.restoreWeapon = restoreWeapon;
            this.externalEvents = externalEvents;
        }

        public int getBreakTicks(int phase) {
            return phase >= 2 ? breakTicksPhase2 : breakTicksPhase1;
        }

        public Block pickSignatureBlock(int placedIndex) {
            return signatureBlocks[Math.floorMod(placedIndex, signatureBlocks.length)];
        }

        public static BossProfile forDanny(Consumer<Mob> restoreSword) {
            return new BossProfile(
                    new Block[]{Blocks.COBBLESTONE},
                    BREAK_TICKS_STANDARD, // 1.0s P1
                    BREAK_TICKS_FAST,     // 0.5s P2
                    Items.DIAMOND_PICKAXE,
                    Items.DIAMOND_AXE,
                    4,
                    0.46,
                    2.2,
                    true,
                    DEFAULT_WATER_SWIM_SPEED,
                    SoundSource.HOSTILE,
                    restoreSword,
                    true
            );
        }

        public static BossProfile forRyl3y(Consumer<Mob> restoreBow) {
            return new BossProfile(
                    new Block[]{Blocks.OAK_PLANKS, Blocks.OAK_PLANKS, Blocks.OAK_LOG},
                    BREAK_TICKS_STANDARD, // 1.0s P1
                    BREAK_TICKS_FAST,     // 0.5s P2
                    Items.DIAMOND_PICKAXE,
                    Items.DIAMOND_AXE,
                    4,
                    0.46,
                    2.4,
                    true,
                    DEFAULT_WATER_SWIM_SPEED,
                    SoundSource.HOSTILE,
                    restoreBow,
                    false
            );
        }

        public static BossProfile forNoah(Consumer<Mob> restoreWeapon) {
            return new BossProfile(
                    new Block[]{Blocks.OBSIDIAN},
                    BREAK_TICKS_FAST, // 0.5s both phases
                    BREAK_TICKS_FAST,
                    Items.NETHERITE_PICKAXE,
                    Items.NETHERITE_AXE,
                    2,
                    0.50,
                    2.0,
                    true,
                    0.30,
                    SoundSource.HOSTILE,
                    restoreWeapon,
                    false
            );
        }
    }

    public static class UtilitySession {
        public UtilityMode mode = UtilityMode.NONE;
        public int modeTicks = 0;
        public int phase = 1;
        public boolean preferRetreat = false;
        public boolean allowMlg = true;

        // MLG water bucket state
        public BlockPos tempWaterPos = null;
        public int mlgCooldown = 0;
        public boolean mlgPlaced = false;
        public boolean mlgPickedUp = false;
        public int mlgPickupTicks = 0;
        public int mlgWaitGroundTicks = 0;

        // Cobweb clearing state
        public int cobwebCooldown = 0;
        public boolean cobwebWaterPlaced = false;
        public boolean cobwebPickupDone = false;
        public int cobwebTimerTicks = 0;

        // Pickaxe / Axe break-out state
        public int breakOutCooldown = 0;
        public boolean hasLastStuckPos = false;
        public Vec3 lastStuckPos = Vec3.ZERO;
        public int stuckTicks = 0;
        public BlockPos breakingPos = null;
        public ItemStack breakingTool = ItemStack.EMPTY;
        public int breakProgress = 0;
        public int breakDuration = BREAK_TICKS_STANDARD;
        public int blocksBrokenThisBurst = 0;
        public int hitsTakenWhileBreaking = 0;
        public Vec3 breakExitDir = new Vec3(0.0, 0.0, 1.0);
        public boolean resumeBridgeAfterBreak = false;

        // Fast bridging / pillaring state
        public int bridgeCooldown = 0;
        public int placeCooldown = 0;
        public boolean pillarMode = false;
        public boolean pillarJumping = false;
        public int pillarJumpTicks = 0;
        public BlockPos pillarPlacePos = null;
        public int blocksPlacedThisBurst = 0;
        public int hitsTakenWhileBridging = 0;
        public int solidAheadTicks = 0;

        public void enterMode(UtilityMode next) {
            this.mode = next;
            this.modeTicks = 0;
        }

        public void tickCooldowns() {
            if (mlgCooldown > 0) mlgCooldown--;
            if (cobwebCooldown > 0) cobwebCooldown--;
            if (breakOutCooldown > 0) breakOutCooldown--;
            if (bridgeCooldown > 0) bridgeCooldown--;
            if (placeCooldown > 0) placeCooldown--;
        }

        public boolean isActive() {
            return mode != UtilityMode.NONE;
        }
    }

    // ===== Registry & Fake-Hit Entrance Protection API =====

    public static void register(Mob boss, BossProfile profile, UtilitySession session) {
        ACTIVE_BOSSES.put(boss.getUUID(), new RegisteredBoss(profile, session));
    }

    public static void unregister(UUID bossId) {
        ACTIVE_BOSSES.remove(bossId);
    }

    public static void setEntranceProtected(Mob boss, boolean protectedState) {
        if (protectedState) {
            boss.getPersistentData().putBoolean(ENTRANCE_PROTECTED_NBT, true);
        } else {
            boss.getPersistentData().remove(ENTRANCE_PROTECTED_NBT);
        }
    }

    public static boolean isEntranceProtected(Entity entity) {
        return entity != null && entity.getPersistentData().getBoolean(ENTRANCE_PROTECTED_NBT);
    }

    // ===== NeoForge Shared Events =====

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        ACTIVE_BOSSES.clear();
    }

    /**
     * Task 1.4 Fake-Hit Protection:
     * Running in LivingDamageEvent.Pre (instead of canceling LivingIncomingDamageEvent)
     * lets hurt flash, hit sound, and knockback play while removing all HP & absorption damage.
     */
    @SubscribeEvent
    public static void onLivingDamagePre(LivingDamageEvent.Pre event) {
        if (!(event.getEntity() instanceof Mob mob)) return;
        if (event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return;

        if (isEntranceProtected(mob)) {
            event.setNewDamage(0.0F);
            mob.clearFire();
        }
    }

    @SubscribeEvent
    public static void onLivingDamagePost(LivingDamageEvent.Post event) {
        RegisteredBoss reg = ACTIVE_BOSSES.get(event.getEntity().getUUID());
        if (reg == null || reg.profile.externalEvents) return;

        if (reg.session.mode == UtilityMode.BREAK_OUT) {
            reg.session.hitsTakenWhileBreaking++;
        } else if (reg.session.mode == UtilityMode.BRIDGE_PILLAR) {
            reg.session.hitsTakenWhileBridging++;
        }
    }

    @SubscribeEvent
    public static void onLivingFall(LivingFallEvent event) {
        if (!(event.getEntity() instanceof Mob mob)) return;
        if (!(mob.level() instanceof ServerLevel level)) return;

        if (isEntranceProtected(mob)) {
            event.setDistance(0.0F);
            event.setCanceled(true);
            return;
        }

        RegisteredBoss reg = ACTIVE_BOSSES.get(mob.getUUID());
        if (reg == null || reg.profile.externalEvents || !reg.session.allowMlg) return;

        if (tryHandleFall(level, mob, reg.profile, reg.session, event.getDistance(), reg.session.preferRetreat)) {
            event.setDistance(0.0F);
            event.setCanceled(true);
        }
    }

    // ===== Public Utility Lifecycle API =====

    /**
     * Tick-accurate MLG backup called from LivingFallEvent.
     * Returns true if fall damage should be canceled.
     */
    public static boolean tryHandleFall(ServerLevel level, Mob boss, BossProfile profile,
                                        UtilitySession s, float fallDistance, boolean preferRetreat) {
        if (level.dimensionType().ultraWarm() || boss.isInWater()) return false;

        if (s.mode == UtilityMode.MLG_WATER) {
            if (!s.mlgPlaced) {
                tryPlaceMlgWater(level, boss, profile, s);
            }
            return s.mlgPlaced;
        }

        if (fallDistance >= MLG_TRIGGER_FALL_DIST && s.mlgCooldown <= 0) {
            cleanup(level, boss, s);
            s.preferRetreat = preferRetreat;
            startMlgWater(boss, s);
            if (tryPlaceMlgWater(level, boss, profile, s)) {
                return true;
            }
            // Couldn't place water right away; reset cleanly so we don't stall
            s.mode = UtilityMode.NONE;
            if (profile.restoreWeapon != null) profile.restoreWeapon.accept(boss);
        }
        return false;
    }

    /**
     * Checks whether any shared utility should interrupt the boss's current state.
     * Priority: MLG water -> Cobweb clear -> Bridge/Pillar -> Break-out.
     * Returns true if a utility mode was just started.
     */
    public static boolean tryInterrupt(ServerLevel level, Mob boss, ServerPlayer target,
                                       BossProfile profile, UtilitySession s,
                                       boolean allowMlg, boolean allowCobweb, boolean allowTerrain) {
        s.allowMlg = allowMlg;

        // 1. Water Bucket MLG interrupt on real falls
        if (allowMlg && s.mode != UtilityMode.MLG_WATER && s.mlgCooldown <= 0
                && shouldStartMlgWater(level, boss)) {
            cleanup(level, boss, s);
            startMlgWater(boss, s);
            return true;
        }

        // 2. Water Bucket Cobweb-clear interrupt
        if (allowCobweb && s.mode != UtilityMode.MLG_WATER && s.mode != UtilityMode.CLEAR_COBWEB
                && s.cobwebCooldown <= 0) {
            BlockPos webPos = findCobwebInHitbox(level, boss);
            if (webPos != null) {
                cleanup(level, boss, s);
                startClearCobweb(boss, profile, s, webPos);
                return true;
            }
        }

        // 3 & 4. Terrain traversal (only when caller allows and no utility already active)
        if (!allowTerrain || s.mode != UtilityMode.NONE) {
            if (s.mode == UtilityMode.NONE) {
                resetStuckTracking(s);
            }
            return false;
        }

        // 3. Fast Pillaring / Bridging (player high above, cliff/drop, or lava gap)
        if (s.bridgeCooldown <= 0) {
            if (shouldStartPillar(level, boss, target, profile)) {
                resetStuckTracking(s);
                startBridgePillar(level, boss, target, profile, s, true);
                return s.mode == UtilityMode.BRIDGE_PILLAR || s.mode == UtilityMode.BREAK_OUT;
            }
            if (profile.bridgeEnabled && shouldStartBridge(level, boss, target)) {
                resetStuckTracking(s);
                startBridgePillar(level, boss, target, profile, s, false);
                return s.mode == UtilityMode.BRIDGE_PILLAR;
            }
        }

        // 4. Fixed-time Pickaxe / Axe Break-out when boxed in or walled
        if (s.breakOutCooldown <= 0 && checkEnclosedOrStuck(level, boss, target, s)) {
            startBreakOut(level, boss, target, profile, s, null, false);
            return s.mode == UtilityMode.BREAK_OUT;
        }

        return false;
    }

    /**
     * Advances the currently active utility mode.
     * Returns true when the utility finishes (and caller should resume combat/AI).
     */
    public static boolean tickActive(ServerLevel level, Mob boss, ServerPlayer target,
                                     BossProfile profile, UtilitySession s) {
        if (s.mode == UtilityMode.NONE) return true;

        boolean finished = switch (s.mode) {
            case MLG_WATER -> tickMlgWater(level, boss, target, profile, s);
            case CLEAR_COBWEB -> tickClearCobweb(level, boss, target, profile, s);
            case BREAK_OUT -> tickBreakOut(level, boss, target, profile, s);
            case BRIDGE_PILLAR -> tickBridgePillar(level, boss, target, profile, s);
            case NONE -> true;
        };

        if (finished) {
            s.mode = UtilityMode.NONE;
            s.modeTicks = 0;
            boss.setShiftKeyDown(false);
            if (profile.restoreWeapon != null) {
                profile.restoreWeapon.accept(boss);
            }
            resetStuckTracking(s);
            return true;
        }

        s.modeTicks++;
        return false;
    }

    public static void cleanup(ServerLevel level, Mob boss, UtilitySession s) {
        if (s.breakingPos != null) {
            level.destroyBlockProgress(boss.getId(), s.breakingPos, -1);
            s.breakingPos = null;
        }
        if (s.tempWaterPos != null) {
            BlockState ws = level.getBlockState(s.tempWaterPos);
            if (ws.is(Blocks.WATER) && ws.getFluidState().isSource()) {
                level.setBlock(s.tempWaterPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            }
            s.tempWaterPos = null;
        }
        boss.setShiftKeyDown(false);
        s.mode = UtilityMode.NONE;
        s.modeTicks = 0;
        s.mlgPlaced = false;
        s.mlgPickedUp = false;
        s.mlgPickupTicks = 0;
        s.mlgWaitGroundTicks = 0;
        s.cobwebWaterPlaced = false;
        s.cobwebPickupDone = false;
        s.cobwebTimerTicks = 0;
        s.breakProgress = 0;
        s.blocksBrokenThisBurst = 0;
        s.hitsTakenWhileBreaking = 0;
        s.breakingTool = ItemStack.EMPTY;
        s.resumeBridgeAfterBreak = false;
        s.pillarMode = false;
        s.pillarJumping = false;
        s.pillarJumpTicks = 0;
        s.pillarPlacePos = null;
        s.blocksPlacedThisBurst = 0;
        s.hitsTakenWhileBridging = 0;
        s.solidAheadTicks = 0;
        resetStuckTracking(s);
    }

    // ===== Utility 1: Water Bucket MLG =====

    private static boolean shouldStartMlgWater(ServerLevel level, Mob boss) {
        if (level.dimensionType().ultraWarm()) return false;
        if (boss.onGround() || boss.isInWater() || boss.isInLava()) return false;
        if (boss.fallDistance < MLG_TRIGGER_FALL_DIST || boss.getDeltaMovement().y > -0.15) return false;
        double groundDist = getDistanceToGround(level, boss, (int) Math.ceil(MLG_AIM_RANGE) + 2);
        return groundDist >= 0.0 && groundDist <= MLG_AIM_RANGE;
    }

    private static void startMlgWater(Mob boss, UtilitySession s) {
        boss.stopUsingItem();
        boss.setSprinting(false);
        boss.setShiftKeyDown(false);
        equipIfDifferent(boss, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
        s.tempWaterPos = null;
        s.mlgPlaced = false;
        s.mlgPickedUp = false;
        s.mlgPickupTicks = 0;
        s.mlgWaitGroundTicks = 0;
        s.enterMode(UtilityMode.MLG_WATER);
    }

    private static boolean tickMlgWater(ServerLevel level, Mob boss, ServerPlayer target,
                                        BossProfile profile, UtilitySession s) {
        boss.setSprinting(false);

        if (!s.mlgPlaced) {
            boss.setXRot(stepAngle(boss.getXRot(), 88.0F, 36.0F));
            equipIfDifferent(boss, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));

            double groundDist = getDistanceToGround(level, boss, 12);
            double placeThreshold = Math.max(2.4, Math.abs(boss.getDeltaMovement().y) * 2.2);

            if (groundDist < 0.0 && boss.isInWater()) {
                s.mlgCooldown = MLG_COOLDOWN_TICKS;
                return true;
            }

            if ((groundDist >= 0.0 && groundDist <= placeThreshold) || boss.onGround()) {
                tryPlaceMlgWater(level, boss, profile, s);
            }

            if (!s.mlgPlaced && (boss.onGround() || s.modeTicks > 60)) {
                s.mlgCooldown = MLG_COOLDOWN_TICKS;
                return true;
            }
            return false;
        }

        if (!s.mlgPickedUp) {
            if (s.tempWaterPos != null) {
                lookHeadAtPos(boss, Vec3.atCenterOf(s.tempWaterPos), 45.0F, 36.0F);
            }
            s.mlgPickupTicks--;
            s.mlgWaitGroundTicks++;
            if (s.mlgPickupTicks <= 0 && (boss.onGround() || s.mlgWaitGroundTicks >= 12)) {
                pickupTempWater(level, boss, profile, s);
                s.mlgPickedUp = true;
                s.mlgPickupTicks = MLG_POST_PICKUP_TICKS;
            }
            return false;
        }

        lookHeadAt(boss, target, HEAD_TURN_FAST, PITCH_TURN_SPEED);
        s.mlgPickupTicks--;
        if (s.mlgPickupTicks <= 0) {
            s.mlgCooldown = MLG_COOLDOWN_TICKS;
            return true;
        }
        return false;
    }

    private static boolean tryPlaceMlgWater(ServerLevel level, Mob boss, BossProfile profile, UtilitySession s) {
        if (level.dimensionType().ultraWarm()) return false;

        BlockPos waterPos = findMlgWaterSpot(level, boss);
        if (waterPos == null) return false;

        BlockState existing = level.getBlockState(waterPos);
        if (existing.is(Blocks.COBWEB)) {
            level.destroyBlock(waterPos, true, boss);
        }
        level.setBlock(waterPos, Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL);
        boss.swing(InteractionHand.MAIN_HAND);
        equipNoDrop(boss, EquipmentSlot.MAINHAND, new ItemStack(Items.BUCKET));
        playSound(level, Vec3.atCenterOf(waterPos), "item.bucket.empty", profile.soundSource, 1.0F, 1.0F);
        level.sendParticles(ParticleTypes.SPLASH,
                waterPos.getX() + 0.5, waterPos.getY() + 0.4, waterPos.getZ() + 0.5,
                12, 0.35, 0.15, 0.35, 0.08);

        boss.resetFallDistance();
        s.tempWaterPos = waterPos.immutable();
        s.mlgPlaced = true;
        s.mlgPickedUp = false;
        s.mlgPickupTicks = MLG_PICKUP_DELAY_TICKS;
        s.mlgWaitGroundTicks = 0;
        return true;
    }

    private static BlockPos findMlgWaterSpot(ServerLevel level, Mob boss) {
        BlockPos start = BlockPos.containing(boss.getX(), boss.getY() - 0.05, boss.getZ());
        for (int dy = 0; dy <= 5; dy++) {
            BlockPos floor = start.below(dy);
            BlockState fs = level.getBlockState(floor);
            if (!fs.getCollisionShape(level, floor).isEmpty()) {
                BlockPos above = floor.above();
                if (canPlaceTempWater(level, above)) return above;
                break;
            }
        }
        BlockPos feet = boss.blockPosition();
        return canPlaceTempWater(level, feet) ? feet : null;
    }

    private static double getDistanceToGround(ServerLevel level, Mob boss, int maxDepth) {
        BlockPos start = BlockPos.containing(boss.getX(), boss.getY() - 0.05, boss.getZ());
        for (int dy = 0; dy <= maxDepth; dy++) {
            BlockPos p = start.below(dy);
            BlockState state = level.getBlockState(p);
            if (isSafeLandingBlock(state)) {
                return -1.0;
            }
            VoxelShape shape = state.getCollisionShape(level, p);
            if (!shape.isEmpty()) {
                double topY = p.getY() + shape.max(Direction.Axis.Y);
                return Math.max(0.0, boss.getY() - topY);
            }
        }
        return -1.0;
    }

    private static boolean isSafeLandingBlock(BlockState state) {
        return state.getFluidState().is(FluidTags.WATER)
                || state.is(Blocks.SLIME_BLOCK)
                || state.is(Blocks.HAY_BLOCK)
                || state.is(Blocks.COBWEB);
    }

    private static boolean canPlaceTempWater(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.isAir() || state.is(Blocks.COBWEB) || state.canBeReplaced();
    }

    private static void pickupTempWater(ServerLevel level, Mob boss, BossProfile profile, UtilitySession s) {
        if (s.tempWaterPos != null) {
            BlockState ws = level.getBlockState(s.tempWaterPos);
            if (ws.is(Blocks.WATER) && ws.getFluidState().isSource()) {
                level.setBlock(s.tempWaterPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                playSound(level, Vec3.atCenterOf(s.tempWaterPos), "item.bucket.fill", profile.soundSource, 0.95F, 1.0F);
                boss.swing(InteractionHand.MAIN_HAND);
            }
            s.tempWaterPos = null;
        }
        equipNoDrop(boss, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
    }

    // ===== Utility 2: Water Bucket Cobweb Clearing =====

    private static BlockPos findCobwebInHitbox(ServerLevel level, Mob boss) {
        AABB bb = boss.getBoundingBox().inflate(0.08, 0.0, 0.08);
        BlockPos min = BlockPos.containing(bb.minX, bb.minY, bb.minZ);
        BlockPos max = BlockPos.containing(bb.maxX, bb.maxY, bb.maxZ);
        for (BlockPos p : BlockPos.betweenClosed(min, max)) {
            if (level.getBlockState(p).is(Blocks.COBWEB)) {
                return p.immutable();
            }
        }
        return null;
    }

    private static void startClearCobweb(Mob boss, BossProfile profile, UtilitySession s, BlockPos webPos) {
        boss.stopUsingItem();
        boss.setSprinting(false);
        boss.setShiftKeyDown(false);
        boss.getNavigation().stop();
        s.tempWaterPos = webPos.immutable();
        s.cobwebWaterPlaced = false;
        s.cobwebPickupDone = false;
        s.cobwebTimerTicks = 0;

        boolean ultraWarm = boss.level() instanceof ServerLevel sl && sl.dimensionType().ultraWarm();
        if (ultraWarm) {
            if (profile.restoreWeapon != null) profile.restoreWeapon.accept(boss);
        } else {
            equipIfDifferent(boss, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
        }
        s.enterMode(UtilityMode.CLEAR_COBWEB);
    }

    private static boolean tickClearCobweb(ServerLevel level, Mob boss, ServerPlayer target,
                                           BossProfile profile, UtilitySession s) {
        boss.setSprinting(false);

        if (s.tempWaterPos == null || s.modeTicks > 40) {
            cleanup(level, boss, s);
            s.cobwebCooldown = COBWEB_COOLDOWN_TICKS;
            return true;
        }

        lookHeadAtPos(boss, Vec3.atCenterOf(s.tempWaterPos), 42.0F, 32.0F);

        // Nether fallback: water evaporates, so slash through cobwebs directly
        if (level.dimensionType().ultraWarm()) {
            if (profile.restoreWeapon != null) profile.restoreWeapon.accept(boss);
            if (s.modeTicks % 3 == 0) {
                boss.swing(InteractionHand.MAIN_HAND);
            }
            if (s.modeTicks >= 6) {
                clearCobwebsAround(level, boss, s.tempWaterPos, 0.85);
                s.tempWaterPos = null;
                s.cobwebCooldown = COBWEB_COOLDOWN_TICKS;
                return true;
            }
            return false;
        }

        if (!s.cobwebWaterPlaced) {
            equipIfDifferent(boss, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
            if (s.modeTicks >= COBWEB_REACT_TICKS) {
                clearCobwebsAround(level, boss, s.tempWaterPos, 0.95);
                if (canPlaceTempWater(level, s.tempWaterPos)) {
                    level.setBlock(s.tempWaterPos, Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL);
                }
                boss.swing(InteractionHand.MAIN_HAND);
                equipNoDrop(boss, EquipmentSlot.MAINHAND, new ItemStack(Items.BUCKET));
                playSound(level, Vec3.atCenterOf(s.tempWaterPos), "item.bucket.empty", profile.soundSource, 1.0F, 1.05F);
                level.sendParticles(ParticleTypes.SPLASH,
                        s.tempWaterPos.getX() + 0.5, s.tempWaterPos.getY() + 0.5, s.tempWaterPos.getZ() + 0.5,
                        10, 0.35, 0.25, 0.35, 0.08);
                s.cobwebWaterPlaced = true;
                s.cobwebTimerTicks = COBWEB_WATER_HOLD_TICKS;
            }
            return false;
        }

        if (!s.cobwebPickupDone) {
            s.cobwebTimerTicks--;
            if (s.cobwebTimerTicks <= 0) {
                clearCobwebsAround(level, boss, s.tempWaterPos, 0.65);
                pickupTempWater(level, boss, profile, s);
                s.cobwebPickupDone = true;
                s.cobwebTimerTicks = MLG_POST_PICKUP_TICKS;
            }
            return false;
        }

        s.cobwebTimerTicks--;
        if (s.cobwebTimerTicks <= 0) {
            s.cobwebCooldown = COBWEB_COOLDOWN_TICKS;
            return true;
        }
        return false;
    }

    private static void clearCobwebsAround(ServerLevel level, Mob boss, BlockPos center, double radius) {
        AABB box = new AABB(center).inflate(radius, 0.5, radius);
        BlockPos min = BlockPos.containing(box.minX, box.minY, box.minZ);
        BlockPos max = BlockPos.containing(box.maxX, box.maxY, box.maxZ);
        List<BlockPos> toBreak = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(min, max)) {
            if (level.getBlockState(p).is(Blocks.COBWEB)) {
                toBreak.add(p.immutable());
            }
        }
        for (BlockPos web : toBreak) {
            level.destroyBlock(web, true, boss);
        }
    }

    // ===== Utility 3: Fast Bridging & Pillaring (Signature Blocks) =====

    private static boolean shouldStartPillar(ServerLevel level, Mob boss, ServerPlayer target, BossProfile profile) {
        if (boss.isInWater() || boss.isInLava()) return false;
        double dy = target.getY() - boss.getY();
        if (dy < profile.pillarMinDeltaY) return false;

        double horizDist = flatDist(boss.position(), target.position());
        if (horizDist > PILLAR_MAX_HORIZ_DIST && !boss.horizontalCollision && boss.hasLineOfSight(target)) {
            return false;
        }

        if (!boss.onGround() && Math.abs(boss.getDeltaMovement().y) > 0.25) return false;

        // Avoid endless stalling directly beneath bedrock
        BlockPos ceiling = boss.blockPosition().above(2);
        if (isSolidNonFluid(level, ceiling) && !isSolidBreakable(level, ceiling)) {
            return false;
        }
        return true;
    }

    private static boolean shouldStartBridge(ServerLevel level, Mob boss, ServerPlayer target) {
        if (!boss.onGround() || boss.isInWater() || boss.isInLava()) return false;
        double horizDist = flatDist(boss.position(), target.position());
        if (horizDist < BRIDGE_TRIGGER_MIN_DIST) return false;

        Vec3 dir = flatDir(boss.position(), target.position());
        int floorY = Mth.floor(boss.getY() - 0.05);

        BlockPos aheadFoot = new BlockPos(
                Mth.floor(boss.getX() + dir.x * 1.1),
                floorY + 1,
                Mth.floor(boss.getZ() + dir.z * 1.1)
        );
        // Don't bridge into a solid wall right ahead (let jump or break-out handle it)
        if (isSolidNonFluid(level, aheadFoot)) return false;

        BlockPos aheadFloor = aheadFoot.below();
        if (isSolidNonFluid(level, aheadFloor)) return false;

        if (isDangerousLiquid(level, aheadFloor) || isDangerousLiquid(level, aheadFoot)) {
            return true;
        }

        int dropDepth = measureDropDepth(level, aheadFloor, (int) Math.ceil(BRIDGE_DROP_DEPTH) + 1);
        if (dropDepth >= BRIDGE_DROP_DEPTH) return true;

        // Also bridge across smaller pits/caves when chasing at same or higher elevation
        return dropDepth >= 2 && target.getY() >= boss.getY() - 1.5;
    }

    private static void startBridgePillar(ServerLevel level, Mob boss, ServerPlayer target,
                                          BossProfile profile, UtilitySession s, boolean pillarMode) {
        boss.stopUsingItem();
        boss.setSprinting(false);
        boss.getNavigation().stop();

        s.pillarMode = pillarMode;
        s.pillarJumping = false;
        s.pillarJumpTicks = 0;
        s.pillarPlacePos = null;
        s.blocksPlacedThisBurst = 0;
        s.hitsTakenWhileBridging = 0;
        s.solidAheadTicks = 0;
        s.resumeBridgeAfterBreak = false;

        // If starting a pillar inside a cave with a breakable ceiling, dig up first
        if (pillarMode) {
            BlockPos ceiling = boss.blockPosition().above(2);
            if (isSolidNonFluid(level, ceiling)) {
                if (isSolidBreakable(level, ceiling)) {
                    startBreakOut(level, boss, target, profile, s, ceiling, true);
                } else {
                    s.bridgeCooldown = BRIDGE_CEILING_FAIL_COOLDOWN;
                }
                return;
            }
        }

        equipIfDifferent(boss, EquipmentSlot.MAINHAND, new ItemStack(profile.pickSignatureBlock(0)));
        s.enterMode(UtilityMode.BRIDGE_PILLAR);
    }

    private static boolean tickBridgePillar(ServerLevel level, Mob boss, ServerPlayer target,
                                            BossProfile profile, UtilitySession s) {
        double dy = target.getY() - boss.getY();
        double horizDist = flatDist(boss.position(), target.position());

        // Abort into immediate combat if the player closes in on the same level
        if (s.hitsTakenWhileBridging >= 2 && horizDist <= 3.6 && Math.abs(dy) <= 2.2 && boss.hasLineOfSight(target)) {
            s.bridgeCooldown = BRIDGE_COOLDOWN_TICKS;
            return true;
        }
        if (horizDist <= 3.0 && Math.abs(dy) <= 2.0 && boss.hasLineOfSight(target)) {
            s.bridgeCooldown = BRIDGE_COOLDOWN_TICKS;
            return true;
        }
        if (s.blocksPlacedThisBurst >= BRIDGE_MAX_BLOCKS_BURST || s.modeTicks >= BRIDGE_MAX_TICKS) {
            s.bridgeCooldown = BRIDGE_COOLDOWN_TICKS;
            return true;
        }

        // Switch dynamically between pillaring and horizontal bridging as height gap changes
        if (s.pillarMode && dy < 1.2 && !s.pillarJumping) {
            if (horizDist > 2.4 && profile.bridgeEnabled && shouldStartBridge(level, boss, target)) {
                s.pillarMode = false;
                s.solidAheadTicks = 0;
            } else {
                s.bridgeCooldown = BRIDGE_COOLDOWN_TICKS;
                return true;
            }
        } else if (!s.pillarMode && dy >= profile.pillarMinDeltaY && boss.onGround()) {
            s.pillarMode = true;
            s.pillarJumping = false;
            s.pillarPlacePos = null;
        }

        Block blockToPlace = profile.pickSignatureBlock(s.blocksPlacedThisBurst);
        equipIfDifferent(boss, EquipmentSlot.MAINHAND, new ItemStack(blockToPlace));

        if (s.pillarMode) {
            return tickPillarStep(level, boss, target, profile, s, blockToPlace);
        }
        return tickBridgeStep(level, boss, target, profile, s, blockToPlace);
    }

    private static boolean tickPillarStep(ServerLevel level, Mob boss, ServerPlayer target,
                                          BossProfile profile, UtilitySession s, Block blockToPlace) {
        boss.setSprinting(false);
        boss.setShiftKeyDown(false);
        boss.setXRot(stepAngle(boss.getXRot(), 82.0F, 40.0F));

        if (!s.pillarJumping) {
            if (s.placeCooldown > 0 || (!boss.onGround() && !boss.isInWater())) {
                return false;
            }

            // Check headroom for cave ceiling before jumping
            BlockPos ceiling = boss.blockPosition().above(2);
            if (isSolidNonFluid(level, ceiling)) {
                if (isSolidBreakable(level, ceiling)) {
                    startBreakOut(level, boss, target, profile, s, ceiling, true);
                    return false;
                }
                s.bridgeCooldown = BRIDGE_CEILING_FAIL_COOLDOWN;
                return true;
            }

            BlockPos placePos = BlockPos.containing(boss.getX(), Mth.floor(boss.getY() + 0.05), boss.getZ());
            if (!canPlaceBuildBlock(level, placePos, s)) {
                placePos = placePos.above();
                if (!canPlaceBuildBlock(level, placePos, s)) {
                    s.bridgeCooldown = BRIDGE_COOLDOWN_TICKS;
                    return true;
                }
            }

            s.pillarPlacePos = placePos.immutable();
            s.pillarJumping = true;
            s.pillarJumpTicks = 0;

            if (boss.hurtTime <= 4) {
                double cx = placePos.getX() + 0.5;
                double cz = placePos.getZ() + 0.5;
                double pullX = Mth.clamp((cx - boss.getX()) * 0.28, -0.14, 0.14);
                double pullZ = Mth.clamp((cz - boss.getZ()) * 0.28, -0.14, 0.14);
                boss.setDeltaMovement(pullX, profile.pillarJumpVelocity, pullZ);
                boss.setOnGround(false);
            }
            return false;
        }

        s.pillarJumpTicks++;
        if (s.pillarPlacePos == null || s.pillarJumpTicks > PILLAR_JUMP_TIMEOUT_TICKS
                || boss.getY() < s.pillarPlacePos.getY() - 0.5) {
            s.pillarJumping = false;
            s.pillarPlacePos = null;
            return false;
        }

        // Keep boss loosely centered over the pillar unless knocked back
        if (boss.hurtTime <= 4) {
            Vec3 cur = boss.getDeltaMovement();
            double cx = s.pillarPlacePos.getX() + 0.5;
            double cz = s.pillarPlacePos.getZ() + 0.5;
            double pullX = Mth.clamp((cx - boss.getX()) * 0.24, -0.12, 0.12);
            double pullZ = Mth.clamp((cz - boss.getZ()) * 0.24, -0.12, 0.12);
            boss.setDeltaMovement(pullX, cur.y, pullZ);
        }

        if (boss.getY() >= s.pillarPlacePos.getY() + 0.96) {
            if (canPlaceBuildBlock(level, s.pillarPlacePos, s)) {
                placeSignatureBlock(level, boss, profile, s.pillarPlacePos, blockToPlace);
                boss.setPos(boss.getX(), Math.max(boss.getY(), s.pillarPlacePos.getY() + 1.001), boss.getZ());
                boss.resetFallDistance();
                s.blocksPlacedThisBurst++;
            }
            s.pillarJumping = false;
            s.pillarPlacePos = null;
            s.placeCooldown = profile.placeIntervalTicks;
        }
        return false;
    }

    private static boolean tickBridgeStep(ServerLevel level, Mob boss, ServerPlayer target,
                                          BossProfile profile, UtilitySession s, Block blockToPlace) {
        Vec3 dir = flatDir(boss.position(), target.position());
        boss.setSprinting(false);
        turnBodyToward(boss, dir, 22.0F);
        lookHeadAlongDirection(boss, dir, HEAD_TURN_FAST, 62.0F);

        int floorY = Mth.floor(boss.getY() - 0.05);
        BlockPos aheadFoot = new BlockPos(
                Mth.floor(boss.getX() + dir.x * 1.0),
                floorY + 1,
                Mth.floor(boss.getZ() + dir.z * 1.0)
        );
        BlockPos aheadHead = aheadFoot.above();

        // Hit a wall mid-bridge -> jump up 1 block or mine right through
        if (isSolidNonFluid(level, aheadHead)) {
            if (isSolidBreakable(level, aheadHead)) {
                startBreakOut(level, boss, target, profile, s, aheadHead, false);
                return false;
            }
            s.bridgeCooldown = BRIDGE_COOLDOWN_TICKS;
            return true;
        }
        if (isSolidNonFluid(level, aheadFoot) && boss.onGround()) {
            jumpWithBoost(boss, dir, 0.08);
            s.bridgeCooldown = BRIDGE_COOLDOWN_TICKS;
            return true;
        }

        BlockPos underAhead = aheadFoot.below();
        BlockPos underSelf = new BlockPos(Mth.floor(boss.getX()), floorY, Mth.floor(boss.getZ()));
        boolean placedAny = false;

        if (s.placeCooldown <= 0) {
            if (canPlaceBuildBlock(level, underSelf, s)) {
                placeSignatureBlock(level, boss, profile, underSelf, blockToPlace);
                s.blocksPlacedThisBurst++;
                placedAny = true;
            } else if (canPlaceBuildBlock(level, underAhead, s)) {
                placeSignatureBlock(level, boss, profile, underAhead, blockToPlace);
                s.blocksPlacedThisBurst++;
                placedAny = true;
            }
            if (placedAny) {
                boss.setShiftKeyDown(true);
                s.placeCooldown = profile.placeIntervalTicks;
            }
        } else {
            boss.setShiftKeyDown(false);
        }

        // Track solid floor ahead to exit cleanly once safely across the gap
        BlockPos twoAheadFloor = new BlockPos(
                Mth.floor(boss.getX() + dir.x * 1.8),
                floorY,
                Mth.floor(boss.getZ() + dir.z * 1.8)
        );
        if (!placedAny && isSolidNonFluid(level, underAhead) && isSolidNonFluid(level, twoAheadFloor)) {
            s.solidAheadTicks++;
        } else {
            s.solidAheadTicks = 0;
        }

        steerHorizontal(boss, dir, BRIDGE_SPEED, profile.waterSwimSpeed);

        if (s.solidAheadTicks >= 6 && s.modeTicks >= 10) {
            s.bridgeCooldown = BRIDGE_COOLDOWN_TICKS;
            return true;
        }
        return false;
    }

    private static void placeSignatureBlock(ServerLevel level, Mob boss, BossProfile profile,
                                            BlockPos pos, Block block) {
        BlockState state = block.defaultBlockState();
        level.setBlock(pos, state, Block.UPDATE_ALL);
        boss.swing(InteractionHand.MAIN_HAND);
        Vec3 center = Vec3.atCenterOf(pos);
        level.playSound(null, center.x, center.y, center.z,
                state.getSoundType(level, pos, boss).getPlaceSound(),
                profile.soundSource, 0.9F, 0.95F + level.random.nextFloat() * 0.12F);
        level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state),
                center.x, center.y + 0.3, center.z,
                6, 0.28, 0.2, 0.28, 0.05);
    }

    private static boolean canPlaceBuildBlock(ServerLevel level, BlockPos pos, UtilitySession s) {
        if (pos.equals(s.tempWaterPos)) return false;
        BlockState state = level.getBlockState(pos);
        if (state.getDestroySpeed(level, pos) < 0.0F) return false;
        return state.isAir()
                || state.canBeReplaced()
                || (!state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty());
    }

    private static boolean isDangerousLiquid(ServerLevel level, BlockPos pos) {
        return level.getFluidState(pos).is(FluidTags.LAVA);
    }

    private static int measureDropDepth(ServerLevel level, BlockPos start, int maxDepth) {
        for (int dy = 0; dy <= maxDepth; dy++) {
            BlockPos check = start.below(dy);
            if (isSolidNonFluid(level, check)) {
                return dy;
            }
        }
        return maxDepth;
    }

    // ===== Utility 4: Fixed-Time Pickaxe & Axe Break-Out =====

    private static void resetStuckTracking(UtilitySession s) {
        s.stuckTicks = 0;
        s.hasLastStuckPos = false;
    }

    private static boolean checkEnclosedOrStuck(ServerLevel level, Mob boss, ServerPlayer target, UtilitySession s) {
        if (boss.isInWater() || !boss.onGround()) {
            resetStuckTracking(s);
            return false;
        }

        double dist = boss.distanceTo(target);
        boolean canSee = boss.hasLineOfSight(target);
        if (dist <= 3.8 && canSee) {
            resetStuckTracking(s);
            return false;
        }

        Vec3 cur = boss.position();
        if (!s.hasLastStuckPos) {
            s.lastStuckPos = cur;
            s.hasLastStuckPos = true;
            s.stuckTicks = 0;
            return false;
        }

        double dx = cur.x - s.lastStuckPos.x;
        double dz = cur.z - s.lastStuckPos.z;
        if (dx * dx + dz * dz > 0.55 * 0.55) {
            s.lastStuckPos = cur;
            s.stuckTicks = 0;
            return false;
        }

        s.stuckTicks++;
        int blockedSides = countBlockedCardinalSides(level, boss);
        boolean boxed = blockedSides >= 3 && s.stuckTicks >= ENCLOSED_STUCK_TICKS;
        boolean walled = (!canSee || boss.horizontalCollision) && dist > 2.2 && s.stuckTicks >= WALL_STUCK_TICKS;

        return (boxed || walled) && findBreakTarget(level, boss, target, s.preferRetreat) != null;
    }

    private static int countBlockedCardinalSides(ServerLevel level, Mob boss) {
        BlockPos feet = boss.blockPosition();
        int count = 0;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            if (isSolidNonFluid(level, feet.relative(dir)) || isSolidNonFluid(level, feet.relative(dir).above())) {
                count++;
            }
        }
        return count;
    }

    private static void startBreakOut(ServerLevel level, Mob boss, ServerPlayer target,
                                      BossProfile profile, UtilitySession s,
                                      BlockPos forcedTarget, boolean resumeBridgeAfter) {
        Vec3 exitDir = s.preferRetreat
                ? flatDir(target.position(), boss.position())
                : flatDir(boss.position(), target.position());
        BlockPos first = (forcedTarget != null && isSolidBreakable(level, forcedTarget))
                ? forcedTarget
                : findBreakTarget(level, boss, target, s.preferRetreat);
        if (first == null) {
            resetStuckTracking(s);
            return;
        }

        boss.stopUsingItem();
        boss.setSprinting(false);
        boss.setShiftKeyDown(false);
        boss.getNavigation().stop();
        s.breakExitDir = exitDir;
        s.blocksBrokenThisBurst = 0;
        s.hitsTakenWhileBreaking = 0;
        s.resumeBridgeAfterBreak = resumeBridgeAfter;
        beginMiningBlock(level, boss, profile, s, first);
        s.enterMode(UtilityMode.BREAK_OUT);
    }

    private static void beginMiningBlock(ServerLevel level, Mob boss, BossProfile profile,
                                         UtilitySession s, BlockPos pos) {
        if (s.breakingPos != null) {
            level.destroyBlockProgress(boss.getId(), s.breakingPos, -1);
        }
        BlockState state = level.getBlockState(pos);
        ItemStack tool = selectBestBreakTool(state, profile);
        s.breakingPos = pos.immutable();
        s.breakingTool = tool;
        s.breakProgress = 0;
        // Fixed break time (1.0s or 0.5s) — ignores vanilla block hardness so obsidian never stalls bosses
        s.breakDuration = profile.getBreakTicks(s.phase);
        equipIfDifferent(boss, EquipmentSlot.MAINHAND, tool);
    }

    private static boolean tickBreakOut(ServerLevel level, Mob boss, ServerPlayer target,
                                        BossProfile profile, UtilitySession s) {
        boss.setSprinting(false);

        // If player hops close to fight, stop mining and swing back
        if (s.hitsTakenWhileBreaking >= 2 && boss.distanceTo(target) <= 3.6 && boss.hasLineOfSight(target)) {
            if (s.breakingPos != null) {
                level.destroyBlockProgress(boss.getId(), s.breakingPos, -1);
                s.breakingPos = null;
            }
            s.resumeBridgeAfterBreak = false;
            s.breakOutCooldown = BREAK_OUT_COOLDOWN_TICKS;
            return true;
        }

        if (s.blocksBrokenThisBurst >= BREAK_MAX_BLOCKS_BURST || s.modeTicks > 180) {
            return finishBreakOut(level, boss, target, profile, s);
        }

        if (s.breakingPos == null) {
            BlockPos next = findBreakTarget(level, boss, target, s.preferRetreat);
            if (next == null) {
                return finishBreakOut(level, boss, target, profile, s);
            }
            beginMiningBlock(level, boss, profile, s, next);
        }

        BlockState state = level.getBlockState(s.breakingPos);
        if (!isSolidBreakable(level, s.breakingPos)) {
            level.destroyBlockProgress(boss.getId(), s.breakingPos, -1);
            s.breakingPos = null;
            if (s.resumeBridgeAfterBreak) {
                return finishBreakOut(level, boss, target, profile, s);
            }
            BlockPos next = findBreakTarget(level, boss, target, s.preferRetreat);
            if (next == null) {
                return finishBreakOut(level, boss, target, profile, s);
            }
            beginMiningBlock(level, boss, profile, s, next);
            return false;
        }

        equipIfDifferent(boss, EquipmentSlot.MAINHAND, s.breakingTool);
        Vec3 blockCenter = Vec3.atCenterOf(s.breakingPos);
        lookHeadAtPos(boss, blockCenter, HEAD_TURN_FAST, PITCH_TURN_SPEED);
        turnBodyToward(boss, flatDir(boss.position(), blockCenter), BODY_RUN_TURN_SPEED);

        if (s.breakProgress % 4 == 0) {
            boss.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, blockCenter.x, blockCenter.y, blockCenter.z,
                    state.getSoundType(level, s.breakingPos, boss).getHitSound(),
                    profile.soundSource, 0.75F, 0.9F + level.random.nextFloat() * 0.2F);
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state),
                    blockCenter.x, blockCenter.y, blockCenter.z,
                    4, 0.35, 0.35, 0.35, 0.08);
        }

        s.breakProgress++;
        int stage = Mth.clamp((int) (((float) s.breakProgress / Math.max(1, s.breakDuration)) * 10.0F), 0, 9);
        level.destroyBlockProgress(boss.getId(), s.breakingPos, stage);

        if (s.breakProgress >= s.breakDuration) {
            BlockPos broke = s.breakingPos;
            level.destroyBlockProgress(boss.getId(), broke, -1);
            level.destroyBlock(broke, true, boss);
            s.blocksBrokenThisBurst++;
            s.breakingPos = null;

            // Chain straight back into pillaring after clearing a cave ceiling
            if (s.resumeBridgeAfterBreak || broke.getY() >= boss.blockPosition().getY() + 2) {
                return finishBreakOut(level, boss, target, profile, s);
            }

            // Open the matching feet block below a broken head block for a clean 2-tall exit
            BlockPos below = broke.below();
            if (broke.getY() == boss.blockPosition().getY() + 1 && isSolidBreakable(level, below)) {
                beginMiningBlock(level, boss, profile, s, below);
                return false;
            }

            if (countBlockedCardinalSides(level, boss) >= 3 && s.blocksBrokenThisBurst < BREAK_MAX_BLOCKS_BURST) {
                BlockPos another = findBreakTarget(level, boss, target, s.preferRetreat);
                if (another != null) {
                    beginMiningBlock(level, boss, profile, s, another);
                    return false;
                }
            }

            return finishBreakOut(level, boss, target, profile, s);
        }
        return false;
    }

    private static boolean finishBreakOut(ServerLevel level, Mob boss, ServerPlayer target,
                                          BossProfile profile, UtilitySession s) {
        if (s.breakingPos != null) {
            level.destroyBlockProgress(boss.getId(), s.breakingPos, -1);
            s.breakingPos = null;
        }
        s.breakingTool = ItemStack.EMPTY;
        s.breakOutCooldown = BREAK_OUT_COOLDOWN_TICKS;

        boolean resumePillar = s.resumeBridgeAfterBreak && (target.getY() - boss.getY() >= profile.pillarMinDeltaY - 0.5);
        s.resumeBridgeAfterBreak = false;

        if (resumePillar) {
            s.pillarMode = true;
            s.pillarJumping = false;
            s.pillarJumpTicks = 0;
            s.pillarPlacePos = null;
            s.hitsTakenWhileBridging = 0;
            equipIfDifferent(boss, EquipmentSlot.MAINHAND, new ItemStack(profile.pickSignatureBlock(s.blocksPlacedThisBurst)));
            s.enterMode(UtilityMode.BRIDGE_PILLAR);
            return false;
        }

        steerHorizontal(boss, s.breakExitDir, 0.30, profile.waterSwimSpeed);
        if (boss.onGround() && boss.horizontalCollision) {
            jumpWithBoost(boss, s.breakExitDir, 0.08);
        }
        return true;
    }

    private static BlockPos findBreakTarget(ServerLevel level, Mob boss, ServerPlayer target, boolean preferRetreat) {
        Vec3 dir = preferRetreat
                ? flatDir(target.position(), boss.position())
                : flatDir(boss.position(), target.position());

        Direction primary = Math.abs(dir.x) >= Math.abs(dir.z)
                ? (dir.x >= 0 ? Direction.EAST : Direction.WEST)
                : (dir.z >= 0 ? Direction.SOUTH : Direction.NORTH);
        Direction perp = (primary == Direction.EAST || primary == Direction.WEST)
                ? (dir.z >= 0 ? Direction.SOUTH : Direction.NORTH)
                : (dir.x >= 0 ? Direction.EAST : Direction.WEST);
        Direction[] order = {primary, perp, perp.getOpposite(), primary.getOpposite()};

        BlockPos feet = boss.blockPosition();
        for (Direction d : order) {
            BlockPos headBlock = feet.relative(d).above();
            if (isSolidBreakable(level, headBlock)) return headBlock;
            BlockPos footBlock = feet.relative(d);
            if (isSolidBreakable(level, footBlock)) return footBlock;
        }

        BlockPos ceiling = feet.above(2);
        return isSolidBreakable(level, ceiling) ? ceiling : null;
    }

    private static ItemStack selectBestBreakTool(BlockState state, BossProfile profile) {
        ItemStack pick = new ItemStack(profile.pickaxeItem);
        ItemStack axe = new ItemStack(profile.axeItem);
        if (state.is(BlockTags.MINEABLE_WITH_AXE)) return axe;
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) return pick;
        return axe.getDestroySpeed(state) > pick.getDestroySpeed(state) ? axe : pick;
    }

    public static boolean isSolidNonFluid(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.isAir()
                && !state.is(Blocks.COBWEB)
                && state.getFluidState().isEmpty()
                && !state.getCollisionShape(level, pos).isEmpty();
    }

    public static boolean isSolidBreakable(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!isSolidNonFluid(level, pos)) return false;
        return state.getDestroySpeed(level, pos) >= 0.0F;
    }

    // ===== Shared Movement, Rotation, Equipment & Audio Helpers =====

    public static void steerHorizontal(Mob boss, Vec3 dir, double targetSpeed, double waterSwimSpeed) {
        if (boss.hurtTime > 4) return;
        Vec3 cur = boss.getDeltaMovement();
        double lerp = boss.isInWater() ? 0.24 : (boss.onGround() ? 0.42 : 0.18);
        double speed = boss.isInWater() ? Math.min(targetSpeed, waterSwimSpeed) : targetSpeed;
        double nx = Mth.lerp(lerp, cur.x, dir.x * speed);
        double nz = Mth.lerp(lerp, cur.z, dir.z * speed);
        boss.setDeltaMovement(nx, cur.y, nz);
    }

    public static void jumpWithBoost(Mob boss, Vec3 dir, double extraForward) {
        if (boss.isInWater()) return;
        Vec3 cur = boss.getDeltaMovement();
        boss.setDeltaMovement(cur.x + dir.x * extraForward, 0.42, cur.z + dir.z * extraForward);
        boss.setOnGround(false);
    }

    public static void equipIfDifferent(Mob boss, EquipmentSlot slot, ItemStack stack) {
        if (!boss.getItemBySlot(slot).is(stack.getItem())) {
            equipNoDrop(boss, slot, stack);
        }
    }

    public static void equipNoDrop(Mob boss, EquipmentSlot slot, ItemStack stack) {
        boss.setItemSlot(slot, stack);
        boss.setDropChance(slot, 0.0F);
    }

    public static Vec3 flatDir(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.0001) return new Vec3(0.0, 0.0, 1.0);
        return new Vec3(dx / len, 0.0, dz / len);
    }

    public static double flatDist(Vec3 a, Vec3 b) {
        double dx = b.x - a.x;
        double dz = b.z - a.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    public static void lookHeadAt(Mob boss, Entity target, float maxHeadStep, float maxPitchStep) {
        lookHeadAtPos(boss, target.getEyePosition(), maxHeadStep, maxPitchStep);
    }

    public static void lookHeadAtPos(Mob boss, Vec3 pos, float maxHeadStep, float maxPitchStep) {
        double dx = pos.x - boss.getX();
        double dy = pos.y - boss.getEyeY();
        double dz = pos.z - boss.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float targetYaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float targetPitch = (float) (-(Math.atan2(dy, horiz) * (180.0 / Math.PI)));

        float nextHead = stepAngle(boss.getYHeadRot(), targetYaw, maxHeadStep);
        float nextPitch = stepAngle(boss.getXRot(), targetPitch, maxPitchStep);
        boss.setYHeadRot(nextHead);
        boss.setXRot(nextPitch);

        float twist = wrapDeg(nextHead - boss.yBodyRot);
        if (Math.abs(twist) > MAX_HEAD_TWIST_DEG) {
            float needed = boss.yBodyRot + Math.copySign(Math.abs(twist) - MAX_HEAD_TWIST_DEG, twist);
            float nextBody = stepAngle(boss.yBodyRot, needed, BODY_FOLLOW_SPEED);
            boss.yBodyRot = nextBody;
            boss.setYRot(nextBody);
        }
    }

    public static void lookHeadAlongDirection(Mob boss, Vec3 dir, float maxHeadStep, float targetPitch) {
        float targetYaw = (float) (Math.atan2(dir.z, dir.x) * (180.0 / Math.PI)) - 90.0F;
        boss.setYHeadRot(stepAngle(boss.getYHeadRot(), targetYaw, maxHeadStep));
        boss.setXRot(stepAngle(boss.getXRot(), targetPitch, PITCH_TURN_SPEED));
    }

    public static void turnBodyToward(Mob boss, Vec3 dir, float maxBodyStep) {
        float targetYaw = (float) (Math.atan2(dir.z, dir.x) * (180.0 / Math.PI)) - 90.0F;
        float nextBody = stepAngle(boss.yBodyRot, targetYaw, maxBodyStep);
        boss.yBodyRot = nextBody;
        boss.setYRot(nextBody);
    }

    public static float stepAngle(float current, float target, float maxStep) {
        float diff = wrapDeg(target - current);
        if (Math.abs(diff) <= maxStep) {
            return current + diff;
        }
        return current + Math.copySign(maxStep, diff);
    }

    public static float wrapDeg(float angle) {
        float a = angle % 360.0F;
        if (a >= 180.0F) a -= 360.0F;
        if (a < -180.0F) a += 360.0F;
        return a;
    }

    public static void playSound(ServerLevel level, Vec3 pos, String soundId, SoundSource source,
                                 float volume, float pitch) {
        SoundEvent sound = BuiltInRegistries.SOUND_EVENT.get(ResourceLocation.withDefaultNamespace(soundId));
        if (sound != null) {
            level.playSound(null, pos.x, pos.y, pos.z, sound, source, volume, pitch);
        }
    }
}