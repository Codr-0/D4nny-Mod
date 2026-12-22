package com.codr.danny;

import net.minecraft.core.BlockPos;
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
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class D4nnyPhase1AI {

    // ===== Easily tunable Phase 1 constants =====
    public static final int PHASE1_GOLDEN_APPLES = 8;
    public static final int PHASE2_GOLDEN_APPLES = 10;
    private static final String GAPPLES_NBT = "d4nny_gapples";
    private static final String PHASE_NBT = "d4nny_phase";

    private static final float COMBO_DAMAGE = 6.0F;
    private static final float COUNTER_DAMAGE = 5.0F;
    private static final float ATTACK_DASH_DAMAGE = 7.0F;

    // ===== Easily tunable Phase 2 constants (OP / Netherite-tier fight) =====
    private static final ResourceLocation P2_EXTRA_HEALTH_ID =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "phase2_extra_hearts");
    private static final double P2_EXTRA_HEALTH = 20.0; // +10 hearts (second row on a 20 HP base)

    private static final float P2_COMBO_DAMAGE = 11.5F;
    private static final float P2_COUNTER_DAMAGE = 9.5F;
    private static final float P2_ATTACK_DASH_DAMAGE = 14.0F;

    private static final int P2_EAT_DURATION_TICKS = 24;
    private static final double P2_REACH_MELEE = 3.65;
    private static final double P2_SPRINT_SPEED = 0.425;
    private static final double P2_NEUTRAL_SPEED = 0.30;
    private static final double P2_RETREAT_SPEED = 0.415;

    // Phase 2 combo shield pressure (blocking is no longer a reliable free reset)
    private static final float P2_COMBO_SHIELD_STUN_CHANCE = 0.35F;     // disables shield + keeps swinging
    private static final float P2_COMBO_SHRUG_BLOCK_CHANCE = 0.35F;     // ignores block stun + keeps pressuring
    private static final int P2_COMBO_SHIELD_STUN_TICKS = 70;           // 3.5s disabled shield

    // Phase 2 transition cutscene timing (20 ticks = 1.0s)
    private static final String P2_LINE_1 = "how could you...";
    private static final String P2_LINE_2 = "I'll give you no mercy";
    private static final int P2_LINE_1_TICK = 42;
    private static final int P2_LOOK_UP_START_TICK = 86;
    private static final int P2_LINE_2_TICK = 98;
    private static final int P2_TRANSITION_END_TICK = 122;
    private static final double P2_BREAK_SHOCKWAVE_RADIUS = 12.0;
    private static final double P2_BREAK_SHOCKWAVE_PUSH = 1.75;
    private static final double P2_AURA_RADIUS = 6.5;

    // Phase 2 Mace-Sword Play ballistic leap tuning
    private static final int MACE_WINDUP_TICKS = 7;                     // tight 0.35s crouch telegraph
    private static final int MACE_RECOVERY_TICKS = 8;                   // 0.4s before sword combo resumes
    private static final int MACE_SWORD_SWAP_TICK = 4;                  // swaps back to sword mid-recovery
    private static final int MACE_COOLDOWN_MIN_TICKS = 95;              // ~4.75s
    private static final int MACE_COOLDOWN_VAR_TICKS = 45;              // +0..2.25s
    private static final double MACE_GRAVITY = 0.08;
    private static final double MACE_MIN_DIST = 5.0;
    private static final double MACE_MAX_DIST = 26.0;
    private static final double MACE_MIN_CLEARANCE = 3.6;
    private static final double MACE_HIT_REACH = 3.45;
    private static final double MACE_AOE_RADIUS = 4.5;
    private static final double MACE_LEAD_FACTOR = 0.92;                // bow-like velocity lead
    private static final float MACE_BASE_DAMAGE = 28.0F;
    private static final float MACE_FALL_SCALING = 2.2F;
    private static final float MACE_MIN_DAMAGE = 36.0F;
    private static final float MACE_MAX_DAMAGE = 52.0F;
    private static final float MACE_AOE_DAMAGE = 18.0F;
    private static final float MACE_BLOCKED_CHIP_FACTOR = 0.45F;        // punches through broken guard
    private static final int MACE_SHIELD_STUN_TICKS = 120;              // 6.0s disabled shield

    private static final double ATTACK_DASH_LAUNCH_HORIZ = 2.65;
    private static final double ATTACK_DASH_LAUNCH_VERT = 0.85;
    private static final int SHIELD_STUN_TICKS = 90; // 4.5s disabled shield

    private static final int EAT_DURATION_TICKS = 30;     // stops just before vanilla tick-32 consume to prevent double burp
    private static final int MULTI_GAP_PAUSE_TICKS = 7;   // brief breath between consecutive apples
    private static final int EQUIP_STEP_TICKS = 8;        // ~0.4s between sword -> boots -> legs -> chest -> helm

    private static final float LOW_HP_FRACTION = 0.45F;      // starts double-gapping + disbelief chats
    private static final float CRITICAL_HP_FRACTION = 0.28F; // can chain up to 3 gaps when far enough
    private static final double GAP_START_DIST = 6.5;
    private static final double MULTI_GAP_SAFE_DIST = 9.0;

    private static final double REACH_MELEE = 3.35;
    private static final double REACH_ATTACK_DASH = 3.15;

    // Head-only look tuning (degrees per tick)
    private static final float HEAD_TURN_FAST = 34.0F;
    private static final float HEAD_TURN_NORMAL = 24.0F;
    private static final float PITCH_TURN_SPEED = 18.0F;
    private static final float MAX_HEAD_TWIST_DEG = 68.0F; // only gently pulls torso if player wraps behind him
    private static final float BODY_FOLLOW_SPEED = 6.5F;
    private static final float BODY_RUN_TURN_SPEED = 12.0F;

    // Water exit tuning
    private static final int WATER_EXIT_ENTER_TICKS = 3;
    private static final double WATER_SWIM_SPEED = 0.25;
    private static final int SHORE_SCAN_RADIUS = 12;

    // Mid-fight chat tuning
    private static final double FX_RADIUS = 64.0;
    private static final double CHAT_SAFE_DIST = 10.5;
    private static final double CHAT_ABORT_DIST = 5.5;
    private static final int CHAT_COOLDOWN_MIN_TICKS = 240; // 12s
    private static final int CHAT_COOLDOWN_VAR_TICKS = 160; // +0..8s
    private static final int CHAT_POST_SEND_TICKS = 12;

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

    private static final String[] P2_TRASH_TALK_LINES = {
            "keep running.",
            "shield won't save you now.",
            "should've stayed down.",
            "no more holding back.",
            "where's that energy now?",
            "lock in."
    };

    private static final String[] P2_LOW_HP_LINES = {
            "impossible.",
            "why won't you drop",
            "stop eating and fight me",
            "you're actually annoying"
    };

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
        PHASE2_TRANSITION,
        MACE_LEAP_WINDUP,
        MACE_LEAP_AIR,
        MACE_SLAM_RECOVERY
    }

    private enum DashType {
        ESCAPE,
        ATTACK
    }

    private static class CombatSession {
        final ResourceKey<Level> dimension;
        final UUID dannyId;
        final UUID targetId;

        State state = State.EQUIPPING;
        State postWaterState = State.NEUTRAL_PACE;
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

        // Mace-Sword Play ballistic arc state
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

    // ===== Public hooks =====

    public static void startFight(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        if (target == null || !target.isAlive() || !danny.isAlive()) return;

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
        int defaultGapples = savedPhase >= 2 ? PHASE2_GOLDEN_APPLES : PHASE1_GOLDEN_APPLES;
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
            equipNoDrop(danny, EquipmentSlot.HEAD, ItemStack.EMPTY);
            if (applyPhase2MaxHealth(danny)) {
                danny.setHealth(danny.getMaxHealth());
            }
            applyPhase2Resistance(danny);
            session.maceCooldown = 40;
        }
        session.enter(State.EQUIPPING);
        SESSIONS.put(danny.getUUID(), session);
    }

    public static int getPhase(D4nnyEntity danny) {
        CombatSession s = SESSIONS.get(danny.getUUID());
        if (s != null) return s.phase;
        return danny.getPersistentData().contains(PHASE_NBT)
                ? Math.max(1, danny.getPersistentData().getInt(PHASE_NBT))
                : 1;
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

    /** Call this to trigger Phase 2 manually (also auto-triggers on lethal Phase 1 damage). */
    public static void resetForPhase2(D4nnyEntity danny) {
        CombatSession s = SESSIONS.get(danny.getUUID());
        if (s != null) {
            if (s.phase >= 2) return;
            if (danny.level() instanceof ServerLevel level) {
                beginPhase2Transition(level, danny, s);
                return;
            }
        }
        danny.stopUsingItem();
        danny.clearFire();
        ensureSwordInHand(danny);
        equipNoDrop(danny, EquipmentSlot.HEAD, ItemStack.EMPTY);
        danny.getPersistentData().putInt(PHASE_NBT, 2);
        danny.getPersistentData().putInt(GAPPLES_NBT, PHASE2_GOLDEN_APPLES);
        applyPhase2MaxHealth(danny);
        danny.setHealth(danny.getMaxHealth());
        danny.setAbsorptionAmount(0.0F);
        applyPhase2Resistance(danny);
    }

    public static void stopFight(D4nnyEntity danny) {
        SESSIONS.remove(danny.getUUID());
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

    // ===== Forge/NeoForge Events =====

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

        // Intercept lethal damage in Phase 1 to shatter his helmet and transition into Phase 2
        if (session.phase == 1 && danny.level() instanceof ServerLevel level) {
            float unabsorbed = Math.max(0.0F, event.getNewDamage() - danny.getAbsorptionAmount());
            if (unabsorbed >= danny.getHealth()) {
                event.setNewDamage(0.0F);
                beginPhase2Transition(level, danny, session);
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
                it.remove();
                continue;
            }

            ServerPlayer target = level.getServer().getPlayerList().getPlayer(session.targetId);
            if (target == null || !target.isAlive() || target.isSpectator() || target.level() != level) {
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

    // ===== Core State Machine =====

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

        updateTargetVelocity(s, target);

        // Keep invisible Resistance I active in Phase 2 to offset the shattered helmet and boost durability
        if (s.phase >= 2 && s.state != State.PHASE2_TRANSITION && danny.tickCount % 40 == 0) {
            applyPhase2Resistance(danny);
        }

        // Real water physics: NO walking on water! Grant Dolphin's Grace and let him actually swim in it.
        boolean inWater = danny.isInWater();
        if (inWater) {
            s.waterTicks++;
            danny.addEffect(new MobEffectInstance(MobEffects.DOLPHINS_GRACE, 40, 0, true, false, false));

            double waterDepth = danny.getFluidHeight(FluidTags.WATER);
            // Keep him properly submerged instead of bobbing on top of the surface;
            // only nudge softly upward once his head goes underwater so he doesn't sink and drown.
            if ((danny.isUnderWater() || waterDepth > 1.35) && s.state != State.MACE_LEAP_AIR) {
                Vec3 vel = danny.getDeltaMovement();
                danny.setDeltaMovement(vel.x, Mth.lerp(0.18, vel.y, 0.045), vel.z);
            }
            if (s.state == State.EXITING_WATER || s.state == State.ESCAPE_DASH || s.state == State.ATTACK_DASH) {
                danny.setSwimming(danny.isUnderWater() || waterDepth > 0.65);
            }

            if (s.waterTicks >= WATER_EXIT_ENTER_TICKS
                    && s.state != State.EXITING_WATER
                    && s.state != State.EQUIPPING
                    && s.state != State.ESCAPE_DASH
                    && s.state != State.ATTACK_DASH
                    && s.state != State.PHASE2_TRANSITION
                    && s.state != State.MACE_LEAP_WINDUP
                    && s.state != State.MACE_LEAP_AIR
                    && s.state != State.MACE_SLAM_RECOVERY) {
                enterExitingWater(danny, s);
            }
        } else if (s.state != State.EXITING_WATER) {
            s.waterTicks = 0;
            danny.setSwimming(false);
        }

        switch (s.state) {
            case EQUIPPING -> tickEquipping(level, danny, target, s);
            case NEUTRAL_PACE -> tickNeutralPace(level, danny, target, s);
            case COMBO_ATTACK -> tickComboAttack(level, danny, target, s);
            case RETREAT_TO_GAP -> tickRetreatToGap(level, danny, target, s);
            case EATING_GAP -> tickEatingGap(level, danny, target, s);
            case DASH_WINDUP -> tickDashWindup(level, danny, target, s);
            case ESCAPE_DASH -> tickEscapeDash(level, danny, target, s);
            case ATTACK_DASH -> tickAttackDash(level, danny, target, s);
            case EXITING_WATER -> tickExitingWater(level, danny, target, s);
            case TYPING_CHAT -> tickTypingChat(level, danny, target, s);
            case PHASE2_TRANSITION -> tickPhase2Transition(level, danny, target, s);
            case MACE_LEAP_WINDUP -> tickMaceLeapWindup(level, danny, target, s);
            case MACE_LEAP_AIR -> tickMaceLeapAir(level, danny, target, s);
            case MACE_SLAM_RECOVERY -> tickMaceSlamRecovery(level, danny, target, s);
        }

        s.stateTicks++;
    }

    private static void tickEquipping(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.setSprinting(false);
        danny.getNavigation().stop();
        // Head tracks you smoothly; torso stays planted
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

    private static void tickNeutralPace(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        ensureSwordInHand(danny);
        lookHeadAt(danny, target, HEAD_TURN_NORMAL, PITCH_TURN_SPEED);

        double dist = danny.distanceTo(target);

        boolean p2 = s.phase >= 2;

        // If the player is far enough away, occasionally pause to drop trash talk or disbelief
        if (maybeStartTypingChat(level, danny, target, s, dist, p2 ? 0.015F : 0.03F)) {
            return;
        }

        Vec3 toPlayer = flatDir(danny.position(), target.position());
        Vec3 strafe = new Vec3(-toPlayer.z, 0.0, toPlayer.x).scale(s.strafeDir);

        // Phase 2 closes tighter and pressures more aggressively instead of passively circling
        double radial = 0.0;
        if (dist > (p2 ? 6.0 : 7.5)) radial = p2 ? 1.0 : 0.85;
        else if (dist < (p2 ? 3.5 : 4.5)) radial = p2 ? -0.45 : -0.65;

        Vec3 moveDir = toPlayer.scale(radial).add(strafe.scale(0.85));
        if (moveDir.lengthSqr() > 0.001) {
            moveDir = moveDir.normalize();
            boolean sprint = dist > (p2 ? 6.2 : 8.5) && !danny.isInWater();
            danny.setSprinting(sprint);
            double walkSpd = p2 ? P2_NEUTRAL_SPEED : 0.25;
            double sprintSpd = p2 ? 0.39 : 0.34;
            steerHorizontal(danny, moveDir, sprint ? sprintSpd : walkSpd);
            if (!danny.isInWater() && danny.onGround()
                    && (danny.horizontalCollision || (sprint && s.stateTicks % (p2 ? 11 : 13) == 0))) {
                jumpWithBoost(danny, moveDir, p2 ? 0.10 : 0.08);
            }
        }

        if (s.stateTicks >= s.neutralDuration) {
            if (p2 && tryStartMaceLeap(level, danny, target, s, dist, 0.50F)) {
                return;
            }
            // Occasionally surprise a careless player straight out of neutral with an Attack Dash
            if (s.dashCooldown <= 0 && dist <= 14.0 && dist >= 4.0
                    && level.random.nextFloat() < (p2 ? 0.28F : 0.16F)) {
                startDashWindup(level, danny, target, s, DashType.ATTACK);
            } else {
                s.gapsEatenThisChain = 0;
                s.enter(State.COMBO_ATTACK);
            }
        }
    }

    private static void tickComboAttack(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        ensureSwordInHand(danny);
        boolean p2 = s.phase >= 2;
        lookHeadAt(danny, target, p2 ? 42.0F : HEAD_TURN_FAST, PITCH_TURN_SPEED);

        double dist = danny.distanceTo(target);
        boolean canSee = danny.hasLineOfSight(target);

        if (canSee) {
            danny.getNavigation().stop();
            Vec3 dir = flatDir(danny.position(), target.position());
            boolean sprint = s.sprintResetTicks <= 0 && !danny.isInWater();
            danny.setSprinting(sprint);
            if (dist > (p2 ? 1.55 : 1.75)) {
                turnBodyToward(danny, dir, p2 ? 16.0F : BODY_RUN_TURN_SPEED);
                double speed = sprint ? (p2 ? P2_SPRINT_SPEED : 0.39) : (p2 ? 0.26 : 0.22);
                steerHorizontal(danny, dir, speed);
                if (!danny.isInWater() && danny.onGround()
                        && (danny.horizontalCollision || (sprint && dist > 2.6 && s.stateTicks % (p2 ? 10 : 11) == 0))) {
                    jumpWithBoost(danny, dir, p2 ? 0.13 : 0.11);
                }
            } else if (p2) {
                // Tight micro-strafe in close range so combos stay sticky instead of awkward stalemates
                Vec3 strafe = new Vec3(-dir.z, 0.0, dir.x).scale(s.strafeDir);
                steerHorizontal(danny, strafe, 0.22);
                if (s.stateTicks % 18 == 0) {
                    s.strafeDir = -s.strafeDir;
                }
            }
        } else {
            // Fall back to pathfinding when a wall blocks line of sight
            danny.setSprinting(!danny.isInWater());
            if (s.stateTicks % 5 == 0) {
                danny.getNavigation().moveTo(target, p2 ? 1.48 : 1.35);
            }
        }

        // In Phase 2, running out of melee triggers Mace-Sword Play right onto your head
        if (p2 && dist >= 7.5 && dist <= MACE_MAX_DIST && canSee && !danny.isInWater()
                && tryStartMaceLeap(level, danny, target, s, dist, dist > 11.5 ? 0.72F : 0.08F)) {
            return;
        }

        // If the player ran way off, consider closing with Attack Dash
        if (s.dashCooldown <= 0 && dist > (p2 ? 13.0 : 15.0) && canSee && !danny.isInWater()) {
            startDashWindup(level, danny, target, s, DashType.ATTACK);
            return;
        }

        // Combo swing check
        double reach = p2 ? P2_REACH_MELEE : REACH_MELEE;
        if (dist <= reach && canSee && s.attackCooldown <= 0) {
            danny.swing(InteractionHand.MAIN_HAND);
            float dmg = p2 ? P2_COMBO_DAMAGE : COMBO_DAMAGE;
            // Phase 2 uses tighter knockback so targets stay trapped inside his combo range
            double hKb = p2 ? 0.42 : 0.55;
            double vKb = p2 ? 0.30 : 0.28;
            boolean blocked = performSwing(level, danny, target, dmg, hKb, vKb);

            if (blocked) {
                onComboBlockedPlaceholder(level, danny, target);
                if (p2) {
                    float roll = level.random.nextFloat();
                    if (roll < P2_COMBO_SHIELD_STUN_CHANCE) {
                        // Shield shattered mid-combo — stay glued on the player and keep swinging!
                        disablePlayerShield(level, target, P2_COMBO_SHIELD_STUN_TICKS, 0.85F);
                        if (target.isAlive()) {
                            Vec3 push = flatDir(danny.position(), target.position());
                            target.setDeltaMovement(push.x * 0.45, 0.14, push.z * 0.45);
                            target.connection.send(new ClientboundSetEntityMotionPacket(target));
                        }
                        s.attackCooldown = 7;
                        s.sprintResetTicks = 1;
                        return;
                    } else if (roll < P2_COMBO_SHIELD_STUN_CHANCE + P2_COMBO_SHRUG_BLOCK_CHANCE) {
                        // Shrugs off the block without retreating — blocking is no longer a free reset!
                        s.strafeDir = -s.strafeDir;
                        s.attackCooldown = 9;
                        s.sprintResetTicks = 2;
                        return;
                    }
                    // Remaining ~30%: rare short retreat window
                    enterRetreatToGap(level, danny, s, true);
                    return;
                }
                // Phase 1 silent "stun" — no visible particles/indicator, stops mid-combo and runs to gap
                enterRetreatToGap(level, danny, s, true);
                return;
            }

            onComboHitLandedPlaceholder(level, danny, target);
            if (p2) {
                s.attackCooldown = 8 + level.random.nextInt(2);
                s.sprintResetTicks = 1;
                if (s.stateTicks % 20 == 0) {
                    s.strafeDir = -s.strafeDir;
                }
            } else {
                s.attackCooldown = 10 + level.random.nextInt(4);
                s.sprintResetTicks = 2; // subtle W-tap rhythm
            }
        }

        // Anti-stall reset into Mace Leap, Attack Dash, or brief neutral beat
        int stallLimit = p2 ? 115 : 180;
        if (s.stateTicks > stallLimit) {
            if (p2 && tryStartMaceLeap(level, danny, target, s, dist, 0.70F)) {
                return;
            }
            if (s.dashCooldown <= 0 && dist <= 13.0 && !danny.isInWater()) {
                startDashWindup(level, danny, target, s, DashType.ATTACK);
            } else {
                enterNeutral(level, s);
            }
        }
    }

    private static void tickRetreatToGap(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        ensureSwordInHand(danny);

        // Brief silent vulnerability pause right after his combo got blocked (stopped mid-sentence)
        if (s.silentStunTicks > 0) {
            s.silentStunTicks--;
            danny.setSprinting(false);
            lookHeadAt(danny, target, HEAD_TURN_NORMAL, PITCH_TURN_SPEED);
            return;
        }

        double dist = danny.distanceTo(target);
        boolean canSee = danny.hasLineOfSight(target);
        float hpFrac = danny.getHealth() / danny.getMaxHealth();
        boolean lowHp = hpFrac <= LOW_HP_FRACTION;

        boolean p2 = s.phase >= 2;

        // Turn back briefly to try landing counter-hits and stop the player from chaining hits
        if (s.turnBackTicks > 0) {
            s.turnBackTicks--;
            lookHeadAt(danny, target, p2 ? 42.0F : HEAD_TURN_FAST, PITCH_TURN_SPEED);
            danny.setSprinting(false);
            double reach = p2 ? P2_REACH_MELEE : REACH_MELEE;
            if (dist <= reach && canSee && s.attackCooldown <= 0) {
                danny.swing(InteractionHand.MAIN_HAND);
                float dmg = p2 ? P2_COUNTER_DAMAGE : COUNTER_DAMAGE;
                boolean blocked = performSwing(level, danny, target, dmg, 0.72, 0.30);
                s.attackCooldown = p2 ? 8 : 10;
                if (blocked && p2 && level.random.nextFloat() < P2_COMBO_SHIELD_STUN_CHANCE) {
                    disablePlayerShield(level, target, P2_COMBO_SHIELD_STUN_TICKS, 0.85F);
                    s.turnBackTicks = 0;
                    s.gapsEatenThisChain = 0;
                    s.enter(State.COMBO_ATTACK);
                    return;
                }
                if (!blocked) {
                    s.counterHitsLanded++;
                    int neededCounters = (p2 && !lowHp) ? 1 : 2;
                    if (s.counterHitsLanded >= neededCounters) {
                        s.turnBackTicks = 0;
                        s.gapsEatenThisChain = 0;
                        s.enter(State.COMBO_ATTACK);
                        return;
                    }
                }
                // After taking a swipe, turn back to running
                s.turnBackTicks = Math.min(s.turnBackTicks, 4);
            }
            return;
        }

        // Far enough away to briefly stop and talk trash / react in disbelief
        if (maybeStartTypingChat(level, danny, target, s, dist, p2 ? (lowHp ? 0.03F : 0.012F) : (lowHp ? 0.06F : 0.025F))) {
            return;
        }

        // Sprint-jump away with a subtle weave so movement feels human
        Vec3 away = flatDir(target.position(), danny.position());
        Vec3 perp = new Vec3(-away.z, 0.0, away.x);
        double weave = Math.sin((s.stateTicks + s.weaveSeed) * 0.14) * 0.38;
        Vec3 runDir = away.add(perp.scale(weave)).normalize();

        turnBodyToward(danny, runDir, p2 ? 15.0F : BODY_RUN_TURN_SPEED);
        lookHeadAlongDirection(danny, runDir, HEAD_TURN_NORMAL, 0.0F);
        boolean sprint = !danny.isInWater();
        danny.setSprinting(sprint);
        steerHorizontal(danny, runDir, sprint ? (p2 ? P2_RETREAT_SPEED : 0.385) : 0.24);
        if (sprint && danny.onGround() && (danny.horizontalCollision || s.stateTicks % (p2 ? 10 : 11) == 0)) {
            jumpWithBoost(danny, runDir, p2 ? 0.12 : 0.11);
        }

        // Occasionally turn back to swing if the player is right on his heels
        if (dist <= 4.7 && canSee && s.counterCheckCooldown <= 0) {
            float chance = s.hitsTakenInRetreat > 0 ? 0.32F : 0.08F;
            if (level.random.nextFloat() < chance) {
                s.turnBackTicks = 15;
                s.counterCheckCooldown = 22 + level.random.nextInt(14);
                return;
            }
        }

        // If he got enough room and still has golden apples, start eating one
        boolean needsHeal = hpFrac < 0.92F;
        boolean wantsAbsorption = danny.getAbsorptionAmount() <= 0.0F && level.random.nextFloat() < 0.03F;
        if (s.gapplesLeft > 0 && s.eatCooldown <= 0 && dist >= GAP_START_DIST && s.stateTicks >= 16
                && (needsHeal || wantsAbsorption)) {
            startEatingGap(danny, s);
            return;
        }

        // If he hasn't landed 2 counter-hits after retreating long enough, unleash his Dash ultimate
        boolean dashTrigger = s.stateTicks >= s.retreatDashThreshold
                || (s.gapplesLeft <= 0 && s.stateTicks >= 45)
                || (s.hitsTakenInRetreat >= 3 && s.stateTicks >= 28);
        if (dashTrigger && !danny.isInWater()) {
            if (p2 && !lowHp && tryStartMaceLeap(level, danny, target, s, dist, 0.48F)) {
                return;
            }
            if (s.dashCooldown <= 0) {
                // When low HP, prefer escaping further so he can double/triple-gap
                float attackChance = lowHp ? 0.22F : (dist < 4.8 ? 0.55F : (p2 ? 0.58F : 0.40F));
                DashType chosen = level.random.nextFloat() < attackChance ? DashType.ATTACK : DashType.ESCAPE;
                startDashWindup(level, danny, target, s, chosen);
            }
        }
    }

    private static void startEatingGap(D4nnyEntity danny, CombatSession s) {
        equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.GOLDEN_APPLE));
        danny.startUsingItem(InteractionHand.MAIN_HAND);
        s.eatTicks = 0;
        s.eatPauseTicks = 0;
        s.hitsTakenWhileEating = 0;
        s.enter(State.EATING_GAP);
    }

    private static void tickEatingGap(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        // Keep retreating slower while eating (like walking backwards while holding right-click)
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

        // Short human pause between chained golden apples when low HP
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

        // If player rushes in and lands a hit mid-eat, cancel to fight back or dash!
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

        int eatDuration = s.phase >= 2 ? P2_EAT_DURATION_TICKS : EAT_DURATION_TICKS;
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

            // Multi-gap when getting close to losing a lot of HP and safely far enough away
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

            if (lowHp && maybeStartTypingChat(level, danny, target, s, dist, 0.35F)) {
                return;
            }

            if (s.phase >= 2 && !danny.isInWater() && dist >= MACE_MIN_DIST && dist <= 22.0
                    && tryStartMaceLeap(level, danny, target, s, dist, lowHp ? 0.35F : 0.65F)) {
                return;
            }
            if (s.dashCooldown <= 0 && !danny.isInWater() && dist < 9.0) {
                float attackChance = lowHp ? 0.25F : 0.50F;
                DashType chosen = level.random.nextFloat() < attackChance ? DashType.ATTACK : DashType.ESCAPE;
                startDashWindup(level, danny, target, s, chosen);
            } else if (lowHp && s.gapplesLeft > 0) {
                enterRetreatToGap(level, danny, s, false);
            } else {
                enterNeutral(level, s);
            }
        }
    }

    private static void startDashWindup(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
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
        int windupDuration = isAttack ? 14 : 8; // readable ~0.7s telegraph so player can raise shield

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

        // Slight early steering so it hits sharply, then commits so skilled players can sidestep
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

            // Guarantee the ultimate impact registers cleanly regardless of prior hit i-frames
            target.invulnerableTime = 0;
            float dashDmg = s.phase >= 2 ? P2_ATTACK_DASH_DAMAGE : ATTACK_DASH_DAMAGE;
            boolean blocked = performSwing(level, danny, target, dashDmg, 0.0, 0.0);

            Vec3 launchDir = flatDir(danny.position(), target.position());
            if (blocked) {
                // Shield absorbs the launch, but gets stunned/disabled so D4nny gains the upper hand
                target.getCooldowns().addCooldown(Items.SHIELD, SHIELD_STUN_TICKS);
                target.stopUsingItem();
                level.broadcastEntityEvent(target, (byte) 30);
                playSound(level, target.position(), "item.shield.break", SoundSource.PLAYERS, 1.2F, 0.9F);

                target.setDeltaMovement(launchDir.x * 0.65, 0.16, launchDir.z * 0.65);
                target.connection.send(new ClientboundSetEntityMotionPacket(target));

                // Small beat then straight into combo pressure while player's shield is dead
                s.attackCooldown = 10;
                s.dashCooldown = 120 + level.random.nextInt(40);
                s.enter(State.COMBO_ATTACK);
                return;
            } else {
                // Unblocked Attack Dash: normal sword damage + massive launch (fall damage risk!)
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

    // ===== Phase 2 Transition (helmet break, slow look down, shockwave aura, dialogue) =====

    private static void beginPhase2Transition(ServerLevel level, D4nnyEntity danny, CombatSession s) {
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
        s.fallImmuneTicks = P2_TRANSITION_END_TICK + 10;
        s.gapplesLeft = PHASE2_GOLDEN_APPLES;

        danny.getPersistentData().putInt(PHASE_NBT, 2);
        danny.getPersistentData().putInt(GAPPLES_NBT, PHASE2_GOLDEN_APPLES);

        danny.stopUsingItem();
        danny.clearFire();
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setSwimming(false);
        danny.setShiftKeyDown(false);
        danny.resetFallDistance();
        danny.removeAllEffects();
        applyPhase2MaxHealth(danny);
        danny.setHealth(danny.getMaxHealth());
        danny.setAbsorptionAmount(0.0F);
        ensureSwordInHand(danny);

        // Lock torso facing toward the player before slowly bowing his head downward
        ServerPlayer target = level.getServer().getPlayerList().getPlayer(s.targetId);
        if (target != null && target.isAlive() && target.level() == level) {
            Vec3 toTarget = flatDir(danny.position(), target.position());
            float yaw = (float) (Math.atan2(toTarget.z, toTarget.x) * (180.0 / Math.PI)) - 90.0F;
            danny.yBodyRot = yaw;
            danny.setYRot(yaw);
            danny.setYHeadRot(yaw);
            s.transitionLockedBodyYaw = yaw;
        } else {
            s.transitionLockedBodyYaw = danny.yBodyRot;
        }

        // Shatter the diamond helmet visually + remove it from HEAD slot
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
        equipNoDrop(danny, EquipmentSlot.HEAD, ItemStack.EMPTY);

        // Loud, low-pitched armor shatter layered for impact
        playSound(level, headPos, "entity.item.break", SoundSource.HOSTILE, 2.0F, 0.42F);
        playSound(level, headPos, "item.shield.break", SoundSource.HOSTILE, 2.0F, 0.48F);
        playSound(level, headPos, "block.anvil.land", SoundSource.HOSTILE, 1.15F, 0.50F);

        // Immediate shockwave pushing mobs and players outward
        spawnPushShockwave(level, danny, P2_BREAK_SHOCKWAVE_RADIUS, P2_BREAK_SHOCKWAVE_PUSH, 0.38);

        danny.setDeltaMovement(0.0, 0.0, 0.0);
        danny.hurtMarked = true;
        s.enter(State.PHASE2_TRANSITION);
    }

    private static void tickPhase2Transition(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setShiftKeyDown(false);
        ensureSwordInHand(danny);

        // Stay planted in place (keep gravity gently pulling down if triggered in mid-air)
        Vec3 curVel = danny.getDeltaMovement();
        double vy = danny.onGround() ? 0.0 : (danny.isInWater() ? 0.04 : Math.max(-0.6, curVel.y - 0.06));
        danny.setDeltaMovement(0.0, vy, 0.0);
        danny.yBodyRot = s.transitionLockedBodyYaw;
        danny.setYRot(s.transitionLockedBodyYaw);

        // Continuous aura push keeping mobs and players away while he's standing still
        applyRepulsionAura(level, danny, P2_AURA_RADIUS, s.stateTicks);

        // Head animation: slowly bow down -> pause -> lift back up to stare straight at the player
        if (s.stateTicks < P2_LOOK_UP_START_TICK) {
            float progress = Mth.clamp(s.stateTicks / 40.0F, 0.0F, 1.0F);
            float maxStep = Mth.lerp(progress, 0.85F, 1.6F);
            danny.setYHeadRot(stepAngle(danny.getYHeadRot(), s.transitionLockedBodyYaw, 3.0F));
            danny.setXRot(stepAngle(danny.getXRot(), 44.0F, maxStep));
        } else {
            double dx = target.getX() - danny.getX();
            double dy = target.getEyeY() - danny.getEyeY();
            double dz = target.getZ() - danny.getZ();
            double horiz = Math.sqrt(dx * dx + dz * dz);
            float targetYaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
            float targetPitch = (float) (-(Math.atan2(dy, horiz) * (180.0 / Math.PI)));
            float ramp = Mth.clamp((s.stateTicks - P2_LOOK_UP_START_TICK) / 16.0F, 0.0F, 1.0F);
            float pitchStep = Mth.lerp(ramp, 2.2F, 6.0F);
            float yawStep = Mth.lerp(ramp, 3.0F, 10.0F);
            danny.setYHeadRot(stepAngle(danny.getYHeadRot(), targetYaw, yawStep));
            danny.setXRot(stepAngle(danny.getXRot(), targetPitch, pitchStep));
            s.transitionLockedBodyYaw = stepAngle(s.transitionLockedBodyYaw, targetYaw, 3.5F);
            danny.yBodyRot = s.transitionLockedBodyYaw;
            danny.setYRot(s.transitionLockedBodyYaw);
        }

        // Tension particles around him while recovering
        if (s.stateTicks % 4 == 0) {
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    danny.getX(), danny.getY() + 1.0, danny.getZ(),
                    2, 0.45, 0.6, 0.45, 0.04);
        }
        if (s.stateTicks >= P2_LOOK_UP_START_TICK && s.stateTicks % 3 == 0) {
            level.sendParticles(ParticleTypes.LARGE_SMOKE,
                    danny.getX(), danny.getY() + 0.5, danny.getZ(),
                    2, 0.35, 0.4, 0.35, 0.03);
        }

        if (!s.p2Line1Sent && s.stateTicks >= P2_LINE_1_TICK) {
            s.p2Line1Sent = true;
            sayLine(level, danny.position(), P2_LINE_1);
        }

        if (!s.p2Line2Sent && s.stateTicks >= P2_LINE_2_TICK) {
            s.p2Line2Sent = true;
            sayLine(level, danny.position(), P2_LINE_2);
            playSound(level, danny.position(), "block.end_portal.spawn", SoundSource.HOSTILE, 0.85F, 0.52F);
        }

        if (s.stateTicks >= P2_TRANSITION_END_TICK) {
            // Final release pulse, grant Phase 2 durability buff, and open aggressively
            spawnPushShockwave(level, danny, 7.5, 1.1, 0.25);
            playSound(level, danny.position(), "entity.player.attack.sweep", SoundSource.HOSTILE, 1.3F, 0.68F);
            applyPhase2Resistance(danny);
            s.maceCooldown = 0;
            s.dashCooldown = 25;

            double dist = danny.distanceTo(target);
            if (!danny.isInWater() && dist >= MACE_MIN_DIST && dist <= MACE_MAX_DIST
                    && tryStartMaceLeap(level, danny, target, s, dist, 1.0F)) {
                return;
            }
            s.enter(State.COMBO_ATTACK);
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

        // Readable swirling edge ring showing the repulsion aura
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

    // ===== Phase 2 Mace-Sword Play (bow-arc ballistic leap + mace slam + sword combo) =====

    private static boolean tryStartMaceLeap(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                            CombatSession s, double dist, float chance) {
        if (s.phase < 2 || s.maceCooldown > 0 || danny.isInWater()) return false;
        if (dist < MACE_MIN_DIST || dist > MACE_MAX_DIST) return false;
        if (level.random.nextFloat() >= chance) return false;

        double desiredClearance = Mth.clamp(3.8 + dist * 0.28, 4.5, 11.0);
        double maxY = Math.max(danny.getY(), target.getY());
        double apexY = computeSafeMaceApex(level, danny.position(), target.position(), maxY + desiredClearance);
        if (apexY - danny.getY() < MACE_MIN_CLEARANCE || apexY - target.getY() < 3.2) {
            return false; // roof/cave too low for a clean ballistic leap
        }

        danny.stopUsingItem();
        ensureSwordInHand(danny);
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setShiftKeyDown(true);

        s.gapsEatenThisChain = 0;
        s.macePeakY = apexY;
        s.maceEquipped = false;
        s.maceCeilingClipped = false;
        s.maceDirectHitApplied = false;
        s.maceSlamPlayed = false;

        playSound(level, danny.position(), "entity.wind_charge.wind_burst", SoundSource.HOSTILE, 1.05F, 1.15F);
        playSound(level, danny.position(), "item.trident.riptide_2", SoundSource.HOSTILE, 0.9F, 1.1F);
        s.enter(State.MACE_LEAP_WINDUP);
        return true;
    }

    private static void tickMaceLeapWindup(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.setSprinting(false);
        danny.setShiftKeyDown(true);
        lookHeadAt(danny, target, 45.0F, PITCH_TURN_SPEED);
        Vec3 dir = flatDir(danny.position(), target.position());
        turnBodyToward(danny, dir, 28.0F);

        level.sendParticles(ParticleTypes.CLOUD,
                danny.getX(), danny.getY() + 0.15, danny.getZ(),
                3, 0.3, 0.08, 0.3, 0.04);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                danny.getX(), danny.getY() + 0.6, danny.getZ(),
                2, 0.3, 0.25, 0.3, 0.06);

        if (s.stateTicks >= MACE_WINDUP_TICKS) {
            double dist = danny.distanceTo(target);
            double desiredClearance = Mth.clamp(3.8 + dist * 0.28, 4.5, 11.0);
            double baseApex = Math.max(danny.getY(), target.getY()) + desiredClearance;
            double apexY = computeSafeMaceApex(level, danny.position(), target.position(), baseApex);
            if (apexY - danny.getY() < MACE_MIN_CLEARANCE) {
                danny.setShiftKeyDown(false);
                s.maceCooldown = 25;
                s.enter(State.COMBO_ATTACK);
                return;
            }

            double dyUp = Math.max(MACE_MIN_CLEARANCE, apexY - danny.getY());
            double dyDown = Math.max(3.2, apexY - target.getY());
            double tUp = Math.sqrt(2.0 * dyUp / MACE_GRAVITY);
            double tDown = Math.sqrt(2.0 * dyDown / MACE_GRAVITY);

            s.maceStartX = danny.getX();
            s.maceStartY = danny.getY();
            s.maceStartZ = danny.getZ();
            s.macePeakY = apexY;
            s.maceUpTicks = tUp;
            s.maceTotalTicks = tUp + tDown;
            s.maceVy0 = Math.sqrt(2.0 * MACE_GRAVITY * dyUp);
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

            playSound(level, danny.position(), "entity.wind_charge.wind_burst", SoundSource.HOSTILE, 1.3F, 0.88F);
            playSound(level, danny.position(), "entity.player.attack.sweep", SoundSource.HOSTILE, 1.15F, 0.72F);
            level.sendParticles(ParticleTypes.CLOUD,
                    danny.getX(), danny.getY() + 0.25, danny.getZ(),
                    10, 0.45, 0.15, 0.45, 0.10);
            s.enter(State.MACE_LEAP_AIR);
        }
    }

    private static void tickMaceLeapAir(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        s.maceAirTicks++;
        danny.setShiftKeyDown(false);
        danny.setSprinting(true);
        danny.resetFallDistance();
        s.fallImmuneTicks = Math.max(s.fallImmuneTicks, 12);
        lookHeadAt(danny, target, 48.0F, 32.0F);
        turnBodyToward(danny, flatDir(danny.position(), target.position()), 24.0F);

        // Whip out the Mace halfway up the bow arc so the player sees the weapon swap overhead
        if (!s.maceEquipped && s.maceAirTicks >= Math.max(3, (int) (s.maceUpTicks * 0.45))) {
            s.maceEquipped = true;
            equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.MACE));
            danny.swing(InteractionHand.MAIN_HAND);
            playSound(level, danny.position(), "item.armor.equip_iron", SoundSource.HOSTILE, 1.1F, 1.35F);
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    danny.getX(), danny.getY() + 1.2, danny.getZ(),
                    8, 0.35, 0.35, 0.35, 0.10);
        }

        // If he clips an overhang while rising, drop straight into the dive instead of sticking to the ceiling
        if (!s.maceCeilingClipped && danny.verticalCollision && s.maceAirTicks > 2 && s.maceAirTicks < s.maceUpTicks) {
            s.maceCeilingClipped = true;
            s.macePeakY = Math.max(danny.getY(), s.maceStartY + 1.0);
            s.maceUpTicks = s.maceAirTicks;
        }

        double remaining = Math.max(1.0, s.maceTotalTicks - s.maceAirTicks);
        // Track player movement along the flight until the last 3 ticks (locks in final dive cleanly)
        if (remaining > 3.0) {
            Vec3 pred = predictTargetPos(s, target, remaining, danny.position());
            s.maceAimX = pred.x;
            s.maceAimZ = pred.z;
        }

        double vy;
        if (s.maceCeilingClipped) {
            double fallTicks = Math.max(1.0, s.maceAirTicks - s.maceUpTicks + 1.0);
            vy = Mth.clamp(-0.14 - fallTicks * MACE_GRAVITY, -1.55, -0.14);
        } else {
            double tNext = s.maceAirTicks + 1.0;
            double yParabolic = s.maceStartY + s.maceVy0 * tNext - 0.5 * MACE_GRAVITY * tNext * tNext;
            vy = Mth.clamp(yParabolic - danny.getY(), -1.55, 1.45);
        }
        double vx = (s.maceAimX - danny.getX()) / remaining;
        double vz = (s.maceAimZ - danny.getZ()) / remaining;
        Vec3 hClamped = clampHorizSpeed(vx, vz, 1.85);
        danny.setDeltaMovement(hClamped.x, vy, hClamped.z);

        // Bow-arc particle trail (sparks intensify during the lethal dive)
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

        // Direct mid-dive Mace smash check
        double dist = danny.distanceTo(target);
        if (diving && !s.maceDirectHitApplied && dist <= MACE_HIT_REACH
                && danny.getY() >= target.getY() - 0.75) {
            applyDirectMaceSmash(level, danny, target, s);
        }

        // Touchdown check
        boolean landed = danny.onGround() || danny.isInWater()
                || s.maceAirTicks >= (int) Math.ceil(s.maceTotalTicks) + 12;
        if (diving && landed) {
            if (!s.maceSlamPlayed) {
                executeMaceGroundSlam(level, danny, target, s);
            }
            danny.resetFallDistance();
            s.fallImmuneTicks = 12;
            s.maceCooldown = MACE_COOLDOWN_MIN_TICKS + level.random.nextInt(MACE_COOLDOWN_VAR_TICKS);
            s.enter(State.MACE_SLAM_RECOVERY);
        }
    }

    private static void applyDirectMaceSmash(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        s.maceDirectHitApplied = true;
        if (!s.maceEquipped) {
            s.maceEquipped = true;
            equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.MACE));
        }

        float fallBlocks = Math.max(4.0F, (float) (s.macePeakY - danny.getY()));
        float rawDmg = Mth.clamp(MACE_BASE_DAMAGE + fallBlocks * MACE_FALL_SCALING, MACE_MIN_DAMAGE, MACE_MAX_DAMAGE);

        danny.swing(InteractionHand.MAIN_HAND);
        target.invulnerableTime = 0;
        boolean blocked = performSwing(level, danny, target, rawDmg, 0.0, 0.0);

        Vec3 knockDir = flatDir(danny.position(), target.position());
        if (blocked) {
            // Mace shatters the shield completely and forces heavy chip damage through the guard
            disablePlayerShield(level, target, MACE_SHIELD_STUN_TICKS, 0.72F);
            target.invulnerableTime = 0;
            target.hurt(level.damageSources().mobAttack(danny), rawDmg * MACE_BLOCKED_CHIP_FACTOR);
            if (target.isAlive()) {
                target.setDeltaMovement(knockDir.x * 0.95, 0.36, knockDir.z * 0.95);
                target.connection.send(new ClientboundSetEntityMotionPacket(target));
            }
        } else if (target.isAlive()) {
            // Keep knockback tight enough so his instant Sword swap can finish the combo
            target.setDeltaMovement(knockDir.x * 0.85, 0.48, knockDir.z * 0.85);
            target.connection.send(new ClientboundSetEntityMotionPacket(target));
        }

        playSound(level, target.position(), "item.mace.smash_air", SoundSource.HOSTILE, 1.4F, 0.88F);
        playSound(level, target.position(), "item.mace.smash_ground_heavy", SoundSource.HOSTILE, 1.5F, 0.85F);
        level.sendParticles(ParticleTypes.CRIT,
                target.getX(), target.getY() + 1.0, target.getZ(),
                22, 0.45, 0.45, 0.45, 0.28);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                target.getX(), target.getY() + 0.9, target.getZ(),
                18, 0.5, 0.45, 0.5, 0.16);
        spawnPushShockwave(level, danny, MACE_AOE_RADIUS + 1.5, 1.15, 0.34);
        s.maceSlamPlayed = true;
    }

    private static void executeMaceGroundSlam(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        s.maceSlamPlayed = true;
        playSound(level, danny.position(), "item.mace.smash_ground_heavy", SoundSource.HOSTILE, 1.6F, 0.82F);
        spawnPushShockwave(level, danny, MACE_AOE_RADIUS + 1.5, 1.25, 0.36);

        // Near-miss AoE splash so stepping a block sideways isn't a free dodge
        if (!s.maceDirectHitApplied && danny.distanceTo(target) <= MACE_AOE_RADIUS) {
            target.invulnerableTime = 0;
            boolean blocked = performSwing(level, danny, target, MACE_AOE_DAMAGE, 0.70, 0.38);
            if (blocked) {
                disablePlayerShield(level, target, MACE_SHIELD_STUN_TICKS / 2, 0.82F);
            }
            level.sendParticles(ParticleTypes.CRIT,
                    target.getX(), target.getY() + 0.9, target.getZ(),
                    10, 0.35, 0.35, 0.35, 0.20);
        }
    }

    private static void tickMaceSlamRecovery(ServerLevel level, D4nnyEntity danny, ServerPlayer target, CombatSession s) {
        danny.setSprinting(false);
        danny.resetFallDistance();
        lookHeadAt(danny, target, 45.0F, PITCH_TURN_SPEED);

        // Swap back to Diamond Sword midway through recovery to chain straight into sword pressure
        if (s.stateTicks == MACE_SWORD_SWAP_TICK) {
            ensureSwordInHand(danny);
            s.maceEquipped = false;
            playSound(level, danny.position(), "item.armor.equip_generic", SoundSource.HOSTILE, 0.9F, 1.25F);
        }

        if (s.stateTicks >= MACE_RECOVERY_TICKS) {
            ensureSwordInHand(danny);
            s.maceEquipped = false;
            s.attackCooldown = 3;
            s.sprintResetTicks = 0;
            s.gapsEatenThisChain = 0;
            s.enter(State.COMBO_ATTACK);
        }
    }

    private static double computeSafeMaceApex(ServerLevel level, Vec3 start, Vec3 end, double desiredApex) {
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

    private static Vec3 predictTargetPos(CombatSession s, ServerPlayer target, double flightTicks, Vec3 origin) {
        double leadX = target.getX() + s.targetHorizVel.x * flightTicks * MACE_LEAD_FACTOR;
        double leadZ = target.getZ() + s.targetHorizVel.z * flightTicks * MACE_LEAD_FACTOR;
        double dx = leadX - origin.x;
        double dz = leadZ - origin.z;
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist > MACE_MAX_DIST + 2.0) {
            double scale = (MACE_MAX_DIST + 2.0) / dist;
            leadX = origin.x + dx * scale;
            leadZ = origin.z + dz * scale;
        }
        return new Vec3(leadX, target.getY(), leadZ);
    }

    private static void updateTargetVelocity(CombatSession s, ServerPlayer target) {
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
            // Reset smoothly after teleport / pearl / respawn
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

    private static Vec3 clampHorizSpeed(double vx, double vz, double maxSpeed) {
        double spd = Math.sqrt(vx * vx + vz * vz);
        if (spd > maxSpeed && spd > 0.0001) {
            double s = maxSpeed / spd;
            return new Vec3(vx * s, 0.0, vz * s);
        }
        return new Vec3(vx, 0.0, vz);
    }

    private static void disablePlayerShield(ServerLevel level, ServerPlayer target, int ticks, float pitch) {
        target.getCooldowns().addCooldown(Items.SHIELD, ticks);
        target.stopUsingItem();
        level.broadcastEntityEvent(target, (byte) 30);
        playSound(level, target.position(), "item.shield.break", SoundSource.PLAYERS, 1.3F, pitch);
    }

    private static void spawnPushShockwave(ServerLevel level, D4nnyEntity danny, double radius,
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

    /** Adds a permanent +20 HP (second row of hearts) modifier once; returns true only if newly added. */
    private static boolean applyPhase2MaxHealth(D4nnyEntity danny) {
        AttributeInstance maxHp = danny.getAttribute(Attributes.MAX_HEALTH);
        if (maxHp == null || maxHp.hasModifier(P2_EXTRA_HEALTH_ID)) {
            return false;
        }
        maxHp.addPermanentModifier(new AttributeModifier(
                P2_EXTRA_HEALTH_ID,
                P2_EXTRA_HEALTH,
                AttributeModifier.Operation.ADD_VALUE
        ));
        return true;
    }

    private static void applyPhase2Resistance(D4nnyEntity danny) {
        danny.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 200, 0, true, false, false));
    }

    // ===== Water Exit (Dolphin's Grace swim out + occasional dash out) =====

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

        // Swim normally inside the water with Dolphin's Grace speed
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

        // Climb onto dry shoreline block when pressing up against the bank
        if (danny.horizontalCollision && s.shoreTarget != null) {
            Vec3 cur = danny.getDeltaMovement();
            danny.setDeltaMovement(cur.x + swimDir.x * 0.16, 0.42, cur.z + swimDir.z * 0.16);
            danny.setOnGround(false);
        }

        // Occasionally dash out of the water if stuck swimming for a bit or taking hits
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

    // ===== Mid-Fight Trash Talk / Disbelief Typing =====

    private static boolean maybeStartTypingChat(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
                                                CombatSession s, double dist, float baseChance) {
        if (danny.isInWater() || dist < CHAT_SAFE_DIST || s.chatCooldown > 0) return false;

        boolean disbelief = (danny.getHealth() / danny.getMaxHealth()) <= LOW_HP_FRACTION;
        float chance = (disbelief && !s.sentFirstLowHpChat) ? 0.85F : baseChance;
        if (level.random.nextFloat() >= chance) return false;

        startTypingChat(level, danny, s, disbelief);
        return true;
    }

    private static void startTypingChat(ServerLevel level, D4nnyEntity danny, CombatSession s, boolean disbelief) {
        String[] pool = (s.phase >= 2)
                ? (disbelief ? P2_LOW_HP_LINES : P2_TRASH_TALK_LINES)
                : (disbelief ? DISBELIEF_LINES : TRASH_TALK_LINES);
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
        // Longer lines take slightly longer to type, like a real tilted player standing still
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

        // Body stays dead still; only his head tracks you while typing
        lookHeadAt(danny, target, HEAD_TURN_NORMAL, PITCH_TURN_SPEED);

        double dist = danny.distanceTo(target);
        if (!s.chatSent && (s.hitsTakenWhileTyping >= 1 || dist < CHAT_ABORT_DIST)) {
            // Player rushed him mid-type — abort message and fight back!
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

    // ===== Transition Helpers =====

    private static void enterNeutral(ServerLevel level, CombatSession s) {
        s.gapsEatenThisChain = 0;
        s.eatPauseTicks = 0;
        s.neutralDuration = (s.phase >= 2 ? 12 + level.random.nextInt(10) : 22 + level.random.nextInt(22));
        s.strafeDir = level.random.nextBoolean() ? 1 : -1;
        s.enter(State.NEUTRAL_PACE);
    }

    private static void enterRetreatToGap(ServerLevel level, D4nnyEntity danny, CombatSession s, boolean fromShieldBlock) {
        boolean p2 = s.phase >= 2;
        s.silentStunTicks = fromShieldBlock ? (p2 ? 3 : 6) : 0;
        s.counterHitsLanded = 0;
        s.counterCheckCooldown = fromShieldBlock ? (p2 ? 12 : 18) : (p2 ? 7 : 10);
        s.turnBackTicks = 0;
        s.hitsTakenInRetreat = 0;
        s.gapsEatenThisChain = 0;
        s.eatPauseTicks = 0;
        s.retreatDashThreshold = p2 ? (50 + level.random.nextInt(24)) : (70 + level.random.nextInt(32));
        s.weaveSeed = level.random.nextInt(1000);
        danny.getNavigation().stop();
        s.enter(State.RETREAT_TO_GAP);
    }

    // ===== Placeholders for future polish / Phase 2 hooks =====

    @SuppressWarnings("unused")
    private static void onComboHitLandedPlaceholder(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        // Placeholder: add stone wall traps, strafe resets, or combo sound variations here later
    }

    @SuppressWarnings("unused")
    private static void onComboBlockedPlaceholder(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        // Placeholder: silent stun by design — hook for future AI learning / dialogue reactions
    }

    // ===== Low-level Attack, Equipment, Movement, Rotation & Audio Helpers =====

    private static boolean performSwing(ServerLevel level, D4nnyEntity danny, ServerPlayer target,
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

    private static void steerHorizontal(D4nnyEntity danny, Vec3 dir, double targetSpeed) {
        // Preserve natural knockback briefly right after D4nny takes a hit
        if (danny.hurtTime > 4) return;
        Vec3 cur = danny.getDeltaMovement();
        double lerp = danny.isInWater() ? 0.24 : (danny.onGround() ? 0.42 : 0.18);
        double speed = danny.isInWater() ? Math.min(targetSpeed, WATER_SWIM_SPEED) : targetSpeed;
        double nx = Mth.lerp(lerp, cur.x, dir.x * speed);
        double nz = Mth.lerp(lerp, cur.z, dir.z * speed);
        danny.setDeltaMovement(nx, cur.y, nz);
    }

    private static void jumpWithBoost(D4nnyEntity danny, Vec3 dir, double extraForward) {
        if (danny.isInWater()) return;
        Vec3 cur = danny.getDeltaMovement();
        danny.setDeltaMovement(cur.x + dir.x * extraForward, 0.42, cur.z + dir.z * extraForward);
        danny.setOnGround(false);
    }

    private static void ensureSwordInHand(D4nnyEntity danny) {
        if (!danny.getItemBySlot(EquipmentSlot.MAINHAND).is(Items.DIAMOND_SWORD)) {
            equipNoDrop(danny, EquipmentSlot.MAINHAND, createSword());
        }
    }

    private static void equipNoDrop(D4nnyEntity danny, EquipmentSlot slot, ItemStack stack) {
        danny.setItemSlot(slot, stack);
        danny.setDropChance(slot, 0.0F);
    }

    private static ItemStack createSword() {
        return new ItemStack(Items.DIAMOND_SWORD);
    }

    private static ItemStack createArmorPiece(EquipmentSlot slot) {
        return switch (slot) {
            case FEET -> new ItemStack(Items.DIAMOND_BOOTS);
            case LEGS -> new ItemStack(Items.DIAMOND_LEGGINGS);
            case CHEST -> new ItemStack(Items.DIAMOND_CHESTPLATE);
            case HEAD -> new ItemStack(Items.DIAMOND_HELMET);
            default -> ItemStack.EMPTY;
        };
    }

    private static Vec3 flatDir(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.0001) return new Vec3(0.0, 0.0, 1.0);
        return new Vec3(dx / len, 0.0, dz / len);
    }

    /** Moves ONLY his head toward the target; body stays still unless the target wraps past his shoulder angle. */
    private static void lookHeadAt(D4nnyEntity danny, Entity target, float maxHeadStep, float maxPitchStep) {
        double dx = target.getX() - danny.getX();
        double dy = target.getEyeY() - danny.getEyeY();
        double dz = target.getZ() - danny.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float targetYaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float targetPitch = (float) (-(Math.atan2(dy, horiz) * (180.0 / Math.PI)));

        float nextHead = stepAngle(danny.getYHeadRot(), targetYaw, maxHeadStep);
        float nextPitch = stepAngle(danny.getXRot(), targetPitch, maxPitchStep);
        danny.setYHeadRot(nextHead);
        danny.setXRot(nextPitch);

        // Keep torso untouched while the target stays in front; only gently pivot if they wrap behind him
        float twist = wrapDeg(nextHead - danny.yBodyRot);
        if (Math.abs(twist) > MAX_HEAD_TWIST_DEG) {
            float needed = danny.yBodyRot + Math.copySign(Math.abs(twist) - MAX_HEAD_TWIST_DEG, twist);
            float nextBody = stepAngle(danny.yBodyRot, needed, BODY_FOLLOW_SPEED);
            danny.yBodyRot = nextBody;
            danny.setYRot(nextBody);
        }
    }

    private static void lookHeadAlongDirection(D4nnyEntity danny, Vec3 dir, float maxHeadStep, float targetPitch) {
        float targetYaw = (float) (Math.atan2(dir.z, dir.x) * (180.0 / Math.PI)) - 90.0F;
        danny.setYHeadRot(stepAngle(danny.getYHeadRot(), targetYaw, maxHeadStep));
        danny.setXRot(stepAngle(danny.getXRot(), targetPitch, PITCH_TURN_SPEED));
    }

    private static void turnBodyToward(D4nnyEntity danny, Vec3 dir, float maxBodyStep) {
        float targetYaw = (float) (Math.atan2(dir.z, dir.x) * (180.0 / Math.PI)) - 90.0F;
        float nextBody = stepAngle(danny.yBodyRot, targetYaw, maxBodyStep);
        danny.yBodyRot = nextBody;
        danny.setYRot(nextBody);
    }

    private static float stepAngle(float current, float target, float maxStep) {
        float diff = wrapDeg(target - current);
        if (Math.abs(diff) <= maxStep) {
            return current + diff;
        }
        return current + Math.copySign(maxStep, diff);
    }

    private static float wrapDeg(float angle) {
        float a = angle % 360.0F;
        if (a >= 180.0F) a -= 360.0F;
        if (a < -180.0F) a += 360.0F;
        return a;
    }

    private static void sayLine(ServerLevel level, Vec3 pos, String message) {
        Component text = Component.literal("<D4nny_> " + message);
        double maxDistSqr = FX_RADIUS * FX_RADIUS;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(pos) <= maxDistSqr) {
                player.sendSystemMessage(text);
            }
        }
    }

    private static void playSound(ServerLevel level, Vec3 pos, String soundId, SoundSource source,
                                  float volume, float pitch) {
        SoundEvent sound = BuiltInRegistries.SOUND_EVENT.get(ResourceLocation.withDefaultNamespace(soundId));
        if (sound != null) {
            level.playSound(null, pos.x, pos.y, pos.z, sound, source, volume, pitch);
        }
    }
}