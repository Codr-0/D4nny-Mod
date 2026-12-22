package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class BowAbilityManager {

    // ===== Easily tunable bow ability constants (20 ticks = 1.0s) =====
    public static final int EXPLOSIVE_CHARGE_TICKS = 38;        // 1.9s total draw (~0.9s past full draw)
    private static final float EXPLOSIVE_DAMAGE_RADIUS = 3.2F;
    private static final int EXPLOSIVE_CRATER_RADIUS = 2;
    private static final boolean EXPLOSIVE_BREAK_TERRAIN = true;

    private static final int SLICE_ARMED_DURATION_TICKS = 200;  // 10s window after pressing R
    private static final int SLICE_COOLDOWN_TICKS = 100;        // 5s cooldown after firing
    private static final int SLICE_LAUNCH_TICKS = 12;           // ~0.6s lift before slashes start
    private static final int SLICE_COUNT = 6;                   // Hits 1-5 juggle; hit 6 slams straight down
    private static final int SLICE_INTERVAL_TICKS = 6;          // 0.3s between hits
    private static final float SLICE_DAMAGE = 6.0F;
    private static final float SLICE_FINISHER_DAMAGE = 8.0F;
    private static final double SLICE_MAX_RISE_HEIGHT = 10.0;
    private static final double SLICE_RADIUS = 3.2;
    private static final double SLICE_WHIP_SPEED = 0.62;
    private static final double SLICE_AIR_DRAG = 0.76;
    private static final double SLICE_DROP_VELOCITY = -1.65;

    private static final double SLICE_IMPACT_RADIUS = 3.2;
    private static final float SLICE_IMPACT_DAMAGE = 4.5F;
    private static final int SLICE_IMPACT_TIMEOUT_TICKS = 60;
    private static final boolean SLICE_IMPACT_CARVE_CRATER = false; // flip true for a 1-block dent on slam

    private static final String TAG_HARMING_ARROW = "d4nny_bow_harming";
    private static final String TAG_SLICE_ARROW = "d4nny_bow_slice";
    private static final String TAG_EXPLOSIVE_ARROW = "d4nny_bow_explosive";
    private static final String TAG_SHOOTER_UUID = "d4nny_bow_shooter";

    public enum ShotMode {
        NONE,
        SLICE,
        EXPLOSIVE
    }

    private static ShotMode pendingShotMode = ShotMode.NONE;
    private static boolean pendingHarming = false;

    private static final Map<UUID, Long> ARMED_UNTIL = new HashMap<>();
    private static final Map<UUID, Long> SLICE_COOLDOWN_UNTIL = new HashMap<>();
    private static final Map<UUID, SliceSession> ACTIVE_SLICES = new HashMap<>();

    private static class SliceSession {
        final ResourceKey<Level> dimension;
        final UUID targetId;
        final UUID shooterId;
        final boolean wasNoGravity;
        final double apexY;
        Vec3 anchor = Vec3.ZERO;
        UUID visualArrowId;
        int ticks = 0;
        boolean suspended = false;
        int suspendTicks = 0;
        int slicesDone = 0;
        boolean waitingForGroundImpact = false;
        int fallTicks = 0;

        SliceSession(ResourceKey<Level> dimension, UUID targetId, UUID shooterId,
                     boolean wasNoGravity, double apexY) {
            this.dimension = dimension;
            this.targetId = targetId;
            this.shooterId = shooterId;
            this.wasNoGravity = wasNoGravity;
            this.apexY = apexY;
        }
    }

    // ===== Pending shot bridge (called synchronously around TheBowItem.shoot) =====

    public static void setPendingShotState(ShotMode mode, boolean harming) {
        pendingShotMode = mode;
        pendingHarming = harming;
    }

    public static void clearPendingShotState() {
        pendingShotMode = ShotMode.NONE;
        pendingHarming = false;
    }

    public static void applyPendingShotTag(AbstractArrow arrow, ServerPlayer shooter) {
        CompoundTag data = arrow.getPersistentData();
        data.putUUID(TAG_SHOOTER_UUID, shooter.getUUID());
        if (pendingHarming) {
            data.putBoolean(TAG_HARMING_ARROW, true);
        }
        if (pendingShotMode == ShotMode.SLICE) {
            data.putBoolean(TAG_SLICE_ARROW, true);
            arrow.setCritArrow(true);
        } else if (pendingShotMode == ShotMode.EXPLOSIVE) {
            data.putBoolean(TAG_EXPLOSIVE_ARROW, true);
            arrow.setCritArrow(true);
        }
    }

    // ===== R-Key Arming =====

    public static void tryArmSliceArrow(ServerPlayer player) {
        if (!player.isAlive()) return;
        if (!player.getData(ModAttachments.BOW_AWAKENED.get())) return;
        if (AwakeningSequence.isActive(player.getUUID())
                || BowAwakeningSequence.isActive(player.getUUID())) return;

        boolean holdingBow = player.getMainHandItem().is(ModItems.THE_BOW.get())
                || player.getOffhandItem().is(ModItems.THE_BOW.get());
        if (!holdingBow) return;

        UUID id = player.getUUID();
        long now = player.level().getGameTime();
        if (isSliceArmed(player)) return;

        long readyAt = SLICE_COOLDOWN_UNTIL.getOrDefault(id, 0L);
        if (now < readyAt) {
            float secs = (readyAt - now) / 20.0F;
            player.displayClientMessage(
                    Component.literal(String.format("Slice arrow cooling down (%.1fs)", secs)), true);
            return;
        }

        ARMED_UNTIL.put(id, now + SLICE_ARMED_DURATION_TICKS);
        player.displayClientMessage(Component.literal("Slice arrow ready"), true);

        if (player.level() instanceof ServerLevel level) {
            playSound(level, player.position(), "block.amethyst_block.chime", SoundSource.PLAYERS, 1.2F, 1.4F);
            playSound(level, player.position(), "item.trident.return", SoundSource.PLAYERS, 0.7F, 1.65F);
            spawnHandGlow(level, player, 8);
        }
    }

    public static boolean isSliceArmed(ServerPlayer player) {
        UUID id = player.getUUID();
        Long until = ARMED_UNTIL.get(id);
        if (until == null) return false;
        if (player.level().getGameTime() > until || !player.getData(ModAttachments.BOW_AWAKENED.get())) {
            ARMED_UNTIL.remove(id);
            return false;
        }
        return true;
    }

    public static void consumeSliceArmed(ServerPlayer player) {
        UUID id = player.getUUID();
        ARMED_UNTIL.remove(id);
        SLICE_COOLDOWN_UNTIL.put(id, player.level().getGameTime() + SLICE_COOLDOWN_TICKS);
    }

    // ===== NeoForge Events =====

    /**
     * Lets Harming II magic damage actually land right after Power VII's physical arrow hit,
     * instead of getting swallowed by invulnerability frames. Skips undead (vanilla heals them).
     */
    @SubscribeEvent
    public static void onLivingDamagePost(LivingDamageEvent.Post event) {
        if (!event.getSource().is(DamageTypeTags.IS_PROJECTILE)) return;
        if (!(event.getSource().getDirectEntity() instanceof AbstractArrow arrow)) return;
        if (!arrow.getPersistentData().getBoolean(TAG_HARMING_ARROW)) return;

        LivingEntity target = event.getEntity();
        if (target.isAlive() && !target.isInvertedHealAndHarm()) {
            target.invulnerableTime = 0;
        }
    }

    @SubscribeEvent
    public static void onProjectileImpact(ProjectileImpactEvent event) {
        if (!(event.getProjectile() instanceof AbstractArrow arrow)) return;
        if (!(arrow.level() instanceof ServerLevel level)) return;

        CompoundTag data = arrow.getPersistentData();
        boolean isExplosive = data.getBoolean(TAG_EXPLOSIVE_ARROW);
        boolean isSlice = data.getBoolean(TAG_SLICE_ARROW);
        if (!isExplosive && !isSlice) return;

        UUID shooterId = getShooterUuid(arrow, data);
        HitResult hit = event.getRayTraceResult();

        if (isExplosive) {
            if (shooterId != null
                    && hit instanceof EntityHitResult ehr
                    && ehr.getEntity().getUUID().equals(shooterId)
                    && arrow.tickCount < 3) {
                event.setCanceled(true);
                return;
            }
            data.remove(TAG_EXPLOSIVE_ARROW);
            triggerExplosiveImpact(level, shooterId, hit.getLocation());
            event.setCanceled(true);
            arrow.discard();
            return;
        }

        if (hit instanceof EntityHitResult ehr && ehr.getEntity() instanceof LivingEntity target) {
            if ((shooterId != null && target.getUUID().equals(shooterId)) || target.isSpectator()) {
                event.setCanceled(true);
                return;
            }
            if (target instanceof TamableAnimal tame
                    && tame.isTame()
                    && shooterId != null
                    && shooterId.equals(tame.getOwnerUUID())) {
                event.setCanceled(true);
                return;
            }
            if (target instanceof D4nnyEntity danny
                    && (D4nnyCombatCore.isInPhase2Transition(danny) || D4nnyFinale.isFinaleActor(danny))) {
                data.remove(TAG_SLICE_ARROW);
                return;
            }

            data.remove(TAG_SLICE_ARROW);
            if (!ACTIVE_SLICES.containsKey(target.getUUID())) {
                startSliceSession(level, target, shooterId);
                event.setCanceled(true);
                arrow.discard();
            }
            return;
        }

        if (hit.getType() == HitResult.Type.BLOCK) {
            data.remove(TAG_SLICE_ARROW);
        }
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;

        // Ambient glint particles while R slice arrow is armed
        long now = level.getGameTime();
        if (now % 4 == 0 && !ARMED_UNTIL.isEmpty()) {
            var armedIt = ARMED_UNTIL.entrySet().iterator();
            while (armedIt.hasNext()) {
                Map.Entry<UUID, Long> entry = armedIt.next();
                ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.getKey());
                if (player == null || !player.isAlive()) {
                    armedIt.remove();
                    continue;
                }
                if (player.level() != level) continue;
                if (now > entry.getValue() || !player.getData(ModAttachments.BOW_AWAKENED.get())) {
                    armedIt.remove();
                    continue;
                }
                if (player.getMainHandItem().is(ModItems.THE_BOW.get())
                        || player.getOffhandItem().is(ModItems.THE_BOW.get())) {
                    spawnHandGlow(level, player, 2);
                }
            }
        }

        if (ACTIVE_SLICES.isEmpty()) return;

        var it = ACTIVE_SLICES.entrySet().iterator();
        while (it.hasNext()) {
            SliceSession s = it.next().getValue();
            if (!s.dimension.equals(level.dimension())) continue;

            Entity entity = level.getEntity(s.targetId);
            if (!(entity instanceof LivingEntity target) || !target.isAlive()) {
                cleanupSlice(level, null, s);
                it.remove();
                continue;
            }

            if (tickSliceSession(level, target, s)) {
                cleanupSlice(level, target, s);
                it.remove();
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID id = event.getEntity().getUUID();
        ARMED_UNTIL.remove(id);
        SLICE_COOLDOWN_UNTIL.remove(id);
        SliceSession s = ACTIVE_SLICES.remove(id);
        if (s != null && event.getEntity().level() instanceof ServerLevel level) {
            cleanupSlice(level, event.getEntity(), s);
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        for (SliceSession s : ACTIVE_SLICES.values()) {
            ServerLevel level = event.getServer().getLevel(s.dimension);
            if (level == null) continue;
            Entity target = level.getEntity(s.targetId);
            cleanupSlice(level, target instanceof LivingEntity living ? living : null, s);
        }
        ACTIVE_SLICES.clear();
        ARMED_UNTIL.clear();
        SLICE_COOLDOWN_UNTIL.clear();
    }

    // ===== Slice-Barrage Execution =====

    private static void startSliceSession(ServerLevel level, LivingEntity target, UUID shooterId) {
        double apexY = findSafeApexY(level, target, SLICE_MAX_RISE_HEIGHT);
        double rise = Math.max(2.5, apexY - target.getY());
        double launchVy = Mth.clamp(Math.sqrt(2.0 * 0.08 * rise) * 1.05, 0.72, 1.40);

        target.setDeltaMovement(0.0, launchVy, 0.0);
        syncMotion(target);

        playSound(level, target.position(), "entity.wind_charge.wind_burst", SoundSource.PLAYERS, 1.2F, 1.15F);
        level.sendParticles(ParticleTypes.CLOUD, target.getX(), target.getY() + 0.3, target.getZ(),
                12, 0.4, 0.2, 0.4, 0.08);
        level.sendParticles(ParticleTypes.END_ROD, target.getX(), target.getY() + 0.8, target.getZ(),
                8, 0.35, 0.4, 0.35, 0.08);

        SliceSession s = new SliceSession(
                level.dimension(),
                target.getUUID(),
                shooterId,
                target.isNoGravity(),
                apexY
        );

        Arrow visual = EntityType.ARROW.create(level);
        if (visual != null) {
            visual.setNoGravity(true);
            visual.setNoPhysics(true);
            visual.setBaseDamage(0.0);
            visual.setCritArrow(true);
            visual.setSilent(true);
            visual.pickup = AbstractArrow.Pickup.DISALLOWED;
            visual.setPos(target.getX(), target.getEyeY(), target.getZ());
            level.addFreshEntity(visual);
            s.visualArrowId = visual.getUUID();
        }

        ACTIVE_SLICES.put(target.getUUID(), s);
    }

    private static boolean tickSliceSession(ServerLevel level, LivingEntity target, SliceSession s) {
        // Stage 3: Falling after the overhead slam — wait for ground impact
        if (s.waitingForGroundImpact) {
            s.fallTicks++;
            level.sendParticles(ParticleTypes.CLOUD,
                    target.getX(), target.getY() + 0.5, target.getZ(), 1, 0.15, 0.15, 0.15, 0.02);
            level.sendParticles(ParticleTypes.END_ROD,
                    target.getX(), target.getY() + 0.8, target.getZ(), 1, 0.1, 0.15, 0.1, 0.02);

            if (target.isInWater() || target.isInLava()) {
                level.sendParticles(ParticleTypes.SPLASH,
                        target.getX(), target.getY() + 0.3, target.getZ(), 14, 0.5, 0.2, 0.5, 0.12);
                return true;
            }
            if (s.fallTicks >= 2 && target.onGround()) {
                triggerGroundImpact(level, target, s);
                return true;
            }
            return s.fallTicks >= SLICE_IMPACT_TIMEOUT_TICKS;
        }

        s.ticks++;

        // Stage 1: Launch upward until near apex or ceiling
        if (!s.suspended) {
            level.sendParticles(ParticleTypes.END_ROD,
                    target.getX(), target.getY() + 0.4, target.getZ(), 2, 0.2, 0.15, 0.2, 0.02);
            if (s.ticks >= SLICE_LAUNCH_TICKS
                    || target.getY() >= s.apexY - 0.5
                    || (s.ticks > 3 && target.verticalCollision)) {
                s.suspended = true;
                s.suspendTicks = 0;
                s.anchor = target.position();
                target.setNoGravity(true);
                target.setDeltaMovement(Vec3.ZERO);
                syncMotion(target);
            }
            return false;
        }

        // Stage 2: Midair juggle — smooth air drag between strikes so the target visibly whips around
        target.fallDistance = 0.0F;
        if (s.suspendTicks % SLICE_INTERVAL_TICKS == 0 && s.slicesDone < SLICE_COUNT) {
            boolean isOverheadFinisher = (s.slicesDone == SLICE_COUNT - 1);
            performSliceStrike(level, target, s, isOverheadFinisher);
            s.slicesDone++;

            if (isOverheadFinisher) {
                // Shatter arrow and drive target straight down
                Vec3 center = target.position().add(0.0, target.getBbHeight() * 0.5, 0.0);
                level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, new ItemStack(Items.ARROW)),
                        center.x, center.y, center.z, 22, 0.35, 0.35, 0.35, 0.18);
                playSound(level, center, "entity.item.break", SoundSource.PLAYERS, 1.35F, 0.85F);

                removeVisualArrow(level, s);
                target.setNoGravity(s.wasNoGravity);
                target.setDeltaMovement(0.0, SLICE_DROP_VELOCITY, 0.0);
                syncMotion(target);

                s.waitingForGroundImpact = true;
                s.fallTicks = 0;
                return !target.isAlive();
            }
        } else {
            // Apply damped momentum + gentle vertical tether so the target drifts back toward apex band
            Vec3 vel = target.getDeltaMovement().scale(SLICE_AIR_DRAG);
            double dy = s.anchor.y - target.getY();
            if (Math.abs(dy) > 1.2) {
                vel = vel.add(0.0, Mth.clamp(dy * 0.05, -0.1, 0.1), 0.0);
            }
            target.setDeltaMovement(vel);
            if (target instanceof ServerPlayer || s.suspendTicks % 2 == 0) {
                syncMotion(target);
            }
        }

        s.suspendTicks++;
        return !target.isAlive();
    }

    private static void performSliceStrike(ServerLevel level, LivingEntity target,
                                           SliceSession s, boolean overheadFinisher) {
        Vec3 center = target.position().add(0.0, target.getBbHeight() * 0.55, 0.0);
        Vec3 start;
        Vec3 end;
        Vec3 dir;

        if (overheadFinisher) {
            dir = new Vec3(0.0, -1.0, 0.0);
            start = center.add(0.0, 3.4, 0.0);
            end = center.add(0.0, -1.6, 0.0);
        } else {
            // If the target drifted away from the juggle anchor, aim the cut back across center
            Vec3 toAnchor = new Vec3(s.anchor.x - target.getX(), 0.0, s.anchor.z - target.getZ());
            double baseAngle;
            if (toAnchor.lengthSqr() > 1.44) {
                baseAngle = Math.atan2(toAnchor.z, toAnchor.x) + (level.random.nextDouble() - 0.5) * 0.9;
            } else {
                baseAngle = (s.slicesDone * (Math.PI * 0.72)) + (level.random.nextDouble() - 0.5) * 0.55;
            }
            double yOff = (s.slicesDone % 2 == 0 ? 1.0 : -1.0) * (0.45 + level.random.nextDouble() * 0.75);
            Vec3 horiz = new Vec3(Math.cos(baseAngle), 0.0, Math.sin(baseAngle));
            start = center.subtract(horiz.scale(SLICE_RADIUS)).add(0.0, -yOff, 0.0);
            end = center.add(horiz.scale(SLICE_RADIUS)).add(0.0, yOff, 0.0);
            dir = end.subtract(start).normalize();
        }

        Entity visual = s.visualArrowId != null ? level.getEntity(s.visualArrowId) : null;
        if (visual instanceof AbstractArrow arrow) {
            Vec3 arrowPos = overheadFinisher ? center.add(0.0, 0.9, 0.0) : end;
            arrow.setPos(arrowPos.x, arrowPos.y, arrowPos.z);
            double horizLen = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
            float yaw = (float) (Mth.atan2(dir.x, dir.z) * (180.0 / Math.PI));
            float pitch = (float) (Mth.atan2(dir.y, horizLen) * (180.0 / Math.PI));
            arrow.setYRot(yaw);
            arrow.setXRot(pitch);
            arrow.yRotO = yaw;
            arrow.xRotO = pitch;
            arrow.setDeltaMovement(Vec3.ZERO);
        }

        // Crisp slash trail straight through the mob
        int steps = overheadFinisher ? 18 : 14;
        for (int i = 0; i <= steps; i++) {
            double f = i / (double) steps;
            double px = Mth.lerp(f, start.x, end.x);
            double py = Mth.lerp(f, start.y, end.y);
            double pz = Mth.lerp(f, start.z, end.z);
            level.sendParticles(i % 2 == 0 ? ParticleTypes.END_ROD : ParticleTypes.ELECTRIC_SPARK,
                    px, py, pz, 1, 0.0, 0.0, 0.0, 0.0);
        }
        level.sendParticles(ParticleTypes.SWEEP_ATTACK, center.x, center.y, center.z, 1, 0.1, 0.1, 0.1, 0.0);
        level.sendParticles(ParticleTypes.CRIT, center.x, center.y, center.z,
                overheadFinisher ? 18 : 8, 0.3, 0.3, 0.3, overheadFinisher ? 0.28 : 0.18);

        if (overheadFinisher) {
            level.sendParticles(ParticleTypes.CLOUD, center.x, center.y + 0.8, center.z,
                    12, 0.65, 0.15, 0.65, 0.08);
            playSound(level, center, "entity.enderman.teleport", SoundSource.PLAYERS, 0.6F, 0.75F);
            playSound(level, center, "entity.player.attack.strong", SoundSource.PLAYERS, 1.3F, 0.75F);
            playSound(level, center, "entity.player.attack.crit", SoundSource.PLAYERS, 1.2F, 0.8F);
        } else {
            float pitchRamp = 0.95F + s.slicesDone * 0.10F;
            playSound(level, center, "entity.enderman.teleport", SoundSource.PLAYERS, 0.45F, pitchRamp + 0.3F);
            playSound(level, center, "entity.player.attack.sweep", SoundSource.PLAYERS, 1.0F, pitchRamp);
            playSound(level, center, "entity.player.attack.crit", SoundSource.PLAYERS, 0.95F, pitchRamp);
        }

        ServerPlayer shooter = s.shooterId != null
                ? level.getServer().getPlayerList().getPlayer(s.shooterId)
                : null;
        float dmg = overheadFinisher ? SLICE_FINISHER_DAMAGE : SLICE_DAMAGE;
        target.invulnerableTime = 0;
        if (shooter != null && visual instanceof AbstractArrow arrow) {
            target.hurt(level.damageSources().arrow(arrow, shooter), dmg);
        } else if (shooter != null) {
            target.hurt(level.damageSources().playerAttack(shooter), dmg);
        } else {
            target.hurt(level.damageSources().generic(), dmg);
        }

        // Override default knockback on hits 1-5 so the target whips along the slash path
        if (!overheadFinisher && target.isAlive()) {
            double vy = Mth.clamp(dir.y * 0.30 + (s.slicesDone % 2 == 0 ? 0.16 : -0.10), -0.26, 0.28);
            target.setDeltaMovement(dir.x * SLICE_WHIP_SPEED, vy, dir.z * SLICE_WHIP_SPEED);
            syncMotion(target);
        }
    }

    private static void triggerGroundImpact(ServerLevel level, LivingEntity target, SliceSession s) {
        Vec3 pos = target.position();
        BlockPos underPos = BlockPos.containing(pos.x, pos.y - 0.25, pos.z);
        BlockState ground = level.getBlockState(underPos);

        if (SLICE_IMPACT_CARVE_CRATER) {
            TheSwordItem.carveSmallCrater(level, underPos, 1);
        }

        level.sendParticles(ParticleTypes.EXPLOSION, pos.x, pos.y + 0.3, pos.z,
                1, 0.1, 0.1, 0.1, 0.0);
        if (!ground.isAir()) {
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, ground),
                    pos.x, pos.y + 0.15, pos.z, 26, 0.85, 0.2, 0.85, 0.2);
        }
        for (int i = 0; i < 16; i++) {
            double a = i * (Math.PI * 2.0 / 16.0);
            level.sendParticles(ParticleTypes.CLOUD,
                    pos.x + Math.cos(a) * 1.1, pos.y + 0.15, pos.z + Math.sin(a) * 1.1,
                    1, 0.1, 0.05, 0.1, 0.06);
        }

        playSound(level, pos, "entity.generic.explode", SoundSource.PLAYERS, 0.75F, 1.35F);
        playSound(level, pos, "block.anvil.land", SoundSource.PLAYERS, 0.45F, 0.75F);

        ServerPlayer shooter = s.shooterId != null
                ? level.getServer().getPlayerList().getPlayer(s.shooterId)
                : null;
        AABB shockBox = new AABB(pos, pos).inflate(SLICE_IMPACT_RADIUS, 1.8, SLICE_IMPACT_RADIUS);
        List<LivingEntity> nearby = level.getEntitiesOfClass(
                LivingEntity.class, shockBox,
                e -> e != target && e.isAlive() && !e.isSpectator()
                        && (s.shooterId == null || !e.getUUID().equals(s.shooterId)));
        for (LivingEntity other : nearby) {
            Vec3 away = other.position().subtract(pos);
            double horiz = Math.sqrt(away.x * away.x + away.z * away.z);
            if (horiz > SLICE_IMPACT_RADIUS) continue;
            if (other instanceof TamableAnimal tame
                    && tame.isTame()
                    && s.shooterId != null
                    && s.shooterId.equals(tame.getOwnerUUID())) {
                continue;
            }
            double falloff = 1.0 - (horiz / SLICE_IMPACT_RADIUS) * 0.5;
            if (shooter != null) {
                other.hurt(level.damageSources().playerAttack(shooter), SLICE_IMPACT_DAMAGE * (float) falloff);
            } else {
                other.hurt(level.damageSources().generic(), SLICE_IMPACT_DAMAGE * (float) falloff);
            }
            double nx = horiz > 0.01 ? away.x / horiz : 0.0;
            double nz = horiz > 0.01 ? away.z / horiz : 0.0;
            other.push(nx * 0.48 * falloff, 0.28, nz * 0.48 * falloff);
            syncMotion(other);
        }
    }

    private static void cleanupSlice(ServerLevel level, LivingEntity target, SliceSession s) {
        removeVisualArrow(level, s);
        if (target != null && !s.waitingForGroundImpact) {
            target.setNoGravity(s.wasNoGravity);
            if (target.isAlive() && s.suspended) {
                Vec3 cur = target.getDeltaMovement();
                target.setDeltaMovement(cur.x, SLICE_DROP_VELOCITY, cur.z);
                syncMotion(target);
            }
        }
    }

    private static void removeVisualArrow(ServerLevel level, SliceSession s) {
        if (s.visualArrowId != null) {
            Entity arrow = level.getEntity(s.visualArrowId);
            if (arrow != null) arrow.discard();
            s.visualArrowId = null;
        }
    }

    private static double findSafeApexY(ServerLevel level, LivingEntity target, double desiredRise) {
        BlockPos base = target.blockPosition();
        int maxScan = (int) Math.ceil(desiredRise) + 2;
        for (int dy = 2; dy <= maxScan; dy++) {
            BlockPos p = base.above(dy);
            if (!level.getBlockState(p).getCollisionShape(level, p).isEmpty()) {
                return Math.max(target.getY() + 2.5, p.getY() - target.getBbHeight() - 0.35);
            }
        }
        return target.getY() + desiredRise;
    }

    // ===== Explosive Arrow Impact =====

    private static void triggerExplosiveImpact(ServerLevel level, UUID shooterId, Vec3 pos) {
        ServerPlayer shooter = shooterId != null
                ? level.getServer().getPlayerList().getPlayer(shooterId)
                : null;
        level.explode(shooter, pos.x, pos.y, pos.z,
                EXPLOSIVE_DAMAGE_RADIUS, Level.ExplosionInteraction.NONE);

        if (EXPLOSIVE_BREAK_TERRAIN) {
            TheSwordItem.carveSmallCrater(level, BlockPos.containing(pos), EXPLOSIVE_CRATER_RADIUS);
        }

        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, pos.x, pos.y + 0.2, pos.z,
                2, 0.5, 0.3, 0.5, 0.0);
        level.sendParticles(ParticleTypes.FLAME, pos.x, pos.y + 0.3, pos.z,
                22, 0.9, 0.5, 0.9, 0.16);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, pos.x, pos.y + 0.3, pos.z,
                16, 0.8, 0.5, 0.8, 0.22);
    }

    // ===== Helpers =====

    private static UUID getShooterUuid(AbstractArrow arrow, CompoundTag data) {
        if (arrow.getOwner() != null) {
            return arrow.getOwner().getUUID();
        }
        return data.hasUUID(TAG_SHOOTER_UUID) ? data.getUUID(TAG_SHOOTER_UUID) : null;
    }

    private static void syncMotion(LivingEntity target) {
        target.hurtMarked = true;
        if (target instanceof ServerPlayer sp) {
            sp.connection.send(new ClientboundSetEntityMotionPacket(sp));
        }
    }

    private static void spawnHandGlow(ServerLevel level, ServerPlayer player, int count) {
        double yawRad = Math.toRadians(player.getYRot());
        double handX = player.getX() - Math.cos(yawRad) * 0.45;
        double handY = player.getY() + 1.05;
        double handZ = player.getZ() - Math.sin(yawRad) * 0.45;
        level.sendParticles(ParticleTypes.END_ROD, handX, handY, handZ, count, 0.18, 0.22, 0.18, 0.02);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, handX, handY, handZ, count, 0.22, 0.22, 0.22, 0.05);
    }

    private static void playSound(ServerLevel level, Vec3 pos, String soundId,
                                  SoundSource source, float volume, float pitch) {
        SoundEvent event = BuiltInRegistries.SOUND_EVENT.get(
                ResourceLocation.fromNamespaceAndPath("minecraft", soundId));
        if (event != null) {
            level.playSound(null, pos.x, pos.y, pos.z, event, source, volume, pitch);
        }
    }
}