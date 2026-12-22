package com.codr.danny;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;

public class D4nnyPhase1AI {

    // ===== Backwards-compatible public constants =====
    public static final int PHASE1_GOLDEN_APPLES = 8;
    public static final int PHASE2_GOLDEN_APPLES = D4nnyPhase2AI.GOLDEN_APPLES;

    // ===== Easily tunable Phase 1 constants =====
    static final int GOLDEN_APPLES = PHASE1_GOLDEN_APPLES;
    static final float COMBO_DAMAGE = 6.0F;
    static final float COUNTER_DAMAGE = 5.0F;
    static final float ATTACK_DASH_DAMAGE = 7.0F;
    static final int EAT_DURATION_TICKS = 30; // stops just before vanilla tick-32 consume

    private static final double REACH_MELEE = 3.35;
    private static final double NEUTRAL_WALK_SPEED = 0.25;
    private static final double NEUTRAL_SPRINT_SPEED = 0.34;
    private static final double COMBO_WALK_SPEED = 0.22;
    private static final double COMBO_SPRINT_SPEED = 0.39;
    private static final double RETREAT_SPEED = 0.385;

    private static final String[] TRASH_TALK_LINES = {
            "bro stop holding right click",
            "imagine needing a shield to fight",
            "literally just shield crutching",
            "actual bot movement",
            "you'd get dropped in 3 seconds on 1.8",
            "wake me up when you drop the shield",
            "nice gameplay man really thrilling"
    };

    private static final String[] DISBELIEF_LINES = {
            "wait what",
            "nah no way",
            "how did that even hit me",
            "im literally lagging",
            "no way im losing to a shield user",
            "hit reg in this version is so broken",
            "ok bro that's just straight up reach",
            "theres no way",
            "my armor has to be bugged"
    };

    // ===== Backwards-compatible public hooks (delegating to D4nnyCombatCore) =====

    public static void startFight(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        D4nnyCombatCore.startFight(level, danny, target);
    }

    public static int getPhase(D4nnyEntity danny) {
        return D4nnyCombatCore.getPhase(danny);
    }

    public static boolean isInPhase2Transition(D4nnyEntity danny) {
        return D4nnyCombatCore.isInPhase2Transition(danny);
    }

    public static boolean isInFight(D4nnyEntity danny) {
        return D4nnyCombatCore.isInFight(danny);
    }

    public static int getGoldenApplesLeft(D4nnyEntity danny) {
        return D4nnyCombatCore.getGoldenApplesLeft(danny);
    }

    public static void resetForPhase2(D4nnyEntity danny) {
        D4nnyCombatCore.resetForPhase2(danny);
    }

    public static void stopFight(D4nnyEntity danny) {
        D4nnyCombatCore.stopFight(danny);
    }

    // ===== Phase 1 AI =====

    static String[] getChatPool(boolean disbelief) {
        return disbelief ? DISBELIEF_LINES : TRASH_TALK_LINES;
    }

    static void enterNeutral(ServerLevel level, D4nnyCombatCore.CombatSession s) {
        s.gapsEatenThisChain = 0;
        s.eatPauseTicks = 0;
        s.neutralDuration = 22 + level.random.nextInt(22);
        s.strafeDir = level.random.nextBoolean() ? 1 : -1;
        s.enter(D4nnyCombatCore.State.NEUTRAL_PACE);
    }

    static void enterRetreatToGap(ServerLevel level, D4nnyEntity danny, D4nnyCombatCore.CombatSession s,
                                  boolean fromShieldBlock) {
        s.silentStunTicks = fromShieldBlock ? 6 : 0;
        s.counterHitsLanded = 0;
        s.counterCheckCooldown = fromShieldBlock ? 18 : 10;
        s.turnBackTicks = 0;
        s.hitsTakenInRetreat = 0;
        s.gapsEatenThisChain = 0;
        s.eatPauseTicks = 0;
        s.retreatDashThreshold = 70 + level.random.nextInt(32);
        s.weaveSeed = level.random.nextInt(1000);
        danny.getNavigation().stop();
        s.enter(D4nnyCombatCore.State.RETREAT_TO_GAP);
    }

    static void tickNeutralPace(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                D4nnyCombatCore.CombatSession s) {
        D4nnyCombatCore.ensureSwordInHand(danny);
        D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_NORMAL, D4nnyCombatCore.PITCH_TURN_SPEED);

        double dist = danny.distanceTo(target);
        if (D4nnyCombatCore.maybeStartTypingChat(level, danny, target, s, dist, 0.03F)) {
            return;
        }

        Vec3 toPlayer = D4nnyCombatCore.flatDir(danny.position(), target.position());
        Vec3 strafe = new Vec3(-toPlayer.z, 0.0, toPlayer.x).scale(s.strafeDir);

        double radial = 0.0;
        if (dist > 7.5) radial = 0.85;
        else if (dist < 4.5) radial = -0.65;

        Vec3 moveDir = toPlayer.scale(radial).add(strafe.scale(0.85));
        if (moveDir.lengthSqr() > 0.001) {
            moveDir = moveDir.normalize();
            boolean sprint = dist > 8.5 && !danny.isInWater();
            danny.setSprinting(sprint);
            D4nnyCombatCore.steerHorizontal(danny, moveDir, sprint ? NEUTRAL_SPRINT_SPEED : NEUTRAL_WALK_SPEED);
            if (!danny.isInWater() && danny.onGround()
                    && (danny.horizontalCollision || (sprint && s.stateTicks % 13 == 0))) {
                D4nnyCombatCore.jumpWithBoost(danny, moveDir, 0.08);
            }
        }

        if (s.stateTicks >= s.neutralDuration) {
            if (s.dashCooldown <= 0 && dist <= 14.0 && dist >= 4.0 && level.random.nextFloat() < 0.16F) {
                D4nnyCombatCore.startDashWindup(level, danny, target, s, D4nnyCombatCore.DashType.ATTACK);
            } else {
                s.gapsEatenThisChain = 0;
                s.enter(D4nnyCombatCore.State.COMBO_ATTACK);
            }
        }
    }

    static void tickComboAttack(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                D4nnyCombatCore.CombatSession s) {
        D4nnyCombatCore.ensureSwordInHand(danny);
        D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_FAST, D4nnyCombatCore.PITCH_TURN_SPEED);

        double dist = danny.distanceTo(target);
        boolean canSee = danny.hasLineOfSight(target);

        if (canSee) {
            danny.getNavigation().stop();
            Vec3 dir = D4nnyCombatCore.flatDir(danny.position(), target.position());
            boolean sprint = s.sprintResetTicks <= 0 && !danny.isInWater();
            danny.setSprinting(sprint);
            if (dist > 1.75) {
                D4nnyCombatCore.turnBodyToward(danny, dir, D4nnyCombatCore.BODY_RUN_TURN_SPEED);
                D4nnyCombatCore.steerHorizontal(danny, dir, sprint ? COMBO_SPRINT_SPEED : COMBO_WALK_SPEED);
                if (!danny.isInWater() && danny.onGround()
                        && (danny.horizontalCollision || (sprint && dist > 2.6 && s.stateTicks % 11 == 0))) {
                    D4nnyCombatCore.jumpWithBoost(danny, dir, 0.11);
                }
            }
        } else {
            danny.setSprinting(!danny.isInWater());
            if (s.stateTicks % 5 == 0) {
                danny.getNavigation().moveTo(target, 1.35);
            }
        }

        if (s.dashCooldown <= 0 && dist > 15.0 && canSee && !danny.isInWater()) {
            D4nnyCombatCore.startDashWindup(level, danny, target, s, D4nnyCombatCore.DashType.ATTACK);
            return;
        }

        if (dist <= REACH_MELEE && canSee && s.attackCooldown <= 0) {
            danny.swing(InteractionHand.MAIN_HAND);
            boolean blocked = D4nnyCombatCore.performSwing(level, danny, target, COMBO_DAMAGE, 0.55, 0.28);

            if (blocked) {
                onComboBlockedPlaceholder(level, danny, target);
                // Silent "stun" — stops mid-combo and runs to gap
                enterRetreatToGap(level, danny, s, true);
                return;
            }

            onComboHitLandedPlaceholder(level, danny, target);
            s.attackCooldown = 10 + level.random.nextInt(4);
            s.sprintResetTicks = 2; // subtle W-tap rhythm
        }

        if (s.stateTicks > 180) {
            if (s.dashCooldown <= 0 && dist <= 13.0 && !danny.isInWater()) {
                D4nnyCombatCore.startDashWindup(level, danny, target, s, D4nnyCombatCore.DashType.ATTACK);
            } else {
                enterNeutral(level, s);
            }
        }
    }

    static void tickRetreatToGap(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                 D4nnyCombatCore.CombatSession s) {
        D4nnyCombatCore.ensureSwordInHand(danny);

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
            D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_FAST, D4nnyCombatCore.PITCH_TURN_SPEED);
            danny.setSprinting(false);
            if (dist <= REACH_MELEE && canSee && s.attackCooldown <= 0) {
                danny.swing(InteractionHand.MAIN_HAND);
                boolean blocked = D4nnyCombatCore.performSwing(level, danny, target, COUNTER_DAMAGE, 0.72, 0.30);
                s.attackCooldown = 10;
                if (!blocked) {
                    s.counterHitsLanded++;
                    if (s.counterHitsLanded >= 2) {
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

        if (D4nnyCombatCore.maybeStartTypingChat(level, danny, target, s, dist, lowHp ? 0.06F : 0.025F)) {
            return;
        }

        Vec3 away = D4nnyCombatCore.flatDir(target.position(), danny.position());
        Vec3 perp = new Vec3(-away.z, 0.0, away.x);
        double weave = Math.sin((s.stateTicks + s.weaveSeed) * 0.14) * 0.38;
        Vec3 runDir = away.add(perp.scale(weave)).normalize();

        D4nnyCombatCore.turnBodyToward(danny, runDir, D4nnyCombatCore.BODY_RUN_TURN_SPEED);
        D4nnyCombatCore.lookHeadAlongDirection(danny, runDir, D4nnyCombatCore.HEAD_TURN_NORMAL, 0.0F);
        boolean sprint = !danny.isInWater();
        danny.setSprinting(sprint);
        D4nnyCombatCore.steerHorizontal(danny, runDir, sprint ? RETREAT_SPEED : 0.24);
        if (sprint && danny.onGround() && (danny.horizontalCollision || s.stateTicks % 11 == 0)) {
            D4nnyCombatCore.jumpWithBoost(danny, runDir, 0.11);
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
        if (dashTrigger && !danny.isInWater() && s.dashCooldown <= 0) {
            float attackChance = lowHp ? 0.22F : (dist < 4.8 ? 0.55F : 0.40F);
            D4nnyCombatCore.DashType chosen = level.random.nextFloat() < attackChance
                    ? D4nnyCombatCore.DashType.ATTACK
                    : D4nnyCombatCore.DashType.ESCAPE;
            D4nnyCombatCore.startDashWindup(level, danny, target, s, chosen);
        }
    }

    static void onAfterEat(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                           D4nnyCombatCore.CombatSession s, double dist, boolean lowHp) {
        if (lowHp && D4nnyCombatCore.maybeStartTypingChat(level, danny, target, s, dist, 0.35F)) {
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

    // ===== Hooks for future Phase 1 polish =====

    @SuppressWarnings("unused")
    private static void onComboHitLandedPlaceholder(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        // Placeholder: add stone wall traps, strafe resets, or combo sound variations here later
    }

    @SuppressWarnings("unused")
    private static void onComboBlockedPlaceholder(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        // Placeholder: silent stun by design — hook for future AI learning / dialogue reactions
    }
}