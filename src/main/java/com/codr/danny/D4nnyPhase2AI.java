package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class D4nnyPhase2AI {

    // ===== Easily tunable Phase 2 constants (OP / Netherite-tier fight) =====
    static final int GOLDEN_APPLES = 10;

    private static final ResourceLocation EXTRA_HEALTH_ID =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "phase2_extra_hearts");
    private static final double EXTRA_HEALTH = 20.0; // +10 hearts (second row on a 20 HP base)

    static final float COMBO_DAMAGE = 11.5F;
    static final float COUNTER_DAMAGE = 9.5F;
    static final float ATTACK_DASH_DAMAGE = 14.0F;
    static final int EAT_DURATION_TICKS = 24;

    private static final double REACH_MELEE = 3.65;
    private static final double SPRINT_SPEED = 0.425;
    private static final double NEUTRAL_SPEED = 0.30;
    private static final double NEUTRAL_SPRINT_SPEED = 0.39;
    private static final double RETREAT_SPEED = 0.415;

    // Manual Diamond Axe shield-break tuning (replaces random sword stuns)
    private static final float AXE_DAMAGE = 9.0F;
    private static final int AXE_SWAP_TICKS = 4;                   // snappy 0.2s hotbar swap telegraph
    private static final int AXE_HOLD_AFTER_SWING_TICKS = 3;       // keeps axe visible briefly before sword swap
    private static final int AXE_SHIELD_STUN_TICKS = 100;          // 5.0s vanilla-style axe disable
    private static final int AXE_BREAK_COOLDOWN_TICKS = 24;        // cooldown after breaking a shield
    private static final int AXE_UNBLOCKED_COOLDOWN_TICKS = 18;    // avoids jitter-swapping on shield flicks

    // Transition cutscene timing (20 ticks = 1.0s)
    private static final String LINE_1 = "how could you...";
    private static final String LINE_2 = "I'll give you no mercy";
    private static final int LINE_1_TICK = 42;
    private static final int LOOK_UP_START_TICK = 86;
    private static final int LINE_2_TICK = 98;
    private static final int TRANSITION_END_TICK = 122;
    private static final double BREAK_SHOCKWAVE_RADIUS = 12.0;
    private static final double BREAK_SHOCKWAVE_PUSH = 1.75;
    private static final double AURA_RADIUS = 6.5;

    // Aerial fall-speed sword slam tuning (mace-like crit on the sword itself — no Mace item)
    private static final int SLAM_WINDUP_TICKS = 7;
    private static final int SLAM_RECOVERY_TICKS = 6;
    private static final int SLAM_COOLDOWN_MIN_TICKS = 95;
    private static final int SLAM_COOLDOWN_VAR_TICKS = 45;
    private static final double SLAM_GRAVITY = 0.08;
    private static final double SLAM_MIN_DIST = 5.0;
    private static final double SLAM_MAX_DIST = 26.0;
    private static final double SLAM_MIN_CLEARANCE = 3.6;
    private static final double SLAM_HIT_REACH = 3.45;
    private static final double SLAM_AOE_RADIUS = 4.5;
    private static final double SLAM_LEAD_FACTOR = 0.92;

    // Scaled purely from downward fall speed (-vy in blocks/tick)
    private static final float SWORD_SLAM_BASE_DAMAGE = 14.0F;
    private static final float SWORD_SLAM_SPEED_MULT = 26.0F;      // ~0.85 -> 36, ~1.10 -> 43, ~1.33 -> 49
    private static final float SWORD_SLAM_MIN_DAMAGE = 22.0F;
    private static final float SWORD_SLAM_MAX_DAMAGE = 52.0F;
    private static final float SWORD_SLAM_AOE_DAMAGE = 18.0F;
    private static final float SWORD_SLAM_BLOCKED_CHIP_FACTOR = 0.40F;

    private static final String[] TRASH_TALK_LINES = {
            "keep running.",
            "shield won't save you now.",
            "should've stayed down.",
            "no more holding back.",
            "where's that energy now?",
            "lock in."
    };

    private static final String[] LOW_HP_LINES = {
            "impossible.",
            "why won't you drop",
            "stop eating and fight me",
            "you're actually annoying"
    };

    // Lightweight per-entity axe-swap state (auto-resets if interrupted by D4nnyCombatCore)
    private static final Map<UUID, AxeBreakState> AXE_STATES = new HashMap<>();

    private static class AxeBreakState {
        boolean active = false;
        boolean swung = false;
        int windupTicks = 0;
        int holdTicks = 0;
        int cooldownUntilTick = 0;
        int lastActiveTick = -10;
    }

    private static AxeBreakState getAxeState(D4nnyEntity danny) {
        AxeBreakState state = AXE_STATES.computeIfAbsent(danny.getUUID(), k -> new AxeBreakState());
        if (state.active && danny.tickCount - state.lastActiveTick > 2) {
            state.active = false;
            state.swung = false;
            state.windupTicks = 0;
            state.holdTicks = 0;
        }
        return state;
    }

    private static void clearAxeActive(D4nnyEntity danny) {
        AxeBreakState state = AXE_STATES.get(danny.getUUID());
        if (state != null) {
            state.active = false;
            state.swung = false;
            state.windupTicks = 0;
            state.holdTicks = 0;
        }
    }

    private static boolean canStartAxeBreak(D4nnyEntity danny, ServerPlayer target, AxeBreakState axe) {
        return danny.tickCount >= axe.cooldownUntilTick
                && target.isBlocking()
                && !target.getCooldowns().isOnCooldown(Items.SHIELD);
    }

    private static void startAxeBreak(ServerLevel level, D4nnyEntity danny, AxeBreakState axe) {
        axe.active = true;
        axe.swung = false;
        axe.windupTicks = 0;
        axe.holdTicks = 0;
        axe.lastActiveTick = danny.tickCount;
        D4nnyCombatCore.equipIfDifferent(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_AXE));
        D4nnyCombatCore.playSound(level, danny.position(), "item.armor.equip_iron", SoundSource.HOSTILE, 0.75F, 1.4F);
    }

    // ===== Phase 2 Setup & Passive Tick =====

    static String[] getChatPool(boolean disbelief) {
        return disbelief ? LOW_HP_LINES : TRASH_TALK_LINES;
    }

    static void onFightResumed(D4nnyEntity danny, D4nnyCombatCore.CombatSession session) {
        AXE_STATES.remove(danny.getUUID());
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.HEAD, ItemStack.EMPTY);
        if (applyMaxHealth(danny)) {
            danny.setHealth(danny.getMaxHealth());
        }
        applyResistance(danny);
        session.maceCooldown = 40;
    }

    static void tickPassive(D4nnyEntity danny, D4nnyCombatCore.CombatSession s) {
        // Keep invisible Resistance I active in Phase 2 to offset the shattered helmet
        if (s.state != D4nnyCombatCore.State.PHASE2_TRANSITION && danny.tickCount % 40 == 0) {
            applyResistance(danny);
        }
    }

    /** Adds a permanent +20 HP (second row of hearts) modifier once; returns true only if newly added. */
    static boolean applyMaxHealth(D4nnyEntity danny) {
        AttributeInstance maxHp = danny.getAttribute(Attributes.MAX_HEALTH);
        if (maxHp == null || maxHp.hasModifier(EXTRA_HEALTH_ID)) {
            return false;
        }
        maxHp.addPermanentModifier(new AttributeModifier(
                EXTRA_HEALTH_ID,
                EXTRA_HEALTH,
                AttributeModifier.Operation.ADD_VALUE
        ));
        return true;
    }

    static void applyResistance(D4nnyEntity danny) {
        danny.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 200, 0, true, false, false));
    }

    // ===== Phase 2 AI States =====

    static void enterNeutral(ServerLevel level, D4nnyCombatCore.CombatSession s) {
        s.gapsEatenThisChain = 0;
        s.eatPauseTicks = 0;
        s.neutralDuration = 12 + level.random.nextInt(10);
        s.strafeDir = level.random.nextBoolean() ? 1 : -1;
        s.enter(D4nnyCombatCore.State.NEUTRAL_PACE);
    }

    static void enterRetreatToGap(ServerLevel level, D4nnyEntity danny, D4nnyCombatCore.CombatSession s,
                                  boolean fromShieldBlock) {
        clearAxeActive(danny);
        s.silentStunTicks = fromShieldBlock ? 3 : 0;
        s.counterHitsLanded = 0;
        s.counterCheckCooldown = fromShieldBlock ? 12 : 7;
        s.turnBackTicks = 0;
        s.hitsTakenInRetreat = 0;
        s.gapsEatenThisChain = 0;
        s.eatPauseTicks = 0;
        s.retreatDashThreshold = 50 + level.random.nextInt(24);
        s.weaveSeed = level.random.nextInt(1000);
        danny.getNavigation().stop();
        s.enter(D4nnyCombatCore.State.RETREAT_TO_GAP);
    }

    static void tickNeutralPace(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                D4nnyCombatCore.CombatSession s) {
        clearAxeActive(danny);
        D4nnyCombatCore.ensureSwordInHand(danny);
        D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_NORMAL, D4nnyCombatCore.PITCH_TURN_SPEED);

        double dist = danny.distanceTo(target);
        if (D4nnyCombatCore.maybeStartTypingChat(level, danny, target, s, dist, 0.015F)) {
            return;
        }

        Vec3 toPlayer = D4nnyCombatCore.flatDir(danny.position(), target.position());
        Vec3 strafe = new Vec3(-toPlayer.z, 0.0, toPlayer.x).scale(s.strafeDir);

        double radial = 0.0;
        if (dist > 6.0) radial = 1.0;
        else if (dist < 3.5) radial = -0.45;

        Vec3 moveDir = toPlayer.scale(radial).add(strafe.scale(0.85));
        if (moveDir.lengthSqr() > 0.001) {
            moveDir = moveDir.normalize();
            boolean sprint = dist > 6.2 && !danny.isInWater();
            danny.setSprinting(sprint);
            D4nnyCombatCore.steerHorizontal(danny, moveDir, sprint ? NEUTRAL_SPRINT_SPEED : NEUTRAL_SPEED);
            if (!danny.isInWater() && danny.onGround()
                    && (danny.horizontalCollision || (sprint && s.stateTicks % 11 == 0))) {
                D4nnyCombatCore.jumpWithBoost(danny, moveDir, 0.10);
            }
        }

        if (s.stateTicks >= s.neutralDuration) {
            if (tryStartSwordSlamLeap(level, danny, target, s, dist, 0.50F)) {
                return;
            }
            if (s.dashCooldown <= 0 && dist <= 14.0 && dist >= 4.0 && level.random.nextFloat() < 0.28F) {
                D4nnyCombatCore.startDashWindup(level, danny, target, s, D4nnyCombatCore.DashType.ATTACK);
            } else {
                s.gapsEatenThisChain = 0;
                s.enter(D4nnyCombatCore.State.COMBO_ATTACK);
            }
        }
    }

    static void tickComboAttack(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                D4nnyCombatCore.CombatSession s) {
        AxeBreakState axe = getAxeState(danny);
        if (axe.active) {
            axe.lastActiveTick = danny.tickCount;
            D4nnyCombatCore.equipIfDifferent(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_AXE));
        } else {
            D4nnyCombatCore.ensureSwordInHand(danny);
        }

        D4nnyCombatCore.lookHeadAt(danny, target, 42.0F, D4nnyCombatCore.PITCH_TURN_SPEED);

        double dist = danny.distanceTo(target);
        boolean canSee = danny.hasLineOfSight(target);

        if (canSee) {
            danny.getNavigation().stop();
            Vec3 dir = D4nnyCombatCore.flatDir(danny.position(), target.position());
            boolean sprint = s.sprintResetTicks <= 0 && !danny.isInWater();
            danny.setSprinting(sprint);
            if (dist > 1.55) {
                D4nnyCombatCore.turnBodyToward(danny, dir, 16.0F);
                D4nnyCombatCore.steerHorizontal(danny, dir, sprint ? SPRINT_SPEED : 0.26);
                if (!danny.isInWater() && danny.onGround()
                        && (danny.horizontalCollision || (sprint && dist > 2.6 && s.stateTicks % 10 == 0))) {
                    D4nnyCombatCore.jumpWithBoost(danny, dir, 0.13);
                }
            } else {
                Vec3 strafe = new Vec3(-dir.z, 0.0, dir.x).scale(s.strafeDir);
                D4nnyCombatCore.steerHorizontal(danny, strafe, 0.22);
                if (s.stateTicks % 18 == 0) {
                    s.strafeDir = -s.strafeDir;
                }
            }
        } else {
            danny.setSprinting(!danny.isInWater());
            if (s.stateTicks % 5 == 0) {
                danny.getNavigation().moveTo(target, 1.48);
            }
        }

        // Don't interrupt an active manual axe swap to leap or dash
        if (!axe.active) {
            if (dist >= 7.5 && dist <= SLAM_MAX_DIST && canSee && !danny.isInWater()
                    && tryStartSwordSlamLeap(level, danny, target, s, dist, dist > 11.5 ? 0.72F : 0.08F)) {
                return;
            }
            if (s.dashCooldown <= 0 && dist > 13.0 && canSee && !danny.isInWater()) {
                D4nnyCombatCore.startDashWindup(level, danny, target, s, D4nnyCombatCore.DashType.ATTACK);
                return;
            }
        }

        // 1. Active manual axe break sequence
        if (axe.active) {
            if (axe.swung) {
                axe.holdTicks--;
                if (axe.holdTicks <= 0) {
                    clearAxeActive(danny);
                    D4nnyCombatCore.ensureSwordInHand(danny);
                }
                return;
            }

            axe.windupTicks++;
            if (dist > REACH_MELEE + 1.8 || !canSee || axe.windupTicks > 18) {
                clearAxeActive(danny);
                D4nnyCombatCore.ensureSwordInHand(danny);
                return;
            }

            if (axe.windupTicks >= AXE_SWAP_TICKS && dist <= REACH_MELEE && canSee && s.attackCooldown <= 0) {
                danny.swing(InteractionHand.MAIN_HAND);
                boolean blocked = D4nnyCombatCore.performSwing(level, danny, target, AXE_DAMAGE, 0.35, 0.25);

                if (blocked) {
                    // Explicit manual axe disable — no sword RNG involved
                    D4nnyCombatCore.disablePlayerShield(level, target, AXE_SHIELD_STUN_TICKS, 0.90F);
                    if (target.isAlive()) {
                        Vec3 push = D4nnyCombatCore.flatDir(danny.position(), target.position());
                        target.setDeltaMovement(push.x * 0.45, 0.14, push.z * 0.45);
                        target.connection.send(new ClientboundSetEntityMotionPacket(target));
                    }
                    axe.cooldownUntilTick = danny.tickCount + AXE_BREAK_COOLDOWN_TICKS;
                    s.attackCooldown = 6; // fast sword punish right after the break
                } else {
                    // Player dropped their shield during the 0.2s windup — normal axe hit, no stun
                    axe.cooldownUntilTick = danny.tickCount + AXE_UNBLOCKED_COOLDOWN_TICKS;
                    s.attackCooldown = 9;
                }

                axe.swung = true;
                axe.holdTicks = AXE_HOLD_AFTER_SWING_TICKS;
                s.sprintResetTicks = 1;
                s.strafeDir = -s.strafeDir;
            }
            return;
        }

        // 2. Proactively whip out the diamond axe when approaching a raised shield
        if (dist <= REACH_MELEE + 1.1 && canSee && s.attackCooldown <= AXE_SWAP_TICKS + 2
                && canStartAxeBreak(danny, target, axe)) {
            startAxeBreak(level, danny, axe);
            return;
        }

        // 3. Standard Phase 2 sword combo
        if (dist <= REACH_MELEE && canSee && s.attackCooldown <= 0) {
            danny.swing(InteractionHand.MAIN_HAND);
            boolean blocked = D4nnyCombatCore.performSwing(level, danny, target, COMBO_DAMAGE, 0.42, 0.30);

            if (blocked) {
                // Player flick-blocked the sword — immediately whip out the axe manually
                if (danny.tickCount >= axe.cooldownUntilTick) {
                    startAxeBreak(level, danny, axe);
                    s.attackCooldown = 2;
                    return;
                }
                enterRetreatToGap(level, danny, s, true);
                return;
            }

            s.attackCooldown = 8 + level.random.nextInt(2);
            s.sprintResetTicks = 1;
            if (s.stateTicks % 20 == 0) {
                s.strafeDir = -s.strafeDir;
            }
        }

        if (!axe.active && s.stateTicks > 115) {
            if (tryStartSwordSlamLeap(level, danny, target, s, dist, 0.70F)) {
                return;
            }
            if (s.dashCooldown <= 0 && dist <= 13.0 && !danny.isInWater()) {
                D4nnyCombatCore.startDashWindup(level, danny, target, s, D4nnyCombatCore.DashType.ATTACK);
            } else {
                enterNeutral(level, s);
            }
        }
    }

    static void tickRetreatToGap(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                 D4nnyCombatCore.CombatSession s) {
        AxeBreakState axe = getAxeState(danny);
        if (axe.active && s.turnBackTicks > 0) {
            axe.lastActiveTick = danny.tickCount;
            D4nnyCombatCore.equipIfDifferent(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_AXE));
        } else {
            clearAxeActive(danny);
            D4nnyCombatCore.ensureSwordInHand(danny);
        }

        if (s.silentStunTicks > 0) {
            s.silentStunTicks--;
            danny.setSprinting(false);
            D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_NORMAL, D4nnyCombatCore.PITCH_TURN_SPEED);
            return;
        }

        double dist = danny.distanceTo(target);
        boolean canSee = danny.hasLineOfSight(target);
        float hpFrac = danny.getHealth() / danny.getMaxHealth();
        boolean lowHp = hpFrac <= D4nnyCombatCore.LOW_HP_FRACTION;

        if (s.turnBackTicks > 0) {
            s.turnBackTicks--;
            D4nnyCombatCore.lookHeadAt(danny, target, 42.0F, D4nnyCombatCore.PITCH_TURN_SPEED);
            danny.setSprinting(false);

            if (axe.active) {
                axe.windupTicks++;
                if (dist > REACH_MELEE + 1.5 || !canSee) {
                    clearAxeActive(danny);
                    D4nnyCombatCore.ensureSwordInHand(danny);
                    return;
                }
                if (axe.windupTicks >= AXE_SWAP_TICKS && dist <= REACH_MELEE && canSee && s.attackCooldown <= 0) {
                    danny.swing(InteractionHand.MAIN_HAND);
                    boolean blocked = D4nnyCombatCore.performSwing(level, danny, target, AXE_DAMAGE, 0.55, 0.28);
                    axe.swung = true;
                    axe.holdTicks = AXE_HOLD_AFTER_SWING_TICKS;
                    axe.lastActiveTick = danny.tickCount;
                    if (blocked) {
                        D4nnyCombatCore.disablePlayerShield(level, target, AXE_SHIELD_STUN_TICKS, 0.90F);
                        axe.cooldownUntilTick = danny.tickCount + AXE_BREAK_COOLDOWN_TICKS;
                        s.attackCooldown = 6;
                        s.turnBackTicks = 0;
                        s.gapsEatenThisChain = 0;
                        s.enter(D4nnyCombatCore.State.COMBO_ATTACK);
                        return;
                    }
                    axe.cooldownUntilTick = danny.tickCount + AXE_UNBLOCKED_COOLDOWN_TICKS;
                    s.attackCooldown = 8;
                    s.turnBackTicks = Math.min(s.turnBackTicks, 4);
                }
                return;
            }

            if (dist <= REACH_MELEE + 0.8 && canSee && canStartAxeBreak(danny, target, axe)) {
                startAxeBreak(level, danny, axe);
                s.turnBackTicks = Math.max(s.turnBackTicks, AXE_SWAP_TICKS + 3);
                return;
            }

            if (dist <= REACH_MELEE && canSee && s.attackCooldown <= 0) {
                danny.swing(InteractionHand.MAIN_HAND);
                boolean blocked = D4nnyCombatCore.performSwing(level, danny, target, COUNTER_DAMAGE, 0.72, 0.30);
                s.attackCooldown = 8;
                if (blocked && danny.tickCount >= axe.cooldownUntilTick) {
                    startAxeBreak(level, danny, axe);
                    s.attackCooldown = 2;
                    s.turnBackTicks = Math.max(s.turnBackTicks, AXE_SWAP_TICKS + 3);
                    return;
                }
                if (!blocked) {
                    s.counterHitsLanded++;
                    int neededCounters = !lowHp ? 1 : 2;
                    if (s.counterHitsLanded >= neededCounters) {
                        s.turnBackTicks = 0;
                        s.gapsEatenThisChain = 0;
                        s.enter(D4nnyCombatCore.State.COMBO_ATTACK);
                        return;
                    }
                }
                s.turnBackTicks = Math.min(s.turnBackTicks, 4);
            }
            return;
        }

        if (axe.active) {
            clearAxeActive(danny);
            D4nnyCombatCore.ensureSwordInHand(danny);
        }

        if (D4nnyCombatCore.maybeStartTypingChat(level, danny, target, s, dist, lowHp ? 0.03F : 0.012F)) {
            return;
        }

        Vec3 away = D4nnyCombatCore.flatDir(target.position(), danny.position());
        Vec3 perp = new Vec3(-away.z, 0.0, away.x);
        double weave = Math.sin((s.stateTicks + s.weaveSeed) * 0.14) * 0.38;
        Vec3 runDir = away.add(perp.scale(weave)).normalize();

        D4nnyCombatCore.turnBodyToward(danny, runDir, 15.0F);
        D4nnyCombatCore.lookHeadAlongDirection(danny, runDir, D4nnyCombatCore.HEAD_TURN_NORMAL, 0.0F);
        boolean sprint = !danny.isInWater();
        danny.setSprinting(sprint);
        D4nnyCombatCore.steerHorizontal(danny, runDir, sprint ? RETREAT_SPEED : 0.24);
        if (sprint && danny.onGround() && (danny.horizontalCollision || s.stateTicks % 10 == 0)) {
            D4nnyCombatCore.jumpWithBoost(danny, runDir, 0.12);
        }

        if (dist <= 4.7 && canSee && s.counterCheckCooldown <= 0) {
            float chance = s.hitsTakenInRetreat > 0 ? 0.32F : 0.08F;
            if (level.random.nextFloat() < chance) {
                s.turnBackTicks = 15;
                s.counterCheckCooldown = 22 + level.random.nextInt(14);
                return;
            }
        }

        boolean needsHeal = hpFrac < 0.92F;
        boolean wantsAbsorption = danny.getAbsorptionAmount() <= 0.0F && level.random.nextFloat() < 0.03F;
        if (s.gapplesLeft > 0 && s.eatCooldown <= 0 && dist >= D4nnyCombatCore.GAP_START_DIST && s.stateTicks >= 16
                && (needsHeal || wantsAbsorption)) {
            D4nnyCombatCore.startEatingGap(danny, s);
            return;
        }

        boolean dashTrigger = s.stateTicks >= s.retreatDashThreshold
                || (s.gapplesLeft <= 0 && s.stateTicks >= 45)
                || (s.hitsTakenInRetreat >= 3 && s.stateTicks >= 28);
        if (dashTrigger && !danny.isInWater()) {
            if (!lowHp && tryStartSwordSlamLeap(level, danny, target, s, dist, 0.48F)) {
                return;
            }
            if (s.dashCooldown <= 0) {
                float attackChance = lowHp ? 0.22F : (dist < 4.8 ? 0.55F : 0.58F);
                D4nnyCombatCore.DashType chosen = level.random.nextFloat() < attackChance
                        ? D4nnyCombatCore.DashType.ATTACK
                        : D4nnyCombatCore.DashType.ESCAPE;
                D4nnyCombatCore.startDashWindup(level, danny, target, s, chosen);
            }
        }
    }

    static void onAfterEat(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                           D4nnyCombatCore.CombatSession s, double dist, boolean lowHp) {
        if (lowHp && D4nnyCombatCore.maybeStartTypingChat(level, danny, target, s, dist, 0.35F)) {
            return;
        }
        if (!danny.isInWater() && dist >= SLAM_MIN_DIST && dist <= 22.0
                && tryStartSwordSlamLeap(level, danny, target, s, dist, lowHp ? 0.35F : 0.65F)) {
            return;
        }
        if (s.dashCooldown <= 0 && !danny.isInWater() && dist < 9.0) {
            float attackChance = lowHp ? 0.25F : 0.50F;
            D4nnyCombatCore.DashType chosen = level.random.nextFloat() < attackChance
                    ? D4nnyCombatCore.DashType.ATTACK
                    : D4nnyCombatCore.DashType.ESCAPE;
            D4nnyCombatCore.startDashWindup(level, danny, target, s, chosen);
        } else if (lowHp && s.gapplesLeft > 0) {
            enterRetreatToGap(level, danny, s, false);
        } else {
            enterNeutral(level, s);
        }
    }

    // ===== Phase 2 Transition Cutscene =====

    static void beginTransition(ServerLevel level, D4nnyEntity danny, D4nnyCombatCore.CombatSession s) {
        AXE_STATES.remove(danny.getUUID());
        s.phase = 2;
        s.p2Line1Sent = false;
        s.p2Line2Sent = false;
        s.gapsEatenThisChain = 0;
        s.eatPauseTicks = 0;
        s.eatCooldown = 0;
        s.dashCooldown = 25;
        s.maceCooldown = 0;
        s.counterHitsLanded = 0;
        s.sentFirstLowHpChat = false;
        s.chatCooldown = 160;
        s.pendingChatLine = null;
        s.fallImmuneTicks = TRANSITION_END_TICK + 10;
        s.gapplesLeft = GOLDEN_APPLES;

        danny.getPersistentData().putInt(D4nnyCombatCore.PHASE_NBT, 2);
        danny.getPersistentData().putInt(D4nnyCombatCore.GAPPLES_NBT, GOLDEN_APPLES);

        danny.stopUsingItem();
        danny.clearFire();
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setSwimming(false);
        danny.setShiftKeyDown(false);
        danny.resetFallDistance();
        danny.removeAllEffects();
        applyMaxHealth(danny);
        danny.setHealth(danny.getMaxHealth());
        danny.setAbsorptionAmount(0.0F);
        D4nnyCombatCore.ensureSwordInHand(danny);

        ServerPlayer target = level.getServer().getPlayerList().getPlayer(s.targetId);
        if (target != null && target.isAlive() && target.level() == level) {
            Vec3 toTarget = D4nnyCombatCore.flatDir(danny.position(), target.position());
            float yaw = (float) (Math.atan2(toTarget.z, toTarget.x) * (180.0 / Math.PI)) - 90.0F;
            danny.yBodyRot = yaw;
            danny.setYRot(yaw);
            danny.setYHeadRot(yaw);
            s.transitionLockedBodyYaw = yaw;
        } else {
            s.transitionLockedBodyYaw = danny.yBodyRot;
        }

        // Shatter diamond helmet visually + clear HEAD slot
        ItemStack brokenHelm = danny.getItemBySlot(EquipmentSlot.HEAD).isEmpty()
                ? new ItemStack(Items.DIAMOND_HELMET)
                : danny.getItemBySlot(EquipmentSlot.HEAD).copy();
        Vec3 headPos = new Vec3(danny.getX(), danny.getEyeY(), danny.getZ());
        level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, brokenHelm),
                headPos.x, headPos.y, headPos.z, 36, 0.32, 0.25, 0.32, 0.22);
        level.sendParticles(ParticleTypes.LARGE_SMOKE,
                headPos.x, headPos.y, headPos.z, 18, 0.4, 0.3, 0.4, 0.05);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                headPos.x, headPos.y, headPos.z, 20, 0.45, 0.35, 0.45, 0.14);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.HEAD, ItemStack.EMPTY);

        D4nnyCombatCore.playSound(level, headPos, "entity.item.break", SoundSource.HOSTILE, 2.0F, 0.42F);
        D4nnyCombatCore.playSound(level, headPos, "item.shield.break", SoundSource.HOSTILE, 2.0F, 0.48F);
        D4nnyCombatCore.playSound(level, headPos, "block.anvil.land", SoundSource.HOSTILE, 1.15F, 0.50F);

        D4nnyCombatCore.spawnPushShockwave(level, danny, BREAK_SHOCKWAVE_RADIUS, BREAK_SHOCKWAVE_PUSH, 0.38);

        danny.setDeltaMovement(0.0, 0.0, 0.0);
        danny.hurtMarked = true;
        s.enter(D4nnyCombatCore.State.PHASE2_TRANSITION);
    }

    static void tickTransition(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                               D4nnyCombatCore.CombatSession s) {
        clearAxeActive(danny);
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setShiftKeyDown(false);
        D4nnyCombatCore.ensureSwordInHand(danny);

        Vec3 curVel = danny.getDeltaMovement();
        double vy = danny.onGround() ? 0.0 : (danny.isInWater() ? 0.04 : Math.max(-0.6, curVel.y - 0.06));
        danny.setDeltaMovement(0.0, vy, 0.0);
        danny.yBodyRot = s.transitionLockedBodyYaw;
        danny.setYRot(s.transitionLockedBodyYaw);

        applyRepulsionAura(level, danny, AURA_RADIUS, s.stateTicks);

        if (s.stateTicks < LOOK_UP_START_TICK) {
            float progress = Mth.clamp(s.stateTicks / 40.0F, 0.0F, 1.0F);
            float maxStep = Mth.lerp(progress, 0.85F, 1.6F);
            danny.setYHeadRot(D4nnyCombatCore.stepAngle(danny.getYHeadRot(), s.transitionLockedBodyYaw, 3.0F));
            danny.setXRot(D4nnyCombatCore.stepAngle(danny.getXRot(), 44.0F, maxStep));
        } else {
            double dx = target.getX() - danny.getX();
            double dy = target.getEyeY() - danny.getEyeY();
            double dz = target.getZ() - danny.getZ();
            double horiz = Math.sqrt(dx * dx + dz * dz);
            float targetYaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
            float targetPitch = (float) (-(Math.atan2(dy, horiz) * (180.0 / Math.PI)));
            float ramp = Mth.clamp((s.stateTicks - LOOK_UP_START_TICK) / 16.0F, 0.0F, 1.0F);
            float pitchStep = Mth.lerp(ramp, 2.2F, 6.0F);
            float yawStep = Mth.lerp(ramp, 3.0F, 10.0F);
            danny.setYHeadRot(D4nnyCombatCore.stepAngle(danny.getYHeadRot(), targetYaw, yawStep));
            danny.setXRot(D4nnyCombatCore.stepAngle(danny.getXRot(), targetPitch, pitchStep));
            s.transitionLockedBodyYaw = D4nnyCombatCore.stepAngle(s.transitionLockedBodyYaw, targetYaw, 3.5F);
            danny.yBodyRot = s.transitionLockedBodyYaw;
            danny.setYRot(s.transitionLockedBodyYaw);
        }

        if (s.stateTicks % 4 == 0) {
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    danny.getX(), danny.getY() + 1.0, danny.getZ(),
                    2, 0.45, 0.6, 0.45, 0.04);
        }
        if (s.stateTicks >= LOOK_UP_START_TICK && s.stateTicks % 3 == 0) {
            level.sendParticles(ParticleTypes.LARGE_SMOKE,
                    danny.getX(), danny.getY() + 0.5, danny.getZ(),
                    2, 0.35, 0.4, 0.35, 0.03);
        }

        if (!s.p2Line1Sent && s.stateTicks >= LINE_1_TICK) {
            s.p2Line1Sent = true;
            D4nnyCombatCore.sayLine(level, danny.position(), LINE_1);
        }

        if (!s.p2Line2Sent && s.stateTicks >= LINE_2_TICK) {
            s.p2Line2Sent = true;
            D4nnyCombatCore.sayLine(level, danny.position(), LINE_2);
            D4nnyCombatCore.playSound(level, danny.position(), "block.end_portal.spawn", SoundSource.HOSTILE, 0.85F, 0.52F);
        }

        if (s.stateTicks >= TRANSITION_END_TICK) {
            D4nnyCombatCore.spawnPushShockwave(level, danny, 7.5, 1.1, 0.25);
            D4nnyCombatCore.playSound(level, danny.position(), "entity.player.attack.sweep", SoundSource.HOSTILE, 1.3F, 0.68F);
            applyResistance(danny);
            s.maceCooldown = 0;
            s.dashCooldown = 25;

            double dist = danny.distanceTo(target);
            if (!danny.isInWater() && dist >= SLAM_MIN_DIST && dist <= SLAM_MAX_DIST
                    && tryStartSwordSlamLeap(level, danny, target, s, dist, 1.0F)) {
                return;
            }
            s.enter(D4nnyCombatCore.State.COMBO_ATTACK);
        }
    }

    private static void applyRepulsionAura(ServerLevel level, D4nnyEntity danny, double radius, int ticks) {
        Vec3 center = danny.position();
        AABB box = danny.getBoundingBox().inflate(radius, 3.5, radius);
        for (LivingEntity other : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (other == danny || other.isSpectator() || !other.isAlive()) continue;
            double dx = other.getX() - center.x;
            double dz = other.getZ() - center.z;
            double horizDist = Math.sqrt(dx * dx + dz * dz);
            if (horizDist >= radius) continue;

            Vec3 dir = horizDist < 0.0001
                    ? new Vec3(0.0, 0.0, 1.0)
                    : new Vec3(dx / horizDist, 0.0, dz / horizDist);
            double strength = 0.28 + 0.55 * (1.0 - horizDist / radius);
            double vy = other.onGround() ? 0.08 : Math.max(other.getDeltaMovement().y, 0.02);
            other.setDeltaMovement(dir.x * strength, vy, dir.z * strength);

            if (other instanceof ServerPlayer player) {
                player.connection.send(new ClientboundSetEntityMotionPacket(player));
            }
        }

        if (ticks % 4 == 0) {
            int points = 12;
            double ringR = 3.2;
            double spin = ticks * 0.16;
            for (int i = 0; i < points; i++) {
                double ang = spin + i * (Math.PI * 2.0 / points);
                double px = center.x + Math.cos(ang) * ringR;
                double pz = center.z + Math.sin(ang) * ringR;
                level.sendParticles(i % 2 == 0 ? ParticleTypes.CLOUD : ParticleTypes.ELECTRIC_SPARK,
                        px, center.y + 0.25, pz, 0, Math.cos(ang), 0.02, Math.sin(ang), 0.12);
            }
        }
    }

    // ===== Aerial Fall-Speed Sword Slam (mace-like crit on the Diamond Sword — no Mace item) =====

    private static boolean tryStartSwordSlamLeap(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                                 D4nnyCombatCore.CombatSession s, double dist, float chance) {
        if (s.maceCooldown > 0 || danny.isInWater()) return false;
        if (dist < SLAM_MIN_DIST || dist > SLAM_MAX_DIST) return false;
        if (level.random.nextFloat() >= chance) return false;

        double desiredClearance = Mth.clamp(3.8 + dist * 0.28, 4.5, 11.0);
        double maxY = Math.max(danny.getY(), target.getY());
        double apexY = computeSafeSlamApex(level, danny.position(), target.position(), maxY + desiredClearance);
        if (apexY - danny.getY() < SLAM_MIN_CLEARANCE || apexY - target.getY() < 3.2) {
            return false;
        }

        clearAxeActive(danny);
        danny.stopUsingItem();
        D4nnyCombatCore.ensureSwordInHand(danny);
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setShiftKeyDown(true);

        s.gapsEatenThisChain = 0;
        s.macePeakY = apexY;
        s.maceEquipped = false; // reused as the mid-air sword charge glint flag
        s.maceCeilingClipped = false;
        s.maceDirectHitApplied = false;
        s.maceSlamPlayed = false;

        D4nnyCombatCore.playSound(level, danny.position(), "entity.wind_charge.wind_burst", SoundSource.HOSTILE, 1.05F, 1.15F);
        D4nnyCombatCore.playSound(level, danny.position(), "item.trident.riptide_2", SoundSource.HOSTILE, 0.9F, 1.1F);
        s.enter(D4nnyCombatCore.State.MACE_LEAP_WINDUP);
        return true;
    }

    static void tickMaceLeapWindup(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                   D4nnyCombatCore.CombatSession s) {
        clearAxeActive(danny);
        D4nnyCombatCore.ensureSwordInHand(danny);
        danny.setSprinting(false);
        danny.setShiftKeyDown(true);
        D4nnyCombatCore.lookHeadAt(danny, target, 45.0F, D4nnyCombatCore.PITCH_TURN_SPEED);
        D4nnyCombatCore.turnBodyToward(danny, D4nnyCombatCore.flatDir(danny.position(), target.position()), 28.0F);

        level.sendParticles(ParticleTypes.CLOUD,
                danny.getX(), danny.getY() + 0.15, danny.getZ(),
                3, 0.3, 0.08, 0.3, 0.04);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                danny.getX(), danny.getY() + 0.6, danny.getZ(),
                2, 0.3, 0.25, 0.3, 0.06);

        if (s.stateTicks >= SLAM_WINDUP_TICKS) {
            double dist = danny.distanceTo(target);
            double desiredClearance = Mth.clamp(3.8 + dist * 0.28, 4.5, 11.0);
            double baseApex = Math.max(danny.getY(), target.getY()) + desiredClearance;
            double apexY = computeSafeSlamApex(level, danny.position(), target.position(), baseApex);
            if (apexY - danny.getY() < SLAM_MIN_CLEARANCE) {
                danny.setShiftKeyDown(false);
                s.maceCooldown = 25;
                s.enter(D4nnyCombatCore.State.COMBO_ATTACK);
                return;
            }

            double dyUp = Math.max(SLAM_MIN_CLEARANCE, apexY - danny.getY());
            double dyDown = Math.max(3.2, apexY - target.getY());
            double tUp = Math.sqrt(2.0 * dyUp / SLAM_GRAVITY);
            double tDown = Math.sqrt(2.0 * dyDown / SLAM_GRAVITY);

            s.maceStartX = danny.getX();
            s.maceStartY = danny.getY();
            s.maceStartZ = danny.getZ();
            s.macePeakY = apexY;
            s.maceUpTicks = tUp;
            s.maceTotalTicks = tUp + tDown;
            s.maceVy0 = Math.sqrt(2.0 * SLAM_GRAVITY * dyUp);
            s.maceAirTicks = 0;
            s.maceEquipped = false;
            s.maceCeilingClipped = false;
            s.maceDirectHitApplied = false;
            s.maceSlamPlayed = false;
            s.fallImmuneTicks = (int) Math.ceil(s.maceTotalTicks) + 25;

            Vec3 leadPos = predictTargetPos(s, target, s.maceTotalTicks, danny.position());
            s.maceAimX = leadPos.x;
            s.maceAimZ = leadPos.z;

            danny.setShiftKeyDown(false);
            danny.setSprinting(true);
            danny.setOnGround(false);
            danny.resetFallDistance();
            danny.hurtMarked = true;

            double initRem = Math.max(1.0, s.maceTotalTicks);
            double initVx = (s.maceAimX - danny.getX()) / initRem;
            double initVz = (s.maceAimZ - danny.getZ()) / initRem;
            Vec3 clamped = clampHorizSpeed(initVx, initVz, 1.85);
            danny.setDeltaMovement(clamped.x, s.maceVy0, clamped.z);

            D4nnyCombatCore.playSound(level, danny.position(), "entity.wind_charge.wind_burst", SoundSource.HOSTILE, 1.3F, 0.88F);
            D4nnyCombatCore.playSound(level, danny.position(), "entity.player.attack.sweep", SoundSource.HOSTILE, 1.15F, 0.72F);
            level.sendParticles(ParticleTypes.CLOUD,
                    danny.getX(), danny.getY() + 0.25, danny.getZ(),
                    10, 0.45, 0.15, 0.45, 0.10);
            s.enter(D4nnyCombatCore.State.MACE_LEAP_AIR);
        }
    }

    static void tickMaceLeapAir(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                D4nnyCombatCore.CombatSession s) {
        s.maceAirTicks++;
        D4nnyCombatCore.ensureSwordInHand(danny);
        danny.setShiftKeyDown(false);
        danny.setSprinting(true);
        danny.resetFallDistance();
        s.fallImmuneTicks = Math.max(s.fallImmuneTicks, 12);
        D4nnyCombatCore.lookHeadAt(danny, target, 48.0F, 32.0F);
        D4nnyCombatCore.turnBodyToward(danny, D4nnyCombatCore.flatDir(danny.position(), target.position()), 24.0F);

        // Telegraph the sword slam near apex (no item swap — keeps the Diamond Sword raised)
        if (!s.maceEquipped && s.maceAirTicks >= Math.max(3, (int) (s.maceUpTicks * 0.65))) {
            s.maceEquipped = true;
            danny.swing(InteractionHand.MAIN_HAND);
            D4nnyCombatCore.playSound(level, danny.position(), "entity.player.attack.sweep", SoundSource.HOSTILE, 1.0F, 1.45F);
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    danny.getX(), danny.getY() + 1.25, danny.getZ(),
                    10, 0.35, 0.35, 0.35, 0.12);
            level.sendParticles(ParticleTypes.CRIT,
                    danny.getX(), danny.getY() + 1.15, danny.getZ(),
                    6, 0.25, 0.25, 0.25, 0.10);
        }

        if (!s.maceCeilingClipped && danny.verticalCollision && s.maceAirTicks > 2 && s.maceAirTicks < s.maceUpTicks) {
            s.maceCeilingClipped = true;
            s.macePeakY = Math.max(danny.getY(), s.maceStartY + 1.0);
            s.maceUpTicks = s.maceAirTicks;
        }

        double remaining = Math.max(1.0, s.maceTotalTicks - s.maceAirTicks);
        if (remaining > 3.0) {
            Vec3 pred = predictTargetPos(s, target, remaining, danny.position());
            s.maceAimX = pred.x;
            s.maceAimZ = pred.z;
        }

        double vy;
        if (s.maceCeilingClipped) {
            double fallTicks = Math.max(1.0, s.maceAirTicks - s.maceUpTicks + 1.0);
            vy = Mth.clamp(-0.14 - fallTicks * SLAM_GRAVITY, -1.55, -0.14);
        } else {
            double tNext = s.maceAirTicks + 1.0;
            double yParabolic = s.maceStartY + s.maceVy0 * tNext - 0.5 * SLAM_GRAVITY * tNext * tNext;
            vy = Mth.clamp(yParabolic - danny.getY(), -1.55, 1.45);
        }
        double vx = (s.maceAimX - danny.getX()) / remaining;
        double vz = (s.maceAimZ - danny.getZ()) / remaining;
        Vec3 hClamped = clampHorizSpeed(vx, vz, 1.85);
        danny.setDeltaMovement(hClamped.x, vy, hClamped.z);

        boolean diving = s.maceAirTicks >= s.maceUpTicks;
        level.sendParticles(ParticleTypes.CLOUD,
                danny.getX(), danny.getY() + 0.5, danny.getZ(),
                diving ? 3 : 2, 0.18, 0.18, 0.18, 0.02);
        if (diving) {
            level.sendParticles(ParticleTypes.CRIT,
                    danny.getX(), danny.getY() + 0.6, danny.getZ(),
                    2, 0.25, 0.25, 0.25, 0.08);
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    danny.getX(), danny.getY() + 0.9, danny.getZ(),
                    2, 0.25, 0.25, 0.25, 0.05);
        }

        double dist = danny.distanceTo(target);
        if (diving && !s.maceDirectHitApplied && dist <= SLAM_HIT_REACH
                && danny.getY() >= target.getY() - 0.75) {
            double fallSpeed = Math.max(0.0, -vy);
            applyDirectSwordSlam(level, danny, target, s, fallSpeed);
        }

        boolean landed = danny.onGround() || danny.isInWater()
                || s.maceAirTicks >= (int) Math.ceil(s.maceTotalTicks) + 12;
        if (diving && landed) {
            if (!s.maceSlamPlayed) {
                executeSwordGroundSlam(level, danny, target, s);
            }
            danny.resetFallDistance();
            s.fallImmuneTicks = 12;
            s.maceCooldown = SLAM_COOLDOWN_MIN_TICKS + level.random.nextInt(SLAM_COOLDOWN_VAR_TICKS);
            s.enter(D4nnyCombatCore.State.MACE_SLAM_RECOVERY);
        }
    }

    private static void applyDirectSwordSlam(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                             D4nnyCombatCore.CombatSession s, double fallSpeed) {
        s.maceDirectHitApplied = true;
        D4nnyCombatCore.ensureSwordInHand(danny);

        // Crit scales strictly off downward fall speed (-vy), mace-style on the Diamond Sword
        float rawDmg = Mth.clamp(
                SWORD_SLAM_BASE_DAMAGE + (float) (fallSpeed * SWORD_SLAM_SPEED_MULT),
                SWORD_SLAM_MIN_DAMAGE,
                SWORD_SLAM_MAX_DAMAGE
        );

        danny.swing(InteractionHand.MAIN_HAND);
        target.invulnerableTime = 0;
        boolean blocked = D4nnyCombatCore.performSwing(level, danny, target, rawDmg, 0.0, 0.0);

        Vec3 knockDir = D4nnyCombatCore.flatDir(danny.position(), target.position());
        if (blocked) {
            // Heavy chip bleeds through the guard, while leaving actual shield disabling to the Axe
            target.invulnerableTime = 0;
            target.hurt(level.damageSources().mobAttack(danny), rawDmg * SWORD_SLAM_BLOCKED_CHIP_FACTOR);
            if (target.isAlive()) {
                target.setDeltaMovement(knockDir.x * 0.90, 0.34, knockDir.z * 0.90);
                target.connection.send(new ClientboundSetEntityMotionPacket(target));
            }
        } else if (target.isAlive()) {
            target.setDeltaMovement(knockDir.x * 0.85, 0.48, knockDir.z * 0.85);
            target.connection.send(new ClientboundSetEntityMotionPacket(target));
        }

        D4nnyCombatCore.playSound(level, target.position(), "entity.player.attack.crit", SoundSource.HOSTILE, 1.5F, 0.78F);
        D4nnyCombatCore.playSound(level, target.position(), "entity.player.attack.strong", SoundSource.HOSTILE, 1.35F, 0.75F);
        D4nnyCombatCore.playSound(level, target.position(), "item.mace.smash_ground_heavy", SoundSource.HOSTILE, 1.25F, 0.90F);
        level.sendParticles(ParticleTypes.CRIT,
                target.getX(), target.getY() + 1.0, target.getZ(),
                24, 0.45, 0.45, 0.45, 0.28);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                target.getX(), target.getY() + 0.9, target.getZ(),
                18, 0.5, 0.45, 0.5, 0.16);
        D4nnyCombatCore.spawnPushShockwave(level, danny, SLAM_AOE_RADIUS + 1.5, 1.15, 0.34);
        s.maceSlamPlayed = true;
    }

    private static void executeSwordGroundSlam(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                               D4nnyCombatCore.CombatSession s) {
        s.maceSlamPlayed = true;
        D4nnyCombatCore.playSound(level, danny.position(), "item.mace.smash_ground_heavy", SoundSource.HOSTILE, 1.35F, 0.86F);
        D4nnyCombatCore.spawnPushShockwave(level, danny, SLAM_AOE_RADIUS + 1.5, 1.25, 0.36);

        if (!s.maceDirectHitApplied && danny.distanceTo(target) <= SLAM_AOE_RADIUS) {
            target.invulnerableTime = 0;
            D4nnyCombatCore.performSwing(level, danny, target, SWORD_SLAM_AOE_DAMAGE, 0.70, 0.38);
            level.sendParticles(ParticleTypes.CRIT,
                    target.getX(), target.getY() + 0.9, target.getZ(),
                    10, 0.35, 0.35, 0.35, 0.20);
        }
    }

    static void tickMaceSlamRecovery(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                     D4nnyCombatCore.CombatSession s) {
        D4nnyCombatCore.ensureSwordInHand(danny);
        danny.setSprinting(false);
        danny.resetFallDistance();
        D4nnyCombatCore.lookHeadAt(danny, target, 45.0F, D4nnyCombatCore.PITCH_TURN_SPEED);

        if (s.stateTicks >= SLAM_RECOVERY_TICKS) {
            s.maceEquipped = false;
            s.attackCooldown = 3;
            s.sprintResetTicks = 0;
            s.gapsEatenThisChain = 0;
            s.enter(D4nnyCombatCore.State.COMBO_ATTACK);

            // If the player blocked the slam and is still holding right-click, whip out the axe immediately
            AxeBreakState axe = getAxeState(danny);
            if (danny.distanceTo(target) <= REACH_MELEE + 1.1 && danny.hasLineOfSight(target)
                    && canStartAxeBreak(danny, target, axe)) {
                startAxeBreak(level, danny, axe);
            }
        }
    }

    private static double computeSafeSlamApex(ServerLevel level, Vec3 start, Vec3 end, double desiredApex) {
        double lowestCeiling = desiredApex + 2.5;
        Vec3 mid = start.add(end).scale(0.5);
        Vec3[] samples = {start, mid, end};
        double scanBase = Math.max(start.y, end.y);
        int maxScan = Math.max(4, (int) Math.ceil(desiredApex - scanBase) + 3);

        for (Vec3 sample : samples) {
            BlockPos base = BlockPos.containing(sample.x, Math.max(sample.y, scanBase), sample.z);
            for (int dy = 2; dy <= maxScan; dy++) {
                BlockPos p = base.above(dy);
                if (!level.getBlockState(p).getCollisionShape(level, p).isEmpty()) {
                    lowestCeiling = Math.min(lowestCeiling, p.getY());
                    break;
                }
            }
        }
        return Math.min(desiredApex, lowestCeiling - 2.1);
    }

    private static Vec3 predictTargetPos(D4nnyCombatCore.CombatSession s, ServerPlayer target,
                                         double flightTicks, Vec3 origin) {
        double leadX = target.getX() + s.targetHorizVel.x * flightTicks * SLAM_LEAD_FACTOR;
        double leadZ = target.getZ() + s.targetHorizVel.z * flightTicks * SLAM_LEAD_FACTOR;
        double dx = leadX - origin.x;
        double dz = leadZ - origin.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist > SLAM_MAX_DIST + 2.0) {
            double scale = (SLAM_MAX_DIST + 2.0) / dist;
            leadX = origin.x + dx * scale;
            leadZ = origin.z + dz * scale;
        }
        return new Vec3(leadX, target.getY(), leadZ);
    }

    private static Vec3 clampHorizSpeed(double vx, double vz, double maxSpeed) {
        double spd = Math.sqrt(vx * vx + vz * vz);
        if (spd > maxSpeed && spd > 0.0001) {
            double s = maxSpeed / spd;
            return new Vec3(vx * s, 0.0, vz * s);
        }
        return new Vec3(vx, 0.0, vz);
    }
}