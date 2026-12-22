package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AwakeningSequence {

    // Timeline milestones (20 ticks = 1 second)
    private static final int TICK_FAKEOUT = 60;   // 3.0s buildup ends
    private static final int TICK_SILENCE = 80;   // 1.0s sonic_charge ends -> 0.5s dead silence
    private static final int TICK_STRIKE = 90;    // 0.5s silence ends -> Strike + lift-off
    private static final int TICK_FREEZE = 174;   // brief suspension before release
    private static final int TICK_RELEASE = 180;  // 4.5s Ascension ends -> shockwave & clear storm

    private static final int CRATER_RADIUS = 12;
    private static final double CRATER_MAX_DEPTH = 5.0;
    private static final int MAX_FLYING_BLOCKS = 32;
    private static final int AFTER_LANDING_GLOW_TICKS = 24;
    private static final int AFTER_LANDING_BOLT_TICKS = 0; // set e.g. 20 to keep outer bolts firing after landing

    private static final Map<UUID, State> ACTIVE = new HashMap<>();

    private static class State {
        int ticks = 0;
        boolean fallingPhase = false;
        boolean landed = false;
        int postLandTicks = 0;
        int auraStep = 0;
        BlockPos origin;
        State(BlockPos origin) {
            this.origin = origin;
        }
    }

    public static boolean isActive(UUID playerId) {
        State s = ACTIVE.get(playerId);
        return s != null && !s.landed;
    }

    public static void start(ServerPlayer player) {
        UUID id = player.getUUID();
        if (ACTIVE.containsKey(id)) return;
        if (!(player.level() instanceof ServerLevel level)) return;

        player.setData(ModAttachments.AWAKENED.get(), true);
        ACTIVE.put(id, new State(player.blockPosition()));

        // Cut music, darken sky (weather + client fog), lock movement down
        sendFx(player, AwakeningFxPayload.ACTION_PICKUP);
        level.setWeatherParameters(0, 600, true, true);
        player.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, TICK_STRIKE + 10, 5, false, false, false));
        player.clearFire();

        playSound(level, player.position(), "block.end_portal.spawn", SoundSource.PLAYERS, 1.3F, 0.5F);
    }

    public static void abort(ServerPlayer player) {
        if (ACTIVE.remove(player.getUUID()) != null) {
            player.setNoGravity(false);
            player.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
            player.removeEffect(MobEffects.LEVITATION);
            sendFx(player, AwakeningFxPayload.ACTION_RESET);
        }
    }

    public static void tick(ServerPlayer player) {
        State s = ACTIVE.get(player.getUUID());
        if (s == null) return;
        if (!(player.level() instanceof ServerLevel level)) return;

        int t = s.ticks++;

        // Post-landing residual glow (and optional extra outer bolts)
        if (s.landed) {
            s.postLandTicks++;
            spawnSwordAuraParticles(level, player);
            if (s.postLandTicks <= AFTER_LANDING_BOLT_TICKS && s.postLandTicks % 4 == 0) {
                spawnExpandingAuraBolts(level, s.origin, ++s.auraStep);
            }
            if (s.postLandTicks >= Math.max(AFTER_LANDING_GLOW_TICKS, AFTER_LANDING_BOLT_TICKS)) {
                ACTIVE.remove(player.getUUID());
            }
            return;
        }

        // Prevent fall damage for the entire sequence
        player.fallDistance = 0.0F;

        // STAGE 1 & 2: Pickup + Buildup (ticks 0..59)
        if (t < TICK_FAKEOUT) {
            clampHorizontal(player, 0.15);
            spawnBuildupParticles(level, player, t / (float) TICK_FAKEOUT);
            if (t == 1) {
                playSound(level, player.position(), "block.portal.trigger", SoundSource.PLAYERS, 0.9F, 0.7F);
            }
            return;
        }

        // STAGE 3: Fake-out (ticks 60..79 sonic charge, ticks 80..89 dead silence)
        if (t < TICK_STRIKE) {
            clampHorizontal(player, 0.08);
            if (t == TICK_FAKEOUT) {
                sendFx(player, AwakeningFxPayload.ACTION_FAKEOUT);
            } else if (t == TICK_SILENCE) {
                sendFx(player, AwakeningFxPayload.ACTION_SILENCE);
            }
            if (t < TICK_SILENCE) {
                spawnInwardChargeParticles(level, player);
            }
            return;
        }

        // STAGE 4: Strike (tick 90)
        if (t == TICK_STRIKE) {
            s.origin = player.blockPosition();
            player.removeEffect(MobEffects.MOVEMENT_SLOWDOWN);
            sendFx(player, AwakeningFxPayload.ACTION_STRIKE);

            // Grant the OP rewards on the climax lightning strike
            ModEvents.applyExtraHearts(player, true);
            ModEvents.giveTheApple(player);
            ModEvents.equipAwakenedArmor(player);

            // 12-block bowl crater with flying debris blocks
            carveBowlCrater(level, s.origin.below(), CRATER_RADIUS, CRATER_MAX_DEPTH);

            // Main bolt on player + ring of bolts around the crater
            spawnVisualBolt(level, player.position());
            spawnBoltRing(level, player.position(), 5.5, 6);

            playSound(level, player.position(), "entity.wither.spawn", SoundSource.PLAYERS, 1.4F, 0.85F);
            playSound(level, player.position(), "entity.lightning_bolt.thunder", SoundSource.PLAYERS, 2.0F, 0.95F);
            playSound(level, player.position(), "entity.generic.explode", SoundSource.PLAYERS, 2.0F, 0.78F);

            level.sendParticles(ParticleTypes.EXPLOSION_EMITTER,
                    player.getX(), player.getY() + 0.5, player.getZ(),
                    4, 2.2, 0.4, 2.2, 0.0);

            // Smooth lift-off into Ascension (4.5s)
            player.setDeltaMovement(0.0, 0.55, 0.0);
            player.hurtMarked = true;
            player.addEffect(new MobEffectInstance(MobEffects.LEVITATION,
                    TICK_FREEZE - TICK_STRIKE, 1, false, false, false));
            return;
        }

        // STAGE 5: Ascension (ticks 91..179)
        if (t < TICK_RELEASE) {
            int ascTick = t - TICK_STRIKE;

            // Multiple bolts firing right as player lifts off the ground + intermittent strikes
            if (t == 94 || t == 98 || t == 103 || t == 108) {
                spawnRandomNearbyBolt(level, player.position(), 2.5, 8.0);
            } else if (ascTick % 14 == 0 && t < TICK_FREEZE) {
                spawnRandomNearbyBolt(level, player.position(), 3.0, 9.5);
            }

            // Sky beam, spinning clouds, and lightning arcs into the sword
            spawnAscensionParticles(level, player, s.origin, ascTick);

            if (t == 92 || t == 138) {
                playSound(level, player.position(), "block.beacon.ambient", SoundSource.PLAYERS, 1.4F, 1.0F);
                playSound(level, player.position(), "block.conduit.ambient", SoundSource.PLAYERS, 1.4F, 0.9F);
            }
            if (t == 100) {
                playSound(level, player.position(), "block.bell.resonate", SoundSource.PLAYERS, 1.6F, 0.72F);
            }
            if (t == 130) {
                playSound(level, player.position(), "entity.elder_guardian.curse", SoundSource.PLAYERS, 1.3F, 0.85F);
            }
            if (t == 142) {
                playSound(level, player.position(), "block.bell.resonate", SoundSource.PLAYERS, 1.6F, 0.88F);
            }

            // Brief dramatic freeze right before Release
            if (t == TICK_FREEZE) {
                player.removeEffect(MobEffects.LEVITATION);
                player.setNoGravity(true);
                player.setDeltaMovement(Vec3.ZERO);
                player.hurtMarked = true;
            }
            return;
        }

        // STAGE 6: Release (tick 180)
        if (t == TICK_RELEASE) {
            player.setNoGravity(false);
            s.fallingPhase = true;
            sendFx(player, AwakeningFxPayload.ACTION_RELEASE);

            // Clear the storm
            level.setWeatherParameters(6000, 0, false, false);

            playSound(level, player.position(), "entity.ender_dragon.growl", SoundSource.PLAYERS, 1.6F, 0.95F);

            releaseShockwave(level, player, 14.0, 2.0);
            ModEvents.grantSafeTicks(player.getUUID(), 120); // generous fall safety net
            return;
        }

        // FALLING PHASE: rapid-fire lightning bolts radiating outward like a spreading aura
        if (s.fallingPhase) {
            int fallTick = t - TICK_RELEASE;
            if (fallTick % 3 == 0) {
                spawnExpandingAuraBolts(level, s.origin, ++s.auraStep);
            }
            spawnSwordAuraParticles(level, player);

            // Wait a few ticks after release so we don't accidentally read grounded immediately
            if (fallTick >= 8 && player.onGround()) {
                // STAGE 7: Landing
                s.landed = true;
                s.postLandTicks = 0;
                player.fallDistance = 0.0F;
                sendFx(player, AwakeningFxPayload.ACTION_LANDING);

                playSound(level, player.position(), "block.beacon.deactivate", SoundSource.PLAYERS, 1.8F, 0.85F);

                // Second small impact ring
                BlockState ground = level.getBlockState(player.getOnPos());
                if (!ground.isAir()) {
                    level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, ground),
                            player.getX(), player.getY() + 0.1, player.getZ(),
                            40, 2.0, 0.1, 2.0, 0.2);
                }
                level.sendParticles(ParticleTypes.CLOUD,
                        player.getX(), player.getY() + 0.15, player.getZ(),
                        24, 1.8, 0.1, 1.8, 0.12);
                releaseShockwave(level, player, 5.5, 0.85);
            } else if (fallTick > 220) {
                // Failsafe in case player fell into water/void/Creative flight
                s.landed = true;
                sendFx(player, AwakeningFxPayload.ACTION_LANDING);
            }
        }
    }

    private static void clampHorizontal(ServerPlayer player, double multiplier) {
        Vec3 v = player.getDeltaMovement();
        player.setDeltaMovement(v.x * multiplier, v.y, v.z * multiplier);
        player.hurtMarked = true;
    }

    private static void spawnBuildupParticles(ServerLevel level, ServerPlayer player, float progress) {
        BlockState ground = level.getBlockState(player.getOnPos());
        int count = 2 + (int) (progress * 7);
        double radius = 1.5 + (1.0 - progress) * 2.5;
        var rand = level.random;

        for (int i = 0; i < count; i++) {
            double angle = rand.nextDouble() * Math.PI * 2.0;
            double dist = 0.6 + rand.nextDouble() * radius;
            double px = player.getX() + Math.cos(angle) * dist;
            double pz = player.getZ() + Math.sin(angle) * dist;
            double py = player.getY() + 0.1;

            // count = 0 sends (dx, dy, dz) as directional upward velocity
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK, px, py, pz,
                    0, 0.0, 0.6 + progress * 0.8, 0.0, 0.25);

            if (!ground.isAir() && i % 2 == 0) {
                level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, ground),
                        px, py, pz, 0, 0.0, 0.5 + progress * 0.9, 0.0, 0.18);
            }
        }
    }

    private static void spawnInwardChargeParticles(ServerLevel level, ServerPlayer player) {
        var rand = level.random;
        double cy = player.getY() + 1.0;
        for (int i = 0; i < 6; i++) {
            double angle = rand.nextDouble() * Math.PI * 2.0;
            double dist = 3.2;
            double px = player.getX() + Math.cos(angle) * dist;
            double pz = player.getZ() + Math.sin(angle) * dist;
            double py = cy + (rand.nextDouble() - 0.5) * 2.0;
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    px, py, pz, 0,
                    player.getX() - px, cy - py, player.getZ() - pz, 0.18);
        }
    }

    private static void spawnAscensionParticles(ServerLevel level, ServerPlayer player, BlockPos origin, int ascTick) {
        double cx = origin.getX() + 0.5;
        double cz = origin.getZ() + 0.5;
        double baseY = origin.getY();

        // Vertical sky beam shooting through the crater and player
        if (ascTick % 2 == 0) {
            for (double y = baseY; y <= player.getY() + 26.0; y += 1.4) {
                level.sendParticles(ParticleTypes.END_ROD, cx, y, cz, 2, 0.25, 0.2, 0.25, 0.02);
                level.sendParticles(ParticleTypes.ELECTRIC_SPARK, cx, y, cz, 2, 0.35, 0.2, 0.35, 0.05);
            }
        }

        // Two counter-rotating cloud rings around the player / crater
        double baseAngle = ascTick * 0.28;
        for (int i = 0; i < 6; i++) {
            double a1 = baseAngle + (i * Math.PI * 2.0 / 6.0);
            double a2 = -baseAngle * 0.8 + (i * Math.PI * 2.0 / 6.0);
            level.sendParticles(ParticleTypes.CLOUD,
                    player.getX() + Math.cos(a1) * 3.5, player.getY() - 0.4, player.getZ() + Math.sin(a1) * 3.5,
                    1, 0.2, 0.08, 0.2, 0.01);
            level.sendParticles(ParticleTypes.CLOUD,
                    cx + Math.cos(a2) * 8.5, baseY + 1.5, cz + Math.sin(a2) * 8.5,
                    2, 0.4, 0.2, 0.4, 0.02);
        }

        // Jagged spark arcs converging straight into the player's right hand (sword)
        if (ascTick % 3 == 0) {
            double yawRad = Math.toRadians(player.getYRot());
            double handX = player.getX() - Math.cos(yawRad) * 0.45;
            double handY = player.getY() + 1.0;
            double handZ = player.getZ() - Math.sin(yawRad) * 0.45;
            var rand = level.random;

            for (int arc = 0; arc < 2; arc++) {
                double a = rand.nextDouble() * Math.PI * 2.0;
                double dist = 3.5 + rand.nextDouble() * 2.0;
                double sx = handX + Math.cos(a) * dist;
                double sy = handY + (rand.nextDouble() - 0.3) * 3.5;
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
    }

    private static void spawnSwordAuraParticles(ServerLevel level, ServerPlayer player) {
        double yawRad = Math.toRadians(player.getYRot());
        double handX = player.getX() - Math.cos(yawRad) * 0.45;
        double handY = player.getY() + 1.0;
        double handZ = player.getZ() - Math.sin(yawRad) * 0.45;
        level.sendParticles(ParticleTypes.END_ROD, handX, handY, handZ, 2, 0.25, 0.3, 0.25, 0.03);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, handX, handY, handZ, 3, 0.3, 0.35, 0.3, 0.08);
    }

    private static void carveBowlCrater(ServerLevel level, BlockPos center, int radius, double maxDepth) {
        List<BlockPos> debrisCandidates = new ArrayList<>();
        int maxY = center.getY() + 4;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                double wobble = Math.sin(dx * 0.9) * Math.cos(dz * 0.7) * 0.9;
                double dist = Math.sqrt(dx * dx + dz * dz) + wobble;
                if (dist > radius) continue;

                double norm = Math.max(0.0, dist / radius);
                int bowlDepth = (int) Math.round(maxDepth * (1.0 - norm * norm));
                int floorY = center.getY() - bowlDepth;

                for (int y = floorY + 1; y <= maxY; y++) {
                    BlockPos pos = new BlockPos(center.getX() + dx, y, center.getZ() + dz);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getDestroySpeed(level, pos) < 0) continue; // bedrock, etc.
                    if (state.is(BlockTags.ALL_SIGNS)) continue;         // protect D4nny_'s sign
                    if (level.getBlockEntity(pos) != null) continue;     // protect chests/furnaces

                    // Sample solid non-fluid blocks near the crater top for flying debris
                    if (y >= center.getY() - 1
                            && state.getFluidState().isEmpty()
                            && state.isSolidRender(level, pos)
                            && dist > 1.5 && dist < radius - 1.0) {
                        debrisCandidates.add(pos);
                    } else {
                        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    }
                }

                // Scorch dirt/grass along the crater floor so it reads like an impact
                BlockPos floorPos = new BlockPos(center.getX() + dx, floorY, center.getZ() + dz);
                BlockState floorState = level.getBlockState(floorPos);
                if (floorState.is(Blocks.GRASS_BLOCK) || floorState.is(Blocks.DIRT)) {
                    if (norm < 0.45) {
                        BlockState scorch = (level.random.nextBoolean() ? Blocks.COBBLESTONE : Blocks.GRAVEL).defaultBlockState();
                        level.setBlockAndUpdate(floorPos, scorch);
                    } else if (norm < 0.85) {
                        level.setBlockAndUpdate(floorPos, Blocks.COARSE_DIRT.defaultBlockState());
                    }
                }
            }
        }

        // Launch up to MAX_FLYING_BLOCKS outward as real falling blocks; clear the rest
        Collections.shuffle(debrisCandidates, new java.util.Random(level.random.nextLong()));
        int launched = 0;
        for (BlockPos pos : debrisCandidates) {
            BlockState state = level.getBlockState(pos);
            if (launched < MAX_FLYING_BLOCKS && !state.isAir()) {
                FallingBlockEntity falling = FallingBlockEntity.fall(level, pos, state);
                falling.disableDrop();
                Vec3 out = new Vec3(pos.getX() - center.getX(), 0.0, pos.getZ() - center.getZ()).normalize();
                double speed = 0.28 + level.random.nextDouble() * 0.35;
                double up = 0.65 + level.random.nextDouble() * 0.55;
                falling.setDeltaMovement(out.x * speed, up, out.z * speed);
                falling.hurtMarked = true;
                launched++;
            } else {
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            }
        }
    }

    private static void releaseShockwave(ServerLevel level, ServerPlayer player, double radius, double pushStrength) {
        // Horizontal expanding particle ring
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

        AABB box = player.getBoundingBox().inflate(radius, 5.0, radius);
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
            target.push(push.x, 0.45 + 0.4 * falloff, push.z);
            if (target instanceof ServerPlayer other) {
                other.connection.send(new ClientboundSetEntityMotionPacket(other));
            }
        }
    }

    private static void spawnVisualBolt(ServerLevel level, Vec3 pos) {
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(pos);
            bolt.setVisualOnly(true);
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
            ));
        }
    }

    private static void spawnRandomNearbyBolt(ServerLevel level, Vec3 center, double minR, double maxR) {
        double angle = level.random.nextDouble() * Math.PI * 2.0;
        double dist = minR + level.random.nextDouble() * (maxR - minR);
        spawnVisualBolt(level, new Vec3(
                center.x + Math.cos(angle) * dist,
                center.y,
                center.z + Math.sin(angle) * dist
        ));
    }

    private static void spawnExpandingAuraBolts(ServerLevel level, BlockPos origin, int step) {
        double radius = Math.min(18.0, 2.5 + step * 1.4);
        Vec3 center = new Vec3(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
        for (int i = 0; i < 2; i++) {
            double angle = level.random.nextDouble() * Math.PI * 2.0;
            spawnVisualBolt(level, new Vec3(
                    center.x + Math.cos(angle) * radius,
                    center.y,
                    center.z + Math.sin(angle) * radius
            ));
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
