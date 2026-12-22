package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceKey;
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
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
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
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class D4nnyCombatCore {

    // ===== Shared NBT & tuning constants =====
    static final String GAPPLES_NBT = "d4nny_gapples";
    static final String PHASE_NBT = "d4nny_phase";

    static final double ATTACK_DASH_LAUNCH_HORIZ = 2.65;
    static final double ATTACK_DASH_LAUNCH_VERT = 0.85;
    static final int SHIELD_STUN_TICKS = 90; // 4.5s disabled shield

    static final int MULTI_GAP_PAUSE_TICKS = 7;   // brief breath between consecutive apples
    static final int EQUIP_STEP_TICKS = 8;        // ~0.4s between sword -> boots -> legs -> chest -> helm

    static final float LOW_HP_FRACTION = 0.45F;        // starts double-gapping + disbelief chats
    static final float CRITICAL_HP_FRACTION = 0.28F;   // can chain up to 3 gaps when far enough
    static final double GAP_START_DIST = 6.5;
    static final double MULTI_GAP_SAFE_DIST = 9.0;
    static final double REACH_ATTACK_DASH = 3.15;

    // Head-only look tuning (degrees per tick)
    static final float HEAD_TURN_FAST = 34.0F;
    static final float HEAD_TURN_NORMAL = 24.0F;
    static final float PITCH_TURN_SPEED = 18.0F;
    static final float MAX_HEAD_TWIST_DEG = 68.0F;
    static final float BODY_FOLLOW_SPEED = 6.5F;
    static final float BODY_RUN_TURN_SPEED = 12.0F;

    // Water exit tuning
    static final int WATER_EXIT_ENTER_TICKS = 3;
    static final double WATER_SWIM_SPEED = 0.25;
    static final int SHORE_SCAN_RADIUS = 12;

    // Utility kit tuning (MLG water bucket, cobweb clear, pickaxe/axe break-out)
    static final float MLG_TRIGGER_FALL_DIST = 4.0F;
    static final double MLG_AIM_RANGE = 8.5;
    static final int MLG_PICKUP_DELAY_TICKS = 5;
    static final int MLG_POST_PICKUP_TICKS = 2;
    static final int MLG_COOLDOWN_TICKS = 14;

    static final int COBWEB_REACT_TICKS = 3;
    static final int COBWEB_WATER_HOLD_TICKS = 6;
    static final int COBWEB_COOLDOWN_TICKS = 12;

    static final int ENCLOSED_STUCK_TICKS = 12;
    static final int WALL_STUCK_TICKS = 28;
    static final int BREAK_MIN_TICKS = 6;
    static final int BREAK_MAX_TICKS = 65;        // keeps obsidian heavy without stalling ~9.5s
    static final int BREAK_MAX_BLOCKS_BURST = 4;
    static final int BREAK_OUT_COOLDOWN_TICKS = 30;

    // Mid-fight chat tuning
    static final double FX_RADIUS = 64.0;
    static final double CHAT_SAFE_DIST = 10.5;
    static final double CHAT_ABORT_DIST = 5.5;
    static final int CHAT_COOLDOWN_MIN_TICKS = 240; // 12s
    static final int CHAT_COOLDOWN_VAR_TICKS = 160; // +0..8s
    static final int CHAT_POST_SEND_TICKS = 12;

    private static final Map<UUID, CombatSession> SESSIONS = new HashMap<>();

    // Synchronous single-thread swing tracking so LivingShieldBlockEvent knows what hit was blocked
    private static UUID activeSwingDannyId = null;
    private static boolean activeSwingBlocked = false;

    public enum State {
        EQUIPPING,
        NEUTRAL_PACE,
        COMBO_ATTACK,
        RETREAT_TO_GAP,
        EATING_GAP,
        DASH_WINDUP,
        ESCAPE_DASH,
        ATTACK_DASH,
        EXITING_WATER,
        TYPING_CHAT,
        MLG_WATER,
        CLEAR_COBWEB,
        BREAK_OUT,
        PHASE2_TRANSITION,
        MACE_LEAP_WINDUP,
        MACE_LEAP_AIR,
        MACE_SLAM_RECOVERY
    }

    enum DashType {
        ESCAPE,
        ATTACK
    }

    static class CombatSession {
        final ResourceKey<Level> dimension;
        final UUID dannyId;
        final UUID targetId;

        State state = State.EQUIPPING;
        State postWaterState = State.NEUTRAL_PACE;
        State postUtilityState = State.NEUTRAL_PACE;
        int stateTicks = 0;
        int equipStage = 0;

        int gapplesLeft;
        int neutralDuration = 30;
        int strafeDir = 1;
        int attackCooldown = 0;
        int sprintResetTicks = 0; // tiny W-tap pause after unblocked hit

        // Retreat / counter-hit state
        int silentStunTicks = 0;
        int counterHitsLanded = 0;
        int counterCheckCooldown = 14;
        int turnBackTicks = 0;
        int hitsTakenInRetreat = 0;
        int weaveSeed = 0;
        int retreatDashThreshold = 80;

        // Eating / multi-gap state
        int eatTicks = 0;
        int eatPauseTicks = 0;
        int gapsEatenThisChain = 0;
        int eatCooldown = 0;
        int hitsTakenWhileEating = 0;

        // Dash state
        int dashCooldown = 50;
        DashType pendingDash = DashType.ESCAPE;
        boolean dashHitApplied = false;
        Vec3 dashDir = new Vec3(0.0, 0.0, 1.0);

        // Water state
        int waterTicks = 0;
        int dryTicks = 0;
        int shoreSearchCooldown = 0;
        BlockPos shoreTarget = null;

        // Utility kit state (MLG bucket, cobweb bucket, pickaxe/axe break-out)
        BlockPos tempWaterPos = null;
        int mlgCooldown = 0;
        boolean mlgPlaced = false;
        boolean mlgPickedUp = false;
        int mlgPickupTicks = 0;
        int mlgWaitGroundTicks = 0;

        int cobwebCooldown = 0;
        boolean cobwebWaterPlaced = false;
        boolean cobwebPickupDone = false;
        int cobwebTimerTicks = 0;

        int breakOutCooldown = 0;
        boolean hasLastStuckPos = false;
        Vec3 lastStuckPos = Vec3.ZERO;
        int stuckTicks = 0;
        BlockPos breakingPos = null;
        ItemStack breakingTool = ItemStack.EMPTY;
        int breakProgress = 0;
        int breakDuration = 12;
        int blocksBrokenThisBurst = 0;
        int hitsTakenWhileBreaking = 0;
        Vec3 breakExitDir = new Vec3(0.0, 0.0, 1.0);

        // Mid-fight typing state
        int chatCooldown = 140;
        boolean sentFirstLowHpChat = false;
        String pendingChatLine = null;
        boolean pendingChatIsDisbelief = false;
        int chatTypeDuration = 0;
        boolean chatSent = false;
        int hitsTakenWhileTyping = 0;
        int lastTrashIndex = -1;
        int lastDisbeliefIndex = -1;

        // Phase 2 & transition state
        int phase = 1;
        boolean p2Line1Sent = false;
        boolean p2Line2Sent = false;
        float transitionLockedBodyYaw = 0.0F;
        int fallImmuneTicks = 0;

        // Server-side player velocity tracking (WASD movement isn't in ServerPlayer.getDeltaMovement())
        boolean hasLastTargetPos = false;
        Vec3 lastTargetPos = Vec3.ZERO;
        Vec3 targetHorizVel = Vec3.ZERO;

        // Phase 2 aerial sword-slam ballistic arc state
        int maceCooldown = 60;
        int maceAirTicks = 0;
        double maceStartX = 0.0;
        double maceStartY = 0.0;
        double maceStartZ = 0.0;
        double maceUpTicks = 12.0;
        double maceTotalTicks = 24.0;
        double maceVy0 = 0.9;
        double macePeakY = 0.0;
        double maceAimX = 0.0;
        double maceAimZ = 0.0;
        boolean maceEquipped = false;
        boolean maceCeilingClipped = false;
        boolean maceDirectHitApplied = false;
        boolean maceSlamPlayed = false;

        CombatSession(ResourceKey<Level> dimension, UUID dannyId, UUID targetId, int gapples) {
            this.dimension = dimension;
            this.dannyId = dannyId;
            this.targetId = targetId;
            this.gapplesLeft = gapples;
        }

        void enter(State next) {
            this.state = next;
            this.stateTicks = 0;
        }
    }

    // ===== Public Lifecycle API =====

    public static void startFight(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        if (target == null || !target.isAlive() || !danny.isAlive()) return;
        if (D4nnyFinale.isFinaleActor(danny)) return;

        // Suppress vanilla wander/melee/target goals so this controller drives D4nny_ like a player
        danny.goalSelector.disableControlFlag(Goal.Flag.MOVE);
        danny.goalSelector.disableControlFlag(Goal.Flag.JUMP);
        danny.goalSelector.disableControlFlag(Goal.Flag.LOOK);
        danny.goalSelector.disableControlFlag(Goal.Flag.TARGET);
        danny.targetSelector.disableControlFlag(Goal.Flag.TARGET);
        danny.getNavigation().stop();
        danny.setTarget(target);

        int savedPhase = danny.getPersistentData().contains(PHASE_NBT)
                ? Math.max(1, danny.getPersistentData().getInt(PHASE_NBT))
                : 1;
        int defaultGapples = savedPhase >= 2 ? D4nnyPhase2AI.GOLDEN_APPLES : D4nnyPhase1AI.GOLDEN_APPLES;
        int gapples = danny.getPersistentData().contains(GAPPLES_NBT)
                ? danny.getPersistentData().getInt(GAPPLES_NBT)
                : defaultGapples;
        danny.getPersistentData().putInt(GAPPLES_NBT, gapples);
        danny.getPersistentData().putInt(PHASE_NBT, savedPhase);

        CombatSession session = new CombatSession(level.dimension(), danny.getUUID(), target.getUUID(), gapples);
        session.phase = savedPhase;
        session.strafeDir = level.random.nextBoolean() ? 1 : -1;
        session.weaveSeed = level.random.nextInt(1000);
        session.lastTargetPos = target.position();
        session.hasLastTargetPos = true;

        if (savedPhase >= 2) {
            D4nnyPhase2AI.onFightResumed(danny, session);
        }

        session.enter(State.EQUIPPING);
        SESSIONS.put(danny.getUUID(), session);
        FakePlayerTabPresence.join(level, FakePlayerTabPresence.DANNY);
    }

    public static int getPhase(D4nnyEntity danny) {
        CombatSession s = SESSIONS.get(danny.getUUID());
        if (s != null) return s.phase;
        return danny.getPersistentData().contains(PHASE_NBT)
                ? Math.max(1, danny.getPersistentData().getInt(PHASE_NBT))
                : 1;
    }

    public static UUID getTargetId(D4nnyEntity danny) {
        CombatSession s = SESSIONS.get(danny.getUUID());
        return s != null ? s.targetId : null;
    }

    public static boolean isInPhase2Transition(D4nnyEntity danny) {
        CombatSession s = SESSIONS.get(danny.getUUID());
        return s != null && s.state == State.PHASE2_TRANSITION;
    }

    public static boolean isInFight(D4nnyEntity danny) {
        return SESSIONS.containsKey(danny.getUUID());
    }

    public static int getGoldenApplesLeft(D4nnyEntity danny) {
        CombatSession s = SESSIONS.get(danny.getUUID());
        return s != null ? s.gapplesLeft : danny.getPersistentData().getInt(GAPPLES_NBT);
    }

    public static void resetForPhase2(D4nnyEntity danny) {
        CombatSession s = SESSIONS.get(danny.getUUID());
        if (s != null) {
            if (s.phase >= 2) return;
            if (danny.level() instanceof ServerLevel level) {
                cleanupUtilityState(level, danny, s);
                D4nnyPhase2AI.beginTransition(level, danny, s);
                return;
            }
        }
        danny.stopUsingItem();
        danny.clearFire();
        ensureSwordInHand(danny);
        equipNoDrop(danny, EquipmentSlot.HEAD, ItemStack.EMPTY);
        danny.getPersistentData().putInt(PHASE_NBT, 2);
        danny.getPersistentData().putInt(GAPPLES_NBT, D4nnyPhase2AI.GOLDEN_APPLES);
        D4nnyPhase2AI.applyMaxHealth(danny);
        danny.setHealth(danny.getMaxHealth());
        danny.setAbsorptionAmount(0.0F);
        D4nnyPhase2AI.applyResistance(danny);
    }

    public static void stopFight(D4nnyEntity danny) {
        CombatSession s = SESSIONS.remove(danny.getUUID());
        if (s != null && danny.level() instanceof ServerLevel level) {
            cleanupUtilityState(level, danny, s);
        }
        danny.stopUsingItem();
        danny.setSprinting(false);
        danny.setSwimming(false);
        danny.setShiftKeyDown(false);
        danny.removeEffect(MobEffects.DAMAGE_RESISTANCE);
        danny.goalSelector.enableControlFlag(Goal.Flag.MOVE);
        danny.goalSelector.enableControlFlag(Goal.Flag.JUMP);
        danny.goalSelector.enableControlFlag(Goal.Flag.LOOK);
        danny.goalSelector.enableControlFlag(Goal.Flag.TARGET);
        danny.targetSelector.enableControlFlag(Goal.Flag.TARGET);
    }

    // ===== NeoForge Events =====

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        SESSIONS.clear();
        activeSwingDannyId = null;
        activeSwingBlocked = false;
    }

    @SubscribeEvent
    public static void onShieldBlock(LivingShieldBlockEvent event) {
        if (activeSwingDannyId == null || !event.getBlocked()) return;
        Entity attacker = event.getDamageSource().getEntity();
        if (attacker == null || !attacker.getUUID().equals(activeSwingDannyId)) return;
        activeSwingBlocked = true;
    }

    @SubscribeEvent
    public static void onLivingIncomingDamage(LivingIncomingDamageEvent event) {
        if (!(event.getEntity() instanceof D4nnyEntity danny)) return;
        CombatSession session = SESSIONS.get(danny.getUUID());
        if (session == null) return;

        // Completely invulnerable (no hit flash, knockback, or armor loss) during the Phase 2 monologue
        if (session.state == State.PHASE2_TRANSITION
                && !event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onLivingDamagePre(LivingDamageEvent.Pre event) {
        if (!(event.getEntity() instanceof D4nnyEntity danny)) return;
        CombatSession session = SESSIONS.get(danny.getUUID());
        if (session == null || event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return;

        if (session.state == State.PHASE2_TRANSITION) {
            event.setNewDamage(0.0F);
            return;
        }

        // Intercept lethal damage in Phase 1 only — Phase 2 dies normally to trigger D4nnyFinale
        if (session.phase == 1 && danny.level() instanceof ServerLevel level) {
            float unabsorbed = Math.max(0.0F, event.getNewDamage() - danny.getAbsorptionAmount());
            if (unabsorbed >= danny.getHealth()) {
                event.setNewDamage(0.0F);
                cleanupUtilityState(level, danny, session);
                D4nnyPhase2AI.beginTransition(level, danny, session);
            }
        }
    }

    @SubscribeEvent
    public static void onLivingFall(LivingFallEvent event) {
        if (!(event.getEntity() instanceof D4nnyEntity danny)) return;
        CombatSession session = SESSIONS.get(danny.getUUID());
        if (session == null) return;

        if (session.state == State.MACE_LEAP_AIR
                || session.state == State.MACE_SLAM_RECOVERY
                || session.state == State.PHASE2_TRANSITION
                || session.fallImmuneTicks > 0) {
            event.setDistance(0.0F);
            event.setCanceled(true);
            return;
        }

        // Tick-accurate MLG backup: LivingFallEvent runs before LevelTickEvent.Post,
        // so catch fast drops right here as long as the dimension supports water.
        if (danny.level() instanceof ServerLevel level
                && !level.dimensionType().ultraWarm()
                && session.state != State.EQUIPPING
                && !danny.isInWater()) {
            if (session.state == State.MLG_WATER) {
                if (!session.mlgPlaced) {
                    tryPlaceMlgWater(level, danny, session);
                }
                if (session.mlgPlaced) {
                    event.setDistance(0.0F);
                    event.setCanceled(true);
                }
            } else if (event.getDistance() >= MLG_TRIGGER_FALL_DIST && session.mlgCooldown <= 0) {
                startMlgWater(danny, session);
                if (tryPlaceMlgWater(level, danny, session)) {
                    event.setDistance(0.0F);
                    event.setCanceled(true);
                }
            }
        }
    }

    @SubscribeEvent
    public static void onLivingDamagePost(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof D4nnyEntity danny)) return;
        CombatSession session = SESSIONS.get(danny.getUUID());
        if (session == null) return;

        if (session.state == State.RETREAT_TO_GAP) {
            session.hitsTakenInRetreat++;
        } else if (session.state == State.EATING_GAP) {
            session.hitsTakenWhileEating++;
        } else if (session.state == State.TYPING_CHAT) {
            session.hitsTakenWhileTyping++;
        } else if (session.state == State.BREAK_OUT) {
            session.hitsTakenWhileBreaking++;
        } else if (session.state == State.NEUTRAL_PACE && session.stateTicks > 6) {
            session.enter(State.COMBO_ATTACK);
        }
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (SESSIONS.isEmpty()) return;

        var it = SESSIONS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, CombatSession> entry = it.next();
            CombatSession session = entry.getValue();
            if (!session.dimension.equals(level.dimension())) continue;

            Entity entity = level.getEntity(session.dannyId);
            if (!(entity instanceof D4nnyEntity danny)) continue;

            if (!danny.isAlive()) {
                cleanupUtilityState(level, danny, session);
                if (!D4nnyFinale.isPendingRespawn(danny.getUUID())
                        && !hasOtherLivingDanny(level, danny.getUUID())) {
                    FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
                }
                it.remove();
                continue;
            }

            ServerPlayer target = level.getServer().getPlayerList().getPlayer(session.targetId);
            if (target == null || !target.isAlive() || target.isSpectator() || target.level() != level) {
                cleanupUtilityState(level, danny, session);
                danny.stopUsingItem();
                danny.setSprinting(false);
                danny.setSwimming(false);
                danny.setShiftKeyDown(false);
                danny.removeEffect(MobEffects.DAMAGE_RESISTANCE);
                danny.goalSelector.enableControlFlag(Goal.Flag.MOVE);
                danny.goalSelector.enableControlFlag(Goal.Flag.JUMP);
                danny.goalSelector.enableControlFlag(Goal.Flag.LOOK);
                danny.goalSelector.enableControlFlag(Goal.Flag.TARGET);
                danny.targetSelector.enableControlFlag(Goal.Flag.TARGET);
                it.remove();
                continue;
            }

            tickSession(level, danny, target, session);
        }
    }

    private static boolean hasOtherLivingDanny(ServerLevel level, UUID excludeId) {
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof D4nnyEntity d && d.isAlive() && !d.getUUID().equals(excludeId)) {
                return true;
            }
        }
        return false;
    }

    // ===== Core Dispatch Loop =====

    private static void tickSession(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        if (s.attackCooldown > 0) s.attackCooldown--;
        if (s.sprintResetTicks > 0) s.sprintResetTicks--;
        if (s.counterCheckCooldown > 0) s.counterCheckCooldown--;
        if (s.eatCooldown > 0) s.eatCooldown--;
        if (s.dashCooldown > 0) s.dashCooldown--;
        if (s.chatCooldown > 0) s.chatCooldown--;
        if (s.shoreSearchCooldown > 0) s.shoreSearchCooldown--;
        if (s.maceCooldown > 0) s.maceCooldown--;
        if (s.fallImmuneTicks > 0) s.fallImmuneTicks--;
        if (s.mlgCooldown > 0) s.mlgCooldown--;
        if (s.cobwebCooldown > 0) s.cobwebCooldown--;
        if (s.breakOutCooldown > 0) s.breakOutCooldown--;

        updateTargetVelocity(s, target);

        if (s.phase >= 2) {
            D4nnyPhase2AI.tickPassive(danny, s);
        }

        boolean inProtectedState = s.state == State.EQUIPPING
                || s.state == State.PHASE2_TRANSITION
                || s.state == State.MACE_LEAP_WINDUP
                || s.state == State.MACE_LEAP_AIR
                || s.state == State.MACE_SLAM_RECOVERY;

        // 1. Water Bucket MLG interrupt on real falls
        if (!inProtectedState && s.state != State.MLG_WATER && s.mlgCooldown <= 0
                && shouldStartMlgWater(level, danny, s)) {
            cleanupUtilityState(level, danny, s);
            startMlgWater(danny, s);
        }

        // 2. Water Bucket Cobweb-clear interrupt
        if (!inProtectedState && s.state != State.MLG_WATER && s.state != State.CLEAR_COBWEB
                && s.state != State.EXITING_WATER && s.cobwebCooldown <= 0) {
            BlockPos webPos = findCobwebInHitbox(level, danny);
            if (webPos != null) {
                cleanupUtilityState(level, danny, s);
                startClearCobweb(danny, s, webPos);
            }
        }

        // 3. Real water physics: Dolphin's Grace swimming instead of walking on water
        boolean inWater = danny.isInWater();
        if (inWater) {
            s.waterTicks++;
            danny.addEffect(new MobEffectInstance(MobEffects.DOLPHINS_GRACE, 40, 0, true, false, false));

            double waterDepth = danny.getFluidHeight(FluidTags.WATER);
            if ((danny.isUnderWater() || waterDepth > 1.35) && s.state != State.MACE_LEAP_AIR) {
                Vec3 vel = danny.getDeltaMovement();
                danny.setDeltaMovement(vel.x, Mth.lerp(0.18, vel.y, 0.045), vel.z);
            }
            if (s.state == State.EXITING_WATER || s.state == State.ESCAPE_DASH || s.state == State.ATTACK_DASH) {
                danny.setSwimming(danny.isUnderWater() || waterDepth > 0.65);
            }

            if (s.waterTicks >= WATER_EXIT_ENTER_TICKS
                    && !inProtectedState
                    && s.state != State.EXITING_WATER
                    && s.state != State.ESCAPE_DASH
                    && s.state != State.ATTACK_DASH
                    && s.state != State.MLG_WATER
                    && s.state != State.CLEAR_COBWEB
                    && s.state != State.BREAK_OUT) {
                enterExitingWater(danny, s);
            }
        } else if (s.state != State.EXITING_WATER) {
            s.waterTicks = 0;
            danny.setSwimming(false);
        }

        // 4. Pickaxe / Axe Break-Out detector when genuinely stuck or boxed in
        if (s.state == State.NEUTRAL_PACE || s.state == State.COMBO_ATTACK || s.state == State.RETREAT_TO_GAP) {
            if (s.breakOutCooldown <= 0 && checkEnclosedOrStuck(level, danny, target, s)) {
                startBreakOut(level, danny, target, s);
            }
        } else {
            resetStuckTracking(s);
        }

        switch (s.state) {
            case EQUIPPING -> tickEquipping(level, danny, target, s);
            case NEUTRAL_PACE -> {
                if (s.phase >= 2) D4nnyPhase2AI.tickNeutralPace(level, danny, target, s);
                else D4nnyPhase1AI.tickNeutralPace(level, danny, target, s);
            }
            case COMBO_ATTACK -> {
                if (s.phase >= 2) D4nnyPhase2AI.tickComboAttack(level, danny, target, s);
                else D4nnyPhase1AI.tickComboAttack(level, danny, target, s);
            }
            case RETREAT_TO_GAP -> {
                if (s.phase >= 2) D4nnyPhase2AI.tickRetreatToGap(level, danny, target, s);
                else D4nnyPhase1AI.tickRetreatToGap(level, danny, target, s);
            }
            case EATING_GAP -> tickEatingGap(level, danny, target, s);
            case DASH_WINDUP -> tickDashWindup(level, danny, target, s);
            case ESCAPE_DASH -> tickEscapeDash(level, danny, target, s);
            case ATTACK_DASH -> tickAttackDash(level, danny, target, s);
            case EXITING_WATER -> tickExitingWater(level, danny, target, s);
            case TYPING_CHAT -> tickTypingChat(level, danny, target, s);
            case MLG_WATER -> tickMlgWater(level, danny, target, s);
            case CLEAR_COBWEB -> tickClearCobweb(level, danny, target, s);
            case BREAK_OUT -> tickBreakOut(level, danny, target, s);
            case PHASE2_TRANSITION -> D4nnyPhase2AI.tickTransition(level, danny, target, s);
            case MACE_LEAP_WINDUP -> D4nnyPhase2AI.tickMaceLeapWindup(level, danny, target, s);
            case MACE_LEAP_AIR -> D4nnyPhase2AI.tickMaceLeapAir(level, danny, target, s);
            case MACE_SLAM_RECOVERY -> D4nnyPhase2AI.tickMaceSlamRecovery(level, danny, target, s);
        }

        s.stateTicks++;
    }

    // ===== Phase Dispatch Helpers =====

    static void enterNeutral(ServerLevel level, CombatSession s) {
        if (s.phase >= 2) D4nnyPhase2AI.enterNeutral(level, s);
        else D4nnyPhase1AI.enterNeutral(level, s);
    }

    static void enterRetreatToGap(ServerLevel level, D4nnyEntity danny, CombatSession s, boolean fromShieldBlock) {
        if (s.phase >= 2) D4nnyPhase2AI.enterRetreatToGap(level, danny, s, fromShieldBlock);
        else D4nnyPhase1AI.enterRetreatToGap(level, danny, s, fromShieldBlock);
    }

    private static void resumeAfterUtility(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        ensureSwordInHand(danny);
        resetStuckTracking(s);
        float hpFrac = danny.getHealth() / danny.getMaxHealth();
        if (s.postUtilityState == State.RETREAT_TO_GAP || (hpFrac <= LOW_HP_FRACTION && s.gapplesLeft > 0)) {
            enterRetreatToGap(level, danny, s, false);
        } else if (danny.distanceTo(target) <= 8.5) {
            s.enter(State.COMBO_ATTACK);
        } else {
            enterNeutral(level, s);
        }
    }

    static void cleanupUtilityState(ServerLevel level, D4nnyEntity danny, CombatSession s) {
        if (s.breakingPos != null) {
            level.destroyBlockProgress(danny.getId(), s.breakingPos, -1);
            s.breakingPos = null;
        }
        if (s.tempWaterPos != null) {
            BlockState ws = level.getBlockState(s.tempWaterPos);
            if (ws.is(Blocks.WATER) && ws.getFluidState().isSource()) {
                level.setBlock(s.tempWaterPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            }
            s.tempWaterPos = null;
        }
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
        resetStuckTracking(s);
    }

    // ===== Utility 1: Water Bucket MLG =====

    private static boolean shouldStartMlgWater(ServerLevel level, D4nnyEntity danny, CombatSession s) {
        if (level.dimensionType().ultraWarm()) return false;
        if (danny.onGround() || danny.isInWater() || danny.isInLava() || s.fallImmuneTicks > 0) return false;
        if (danny.fallDistance < MLG_TRIGGER_FALL_DIST || danny.getDeltaMovement().y > -0.15) return false;
        double groundDist = getDistanceToGround(level, danny, (int) Math.ceil(MLG_AIM_RANGE) + 2);
        return groundDist >= 0.0 && groundDist <= MLG_AIM_RANGE;
    }

    private static void startMlgWater(D4nnyEntity danny, CombatSession s) {
        s.postUtilityState = (s.state == State.EATING_GAP || s.state == State.RETREAT_TO_GAP)
                ? State.RETREAT_TO_GAP
                : State.COMBO_ATTACK;
        danny.stopUsingItem();
        danny.setSprinting(false);
        danny.setShiftKeyDown(false);
        equipIfDifferent(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
        s.tempWaterPos = null;
        s.mlgPlaced = false;
        s.mlgPickedUp = false;
        s.mlgPickupTicks = 0;
        s.mlgWaitGroundTicks = 0;
        s.enter(State.MLG_WATER);
    }

    private static void tickMlgWater(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.setSprinting(false);

        if (!s.mlgPlaced) {
            // Aim straight down like a player lining up a clutch bucket
            danny.setXRot(stepAngle(danny.getXRot(), 88.0F, 36.0F));
            equipIfDifferent(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));

            double groundDist = getDistanceToGround(level, danny, 12);
            double placeThreshold = Math.max(2.4, Math.abs(danny.getDeltaMovement().y) * 2.2);

            if (groundDist < 0.0 && danny.isInWater()) {
                // Already fell into existing water — abort cleanly
                s.mlgCooldown = MLG_COOLDOWN_TICKS;
                resumeAfterUtility(level, danny, target, s);
                return;
            }

            if ((groundDist >= 0.0 && groundDist <= placeThreshold) || danny.onGround()) {
                tryPlaceMlgWater(level, danny, s);
            }

            if (!s.mlgPlaced && (danny.onGround() || s.stateTicks > 60)) {
                s.mlgCooldown = MLG_COOLDOWN_TICKS;
                resumeAfterUtility(level, danny, target, s);
            }
            return;
        }

        // Phase B: wait briefly in water, scoop it back up, flash water bucket, return to sword
        if (!s.mlgPickedUp) {
            if (s.tempWaterPos != null) {
                lookHeadAtPos(danny, Vec3.atCenterOf(s.tempWaterPos), 45.0F, 36.0F);
            }
            s.mlgPickupTicks--;
            s.mlgWaitGroundTicks++;
            if (s.mlgPickupTicks <= 0 && (danny.onGround() || s.mlgWaitGroundTicks >= 12)) {
                pickupTempWater(level, danny, s);
                s.mlgPickedUp = true;
                s.mlgPickupTicks = MLG_POST_PICKUP_TICKS;
            }
            return;
        }

        lookHeadAt(danny, target, HEAD_TURN_FAST, PITCH_TURN_SPEED);
        s.mlgPickupTicks--;
        if (s.mlgPickupTicks <= 0) {
            s.mlgCooldown = MLG_COOLDOWN_TICKS;
            resumeAfterUtility(level, danny, target, s);
        }
    }

    private static boolean tryPlaceMlgWater(ServerLevel level, D4nnyEntity danny, CombatSession s) {
        if (level.dimensionType().ultraWarm()) return false;

        BlockPos waterPos = findMlgWaterSpot(level, danny);
        if (waterPos == null) return false;

        BlockState existing = level.getBlockState(waterPos);
        if (existing.is(Blocks.COBWEB)) {
            level.destroyBlock(waterPos, true, danny);
        }
        level.setBlock(waterPos, Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL);
        danny.swing(InteractionHand.MAIN_HAND);
        equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.BUCKET));
        playSound(level, Vec3.atCenterOf(waterPos), "item.bucket.empty", SoundSource.HOSTILE, 1.0F, 1.0F);
        level.sendParticles(ParticleTypes.SPLASH,
                waterPos.getX() + 0.5, waterPos.getY() + 0.4, waterPos.getZ() + 0.5,
                12, 0.35, 0.15, 0.35, 0.08);

        danny.resetFallDistance();
        s.tempWaterPos = waterPos.immutable();
        s.mlgPlaced = true;
        s.mlgPickedUp = false;
        s.mlgPickupTicks = MLG_PICKUP_DELAY_TICKS;
        s.mlgWaitGroundTicks = 0;
        return true;
    }

    private static BlockPos findMlgWaterSpot(ServerLevel level, D4nnyEntity danny) {
        BlockPos start = BlockPos.containing(danny.getX(), danny.getY() - 0.05, danny.getZ());
        for (int dy = 0; dy <= 5; dy++) {
            BlockPos floor = start.below(dy);
            BlockState fs = level.getBlockState(floor);
            if (!fs.getCollisionShape(level, floor).isEmpty()) {
                BlockPos above = floor.above();
                if (canPlaceTempWater(level, above)) return above;
                break;
            }
        }
        BlockPos feet = danny.blockPosition();
        return canPlaceTempWater(level, feet) ? feet : null;
    }

    /** Returns exact distance to first solid surface below, or -1.0 if landing is already safe / too far. */
    private static double getDistanceToGround(ServerLevel level, D4nnyEntity danny, int maxDepth) {
        BlockPos start = BlockPos.containing(danny.getX(), danny.getY() - 0.05, danny.getZ());
        for (int dy = 0; dy <= maxDepth; dy++) {
            BlockPos p = start.below(dy);
            BlockState state = level.getBlockState(p);
            if (isSafeLandingBlock(state)) {
                return -1.0;
            }
            VoxelShape shape = state.getCollisionShape(level, p);
            if (!shape.isEmpty()) {
                double topY = p.getY() + shape.max(Direction.Axis.Y);
                return Math.max(0.0, danny.getY() - topY);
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

    private static void pickupTempWater(ServerLevel level, D4nnyEntity danny, CombatSession s) {
        if (s.tempWaterPos != null) {
            BlockState ws = level.getBlockState(s.tempWaterPos);
            if (ws.is(Blocks.WATER) && ws.getFluidState().isSource()) {
                level.setBlock(s.tempWaterPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                playSound(level, Vec3.atCenterOf(s.tempWaterPos), "item.bucket.fill", SoundSource.HOSTILE, 0.95F, 1.0F);
                danny.swing(InteractionHand.MAIN_HAND);
            }
            s.tempWaterPos = null;
        }
        equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
    }

    // ===== Utility 2: Water Bucket Cobweb Clearing =====

    private static BlockPos findCobwebInHitbox(ServerLevel level, D4nnyEntity danny) {
        AABB bb = danny.getBoundingBox().inflate(0.08, 0.0, 0.08);
        BlockPos min = BlockPos.containing(bb.minX, bb.minY, bb.minZ);
        BlockPos max = BlockPos.containing(bb.maxX, bb.maxY, bb.maxZ);
        for (BlockPos p : BlockPos.betweenClosed(min, max)) {
            if (level.getBlockState(p).is(Blocks.COBWEB)) {
                return p.immutable();
            }
        }
        return null;
    }

    private static void startClearCobweb(D4nnyEntity danny, CombatSession s, BlockPos webPos) {
        s.postUtilityState = (s.state == State.EATING_GAP || s.state == State.RETREAT_TO_GAP)
                ? State.RETREAT_TO_GAP
                : State.COMBO_ATTACK;
        danny.stopUsingItem();
        danny.setSprinting(false);
        danny.setShiftKeyDown(false);
        danny.getNavigation().stop();
        s.tempWaterPos = webPos.immutable();
        s.cobwebWaterPlaced = false;
        s.cobwebPickupDone = false;
        s.cobwebTimerTicks = 0;

        boolean ultraWarm = danny.level() instanceof ServerLevel sl && sl.dimensionType().ultraWarm();
        equipIfDifferent(danny, EquipmentSlot.MAINHAND,
                ultraWarm ? createSword() : new ItemStack(Items.WATER_BUCKET));
        s.enter(State.CLEAR_COBWEB);
    }

    private static void tickClearCobweb(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.setSprinting(false);

        if (s.tempWaterPos == null || s.stateTicks > 40) {
            cleanupUtilityState(level, danny, s);
            s.cobwebCooldown = COBWEB_COOLDOWN_TICKS;
            resumeAfterUtility(level, danny, target, s);
            return;
        }

        lookHeadAtPos(danny, Vec3.atCenterOf(s.tempWaterPos), 42.0F, 32.0F);

        // Nether fallback: water evaporates, so cut the cobweb with the sword instead
        if (level.dimensionType().ultraWarm()) {
            ensureSwordInHand(danny);
            if (s.stateTicks % 3 == 0) {
                danny.swing(InteractionHand.MAIN_HAND);
            }
            if (s.stateTicks >= 6) {
                clearCobwebsAround(level, danny, s.tempWaterPos, 0.85);
                s.tempWaterPos = null;
                s.cobwebCooldown = COBWEB_COOLDOWN_TICKS;
                resumeAfterUtility(level, danny, target, s);
            }
            return;
        }

        if (!s.cobwebWaterPlaced) {
            equipIfDifferent(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
            if (s.stateTicks >= COBWEB_REACT_TICKS) {
                clearCobwebsAround(level, danny, s.tempWaterPos, 0.95);
                if (canPlaceTempWater(level, s.tempWaterPos)) {
                    level.setBlock(s.tempWaterPos, Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL);
                }
                danny.swing(InteractionHand.MAIN_HAND);
                equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.BUCKET));
                playSound(level, Vec3.atCenterOf(s.tempWaterPos), "item.bucket.empty", SoundSource.HOSTILE, 1.0F, 1.05F);
                level.sendParticles(ParticleTypes.SPLASH,
                        s.tempWaterPos.getX() + 0.5, s.tempWaterPos.getY() + 0.5, s.tempWaterPos.getZ() + 0.5,
                        10, 0.35, 0.25, 0.35, 0.08);
                s.cobwebWaterPlaced = true;
                s.cobwebTimerTicks = COBWEB_WATER_HOLD_TICKS;
            }
            return;
        }

        if (!s.cobwebPickupDone) {
            s.cobwebTimerTicks--;
            if (s.cobwebTimerTicks <= 0) {
                clearCobwebsAround(level, danny, s.tempWaterPos, 0.65);
                pickupTempWater(level, danny, s);
                s.cobwebPickupDone = true;
                s.cobwebTimerTicks = MLG_POST_PICKUP_TICKS;
            }
            return;
        }

        s.cobwebTimerTicks--;
        if (s.cobwebTimerTicks <= 0) {
            s.cobwebCooldown = COBWEB_COOLDOWN_TICKS;
            resumeAfterUtility(level, danny, target, s);
        }
    }

    private static void clearCobwebsAround(ServerLevel level, D4nnyEntity danny, BlockPos center, double radius) {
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
            level.destroyBlock(web, true, danny);
        }
    }

    // ===== Utility 3: Pickaxe & Axe Break-Out =====

    private static void resetStuckTracking(CombatSession s) {
        s.stuckTicks = 0;
        s.hasLastStuckPos = false;
    }

    private static boolean checkEnclosedOrStuck(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                                CombatSession s) {
        if (danny.isInWater() || !danny.onGround()) {
            resetStuckTracking(s);
            return false;
        }

        double dist = danny.distanceTo(target);
        boolean canSee = danny.hasLineOfSight(target);
        // Never interrupt an active close-range trade just because neither fighter moved sideways
        if (dist <= 3.8 && canSee) {
            resetStuckTracking(s);
            return false;
        }

        Vec3 cur = danny.position();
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
        int blockedSides = countBlockedCardinalSides(level, danny);
        boolean boxed = blockedSides >= 3 && s.stuckTicks >= ENCLOSED_STUCK_TICKS;
        boolean walled = (!canSee || danny.horizontalCollision) && dist > 2.2 && s.stuckTicks >= WALL_STUCK_TICKS;

        return (boxed || walled) && findBreakTarget(level, danny, target, s) != null;
    }

    private static int countBlockedCardinalSides(ServerLevel level, D4nnyEntity danny) {
        BlockPos feet = danny.blockPosition();
        int count = 0;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            if (isSolidNonFluid(level, feet.relative(dir)) || isSolidNonFluid(level, feet.relative(dir).above())) {
                count++;
            }
        }
        return count;
    }

    private static void startBreakOut(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        s.postUtilityState = s.state == State.RETREAT_TO_GAP ? State.RETREAT_TO_GAP : State.COMBO_ATTACK;
        Vec3 exitDir = s.state == State.RETREAT_TO_GAP
                ? flatDir(target.position(), danny.position())
                : flatDir(danny.position(), target.position());
        BlockPos first = findBreakTarget(level, danny, target, s);
        if (first == null) {
            resetStuckTracking(s);
            return;
        }

        danny.stopUsingItem();
        danny.setSprinting(false);
        danny.setShiftKeyDown(false);
        danny.getNavigation().stop();
        s.breakExitDir = exitDir;
        s.blocksBrokenThisBurst = 0;
        s.hitsTakenWhileBreaking = 0;
        beginMiningBlock(level, danny, s, first);
        s.enter(State.BREAK_OUT);
    }

    private static void beginMiningBlock(ServerLevel level, D4nnyEntity danny, CombatSession s, BlockPos pos) {
        if (s.breakingPos != null) {
            level.destroyBlockProgress(danny.getId(), s.breakingPos, -1);
        }
        BlockState state = level.getBlockState(pos);
        ItemStack tool = selectBestBreakTool(state);
        s.breakingPos = pos.immutable();
        s.breakingTool = tool;
        s.breakProgress = 0;
        s.breakDuration = computeBreakDurationTicks(level, s, pos, state, tool);
        equipIfDifferent(danny, EquipmentSlot.MAINHAND, tool);
    }

    private static void tickBreakOut(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.setSprinting(false);

        // If the player hops inside the trap to fight, abort mining and punish with the sword
        if (s.hitsTakenWhileBreaking >= 2 && danny.distanceTo(target) <= 3.6 && danny.hasLineOfSight(target)) {
            if (s.breakingPos != null) {
                level.destroyBlockProgress(danny.getId(), s.breakingPos, -1);
                s.breakingPos = null;
            }
            s.breakOutCooldown = BREAK_OUT_COOLDOWN_TICKS;
            ensureSwordInHand(danny);
            resetStuckTracking(s);
            s.enter(State.COMBO_ATTACK);
            return;
        }

        if (s.blocksBrokenThisBurst >= BREAK_MAX_BLOCKS_BURST || s.stateTicks > 220) {
            finishBreakOut(level, danny, target, s);
            return;
        }

        if (s.breakingPos == null) {
            BlockPos next = findBreakTarget(level, danny, target, s);
            if (next == null) {
                finishBreakOut(level, danny, target, s);
                return;
            }
            beginMiningBlock(level, danny, s, next);
        }

        BlockState state = level.getBlockState(s.breakingPos);
        if (!isSolidBreakable(level, s.breakingPos)) {
            level.destroyBlockProgress(danny.getId(), s.breakingPos, -1);
            s.breakingPos = null;
            BlockPos next = findBreakTarget(level, danny, target, s);
            if (next == null) {
                finishBreakOut(level, danny, target, s);
                return;
            }
            beginMiningBlock(level, danny, s, next);
            return;
        }

        equipIfDifferent(danny, EquipmentSlot.MAINHAND, s.breakingTool);
        Vec3 blockCenter = Vec3.atCenterOf(s.breakingPos);
        lookHeadAtPos(danny, blockCenter, HEAD_TURN_FAST, PITCH_TURN_SPEED);
        turnBodyToward(danny, flatDir(danny.position(), blockCenter), BODY_RUN_TURN_SPEED);

        if (s.breakProgress % 4 == 0) {
            danny.swing(InteractionHand.MAIN_HAND);
            level.playSound(null, blockCenter.x, blockCenter.y, blockCenter.z,
                    state.getSoundType(level, s.breakingPos, danny).getHitSound(),
                    SoundSource.HOSTILE, 0.75F, 0.9F + level.random.nextFloat() * 0.2F);
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state),
                    blockCenter.x, blockCenter.y, blockCenter.z,
                    4, 0.35, 0.35, 0.35, 0.08);
        }

        s.breakProgress++;
        int stage = Mth.clamp((int) (((float) s.breakProgress / Math.max(1, s.breakDuration)) * 10.0F), 0, 9);
        level.destroyBlockProgress(danny.getId(), s.breakingPos, stage);

        if (s.breakProgress >= s.breakDuration) {
            BlockPos broke = s.breakingPos;
            level.destroyBlockProgress(danny.getId(), broke, -1);
            level.destroyBlock(broke, true, danny);
            s.blocksBrokenThisBurst++;
            s.breakingPos = null;

            // Open the matching feet block right below a head block for a clean 2-tall exit
            BlockPos below = broke.below();
            if (broke.getY() == danny.blockPosition().getY() + 1 && isSolidBreakable(level, below)) {
                beginMiningBlock(level, danny, s, below);
                return;
            }

            if (countBlockedCardinalSides(level, danny) >= 3 && s.blocksBrokenThisBurst < BREAK_MAX_BLOCKS_BURST) {
                BlockPos another = findBreakTarget(level, danny, target, s);
                if (another != null) {
                    beginMiningBlock(level, danny, s, another);
                    return;
                }
            }

            finishBreakOut(level, danny, target, s);
        }
    }

    private static void finishBreakOut(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        if (s.breakingPos != null) {
            level.destroyBlockProgress(danny.getId(), s.breakingPos, -1);
            s.breakingPos = null;
        }
        s.breakingTool = ItemStack.EMPTY;
        s.breakOutCooldown = BREAK_OUT_COOLDOWN_TICKS;
        ensureSwordInHand(danny);
        steerHorizontal(danny, s.breakExitDir, 0.30);
        if (danny.onGround() && danny.horizontalCollision) {
            jumpWithBoost(danny, s.breakExitDir, 0.08);
        }
        resumeAfterUtility(level, danny, target, s);
    }

    private static BlockPos findBreakTarget(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        Vec3 dir = s.postUtilityState == State.RETREAT_TO_GAP
                ? flatDir(target.position(), danny.position())
                : flatDir(danny.position(), target.position());

        Direction primary = Math.abs(dir.x) >= Math.abs(dir.z)
                ? (dir.x >= 0 ? Direction.EAST : Direction.WEST)
                : (dir.z >= 0 ? Direction.SOUTH : Direction.NORTH);
        Direction perp = (primary == Direction.EAST || primary == Direction.WEST)
                ? (dir.z >= 0 ? Direction.SOUTH : Direction.NORTH)
                : (dir.x >= 0 ? Direction.EAST : Direction.WEST);
        Direction[] order = {primary, perp, perp.getOpposite(), primary.getOpposite()};

        BlockPos feet = danny.blockPosition();
        for (Direction d : order) {
            BlockPos headBlock = feet.relative(d).above();
            if (isSolidBreakable(level, headBlock)) return headBlock;
            BlockPos footBlock = feet.relative(d);
            if (isSolidBreakable(level, footBlock)) return footBlock;
        }

        // Last resort: boxed by unbreakable walls with a breakable cap overhead
        BlockPos ceiling = feet.above(2);
        return isSolidBreakable(level, ceiling) ? ceiling : null;
    }

    private static ItemStack selectBestBreakTool(BlockState state) {
        ItemStack pick = new ItemStack(Items.DIAMOND_PICKAXE);
        ItemStack axe = new ItemStack(Items.DIAMOND_AXE);
        if (state.is(BlockTags.MINEABLE_WITH_AXE)) return axe;
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) return pick;
        return axe.getDestroySpeed(state) > pick.getDestroySpeed(state) ? axe : pick;
    }

    private static int computeBreakDurationTicks(ServerLevel level, CombatSession s, BlockPos pos,
                                                 BlockState state, ItemStack tool) {
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness <= 0.0F) return 1;
        float speed = Math.max(1.0F, tool.getDestroySpeed(state));
        boolean rightTool = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
        float divisor = rightTool ? 30.0F : 100.0F;
        float dmgPerTick = (speed / hardness) / divisor;
        int vanillaTicks = Math.max(1, (int) Math.ceil(1.0F / Math.max(0.0001F, dmgPerTick)));
        float paceScale = s.phase >= 2 ? 0.62F : 0.80F;
        return Mth.clamp(Math.round(vanillaTicks * paceScale), BREAK_MIN_TICKS, BREAK_MAX_TICKS);
    }

    private static boolean isSolidNonFluid(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.isAir()
                && !state.is(Blocks.COBWEB)
                && state.getFluidState().isEmpty()
                && !state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean isSolidBreakable(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!isSolidNonFluid(level, pos)) return false;
        return state.getDestroySpeed(level, pos) >= 0.0F;
    }

    // ===== Shared States =====

    private static void tickEquipping(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.setSprinting(false);
        danny.getNavigation().stop();
        lookHeadAt(danny, target, HEAD_TURN_NORMAL, PITCH_TURN_SPEED);

        int stageTime = s.equipStage * EQUIP_STEP_TICKS;
        if (s.stateTicks == stageTime) {
            switch (s.equipStage) {
                case 0 -> {
                    equipNoDrop(danny, EquipmentSlot.MAINHAND, createSword());
                    danny.swing(InteractionHand.MAIN_HAND);
                    playSound(level, danny.position(), "item.armor.equip_generic", SoundSource.HOSTILE, 1.0F, 1.0F);
                }
                case 1 -> {
                    equipNoDrop(danny, EquipmentSlot.FEET, createArmorPiece(EquipmentSlot.FEET));
                    playSound(level, danny.position(), "item.armor.equip_diamond", SoundSource.HOSTILE, 1.0F, 0.95F);
                }
                case 2 -> {
                    equipNoDrop(danny, EquipmentSlot.LEGS, createArmorPiece(EquipmentSlot.LEGS));
                    playSound(level, danny.position(), "item.armor.equip_diamond", SoundSource.HOSTILE, 1.0F, 1.0F);
                }
                case 3 -> {
                    equipNoDrop(danny, EquipmentSlot.CHEST, createArmorPiece(EquipmentSlot.CHEST));
                    playSound(level, danny.position(), "item.armor.equip_diamond", SoundSource.HOSTILE, 1.0F, 1.05F);
                }
                case 4 -> {
                    if (s.phase < 2) {
                        equipNoDrop(danny, EquipmentSlot.HEAD, createArmorPiece(EquipmentSlot.HEAD));
                        playSound(level, danny.position(), "item.armor.equip_diamond", SoundSource.HOSTILE, 1.0F, 1.1F);
                    }
                }
                default -> {
                    enterNeutral(level, s);
                    return;
                }
            }
            s.equipStage++;
        }
    }

    static void startEatingGap(D4nnyEntity danny, CombatSession s) {
        equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.GOLDEN_APPLE));
        danny.startUsingItem(InteractionHand.MAIN_HAND);
        s.eatTicks = 0;
        s.eatPauseTicks = 0;
        s.hitsTakenWhileEating = 0;
        s.enter(State.EATING_GAP);
    }

    private static void tickEatingGap(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        Vec3 away = flatDir(target.position(), danny.position());
        Vec3 perp = new Vec3(-away.z, 0.0, away.x).scale(s.strafeDir * 0.35);
        Vec3 moveDir = away.add(perp).normalize();
        lookHeadAt(danny, target, HEAD_TURN_NORMAL, PITCH_TURN_SPEED);
        danny.setSprinting(false);
        steerHorizontal(danny, moveDir, 0.16);
        if (!danny.isInWater() && danny.onGround() && danny.horizontalCollision) {
            jumpWithBoost(danny, moveDir, 0.04);
        }

        double dist = danny.distanceTo(target);

        if (s.eatPauseTicks > 0) {
            s.eatPauseTicks--;
            if (s.hitsTakenWhileEating >= 1 || dist < 5.0) {
                danny.stopUsingItem();
                ensureSwordInHand(danny);
                s.gapsEatenThisChain = 0;
                s.eatPauseTicks = 0;
                s.eatCooldown = 30;
                enterRetreatToGap(level, danny, s, false);
                s.turnBackTicks = 14;
                return;
            }
            if (s.eatPauseTicks == 0) {
                if (s.gapplesLeft > 0 && dist >= MULTI_GAP_SAFE_DIST && danny.getHealth() < danny.getMaxHealth() * 0.90F) {
                    equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.GOLDEN_APPLE));
                    danny.startUsingItem(InteractionHand.MAIN_HAND);
                    s.eatTicks = 0;
                    s.hitsTakenWhileEating = 0;
                } else {
                    ensureSwordInHand(danny);
                    s.gapsEatenThisChain = 0;
                    s.eatCooldown = 35;
                    enterNeutral(level, s);
                }
            }
            return;
        }

        if (s.eatTicks % 4 == 0) {
            playSound(level, danny.position(), "entity.generic.eat", SoundSource.HOSTILE, 0.75F,
                    0.9F + level.random.nextFloat() * 0.25F);
            Vec3 mouth = danny.position().add(0.0, 1.45, 0.0);
            level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.GOLDEN_APPLE)),
                    mouth.x, mouth.y, mouth.z, 3, 0.18, 0.12, 0.18, 0.05);
        }

        s.eatTicks++;

        if (s.hitsTakenWhileEating >= 1 && dist < 4.5) {
            danny.stopUsingItem();
            ensureSwordInHand(danny);
            s.gapsEatenThisChain = 0;
            s.eatCooldown = 35;
            if (s.dashCooldown <= 0 && !danny.isInWater() && level.random.nextFloat() < 0.45F) {
                DashType chosen = (danny.getHealth() / danny.getMaxHealth() <= LOW_HP_FRACTION)
                        ? DashType.ESCAPE
                        : (level.random.nextBoolean() ? DashType.ATTACK : DashType.ESCAPE);
                startDashWindup(level, danny, target, s, chosen);
            } else {
                enterRetreatToGap(level, danny, s, false);
                s.turnBackTicks = 15;
            }
            return;
        }

        int eatDuration = s.phase >= 2
                ? D4nnyPhase2AI.EAT_DURATION_TICKS
                : D4nnyPhase1AI.EAT_DURATION_TICKS;
        if (s.eatTicks >= eatDuration) {
            danny.stopUsingItem();
            playSound(level, danny.position(), "entity.player.burp", SoundSource.HOSTILE, 0.85F, 1.0F);

            if (s.gapplesLeft > 0) {
                s.gapplesLeft--;
                danny.getPersistentData().putInt(GAPPLES_NBT, s.gapplesLeft);
            }

            danny.heal(4.0F);
            danny.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 100, 1));
            danny.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 2400, 0));
            s.gapsEatenThisChain++;

            float hpFrac = danny.getHealth() / danny.getMaxHealth();
            boolean lowHp = hpFrac <= LOW_HP_FRACTION;
            int maxChain = hpFrac <= CRITICAL_HP_FRACTION ? 3 : (lowHp ? 2 : 1);

            if (s.gapplesLeft > 0 && s.gapsEatenThisChain < maxChain
                    && dist >= MULTI_GAP_SAFE_DIST && hpFrac < 0.85F) {
                s.eatPauseTicks = MULTI_GAP_PAUSE_TICKS;
                s.hitsTakenWhileEating = 0;
                s.eatTicks = 0;
                return;
            }

            ensureSwordInHand(danny);
            s.gapsEatenThisChain = 0;
            s.eatCooldown = lowHp ? 30 : 90;

            if (s.phase >= 2) {
                D4nnyPhase2AI.onAfterEat(level, danny, target, s, dist, lowHp);
            } else {
                D4nnyPhase1AI.onAfterEat(level, danny, target, s, dist, lowHp);
            }
        }
    }

    static void startDashWindup(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                CombatSession s, DashType type) {
        danny.stopUsingItem();
        ensureSwordInHand(danny);
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setShiftKeyDown(true);

        s.gapsEatenThisChain = 0;
        s.pendingDash = type;
        s.dashHitApplied = false;
        s.dashDir = type == DashType.ATTACK
                ? flatDir(danny.position(), target.position())
                : flatDir(target.position(), danny.position());

        if (type == DashType.ATTACK) {
            playSound(level, danny.position(), "item.trident.riptide_1", SoundSource.HOSTILE, 1.1F, 1.15F);
        } else {
            playSound(level, danny.position(), "entity.ender_dragon.flap", SoundSource.HOSTILE, 0.8F, 1.4F);
        }

        s.enter(State.DASH_WINDUP);
    }

    private static void tickDashWindup(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        boolean isAttack = s.pendingDash == DashType.ATTACK;
        int windupDuration = isAttack ? 14 : 8;

        if (isAttack) {
            lookHeadAt(danny, target, HEAD_TURN_FAST, PITCH_TURN_SPEED);
            s.dashDir = flatDir(danny.position(), target.position());
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    danny.getX(), danny.getY() + 0.9, danny.getZ(),
                    2, 0.35, 0.35, 0.35, 0.05);
        } else {
            s.dashDir = flatDir(target.position(), danny.position());
            turnBodyToward(danny, s.dashDir, 16.0F);
            lookHeadAlongDirection(danny, s.dashDir, HEAD_TURN_FAST, 0.0F);
            level.sendParticles(ParticleTypes.CLOUD,
                    danny.getX(), danny.getY() + 0.3, danny.getZ(),
                    2, 0.25, 0.1, 0.25, 0.02);
        }

        if (s.stateTicks >= windupDuration) {
            danny.setShiftKeyDown(false);
            danny.setSprinting(true);
            playSound(level, danny.position(), "entity.player.attack.sweep", SoundSource.HOSTILE, 1.2F,
                    isAttack ? 0.8F : 1.35F);

            if (isAttack) {
                turnBodyToward(danny, s.dashDir, 45.0F);
                danny.setDeltaMovement(s.dashDir.x * 1.95, 0.30, s.dashDir.z * 1.95);
                s.enter(State.ATTACK_DASH);
            } else {
                danny.setDeltaMovement(s.dashDir.x * 1.85, 0.52, s.dashDir.z * 1.85);
                s.enter(State.ESCAPE_DASH);
            }
        }
    }

    private static void tickEscapeDash(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        level.sendParticles(ParticleTypes.CLOUD,
                danny.getX(), danny.getY() + 0.4, danny.getZ(),
                3, 0.2, 0.15, 0.2, 0.03);

        if (s.stateTicks >= 16 || (s.stateTicks >= 8 && danny.onGround())) {
            s.dashCooldown = 110 + level.random.nextInt(40);
            double dist = danny.distanceTo(target);
            if (maybeStartTypingChat(level, danny, target, s, dist, 0.38F)) {
                return;
            }
            if (s.gapplesLeft > 0 && danny.getHealth() < danny.getMaxHealth() * 0.92F) {
                enterRetreatToGap(level, danny, s, false);
            } else {
                enterNeutral(level, s);
            }
        }
    }

    private static void tickAttackDash(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        lookHeadAt(danny, target, HEAD_TURN_FAST, PITCH_TURN_SPEED);

        if (s.stateTicks <= 4) {
            Vec3 steer = flatDir(danny.position(), target.position());
            Vec3 vel = danny.getDeltaMovement();
            turnBodyToward(danny, steer, 20.0F);
            danny.setDeltaMovement(steer.x * 1.85, vel.y, steer.z * 1.85);
        }

        level.sendParticles(ParticleTypes.CLOUD,
                danny.getX(), danny.getY() + 0.5, danny.getZ(),
                3, 0.22, 0.2, 0.22, 0.02);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                danny.getX(), danny.getY() + 0.9, danny.getZ(),
                2, 0.25, 0.25, 0.25, 0.04);

        double dist = danny.distanceTo(target);
        if (!s.dashHitApplied && dist <= REACH_ATTACK_DASH) {
            s.dashHitApplied = true;
            danny.swing(InteractionHand.MAIN_HAND);

            target.invulnerableTime = 0;
            float dashDmg = s.phase >= 2
                    ? D4nnyPhase2AI.ATTACK_DASH_DAMAGE
                    : D4nnyPhase1AI.ATTACK_DASH_DAMAGE;
            boolean blocked = performSwing(level, danny, target, dashDmg, 0.0, 0.0);

            Vec3 launchDir = flatDir(danny.position(), target.position());
            if (blocked) {
                disablePlayerShield(level, target, SHIELD_STUN_TICKS, 0.9F);
                target.setDeltaMovement(launchDir.x * 0.65, 0.16, launchDir.z * 0.65);
                target.connection.send(new ClientboundSetEntityMotionPacket(target));

                s.attackCooldown = 10;
                s.dashCooldown = 120 + level.random.nextInt(40);
                s.enter(State.COMBO_ATTACK);
                return;
            } else {
                target.setDeltaMovement(
                        launchDir.x * ATTACK_DASH_LAUNCH_HORIZ,
                        ATTACK_DASH_LAUNCH_VERT,
                        launchDir.z * ATTACK_DASH_LAUNCH_HORIZ
                );
                target.connection.send(new ClientboundSetEntityMotionPacket(target));

                playSound(level, target.position(), "entity.player.attack.knockback", SoundSource.HOSTILE, 1.3F, 0.85F);
                playSound(level, target.position(), "entity.player.attack.crit", SoundSource.HOSTILE, 1.2F, 0.9F);
                level.sendParticles(ParticleTypes.CRIT,
                        target.getX(), target.getY() + 1.0, target.getZ(),
                        16, 0.4, 0.4, 0.4, 0.25);

                s.dashCooldown = 120 + level.random.nextInt(40);
                enterNeutral(level, s);
                return;
            }
        }

        if (s.stateTicks >= 20) {
            s.dashCooldown = 100;
            enterNeutral(level, s);
        }
    }

    // ===== Water Exit =====

    private static void enterExitingWater(D4nnyEntity danny, CombatSession s) {
        if (s.state == State.EATING_GAP || s.state == State.RETREAT_TO_GAP) {
            s.postWaterState = State.RETREAT_TO_GAP;
        } else {
            s.postWaterState = s.state == State.TYPING_CHAT ? State.NEUTRAL_PACE : s.state;
        }
        danny.stopUsingItem();
        danny.setShiftKeyDown(false);
        ensureSwordInHand(danny);
        s.gapsEatenThisChain = 0;
        s.eatPauseTicks = 0;
        s.dryTicks = 0;
        s.shoreTarget = null;
        s.shoreSearchCooldown = 0;
        s.enter(State.EXITING_WATER);
    }

    private static void tickExitingWater(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        ensureSwordInHand(danny);

        if (!danny.isInWater()) {
            s.dryTicks++;
            if (s.dryTicks >= 3) {
                danny.setSwimming(false);
                s.waterTicks = 0;
                s.dryTicks = 0;
                s.shoreTarget = null;

                float hpFrac = danny.getHealth() / danny.getMaxHealth();
                if (s.postWaterState == State.RETREAT_TO_GAP || (hpFrac <= LOW_HP_FRACTION && s.gapplesLeft > 0)) {
                    enterRetreatToGap(level, danny, s, false);
                } else if (danny.distanceTo(target) <= 7.0) {
                    s.enter(State.COMBO_ATTACK);
                } else {
                    enterNeutral(level, s);
                }
            }
            return;
        }

        s.dryTicks = 0;
        boolean preferAway = danny.getHealth() / danny.getMaxHealth() <= LOW_HP_FRACTION
                || s.postWaterState == State.RETREAT_TO_GAP;

        if (s.shoreTarget == null || s.shoreSearchCooldown <= 0 || !isDryStandableSpot(level, s.shoreTarget)) {
            s.shoreTarget = findNearestDryShore(level, danny, target, preferAway);
            s.shoreSearchCooldown = 12;
        }

        Vec3 swimGoal = s.shoreTarget != null
                ? Vec3.atBottomCenterOf(s.shoreTarget)
                : target.position();
        Vec3 swimDir = flatDir(danny.position(), swimGoal);

        danny.getNavigation().stop();
        danny.setSprinting(true);
        turnBodyToward(danny, swimDir, BODY_RUN_TURN_SPEED);
        if (danny.distanceTo(target) < 8.5 && s.stateTicks % 24 < 12) {
            lookHeadAt(danny, target, HEAD_TURN_NORMAL, PITCH_TURN_SPEED);
        } else {
            lookHeadAlongDirection(danny, swimDir, HEAD_TURN_NORMAL, 0.0F);
        }

        if (danny.hurtTime <= 4) {
            Vec3 cur = danny.getDeltaMovement();
            double nx = Mth.lerp(0.30, cur.x, swimDir.x * WATER_SWIM_SPEED);
            double nz = Mth.lerp(0.30, cur.z, swimDir.z * WATER_SWIM_SPEED);
            danny.setDeltaMovement(nx, cur.y, nz);
        }

        if (s.stateTicks % 3 == 0) {
            level.sendParticles(ParticleTypes.BUBBLE,
                    danny.getX(), danny.getY() + 0.5, danny.getZ(),
                    2, 0.25, 0.2, 0.25, 0.04);
            level.sendParticles(ParticleTypes.SPLASH,
                    danny.getX(), danny.getY() + 0.85, danny.getZ(),
                    2, 0.25, 0.1, 0.25, 0.05);
        }

        if (danny.horizontalCollision && s.shoreTarget != null) {
            Vec3 cur = danny.getDeltaMovement();
            danny.setDeltaMovement(cur.x + swimDir.x * 0.16, 0.42, cur.z + swimDir.z * 0.16);
            danny.setOnGround(false);
        }

        if (s.dashCooldown <= 0 && s.shoreTarget != null
                && ((s.waterTicks >= 34 && level.random.nextFloat() < 0.06F)
                || (s.waterTicks >= 16 && danny.hurtTime > 0 && level.random.nextFloat() < 0.18F))) {
            danny.setSwimming(false);
            danny.setShiftKeyDown(false);
            s.pendingDash = DashType.ESCAPE;
            s.dashDir = swimDir;
            s.dashHitApplied = false;
            playSound(level, danny.position(), "entity.ender_dragon.flap", SoundSource.HOSTILE, 0.85F, 1.35F);
            playSound(level, danny.position(), "entity.player.splash", SoundSource.HOSTILE, 1.0F, 1.0F);
            level.sendParticles(ParticleTypes.SPLASH,
                    danny.getX(), danny.getY() + 0.6, danny.getZ(),
                    14, 0.4, 0.3, 0.4, 0.12);
            danny.setDeltaMovement(swimDir.x * 1.45, 0.58, swimDir.z * 1.45);
            s.enter(State.ESCAPE_DASH);
        }
    }

    private static BlockPos findNearestDryShore(ServerLevel level, D4nnyEntity danny, ServerPlayer target, boolean preferAway) {
        BlockPos origin = danny.blockPosition();
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;

        for (int r = 1; r <= SHORE_SCAN_RADIUS; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    for (int dy = -2; dy <= 3; dy++) {
                        BlockPos pos = origin.offset(dx, dy, dz);
                        if (!isDryStandableSpot(level, pos)) continue;

                        double climbPenalty = dy > 1 ? dy * 3.5 : Math.abs(dy) * 0.6;
                        double dist = Math.sqrt(dx * dx + dz * dz) + climbPenalty;
                        double playerDist = Math.sqrt(pos.distToCenterSqr(target.position()));
                        double bias = preferAway ? -playerDist * 0.15 : playerDist * 0.05;
                        double score = dist + bias;

                        if (score < bestScore) {
                            bestScore = score;
                            best = pos.immutable();
                        }
                    }
                }
            }
            if (best != null && r >= 6) break;
        }
        return best;
    }

    private static boolean isDryStandableSpot(ServerLevel level, BlockPos pos) {
        BlockState below = level.getBlockState(pos.below());
        BlockState feet = level.getBlockState(pos);
        BlockState head = level.getBlockState(pos.above());

        boolean solidFloor = !below.getCollisionShape(level, pos.below()).isEmpty()
                && !below.getFluidState().is(FluidTags.WATER)
                && !below.getFluidState().is(FluidTags.LAVA);
        boolean clearFeet = feet.getCollisionShape(level, pos).isEmpty()
                && !feet.getFluidState().is(FluidTags.WATER)
                && !feet.getFluidState().is(FluidTags.LAVA);
        boolean clearHead = head.getCollisionShape(level, pos.above()).isEmpty()
                && !head.getFluidState().is(FluidTags.WATER)
                && !head.getFluidState().is(FluidTags.LAVA);

        return solidFloor && clearFeet && clearHead;
    }

    // ===== Mid-Fight Chat =====

    static boolean maybeStartTypingChat(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                        CombatSession s, double dist, float baseChance) {
        if (danny.isInWater() || dist < CHAT_SAFE_DIST || s.chatCooldown > 0) return false;

        boolean disbelief = (danny.getHealth() / danny.getMaxHealth()) <= LOW_HP_FRACTION;
        float chance = (disbelief && !s.sentFirstLowHpChat) ? 0.85F : baseChance;
        if (level.random.nextFloat() >= chance) return false;

        startTypingChat(level, danny, s, disbelief);
        return true;
    }

    private static void startTypingChat(ServerLevel level, D4nnyEntity danny, CombatSession s, boolean disbelief) {
        String[] pool = s.phase >= 2
                ? D4nnyPhase2AI.getChatPool(disbelief)
                : D4nnyPhase1AI.getChatPool(disbelief);
        int prev = disbelief ? s.lastDisbeliefIndex : s.lastTrashIndex;
        int idx = level.random.nextInt(pool.length);
        if (pool.length > 1 && idx == prev) {
            idx = (idx + 1) % pool.length;
        }
        if (disbelief) s.lastDisbeliefIndex = idx;
        else s.lastTrashIndex = idx;

        String line = pool[idx];
        s.pendingChatLine = line;
        s.pendingChatIsDisbelief = disbelief;
        s.chatSent = false;
        s.hitsTakenWhileTyping = 0;
        s.chatTypeDuration = Mth.clamp(12 + (line.length() / 2), 18, 38);

        danny.stopUsingItem();
        ensureSwordInHand(danny);
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setShiftKeyDown(false);
        s.gapsEatenThisChain = 0;
        s.enter(State.TYPING_CHAT);
    }

    private static void tickTypingChat(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.setSprinting(false);
        if (danny.hurtTime <= 4) {
            Vec3 cur = danny.getDeltaMovement();
            danny.setDeltaMovement(cur.x * 0.65, cur.y, cur.z * 0.65);
        }

        lookHeadAt(danny, target, HEAD_TURN_NORMAL, PITCH_TURN_SPEED);

        double dist = danny.distanceTo(target);
        if (!s.chatSent && (s.hitsTakenWhileTyping >= 1 || dist < CHAT_ABORT_DIST)) {
            s.pendingChatLine = null;
            s.chatCooldown = 70;
            if (danny.getHealth() / danny.getMaxHealth() <= LOW_HP_FRACTION && s.gapplesLeft > 0) {
                enterRetreatToGap(level, danny, s, false);
                s.turnBackTicks = 12;
            } else {
                s.enter(State.COMBO_ATTACK);
            }
            return;
        }

        if (!s.chatSent && s.stateTicks >= s.chatTypeDuration && s.pendingChatLine != null) {
            sayLine(level, danny.position(), s.pendingChatLine);
            s.chatSent = true;
            if (s.pendingChatIsDisbelief) {
                s.sentFirstLowHpChat = true;
            }
            s.chatCooldown = CHAT_COOLDOWN_MIN_TICKS + level.random.nextInt(CHAT_COOLDOWN_VAR_TICKS);
        }

        if (s.chatSent && s.stateTicks >= s.chatTypeDuration + CHAT_POST_SEND_TICKS) {
            s.pendingChatLine = null;
            if (danny.getHealth() / danny.getMaxHealth() <= LOW_HP_FRACTION && s.gapplesLeft > 0) {
                enterRetreatToGap(level, danny, s, false);
            } else {
                enterNeutral(level, s);
            }
        }
    }

    // ===== Shared Combat, Movement, Rotation, Audio & Shockwave Helpers =====

    static void updateTargetVelocity(CombatSession s, ServerPlayer target) {
        Vec3 cur = target.position();
        if (!s.hasLastTargetPos) {
            s.lastTargetPos = cur;
            s.targetHorizVel = Vec3.ZERO;
            s.hasLastTargetPos = true;
            return;
        }
        double dx = cur.x - s.lastTargetPos.x;
        double dz = cur.z - s.lastTargetPos.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist > 8.0) {
            s.targetHorizVel = Vec3.ZERO;
        } else {
            double clamped = Math.min(dist, 0.72);
            double scale = dist > 0.0001 ? clamped / dist : 0.0;
            Vec3 inst = new Vec3(dx * scale, 0.0, dz * scale);
            s.targetHorizVel = new Vec3(
                    Mth.lerp(0.45, s.targetHorizVel.x, inst.x),
                    0.0,
                    Mth.lerp(0.45, s.targetHorizVel.z, inst.z)
            );
        }
        s.lastTargetPos = cur;
    }

    static boolean performSwing(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                float damage, double horizKb, double vertKb) {
        activeSwingDannyId = danny.getUUID();
        activeSwingBlocked = false;
        boolean blocked;
        try {
            boolean hurt = target.hurt(level.damageSources().mobAttack(danny), damage);
            blocked = activeSwingBlocked;
            if (!blocked && hurt && (horizKb > 0.0 || vertKb > 0.0)) {
                Vec3 dir = flatDir(danny.position(), target.position());
                Vec3 cur = target.getDeltaMovement();
                target.setDeltaMovement(cur.x * 0.3 + dir.x * horizKb, Math.max(cur.y, vertKb), cur.z * 0.3 + dir.z * horizKb);
                target.connection.send(new ClientboundSetEntityMotionPacket(target));
            }
        } finally {
            activeSwingDannyId = null;
            activeSwingBlocked = false;
        }
        return blocked;
    }

    static void disablePlayerShield(ServerLevel level, ServerPlayer target, int ticks, float pitch) {
        target.getCooldowns().addCooldown(Items.SHIELD, ticks);
        target.stopUsingItem();
        level.broadcastEntityEvent(target, (byte) 30);
        playSound(level, target.position(), "item.shield.break", SoundSource.PLAYERS, 1.3F, pitch);
    }

    static void spawnPushShockwave(ServerLevel level, D4nnyEntity danny, double radius,
                                   double pushStrength, double baseVert) {
        Vec3 center = danny.position();

        int ringPoints = 28;
        for (int i = 0; i < ringPoints; i++) {
            double angle = i * Math.PI * 2.0 / ringPoints;
            double dx = Math.cos(angle);
            double dz = Math.sin(angle);
            level.sendParticles(ParticleTypes.CLOUD,
                    center.x + dx * 1.1, center.y + 0.35, center.z + dz * 1.1,
                    0, dx, 0.04, dz, 0.72);
            if (i % 2 == 0) {
                level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                        center.x + dx * 1.1, center.y + 0.55, center.z + dz * 1.1,
                        0, dx, 0.06, dz, 0.6);
            }
        }

        AABB box = danny.getBoundingBox().inflate(radius, 4.0, radius);
        for (LivingEntity other : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (other == danny || other.isSpectator()) continue;
            Vec3 diff = other.position().subtract(center);
            double dist = Math.max(0.5, diff.length());
            if (dist > radius) continue;

            double falloff = 1.0 - (dist / radius);
            Vec3 dir = flatDir(center, other.position());
            Vec3 push = dir.scale(pushStrength * falloff);
            other.push(push.x, baseVert + 0.25 * falloff, push.z);

            if (other instanceof ServerPlayer player) {
                player.connection.send(new ClientboundSetEntityMotionPacket(player));
            }
        }
    }

    static void steerHorizontal(D4nnyEntity danny, Vec3 dir, double targetSpeed) {
        if (danny.hurtTime > 4) return;
        Vec3 cur = danny.getDeltaMovement();
        double lerp = danny.isInWater() ? 0.24 : (danny.onGround() ? 0.42 : 0.18);
        double speed = danny.isInWater() ? Math.min(targetSpeed, WATER_SWIM_SPEED) : targetSpeed;
        double nx = Mth.lerp(lerp, cur.x, dir.x * speed);
        double nz = Mth.lerp(lerp, cur.z, dir.z * speed);
        danny.setDeltaMovement(nx, cur.y, nz);
    }

    static void jumpWithBoost(D4nnyEntity danny, Vec3 dir, double extraForward) {
        if (danny.isInWater()) return;
        Vec3 cur = danny.getDeltaMovement();
        danny.setDeltaMovement(cur.x + dir.x * extraForward, 0.42, cur.z + dir.z * extraForward);
        danny.setOnGround(false);
    }

    static void ensureSwordInHand(D4nnyEntity danny) {
        if (!danny.getItemBySlot(EquipmentSlot.MAINHAND).is(Items.DIAMOND_SWORD)) {
            equipNoDrop(danny, EquipmentSlot.MAINHAND, createSword());
        }
    }

    static void equipIfDifferent(D4nnyEntity danny, EquipmentSlot slot, ItemStack stack) {
        if (!danny.getItemBySlot(slot).is(stack.getItem())) {
            equipNoDrop(danny, slot, stack);
        }
    }

    static void equipNoDrop(D4nnyEntity danny, EquipmentSlot slot, ItemStack stack) {
        danny.setItemSlot(slot, stack);
        danny.setDropChance(slot, 0.0F);
    }

    static ItemStack createSword() {
        return new ItemStack(Items.DIAMOND_SWORD);
    }

    static ItemStack createArmorPiece(EquipmentSlot slot) {
        return switch (slot) {
            case FEET -> new ItemStack(Items.DIAMOND_BOOTS);
            case LEGS -> new ItemStack(Items.DIAMOND_LEGGINGS);
            case CHEST -> new ItemStack(Items.DIAMOND_CHESTPLATE);
            case HEAD -> new ItemStack(Items.DIAMOND_HELMET);
            default -> ItemStack.EMPTY;
        };
    }

    static Vec3 flatDir(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.0001) return new Vec3(0.0, 0.0, 1.0);
        return new Vec3(dx / len, 0.0, dz / len);
    }

    /** Moves ONLY his head toward the target; body stays still unless the target wraps past his shoulder angle. */
    static void lookHeadAt(D4nnyEntity danny, Entity target, float maxHeadStep, float maxPitchStep) {
        lookHeadAtPos(danny, target.getEyePosition(), maxHeadStep, maxPitchStep);
    }

    static void lookHeadAtPos(D4nnyEntity danny, Vec3 pos, float maxHeadStep, float maxPitchStep) {
        double dx = pos.x - danny.getX();
        double dy = pos.y - danny.getEyeY();
        double dz = pos.z - danny.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float targetYaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float targetPitch = (float) (-(Math.atan2(dy, horiz) * (180.0 / Math.PI)));

        float nextHead = stepAngle(danny.getYHeadRot(), targetYaw, maxHeadStep);
        float nextPitch = stepAngle(danny.getXRot(), targetPitch, maxPitchStep);
        danny.setYHeadRot(nextHead);
        danny.setXRot(nextPitch);

        float twist = wrapDeg(nextHead - danny.yBodyRot);
        if (Math.abs(twist) > MAX_HEAD_TWIST_DEG) {
            float needed = danny.yBodyRot + Math.copySign(Math.abs(twist) - MAX_HEAD_TWIST_DEG, twist);
            float nextBody = stepAngle(danny.yBodyRot, needed, BODY_FOLLOW_SPEED);
            danny.yBodyRot = nextBody;
            danny.setYRot(nextBody);
        }
    }

    static void lookHeadAlongDirection(D4nnyEntity danny, Vec3 dir, float maxHeadStep, float targetPitch) {
        float targetYaw = (float) (Math.atan2(dir.z, dir.x) * (180.0 / Math.PI)) - 90.0F;
        danny.setYHeadRot(stepAngle(danny.getYHeadRot(), targetYaw, maxHeadStep));
        danny.setXRot(stepAngle(danny.getXRot(), targetPitch, PITCH_TURN_SPEED));
    }

    static void turnBodyToward(D4nnyEntity danny, Vec3 dir, float maxBodyStep) {
        float targetYaw = (float) (Math.atan2(dir.z, dir.x) * (180.0 / Math.PI)) - 90.0F;
        float nextBody = stepAngle(danny.yBodyRot, targetYaw, maxBodyStep);
        danny.yBodyRot = nextBody;
        danny.setYRot(nextBody);
    }

    static float stepAngle(float current, float target, float maxStep) {
        float diff = wrapDeg(target - current);
        if (Math.abs(diff) <= maxStep) {
            return current + diff;
        }
        return current + Math.copySign(maxStep, diff);
    }

    static float wrapDeg(float angle) {
        float a = angle % 360.0F;
        if (a >= 180.0F) a -= 360.0F;
        if (a < -180.0F) a += 360.0F;
        return a;
    }

    static void sayLine(ServerLevel level, Vec3 pos, String message) {
        Component text = Component.literal("<D4nny_> " + message);
        double maxDistSqr = FX_RADIUS * FX_RADIUS;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(pos) <= maxDistSqr) {
                player.sendSystemMessage(text);
            }
        }
    }

    static void playSound(ServerLevel level, Vec3 pos, String soundId, SoundSource source,
                          float volume, float pitch) {
        SoundEvent sound = BuiltInRegistries.SOUND_EVENT.get(ResourceLocation.withDefaultNamespace(soundId));
        if (sound != null) {
            level.playSound(null, pos.x, pos.y, pos.z, sound, source, volume, pitch);
        }
    }
}