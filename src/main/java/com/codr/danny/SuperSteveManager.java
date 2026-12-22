package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.armortrim.TrimMaterial;
import net.minecraft.world.item.armortrim.TrimMaterials;
import net.minecraft.world.item.armortrim.TrimPattern;
import net.minecraft.world.item.armortrim.TrimPatterns;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class SuperSteveManager {

    // ===== Easily tunable SuperSteve constants (20 ticks = 1.0s) =====
    private static final long BASE_COOLDOWN_TICKS = 20L;            // 1.0s base cooldown

    private static final double LASER_RANGE = 36.0;
    private static final float LASER_DAMAGE_PER_TICK = 4.0F;        // 80 DPS
    private static final int LASER_MAX_BLOCK_BREAKS_PER_TICK = 2;   // smooth tunneling
    private static final boolean LASER_BREAK_UNBREAKABLES = false;  // set true to break bedrock/portals
    private static final boolean LASER_DROP_BLOCKS = false;         // keeps massive tunnels lag-free

    private static final int FLIGHT_MAX_TICKS = 200;                // 10.0s flight cap

    private static final double SENSE_RADIUS = 40.0;
    private static final int SENSE_DURATION_TICKS = 400;            // 20.0s highlight
    private static final long SENSE_COOLDOWN_TICKS = 400L;          // 20.0s cooldown
    private static final double SENSE_KNOCKBACK_STRENGTH = 0.45;    // 0.0 for silent radar only

    private static final DustParticleOptions WHITE_LASER_DUST =
            new DustParticleOptions(new Vector3f(1.0F, 1.0F, 1.0F), 1.35F);

    private static final EquipmentSlot[] ARMOR_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private static final Map<UUID, Integer> LASER_HELD_TICKS = new HashMap<>();
    private static final Map<UUID, Long> LASER_COOLDOWN_UNTIL = new HashMap<>();

    private static final Map<UUID, Integer> FLIGHT_USED_TICKS = new HashMap<>();
    private static final Map<UUID, Long> FLIGHT_COOLDOWN_UNTIL = new HashMap<>();
    private static final Set<UUID> GRANTED_MAYFLY = new HashSet<>();

    private static final Map<UUID, Long> SENSE_COOLDOWN_UNTIL = new HashMap<>();

    // Swap this single check once N0ah_'s chestplate item & attachment are added
    public static boolean hasSuperStevePower(ServerPlayer player) {
        return false;
    }

    // ===== Armor Trim Helper (Merged Netherite -> Trimmed SuperSteve Netherite) =====

    public static void applySuperSteveTrim(ItemStack armorStack, ServerLevel level) {
        if (armorStack.isEmpty()) return;
        Holder<TrimMaterial> material = level.registryAccess()
                .registryOrThrow(Registries.TRIM_MATERIAL)
                .getHolderOrThrow(TrimMaterials.QUARTZ);
        Holder<TrimPattern> pattern = level.registryAccess()
                .registryOrThrow(Registries.TRIM_PATTERN)
                .getHolderOrThrow(TrimPatterns.SILENCE);
        armorStack.set(DataComponents.TRIM, new ArmorTrim(material, pattern));
    }

    public static void applySuperSteveSetTrim(ServerPlayer player, ServerLevel level) {
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack piece = player.getItemBySlot(slot);
            if (!piece.isEmpty()) {
                applySuperSteveTrim(piece, level);
            }
        }
    }

    // ===== G (ABILITY_2): Laser Eyes =====

    public static void onLaserInput(ServerPlayer player, boolean pressed) {
        UUID id = player.getUUID();
        long now = player.level().getGameTime();

        if (!pressed) {
            stopLaser(player, now);
            return;
        }

        if (!player.isAlive() || !hasSuperStevePower(player)) return;
        if (LASER_HELD_TICKS.containsKey(id)) return;

        long readyAt = LASER_COOLDOWN_UNTIL.getOrDefault(id, 0L);
        if (now < readyAt) {
            showCooldown(player, "Laser Eyes", readyAt - now);
            return;
        }

        LASER_HELD_TICKS.put(id, 0);
        if (player.level() instanceof ServerLevel level) {
            playSound(level, player.position(), "block.beacon.activate", 0.55F, 1.85F);
        }
    }

    private static void stopLaser(ServerPlayer player, long now) {
        Integer held = LASER_HELD_TICKS.remove(player.getUUID());
        if (held == null) return;
        long cooldown = BASE_COOLDOWN_TICKS + held;
        LASER_COOLDOWN_UNTIL.put(player.getUUID(), now + cooldown);
        player.displayClientMessage(
                Component.literal(String.format("Laser cooldown: %.1fs", cooldown / 20.0F)), true);
    }

    private static void tickLaser(ServerPlayer player, ServerLevel level, long now) {
        UUID id = player.getUUID();
        Integer currentHeld = LASER_HELD_TICKS.get(id);
        if (currentHeld == null) return;

        if (!player.isAlive() || !hasSuperStevePower(player)) {
            stopLaser(player, now);
            return;
        }

        int nextHeld = currentHeld + 1;
        LASER_HELD_TICKS.put(id, nextHeld);

        Vec3 eyePos = player.getEyePosition();
        Vec3 look = player.getLookAngle().normalize();
        Vec3 right = look.cross(new Vec3(0.0, 1.0, 0.0));
        if (right.lengthSqr() < 1.0E-4) {
            right = new Vec3(1.0, 0.0, 0.0);
        } else {
            right = right.normalize();
        }
        Vec3 leftEye = eyePos.add(right.scale(-0.14)).add(look.scale(0.35));
        Vec3 rightEye = eyePos.add(right.scale(0.14)).add(look.scale(0.35));

        int breaks = 0;
        double beamLength = LASER_RANGE;
        Set<BlockPos> visited = new HashSet<>();

        for (double dist = 0.8; dist <= LASER_RANGE; dist += 0.5) {
            Vec3 sample = eyePos.add(look.scale(dist));
            BlockPos pos = BlockPos.containing(sample);
            if (!visited.add(pos)) continue;

            BlockState state = level.getBlockState(pos);
            if (state.isAir()) continue;
            if (!state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty()) continue;

            float hardness = state.getDestroySpeed(level, pos);
            boolean canBreak = hardness >= 0.0F || LASER_BREAK_UNBREAKABLES;
            if (canBreak && breaks < LASER_MAX_BLOCK_BREAKS_PER_TICK) {
                level.destroyBlock(pos, LASER_DROP_BLOCKS, player);
                level.sendParticles(ParticleTypes.END_ROD,
                        pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                        3, 0.2, 0.2, 0.2, 0.05);
                breaks++;
            } else {
                beamLength = dist;
                break;
            }
        }

        Vec3 beamEnd = eyePos.add(look.scale(beamLength));

        // Twin white eye beams converging toward the impact point
        double stepSize = 0.65;
        int steps = Math.max(2, (int) (beamLength / stepSize));
        for (int i = 0; i <= steps; i++) {
            double f = i / (double) steps;
            double lx = Mth.lerp(f, leftEye.x, beamEnd.x);
            double ly = Mth.lerp(f, leftEye.y, beamEnd.y);
            double lz = Mth.lerp(f, leftEye.z, beamEnd.z);
            level.sendParticles(WHITE_LASER_DUST, lx, ly, lz, 1, 0.0, 0.0, 0.0, 0.0);
            if (i % 2 == 0) {
                double rx = Mth.lerp(f, rightEye.x, beamEnd.x);
                double ry = Mth.lerp(f, rightEye.y, beamEnd.y);
                double rz = Mth.lerp(f, rightEye.z, beamEnd.z);
                level.sendParticles(ParticleTypes.END_ROD, rx, ry, rz, 1, 0.0, 0.0, 0.0, 0.0);
            }
        }
        level.sendParticles(ParticleTypes.END_ROD,
                beamEnd.x, beamEnd.y, beamEnd.z, 4, 0.15, 0.15, 0.15, 0.06);

        // Damage every living target intersected by the beam every tick
        AABB sweepBox = new AABB(eyePos, beamEnd).inflate(0.75);
        List<LivingEntity> targets = level.getEntitiesOfClass(
                LivingEntity.class, sweepBox,
                e -> e != player && e.isAlive() && !e.isSpectator());
        for (LivingEntity target : targets) {
            if (target.getBoundingBox().inflate(0.35).clip(eyePos, beamEnd).isEmpty()) continue;
            target.invulnerableTime = 0;
            target.hurt(level.damageSources().playerAttack(player), LASER_DAMAGE_PER_TICK);
            level.sendParticles(ParticleTypes.END_ROD,
                    target.getX(), target.getY() + target.getBbHeight() * 0.5, target.getZ(),
                    3, 0.25, 0.25, 0.25, 0.08);
        }

        if (nextHeld % 4 == 1) {
            playSound(level, player.position(), "block.beacon.ambient", 0.45F, 1.9F);
        }
        if (breaks > 0 && nextHeld % 2 == 0) {
            playSound(level, beamEnd, "block.fire.extinguish", 0.3F, 1.65F);
        }
    }

    // ===== V (ABILITY_3): Creative-Style Flight (10s max) =====

    public static void onFlightInput(ServerPlayer player, boolean pressed) {
        if (!pressed) return;

        UUID id = player.getUUID();
        long now = player.level().getGameTime();

        if (FLIGHT_USED_TICKS.containsKey(id)) {
            stopFlight(player, now);
            return;
        }

        if (!player.isAlive() || !hasSuperStevePower(player)) return;

        long readyAt = FLIGHT_COOLDOWN_UNTIL.getOrDefault(id, 0L);
        if (now < readyAt) {
            showCooldown(player, "Flight", readyAt - now);
            return;
        }

        FLIGHT_USED_TICKS.put(id, 0);
        if (!player.isCreative() && !player.isSpectator()) {
            GRANTED_MAYFLY.add(id);
            player.getAbilities().mayfly = true;
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        }
        player.fallDistance = 0.0F;

        if (player.level() instanceof ServerLevel level) {
            playSound(level, player.position(), "entity.ender_dragon.flap", 0.85F, 1.3F);
            level.sendParticles(ParticleTypes.CLOUD,
                    player.getX(), player.getY() + 0.2, player.getZ(),
                    16, 0.65, 0.15, 0.65, 0.08);
        }
        player.displayClientMessage(Component.literal("Flight active (10.0s)"), true);
    }

    private static void stopFlight(ServerPlayer player, long now) {
        Integer used = FLIGHT_USED_TICKS.remove(player.getUUID());
        revokeGrantedMayfly(player);
        if (used == null) return;

        long cooldown = BASE_COOLDOWN_TICKS + used;
        FLIGHT_COOLDOWN_UNTIL.put(player.getUUID(), now + cooldown);
        player.fallDistance = 0.0F;
        player.displayClientMessage(
                Component.literal(String.format("Flight cooldown: %.1fs", cooldown / 20.0F)), true);
    }

    private static void revokeGrantedMayfly(ServerPlayer player) {
        if (!GRANTED_MAYFLY.remove(player.getUUID())) return;
        if (!player.isCreative() && !player.isSpectator()) {
            player.getAbilities().mayfly = false;
            player.getAbilities().flying = false;
            player.onUpdateAbilities();
        }
    }

    private static void tickFlight(ServerPlayer player, ServerLevel level, long now) {
        UUID id = player.getUUID();
        Integer used = FLIGHT_USED_TICKS.get(id);
        if (used == null) return;

        if (!player.isAlive() || !hasSuperStevePower(player)) {
            stopFlight(player, now);
            return;
        }

        int nextUsed = used + 1;
        FLIGHT_USED_TICKS.put(id, nextUsed);
        player.fallDistance = 0.0F;

        if (!player.isCreative() && !player.isSpectator() && !player.getAbilities().mayfly) {
            player.getAbilities().mayfly = true;
            player.onUpdateAbilities();
        }

        if (nextUsed % 2 == 0) {
            level.sendParticles(ParticleTypes.CLOUD,
                    player.getX(), player.getY() + 0.15, player.getZ(),
                    1, 0.2, 0.05, 0.2, 0.01);
        }
        if (nextUsed % 10 == 0) {
            float remaining = Math.max(0.0F, (FLIGHT_MAX_TICKS - nextUsed) / 20.0F);
            player.displayClientMessage(
                    Component.literal(String.format("Flight: %.1fs", remaining)), true);
        }

        if (nextUsed >= FLIGHT_MAX_TICKS) {
            stopFlight(player, now);
        }
    }

    // ===== X (ABILITY_4): Super-Sense (40-block red outline, 20s) =====

    public static void onSuperSenseInput(ServerPlayer player, boolean pressed) {
        if (!pressed || !player.isAlive() || !hasSuperStevePower(player)) return;

        UUID id = player.getUUID();
        long now = player.level().getGameTime();
        long readyAt = SENSE_COOLDOWN_UNTIL.getOrDefault(id, 0L);
        if (now < readyAt) {
            showCooldown(player, "Super-Sense", readyAt - now);
            return;
        }

        if (!(player.level() instanceof ServerLevel level)) return;
        SENSE_COOLDOWN_UNTIL.put(id, now + SENSE_COOLDOWN_TICKS);

        AABB search = player.getBoundingBox().inflate(SENSE_RADIUS);
        double maxDistSq = SENSE_RADIUS * SENSE_RADIUS;
        List<LivingEntity> found = level.getEntitiesOfClass(
                LivingEntity.class, search,
                e -> e != player && e.isAlive() && !e.isSpectator()
                        && e.distanceToSqr(player) <= maxDistSq);

        List<Integer> ids = new ArrayList<>(found.size());
        for (LivingEntity target : found) {
            ids.add(target.getId());
            target.addEffect(new MobEffectInstance(
                    MobEffects.GLOWING, SENSE_DURATION_TICKS, 0, false, false, false));

            if (SENSE_KNOCKBACK_STRENGTH > 0.0) {
                Vec3 push = target.position().subtract(player.position());
                double horiz = Math.sqrt(push.x * push.x + push.z * push.z);
                if (horiz > 0.01 && horiz < 12.0) {
                    target.push((push.x / horiz) * SENSE_KNOCKBACK_STRENGTH,
                            0.18, (push.z / horiz) * SENSE_KNOCKBACK_STRENGTH);
                    target.hurtMarked = true;
                }
            }
        }

        int[] idArray = ids.stream().mapToInt(Integer::intValue).toArray();
        PacketDistributor.sendToPlayer(player, new SuperSensePayload(idArray, SENSE_DURATION_TICKS));

        playSound(level, player.position(), "entity.warden.sonic_boom", 0.55F, 1.35F);
        playSound(level, player.position(), "block.beacon.activate", 0.7F, 1.6F);
        for (int i = 0; i < 24; i++) {
            double angle = i * (Math.PI * 2.0 / 24.0);
            level.sendParticles(ParticleTypes.END_ROD,
                    player.getX() + Math.cos(angle) * 2.2,
                    player.getY() + 1.0,
                    player.getZ() + Math.sin(angle) * 2.2,
                    1, 0.05, 0.05, 0.05, 0.12);
        }
        player.displayClientMessage(
                Component.literal("Super-Sense: " + idArray.length + " detected"), true);
    }

    // ===== Events & Cleanup =====

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        if (!(player.level() instanceof ServerLevel level)) return;

        long now = level.getGameTime();
        tickLaser(player, level, now);
        tickFlight(player, level, now);
    }

    @SubscribeEvent
    public static void onLivingFall(LivingFallEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && hasSuperStevePower(player)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            cleanupPlayer(player);
        }
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            cleanupPlayer(player);
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        LASER_HELD_TICKS.clear();
        LASER_COOLDOWN_UNTIL.clear();
        FLIGHT_USED_TICKS.clear();
        FLIGHT_COOLDOWN_UNTIL.clear();
        SENSE_COOLDOWN_UNTIL.clear();
        GRANTED_MAYFLY.clear();
    }

    private static void cleanupPlayer(ServerPlayer player) {
        UUID id = player.getUUID();
        LASER_HELD_TICKS.remove(id);
        FLIGHT_USED_TICKS.remove(id);
        revokeGrantedMayfly(player);
    }

    private static void showCooldown(ServerPlayer player, String label, long remainingTicks) {
        player.displayClientMessage(
                Component.literal(String.format("%s cooling down (%.1fs)", label, remainingTicks / 20.0F)),
                true);
    }

    private static void playSound(ServerLevel level, Vec3 pos, String soundId, float volume, float pitch) {
        SoundEvent event = BuiltInRegistries.SOUND_EVENT.get(
                ResourceLocation.fromNamespaceAndPath("minecraft", soundId));
        if (event != null) {
            level.playSound(null, pos.x, pos.y, pos.z, event, SoundSource.PLAYERS, volume, pitch);
        }
    }
}