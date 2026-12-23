package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class Ryl3yCombatAI {

    // ===== NBT & Projectile Tags =====
    public static final String IN_FIGHT_NBT = "ryl3y_in_fight";
    public static final String PHASE_NBT = "ryl3y_phase";
    private static final String TAG_RYL3Y_ARROW = "d4nny_ryl3y_arrow";
    private static final String TAG_CLONE_ARROW = "d4nny_ryl3y_clone_arrow";
    private static final String TAG_ARROW_OWNER = "d4nny_ryl3y_arrow_owner";

    // ===== Easily Tunable Combat Stats (20 ticks = 1.0s) =====
    private static final float PHASE2_TRIGGER_HP = 40.0F;      // Shatter chestplate at 50% (20 hearts)
    private static final float PHASE2_HEAL_TO_HP = 50.0F;      // Brief surge up to 25 hearts for Phase 2
    private static final double PHASE1_SPEED = 0.33;
    private static final double PHASE2_SPEED = 0.37;

    private static final double IDEAL_MIN_DIST = 9.5;
    private static final double IDEAL_MAX_DIST = 17.5;
    private static final double ROD_TRIGGER_DIST = 5.2;
    private static final double MELEE_ENTER_DIST = 4.2;
    private static final double MELEE_EXIT_DIST = 6.8;

    private static final int P1_DRAW_TICKS = 22;               // 1.1s draw
    private static final int P1_RECOVER_TICKS = 14;            // 0.7s reset between shots
    private static final int P2_DRAW_TICKS = 17;               // 0.85s draw
    private static final int P2_RECOVER_TICKS = 10;            // 0.5s reset between shots
    private static final int ROD_COOLDOWN_TICKS = 90;          // 4.5s
    private static final int ROD_FLASH_TICKS = 12;             // Briefly shows Fishing Rod in hand
    private static final int MELEE_SWING_COOLDOWN = 15;        // 0.75s
    private static final int BACKDASH_COOLDOWN_TICKS = 110;    // 5.5s (Phase 2)

    // Phase 2 chestplate shatter timing
    private static final int TRANSITION_SHATTER_TICK = 24;
    private static final int TRANSITION_LINE2_TICK = 40;
    private static final int TRANSITION_END_TICK = 48;

    // Phase 2 ghostly white clone volley timing
    private static final int CLONE_COUNT = 5;                  // 5 spectral clones + 1 real Ryl3y_ = 6-point ring
    private static final double VOLLEY_RING_RADIUS = 11.5;
    private static final int VOLLEY_COOLDOWN_TICKS = 170;      // 8.5s between volleys
    private static final int VOLLEY_FIRST_DELAY_TICKS = 34;    // 1.7s into Phase 2
    private static final int VOLLEY_DRAW_END_TICK = 32;        // 1.6s synchronized bow draw
    private static final int VOLLEY_DISMISS_TICK = 52;         // Clones fade out 1.0s after volley
    private static final double FX_RADIUS = 64.0;

    private static final EquipmentSlot[] COMBAT_SLOTS = {
            EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND,
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private enum State {
        BOW_MODE,
        ROD_TRICK,
        MELEE_MODE,
        PHASE2_TRANSITION,
        CLONE_VOLLEY
    }

    private static class CloneShot {
        final UUID cloneId;
        final int fireTick;
        boolean fired = false;

        CloneShot(UUID cloneId, int fireTick) {
            this.cloneId = cloneId;
            this.fireTick = fireTick;
        }
    }

    private static class FightSession {
        final ResourceKey<Level> dimension;
        final UUID ryl3yId;
        UUID targetId;
        int phase = 1;
        State state = State.BOW_MODE;
        boolean pendingPhase2 = false;

        int stateTicks = 0;
        int bowCooldown = 16;
        int drawTicks = 0;
        int shotsFired = 0;
        int strafeDir = 1;
        int strafeSwapTimer = 30;
        int jumpTimer = 28;

        int rodCooldown = 0;
        int meleeCooldown = 0;
        int backdashCooldown = 0;
        int volleyCooldown = VOLLEY_FIRST_DELAY_TICKS;

        boolean realVolleyShotFired = false;
        final List<CloneShot> clones = new ArrayList<>();

        FightSession(ResourceKey<Level> dimension, UUID ryl3yId, UUID targetId) {
            this.dimension = dimension;
            this.ryl3yId = ryl3yId;
            this.targetId = targetId;
        }

        void enter(State next) {
            this.state = next;
            this.stateTicks = 0;
            this.drawTicks = 0;
        }
    }

    private static final Map<UUID, FightSession> SESSIONS = new HashMap<>();
    private static final Map<UUID, UUID> CLONE_OWNERS = new HashMap<>();

    // ===== Public Entry Point (called from BossSummonRituals) =====

    public static void startFight(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target) {
        if (ryl3y == null || !ryl3y.isAlive() || ryl3y.isClone()) return;

        ServerPlayer actualTarget = (target != null && target.isAlive() && target.level() == level && !target.isSpectator())
                ? target
                : findNearestPlayer(level, ryl3y.position(), FX_RADIUS);
        if (actualTarget == null) return;

        ryl3y.setPersistenceRequired();
        ryl3y.setCanPickUpLoot(false);
        ryl3y.getPersistentData().putBoolean(IN_FIGHT_NBT, true);

        int existingPhase = Math.max(1, ryl3y.getPersistentData().getInt(PHASE_NBT));
        ryl3y.getPersistentData().putInt(PHASE_NBT, existingPhase);

        equipForPhase(ryl3y, existingPhase);
        setSpeed(ryl3y, existingPhase >= 2 ? PHASE2_SPEED : PHASE1_SPEED);
        BossCombatCore.setEntranceProtected(ryl3y, false);

        FightSession session = new FightSession(level.dimension(), ryl3y.getUUID(), actualTarget.getUUID());
        session.phase = existingPhase;
        session.strafeDir = level.random.nextBoolean() ? 1 : -1;
        SESSIONS.put(ryl3y.getUUID(), session);
    }

    public static boolean isInFight(Ryl3yEntity ryl3y) {
        return ryl3y != null && !ryl3y.isClone() && SESSIONS.containsKey(ryl3y.getUUID());
    }

    // ===== NeoForge Event Hooks =====

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        SESSIONS.clear();
        CLONE_OWNERS.clear();
    }

    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!(event.getEntity() instanceof Ryl3yEntity ryl3y)) return;

        if (!event.loadedFromDisk()) return;

        // Discard orphaned spectral clones on chunk/world reload
        if (ryl3y.isClone()) {
            ryl3y.discard();
            return;
        }

        if (ryl3y.isAlive()) {
            FakePlayerTabPresence.join(level, FakePlayerTabPresence.RYL3Y, false);
            if (ryl3y.getPersistentData().getBoolean(IN_FIGHT_NBT) && !SESSIONS.containsKey(ryl3y.getUUID())) {
                ServerPlayer nearest = findNearestPlayer(level, ryl3y.position(), FX_RADIUS);
                if (nearest != null) {
                    startFight(level, ryl3y, nearest);
                }
            }
        }
    }

    @SubscribeEvent
    public static void onProjectileImpact(ProjectileImpactEvent event) {
        if (!(event.getProjectile() instanceof AbstractArrow arrow)) return;
        var data = arrow.getPersistentData();
        boolean isRyl3yArrow = data.getBoolean(TAG_RYL3Y_ARROW);
        boolean isCloneArrow = data.getBoolean(TAG_CLONE_ARROW);
        if (!isRyl3yArrow && !isCloneArrow) return;

        // Prevent friendly fire between Ryl3y_ and his own ghostly clones
        if (event.getRayTraceResult() instanceof EntityHitResult ehr && ehr.getEntity() instanceof Ryl3yEntity) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onLivingIncomingDamage(LivingIncomingDamageEvent event) {
        if (event.isCanceled()) return;
        if (!(event.getEntity() instanceof Ryl3yEntity ryl3y)) return;
        if (!(ryl3y.level() instanceof ServerLevel level)) return;
        if (event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return;

        // Clones shatter immediately on any non-boss hit
        if (ryl3y.isClone()) {
            event.setCanceled(true);
            if (!(event.getSource().getEntity() instanceof Ryl3yEntity)) {
                shatterClone(level, ryl3y);
            }
            return;
        }

        FightSession s = SESSIONS.get(ryl3y.getUUID());
        if (s != null && s.state == State.PHASE2_TRANSITION) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onLivingDamagePre(LivingDamageEvent.Pre event) {
        if (!(event.getEntity() instanceof Ryl3yEntity ryl3y)) return;
        if (ryl3y.isClone()) {
            event.setNewDamage(0.0F);
            return;
        }
        if (event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return;

        FightSession s = SESSIONS.get(ryl3y.getUUID());
        if (s == null) return;

        if (s.state == State.PHASE2_TRANSITION) {
            event.setNewDamage(0.0F);
            return;
        }

        // Clamp final post-armor damage so big crits/mace smashes can't skip the chestplate shatter
        if (s.phase == 1 && !s.pendingPhase2) {
            float dmg = event.getNewDamage();
            if (ryl3y.getHealth() - dmg <= PHASE2_TRIGGER_HP) {
                event.setNewDamage(Math.max(0.0F, ryl3y.getHealth() - PHASE2_TRIGGER_HP));
                s.pendingPhase2 = true;
            }
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof Ryl3yEntity ryl3y)) return;
        if (!(ryl3y.level() instanceof ServerLevel level)) return;

        if (ryl3y.isClone()) {
            CLONE_OWNERS.remove(ryl3y.getUUID());
            spawnMistBurst(level, ryl3y.position().add(0.0, 1.0, 0.0), 12);
            return;
        }

        FightSession s = SESSIONS.remove(ryl3y.getUUID());
        if (s != null) {
            dismissAllClones(level, s);
        }
        BossCombatCore.setEntranceProtected(ryl3y, false);

        for (EquipmentSlot slot : COMBAT_SLOTS) {
            ryl3y.setDropChance(slot, 0.0F);
        }

        boolean bypassed = event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY);
        if (bypassed) {
            if (!hasOtherRealRyl3y(level, ryl3y.getUUID())) {
                FakePlayerTabPresence.leave(level, FakePlayerTabPresence.RYL3Y, false);
            }
            return;
        }

        ServerPlayer killer = event.getSource().getEntity() instanceof ServerPlayer sp
                ? sp
                : findNearestPlayer(level, ryl3y.position(), FX_RADIUS);

        sayLine(level, ryl3y.position(), "...fine. take it. don't go near my brother with that.");
        dropUnenchantedTheBow(level, ryl3y, killer);
        spawnVisualLightning(level, ryl3y.position());
        spawnMistBurst(level, ryl3y.position().add(0.0, 1.0, 0.0), 28);

        if (!hasOtherRealRyl3y(level, ryl3y.getUUID())) {
            FakePlayerTabPresence.leave(level, FakePlayerTabPresence.RYL3Y, true);
        }
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (SESSIONS.isEmpty()) return;

        var it = SESSIONS.entrySet().iterator();
        while (it.hasNext()) {
            FightSession s = it.next().getValue();
            if (!s.dimension.equals(level.dimension())) continue;

            Entity entity = level.getEntity(s.ryl3yId);
            if (!(entity instanceof Ryl3yEntity ryl3y) || !ryl3y.isAlive()) {
                dismissAllClones(level, s);
                it.remove();
                continue;
            }

            ServerPlayer target = level.getServer().getPlayerList().getPlayer(s.targetId);
            if (target == null || !target.isAlive() || target.level() != level || target.isSpectator()) {
                target = findNearestPlayer(level, ryl3y.position(), FX_RADIUS);
                if (target == null) {
                    ryl3y.stopUsingItem();
                    dismissAllClones(level, s);
                    ryl3y.getNavigation().stop();
                    continue;
                }
                s.targetId = target.getUUID();
            }

            tickFight(level, ryl3y, target, s);
        }
    }

    // ===== Combat State Machine =====

    private static void tickFight(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        ryl3y.getNavigation().stop();
        if (ryl3y.isInWater()) {
            Vec3 toTarget = BossCombatCore.flatDir(ryl3y.position(), target.position());
            Vec3 vel = ryl3y.getDeltaMovement();
            double vy = ryl3y.horizontalCollision ? 0.36 : Mth.lerp(0.25, vel.y, 0.08);
            ryl3y.setDeltaMovement(vel.x + toTarget.x * 0.08, vy, vel.z + toTarget.z * 0.08);
        }

        if (s.pendingPhase2 && s.phase == 1 && s.state != State.PHASE2_TRANSITION) {
            s.pendingPhase2 = false;
            startPhase2Transition(level, ryl3y, s);
        }

        if (s.rodCooldown > 0) s.rodCooldown--;
        if (s.meleeCooldown > 0) s.meleeCooldown--;
        if (s.backdashCooldown > 0) s.backdashCooldown--;
        if (s.bowCooldown > 0) s.bowCooldown--;
        if (s.phase >= 2 && s.state != State.CLONE_VOLLEY && s.state != State.PHASE2_TRANSITION && s.volleyCooldown > 0) {
            s.volleyCooldown--;
        }

        s.strafeSwapTimer--;
        if (s.strafeSwapTimer <= 0) {
            s.strafeDir = -s.strafeDir;
            s.strafeSwapTimer = 24 + level.random.nextInt(26);
        }

        s.stateTicks++;

        switch (s.state) {
            case BOW_MODE -> tickBowMode(level, ryl3y, target, s);
            case ROD_TRICK -> tickRodTrick(level, ryl3y, target, s);
            case MELEE_MODE -> tickMeleeMode(level, ryl3y, target, s);
            case PHASE2_TRANSITION -> tickPhase2Transition(level, ryl3y, target, s);
            case CLONE_VOLLEY -> tickCloneVolley(level, ryl3y, target, s);
        }
    }

    private static void tickBowMode(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        double dist = ryl3y.distanceTo(target);
        Vec3 toTarget = BossCombatCore.flatDir(ryl3y.position(), target.position());
        Vec3 strafe = new Vec3(-toTarget.z * s.strafeDir, 0.0, toTarget.x * s.strafeDir);

        // Phase 2: launch ghostly white clone volley once ready
        if (s.phase >= 2 && s.volleyCooldown <= 0 && dist <= 32.0) {
            startCloneVolley(level, ryl3y, target, s);
            return;
        }

        // Player rushed in close — rod pop, Phase 2 backdash, or brief Iron Sword punish
        if (dist <= ROD_TRIGGER_DIST && s.rodCooldown <= 0) {
            startRodTrick(level, ryl3y, target, s);
            return;
        }
        if (s.phase >= 2 && dist <= 6.2 && s.backdashCooldown <= 0) {
            performBackdash(level, ryl3y, target, s);
            return;
        }
        if (dist <= MELEE_ENTER_DIST) {
            ryl3y.stopUsingItem();
            BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
            s.enter(State.MELEE_MODE);
            return;
        }

        // Ensure bow is in hand
        if (!ryl3y.getMainHandItem().is(Items.BOW)) {
            BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, createBow(s.phase));
        }

        // Agile strafing + range spacing
        double speed = s.phase >= 2 ? PHASE2_SPEED : PHASE1_SPEED;
        Vec3 moveDir = strafe;
        if (dist < IDEAL_MIN_DIST) {
            moveDir = toTarget.scale(-0.78).add(strafe.scale(0.62)).normalize();
        } else if (dist > IDEAL_MAX_DIST) {
            moveDir = toTarget.scale(0.82).add(strafe.scale(0.45)).normalize();
        }

        double speedScale = ryl3y.isUsingItem() ? 0.62 : 0.92;
        steerHorizontal(ryl3y, moveDir, speed * speedScale);
        lookAtEntity(ryl3y, target);

        s.jumpTimer--;
        if (s.jumpTimer <= 0 && ryl3y.onGround() && !ryl3y.isUsingItem()) {
            jumpWithBoost(ryl3y, moveDir, 0.12);
            s.jumpTimer = 28 + level.random.nextInt(24);
        }

        // Bow draw & shot cycle
        if (s.bowCooldown <= 0 && ryl3y.hasLineOfSight(target) && dist <= 36.0) {
            if (!ryl3y.isUsingItem()) {
                ryl3y.startUsingItem(InteractionHand.MAIN_HAND);
                s.drawTicks = 0;
            }
            s.drawTicks++;
            int requiredDraw = s.phase >= 2 ? P2_DRAW_TICKS : P1_DRAW_TICKS;
            if (s.drawTicks >= requiredDraw) {
                ryl3y.stopUsingItem();
                s.shotsFired++;
                if (s.phase >= 2 && s.shotsFired % 3 == 0) {
                    fireSpreadVolley(level, ryl3y, target);
                } else {
                    fireArrowAtTarget(level, ryl3y, target,
                            s.phase >= 2 ? 5.5 : 4.2,
                            s.phase >= 2 ? 2.75F : 2.5F,
                            s.phase >= 2 ? 1.4F : 2.2F,
                            0.0F,
                            false,
                            s.phase >= 2);
                }
                s.bowCooldown = s.phase >= 2 ? P2_RECOVER_TICKS : P1_RECOVER_TICKS;
                s.drawTicks = 0;
            }
        } else if (ryl3y.isUsingItem() && !ryl3y.hasLineOfSight(target)) {
            ryl3y.stopUsingItem();
            s.drawTicks = 0;
        }
    }

    private static void startRodTrick(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        ryl3y.stopUsingItem();
        s.rodCooldown = ROD_COOLDOWN_TICKS;
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, new ItemStack(Items.FISHING_ROD));
        ryl3y.swing(InteractionHand.MAIN_HAND);
        lookAtEntity(ryl3y, target);

        BossCombatCore.playSound(level, ryl3y.position(), "entity.fishing_bobber.throw", SoundSource.HOSTILE, 1.0F, 1.2F);
        BossCombatCore.playSound(level, target.position(), "entity.fishing_bobber.retrieve", SoundSource.HOSTILE, 0.9F, 1.3F);

        // Quick 1.8.9 rod knock + splash line from Ryl3y_ to target
        Vec3 from = ryl3y.getEyePosition().add(0.0, -0.2, 0.0);
        Vec3 to = target.getEyePosition().add(0.0, -0.35, 0.0);
        for (int i = 1; i <= 7; i++) {
            double f = i / 7.0;
            level.sendParticles(ParticleTypes.CRIT,
                    Mth.lerp(f, from.x, to.x),
                    Mth.lerp(f, from.y, to.y),
                    Mth.lerp(f, from.z, to.z),
                    1, 0.02, 0.02, 0.02, 0.01);
        }

        Vec3 awayFromRyl3y = BossCombatCore.flatDir(ryl3y.position(), target.position());
        target.hurt(level.damageSources().mobAttack(ryl3y), 2.0F);
        target.push(awayFromRyl3y.x * 0.58, 0.34, awayFromRyl3y.z * 0.58);
        syncMotion(target);

        // Hop backward to immediately reclaim bow spacing
        Vec3 backDir = awayFromRyl3y.scale(-1.0);
        ryl3y.setDeltaMovement(backDir.x * 0.55, 0.32, backDir.z * 0.55);
        s.enter(State.ROD_TRICK);
    }

    private static void tickRodTrick(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        Vec3 backDir = BossCombatCore.flatDir(target.position(), ryl3y.position());
        steerHorizontal(ryl3y, backDir, s.phase >= 2 ? PHASE2_SPEED : PHASE1_SPEED);
        lookAtEntity(ryl3y, target);

        if (s.stateTicks >= ROD_FLASH_TICKS) {
            BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, createBow(s.phase));
            s.bowCooldown = 8;
            s.enter(State.BOW_MODE);
        }
    }

    private static void tickMeleeMode(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        double dist = ryl3y.distanceTo(target);
        if (dist >= MELEE_EXIT_DIST) {
            BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, createBow(s.phase));
            s.bowCooldown = 10;
            s.enter(State.BOW_MODE);
            return;
        }
        if (s.phase >= 2 && s.volleyCooldown <= 0) {
            startCloneVolley(level, ryl3y, target, s);
            return;
        }
        if (s.phase >= 2 && s.backdashCooldown <= 0 && dist <= 4.5) {
            performBackdash(level, ryl3y, target, s);
            return;
        }

        Vec3 toTarget = BossCombatCore.flatDir(ryl3y.position(), target.position());
        Vec3 strafe = new Vec3(-toTarget.z * s.strafeDir, 0.0, toTarget.x * s.strafeDir);
        Vec3 dir = dist > 2.6
                ? toTarget.scale(0.65).add(strafe.scale(0.75)).normalize()
                : toTarget.scale(-0.35).add(strafe.scale(0.9)).normalize();

        steerHorizontal(ryl3y, dir, (s.phase >= 2 ? PHASE2_SPEED : PHASE1_SPEED) * 0.96);
        lookAtEntity(ryl3y, target);

        if (dist <= 3.1 && s.meleeCooldown <= 0) {
            s.meleeCooldown = MELEE_SWING_COOLDOWN;
            ryl3y.swing(InteractionHand.MAIN_HAND);
            float dmg = s.phase >= 2 ? 6.0F : 4.5F;
            target.hurt(level.damageSources().mobAttack(ryl3y), dmg);
            target.push(toTarget.x * 0.38, 0.22, toTarget.z * 0.38);
            syncMotion(target);
            BossCombatCore.playSound(level, target.position(), "entity.player.attack.sweep", SoundSource.HOSTILE, 0.9F, 1.05F);
            level.sendParticles(ParticleTypes.SWEEP_ATTACK, target.getX(), target.getY() + 1.0, target.getZ(), 1, 0.1, 0.1, 0.1, 0.0);
        }
    }

    private static void performBackdash(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        ryl3y.stopUsingItem();
        s.backdashCooldown = BACKDASH_COOLDOWN_TICKS;
        Vec3 back = BossCombatCore.flatDir(target.position(), ryl3y.position());
        ryl3y.setDeltaMovement(back.x * 1.15, 0.38, back.z * 1.15);
        BossCombatCore.playSound(level, ryl3y.position(), "entity.wind_charge.wind_burst", SoundSource.HOSTILE, 1.0F, 1.25F);
        level.sendParticles(ParticleTypes.CLOUD, ryl3y.getX(), ryl3y.getY() + 0.5, ryl3y.getZ(), 14, 0.35, 0.35, 0.35, 0.08);
        level.sendParticles(ParticleTypes.END_ROD, ryl3y.getX(), ryl3y.getY() + 0.9, ryl3y.getZ(), 8, 0.3, 0.4, 0.3, 0.06);
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, createBow(s.phase));
        s.bowCooldown = 8;
        s.enter(State.BOW_MODE);
    }

    // ===== Phase 2 Transition: Chestplate Shatter =====

    private static void startPhase2Transition(ServerLevel level, Ryl3yEntity ryl3y, FightSession s) {
        ryl3y.stopUsingItem();
        ryl3y.clearFire();
        ryl3y.setDeltaMovement(0.0, Math.min(0.0, ryl3y.getDeltaMovement().y), 0.0);
        BossCombatCore.setEntranceProtected(ryl3y, true);
        s.enter(State.PHASE2_TRANSITION);

        sayLine(level, ryl3y.position(), "alright... enough playing around.");
        BossCombatCore.playSound(level, ryl3y.position(), "block.anvil.place", SoundSource.HOSTILE, 1.0F, 1.25F);
    }

    private static void tickPhase2Transition(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        ryl3y.setDeltaMovement(0.0, ryl3y.onGround() ? 0.0 : ryl3y.getDeltaMovement().y, 0.0);
        lookAtEntity(ryl3y, target);

        if (s.stateTicks < TRANSITION_SHATTER_TICK) {
            double angle = s.stateTicks * 0.7;
            double rad = 1.2 - (s.stateTicks / (double) TRANSITION_SHATTER_TICK) * 0.6;
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    ryl3y.getX() + Math.cos(angle) * rad, ryl3y.getY() + 1.15,
                    ryl3y.getZ() + Math.sin(angle) * rad, 3, 0.08, 0.15, 0.08, 0.04);
            level.sendParticles(ParticleTypes.CRIT,
                    ryl3y.getX(), ryl3y.getY() + 1.1, ryl3y.getZ(), 2, 0.35, 0.3, 0.35, 0.05);
            return;
        }

        if (s.stateTicks == TRANSITION_SHATTER_TICK) {
            // Shatter the iron chestplate off his torso
            BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.CHEST, ItemStack.EMPTY);
            BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, createBow(2));
            s.phase = 2;
            ryl3y.getPersistentData().putInt(PHASE_NBT, 2);
            setSpeed(ryl3y, PHASE2_SPEED);
            ryl3y.setHealth(Math.max(ryl3y.getHealth(), PHASE2_HEAL_TO_HP));

            Vec3 torso = ryl3y.position().add(0.0, 1.15, 0.0);
            level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.IRON_CHESTPLATE)),
                    torso.x, torso.y, torso.z, 48, 0.45, 0.45, 0.45, 0.28);
            level.sendParticles(ParticleTypes.END_ROD, torso.x, torso.y, torso.z, 26, 0.5, 0.5, 0.5, 0.22);
            level.sendParticles(ParticleTypes.CLOUD, torso.x, torso.y, torso.z, 20, 0.65, 0.4, 0.65, 0.14);

            BossCombatCore.playSound(level, torso, "entity.item.break", SoundSource.HOSTILE, 1.6F, 0.72F);
            BossCombatCore.playSound(level, torso, "block.glass.break", SoundSource.HOSTILE, 1.4F, 0.65F);
            BossCombatCore.playSound(level, torso, "entity.iron_golem.damage", SoundSource.HOSTILE, 1.3F, 0.85F);
            BossCombatCore.playSound(level, torso, "entity.generic.explode", SoundSource.HOSTILE, 0.85F, 1.25F);

            PacketDistributor.sendToPlayersNear(level, null, ryl3y.getX(), ryl3y.getY(), ryl3y.getZ(), FX_RADIUS,
                    new AwakeningFxPayload(AwakeningFxPayload.ACTION_RYL3Y_SPAWN));
            pushNearbyAway(level, ryl3y, 9.0, 1.25);
        }

        if (s.stateTicks == TRANSITION_LINE2_TICK) {
            sayLine(level, ryl3y.position(), "try dodging this.");
        }

        if (s.stateTicks >= TRANSITION_END_TICK) {
            BossCombatCore.setEntranceProtected(ryl3y, false);
            s.volleyCooldown = VOLLEY_FIRST_DELAY_TICKS;
            s.bowCooldown = 16;
            s.enter(State.BOW_MODE);
        }
    }

    // ===== Phase 2 Ghostly White Clone Volley =====

    private static void startCloneVolley(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        ryl3y.stopUsingItem();
        dismissAllClones(level, s);
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, createBow(2));

        int totalPoints = CLONE_COUNT + 1;
        double baseAngle = level.random.nextDouble() * Math.PI * 2.0;
        int realSlot = level.random.nextInt(totalPoints);

        spawnMistBurst(level, ryl3y.position().add(0.0, 1.0, 0.0), 18);
        BossCombatCore.playSound(level, ryl3y.position(), "entity.enderman.teleport", SoundSource.HOSTILE, 1.2F, 1.05F);
        BossCombatCore.playSound(level, target.position(), "block.amethyst_block.chime", SoundSource.HOSTILE, 1.1F, 1.35F);

        for (int i = 0; i < totalPoints; i++) {
            double angle = baseAngle + i * (Math.PI * 2.0 / totalPoints);
            Vec3 spot = findSafeRingSpot(level, target.position(), angle, VOLLEY_RING_RADIUS);

            if (i == realSlot) {
                ryl3y.teleportTo(spot.x, spot.y, spot.z);
                ryl3y.setDeltaMovement(Vec3.ZERO);
                lookAtEntity(ryl3y, target);
                ryl3y.startUsingItem(InteractionHand.MAIN_HAND);
                spawnMistBurst(level, spot.add(0.0, 1.0, 0.0), 14);
            } else {
                Ryl3yEntity clone = ModEntities.RYL3Y.get().create(level);
                if (clone != null) {
                    clone.setClone(true);
                    clone.setPersistenceRequired();
                    clone.setCanPickUpLoot(false);
                    clone.moveTo(spot.x, spot.y, spot.z, 0.0F, 0.0F);
                    BossCombatCore.equipNoDrop(clone, EquipmentSlot.MAINHAND, createBow(2));
                    lookAtEntity(clone, target);
                    level.addFreshEntity(clone);
                    clone.startUsingItem(InteractionHand.MAIN_HAND);

                    CLONE_OWNERS.put(clone.getUUID(), ryl3y.getUUID());
                    int stagger = (i % 4) * 2;
                    s.clones.add(new CloneShot(clone.getUUID(), VOLLEY_DRAW_END_TICK + stagger));
                    spawnMistBurst(level, spot.add(0.0, 1.0, 0.0), 16);
                }
            }
        }

        s.realVolleyShotFired = false;
        s.volleyCooldown = VOLLEY_COOLDOWN_TICKS;
        s.enter(State.CLONE_VOLLEY);
    }

    private static void tickCloneVolley(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target, FightSession s) {
        // Real Ryl3y_ holds his ring position and draws along with his spectral clones
        ryl3y.setDeltaMovement(0.0, ryl3y.onGround() ? 0.0 : ryl3y.getDeltaMovement().y, 0.0);
        lookAtEntity(ryl3y, target);

        if (s.stateTicks < VOLLEY_DRAW_END_TICK) {
            if (!ryl3y.isUsingItem()) ryl3y.startUsingItem(InteractionHand.MAIN_HAND);
            if (s.stateTicks % 5 == 0) {
                level.sendParticles(ParticleTypes.END_ROD,
                        ryl3y.getX(), ryl3y.getY() + 1.1, ryl3y.getZ(), 2, 0.25, 0.4, 0.25, 0.02);
            }
            if (s.stateTicks == 16) {
                BossCombatCore.playSound(level, target.position(), "block.amethyst_block.chime", SoundSource.HOSTILE, 0.9F, 1.65F);
            }
        } else if (!s.realVolleyShotFired) {
            s.realVolleyShotFired = true;
            ryl3y.stopUsingItem();
            fireArrowAtTarget(level, ryl3y, target, 5.5, 2.75F, 1.2F, 0.0F, false, true);
        }

        // Update clones: aim, mist aura, staggered arrow release
        Iterator<CloneShot> cit = s.clones.iterator();
        while (cit.hasNext()) {
            CloneShot cs = cit.next();
            Entity e = level.getEntity(cs.cloneId);
            if (!(e instanceof Ryl3yEntity clone) || !clone.isAlive()) {
                CLONE_OWNERS.remove(cs.cloneId);
                cit.remove();
                continue;
            }

            clone.setDeltaMovement(0.0, clone.onGround() ? 0.0 : clone.getDeltaMovement().y, 0.0);
            lookAtEntity(clone, target);

            if (!cs.fired && s.stateTicks < cs.fireTick) {
                if (!clone.isUsingItem()) clone.startUsingItem(InteractionHand.MAIN_HAND);
                if (s.stateTicks % 4 == 0) {
                    level.sendParticles(ParticleTypes.CLOUD,
                            clone.getX(), clone.getY() + 0.9, clone.getZ(), 1, 0.25, 0.4, 0.25, 0.01);
                    level.sendParticles(ParticleTypes.END_ROD,
                            clone.getX(), clone.getY() + 1.1, clone.getZ(), 1, 0.2, 0.3, 0.2, 0.01);
                }
            } else if (!cs.fired) {
                cs.fired = true;
                clone.stopUsingItem();
                fireArrowAtTarget(level, clone, target, 3.0, 2.25F, 2.4F, 0.0F, true, false);
            }
        }

        if (s.stateTicks >= VOLLEY_DISMISS_TICK) {
            dismissAllClones(level, s);
            s.bowCooldown = P2_RECOVER_TICKS + 6;
            s.enter(State.BOW_MODE);
        }
    }

    private static void shatterClone(ServerLevel level, Ryl3yEntity clone) {
        CLONE_OWNERS.remove(clone.getUUID());
        Vec3 pos = clone.position().add(0.0, 1.0, 0.0);
        BossCombatCore.playSound(level, pos, "block.glass.break", SoundSource.HOSTILE, 0.85F, 1.55F);
        BossCombatCore.playSound(level, pos, "entity.enderman.teleport", SoundSource.HOSTILE, 0.45F, 1.7F);
        spawnMistBurst(level, pos, 20);
        clone.discard();
    }

    private static void dismissAllClones(ServerLevel level, FightSession s) {
        for (CloneShot cs : s.clones) {
            CLONE_OWNERS.remove(cs.cloneId);
            Entity e = level.getEntity(cs.cloneId);
            if (e instanceof Ryl3yEntity clone && clone.isAlive()) {
                spawnMistBurst(level, clone.position().add(0.0, 0.9, 0.0), 12);
                clone.discard();
            }
        }
        s.clones.clear();
    }

    // ===== Arrow Helpers =====

    private static void fireSpreadVolley(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer target) {
        fireArrowAtTarget(level, ryl3y, target, 4.8, 2.65F, 1.5F, -6.5F, false, true);
        fireArrowAtTarget(level, ryl3y, target, 5.5, 2.8F, 1.0F, 0.0F, false, true);
        fireArrowAtTarget(level, ryl3y, target, 4.8, 2.65F, 1.5F, 6.5F, false, true);
    }

    private static void fireArrowAtTarget(ServerLevel level, Ryl3yEntity shooter, ServerPlayer target,
                                          double baseDamage, float velocity, float inaccuracy,
                                          float yawOffsetDeg, boolean fromClone, boolean phase2Crit) {
        Arrow arrow = EntityType.ARROW.create(level);
        if (arrow == null) return;

        arrow.setOwner(shooter);
        arrow.setPos(shooter.getX(), shooter.getEyeY() - 0.1, shooter.getZ());
        arrow.setBaseDamage(baseDamage);
        arrow.setCritArrow(phase2Crit || fromClone);
        arrow.pickup = AbstractArrow.Pickup.DISALLOWED;

        var data = arrow.getPersistentData();
        data.putBoolean(fromClone ? TAG_CLONE_ARROW : TAG_RYL3Y_ARROW, true);
        data.putUUID(TAG_ARROW_OWNER, shooter.getUUID());

        // Gentle velocity lead so strafing remains dodgeable
        double dist = shooter.distanceTo(target);
        double leadTime = Mth.clamp(dist / Math.max(1.0, velocity * 1.4), 0.0, 6.5);
        Vec3 aim = target.position()
                .add(target.getDeltaMovement().x * leadTime * 0.45, target.getBbHeight() * 0.58,
                        target.getDeltaMovement().z * leadTime * 0.45);

        double dx = aim.x - arrow.getX();
        double dy = aim.y - arrow.getY();
        double dz = aim.z - arrow.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);

        if (yawOffsetDeg != 0.0F) {
            double rad = Math.toRadians(yawOffsetDeg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
            double rx = dx * cos - dz * sin;
            double rz = dx * sin + dz * cos;
            dx = rx;
            dz = rz;
        }

        double arcComp = fromClone ? 0.105 : 0.075;
        arrow.shoot(dx, dy + horiz * arcComp, dz, velocity, inaccuracy);
        level.addFreshEntity(arrow);

        shooter.swing(InteractionHand.MAIN_HAND);
        BossCombatCore.playSound(level, shooter.position(), "entity.arrow.shoot", SoundSource.HOSTILE,
                fromClone ? 0.65F : 1.0F,
                fromClone ? (1.25F + level.random.nextFloat() * 0.25F) : (0.95F + level.random.nextFloat() * 0.2F));
    }

    // ===== Equipment, Rewards & Movement Helpers =====

    private static void equipForPhase(Ryl3yEntity ryl3y, int phase) {
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.CHEST,
                phase >= 2 ? ItemStack.EMPTY : new ItemStack(Items.IRON_CHESTPLATE));
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.OFFHAND, ItemStack.EMPTY);
        BossCombatCore.equipNoDrop(ryl3y, EquipmentSlot.MAINHAND, createBow(phase));
    }

    private static ItemStack createBow(int phase) {
        ItemStack bow = new ItemStack(Items.BOW);
        if (phase >= 2) {
            bow.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        }
        return bow;
    }

    private static void dropUnenchantedTheBow(ServerLevel level, Ryl3yEntity ryl3y, ServerPlayer killer) {
        ItemStack reward = new ItemStack(ModItems.THE_BOW.get());
        Vec3 spawnPos = new Vec3(ryl3y.getX(), ryl3y.getEyeY() - 0.2, ryl3y.getZ());
        ItemEntity drop = new ItemEntity(level, spawnPos.x, spawnPos.y, spawnPos.z, reward);

        if (killer != null) {
            Vec3 toPlayer = BossCombatCore.flatDir(ryl3y.position(), killer.position());
            drop.setDeltaMovement(toPlayer.x * 0.34, 0.26, toPlayer.z * 0.34);
        } else {
            drop.setDeltaMovement(0.0, 0.26, 0.0);
        }
        drop.setPickUpDelay(10);
        drop.setInvulnerable(true);
        drop.setUnlimitedLifetime();
        level.addFreshEntity(drop);

        BossCombatCore.playSound(level, spawnPos, "entity.item.pickup", SoundSource.HOSTILE, 0.9F, 0.78F);
    }

    private static Vec3 findSafeRingSpot(ServerLevel level, Vec3 center, double angle, double radius) {
        double tx = center.x + Math.cos(angle) * radius;
        double tz = center.z + Math.sin(angle) * radius;
        int bx = Mth.floor(tx);
        int bz = Mth.floor(tz);
        int baseY = Mth.floor(center.y);

        int[] offsets = {0, 1, -1, 2, -2, 3, -3, 4};
        for (int dy : offsets) {
            BlockPos foot = new BlockPos(bx, baseY + dy, bz);
            BlockState below = level.getBlockState(foot.below());
            BlockState at = level.getBlockState(foot);
            BlockState head = level.getBlockState(foot.above());
            if (below.isFaceSturdy(level, foot.below(), Direction.UP)
                    && at.getCollisionShape(level, foot).isEmpty()
                    && head.getCollisionShape(level, foot.above()).isEmpty()) {
                return new Vec3(bx + 0.5, foot.getY(), bz + 0.5);
            }
        }
        return new Vec3(tx, center.y + 0.5, tz);
    }

    private static void setSpeed(Ryl3yEntity ryl3y, double speed) {
        AttributeInstance attr = ryl3y.getAttribute(Attributes.MOVEMENT_SPEED);
        if (attr != null) attr.setBaseValue(speed);
    }

    private static void steerHorizontal(Ryl3yEntity mob, Vec3 dir, double speed) {
        Vec3 cur = mob.getDeltaMovement();
        mob.setDeltaMovement(
                Mth.lerp(0.35, cur.x, dir.x * speed),
                cur.y,
                Mth.lerp(0.35, cur.z, dir.z * speed)
        );
    }

    private static void jumpWithBoost(Ryl3yEntity mob, Vec3 dir, double boost) {
        Vec3 cur = mob.getDeltaMovement();
        mob.setDeltaMovement(cur.x + dir.x * boost, 0.42, cur.z + dir.z * boost);
    }

    private static void lookAtEntity(Ryl3yEntity mob, Entity target) {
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

    private static void pushNearbyAway(ServerLevel level, Ryl3yEntity source, double radius, double strength) {
        AABB box = source.getBoundingBox().inflate(radius, 4.0, radius);
        for (LivingEntity target : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (target == source || target.isSpectator()) continue;
            if (target instanceof Ryl3yEntity r && r.isClone()) continue;
            double dist = target.distanceTo(source);
            if (dist > radius) continue;
            double falloff = 1.0 - (dist / radius);
            Vec3 dir = BossCombatCore.flatDir(source.position(), target.position());
            target.push(dir.x * strength * falloff, 0.34 + 0.24 * falloff, dir.z * strength * falloff);
            syncMotion(target);
        }
    }

    private static void syncMotion(LivingEntity target) {
        target.hurtMarked = true;
        if (target instanceof ServerPlayer sp) {
            sp.connection.send(new ClientboundSetEntityMotionPacket(sp));
        }
    }

    private static void spawnMistBurst(ServerLevel level, Vec3 pos, int count) {
        level.sendParticles(ParticleTypes.CLOUD, pos.x, pos.y, pos.z, count, 0.35, 0.65, 0.35, 0.06);
        level.sendParticles(ParticleTypes.END_ROD, pos.x, pos.y, pos.z, Math.max(4, count / 2), 0.3, 0.6, 0.3, 0.08);
        level.sendParticles(ParticleTypes.POOF, pos.x, pos.y, pos.z, Math.max(4, count / 2), 0.35, 0.55, 0.35, 0.04);
    }

    private static void spawnVisualLightning(ServerLevel level, Vec3 pos) {
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(pos);
            bolt.setVisualOnly(true);
            level.addFreshEntity(bolt);
        }
    }

    private static boolean hasOtherRealRyl3y(ServerLevel level, UUID excludeId) {
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof Ryl3yEntity r && r.isAlive() && !r.isClone() && !r.getUUID().equals(excludeId)) {
                return true;
            }
        }
        return false;
    }

    private static ServerPlayer findNearestPlayer(ServerLevel level, Vec3 pos, double maxDist) {
        double bestSq = maxDist * maxDist;
        ServerPlayer best = null;
        for (ServerPlayer player : level.players()) {
            if (player.isSpectator() || !player.isAlive()) continue;
            double dSq = player.distanceToSqr(pos);
            if (dSq <= bestSq) {
                bestSq = dSq;
                best = player;
            }
        }
        return best;
    }

    private static void sayLine(ServerLevel level, Vec3 pos, String line) {
        Component msg = Component.literal("<Ryl3y_> " + line);
        double maxDistSq = FX_RADIUS * FX_RADIUS;
        for (ServerPlayer player : level.getPlayers(p -> p.distanceToSqr(pos) <= maxDistSq)) {
            player.sendSystemMessage(msg);
        }
    }
}