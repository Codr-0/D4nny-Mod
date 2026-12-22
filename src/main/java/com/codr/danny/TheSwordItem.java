package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.Tiers;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.function.Predicate;

public class TheSwordItem extends SwordItem {

    private static final double LAUNCH_POWER = 1.9;
    private static final int DASH_COOLDOWN_TICKS = 25; // 1.25s

    private static final double MEGA_LAUNCH_POWER = 3.85; // just under vanilla's 3.9/axis clamp
    private static final int MEGA_DASH_COOLDOWN_TICKS = 45; // 2.25s
    public static final int MEGA_CRATER_RADIUS = 3; // rough TNT blast size

    public static final float SMASH_ATTACK_FALL_THRESHOLD = 2.0F;
    private static final float SMASH_ATTACK_HEAVY_THRESHOLD = 5.0F;
    private static final double SMASH_ATTACK_KNOCKBACK_RADIUS = 3.5;
    private static final double SMASH_ATTACK_KNOCKBACK_POWER = 0.7;

    public TheSwordItem(Properties properties) {
        super(Tiers.DIAMOND, properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        // Don't let dashes interrupt the awakening cutscene
        if (AwakeningSequence.isActive(player.getUUID())
                || BowAwakeningSequence.isActive(player.getUUID())) {
            return InteractionResultHolder.pass(stack);
        }

        if (!level.isClientSide && level instanceof ServerLevel serverLevel) {
            if (player.isShiftKeyDown()) {
                performMegaDash(serverLevel, player);
            } else {
                performNormalDash(serverLevel, player);
            }
        }

        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    private void performNormalDash(ServerLevel level, Player player) {
        Vec3 look = player.getLookAngle().normalize();
        Vec3 velocity = look.scale(LAUNCH_POWER);

        // Tiny upward lift if dashing flat across ground so friction doesn't eat the launch
        if (player.onGround() && velocity.y < 0.25) {
            velocity = new Vec3(velocity.x, 0.35, velocity.z);
        }

        player.setDeltaMovement(velocity);
        player.hurtMarked = true;
        player.fallDistance = 0.0F;
        player.getCooldowns().addCooldown(this, DASH_COOLDOWN_TICKS);
        ModEvents.grantSafeTicks(player.getUUID(), 100); // 5s fall-damage grace

        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.WIND_CHARGE_THROW, SoundSource.PLAYERS, 1.0F, 0.85F);
        level.sendParticles(ParticleTypes.CLOUD,
                player.getX(), player.getY() + 0.5, player.getZ(),
                12, 0.3, 0.2, 0.3, 0.08);
    }

    private void performMegaDash(ServerLevel level, Player player) {
        Vec3 look = player.getLookAngle().normalize();
        Vec3 velocity = look.scale(MEGA_LAUNCH_POWER);

        // Higher ground lift so flat mega-dashes clear terrain instead of scraping dirt
        if (player.onGround() && velocity.y < 0.75) {
            velocity = new Vec3(velocity.x, 0.75, velocity.z);
        }

        velocity = new Vec3(
                Mth.clamp(velocity.x, -3.9, 3.9),
                Mth.clamp(velocity.y, -3.9, 3.9),
                Mth.clamp(velocity.z, -3.9, 3.9)
        );

        player.setDeltaMovement(velocity);
        player.hurtMarked = true;
        player.fallDistance = 0.0F;
        player.getCooldowns().addCooldown(this, MEGA_DASH_COOLDOWN_TICKS);
        ModEvents.grantSafeTicks(player.getUUID(), 180); // 9s grace covers full ~60-block vertical arcs

        // Slight camera shake via the existing client FX channel
        if (player instanceof ServerPlayer serverPlayer) {
            PacketDistributor.sendToPlayer(serverPlayer,
                    new AwakeningFxPayload(AwakeningFxPayload.ACTION_MEGA_DASH));
        }

        // Small TNT-sized crater right beneath the player (safe around signs, bedrock & chests)
        carveSmallCrater(level, player.blockPosition().below(), MEGA_CRATER_RADIUS);

        // Blast & wind burst audio/visuals
        SoundEvent explode = BuiltInRegistries.SOUND_EVENT.get(
                ResourceLocation.fromNamespaceAndPath("minecraft", "entity.generic.explode"));
        if (explode != null) {
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    explode, SoundSource.PLAYERS, 1.4F, 0.95F);
        }
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.WIND_CHARGE_THROW, SoundSource.PLAYERS, 1.3F, 0.55F);

        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER,
                player.getX(), player.getY() + 0.3, player.getZ(),
                1, 0.2, 0.1, 0.2, 0.0);
        level.sendParticles(ParticleTypes.CLOUD,
                player.getX(), player.getY() + 0.4, player.getZ(),
                26, 0.9, 0.25, 0.9, 0.22);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                player.getX(), player.getY() + 0.5, player.getZ(),
                18, 0.6, 0.4, 0.6, 0.25);
    }

    public static void carveSmallCrater(ServerLevel level, BlockPos center, int radius) {
        int rSq = radius * radius;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dy = -radius; dy <= 1; dy++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    int distSq = dx * dx + dy * dy + dz * dz;
                    if (distSq > rSq) continue;
                    // Break up the outer rim so it looks blasted rather than geometric
                    if (distSq >= rSq - 2 && level.random.nextFloat() < 0.35F) continue;

                    BlockPos pos = center.offset(dx, dy, dz);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getDestroySpeed(level, pos) < 0) continue; // bedrock, etc.
                    if (state.is(BlockTags.ALL_SIGNS)) continue;         // keep D4nny_'s sign safe
                    if (level.getBlockEntity(pos) != null) continue;     // keep chests/furnaces safe

                    level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                }
            }
        }
    }

    @Override
    public boolean hurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
        if (attacker instanceof ServerPlayer serverplayer && canSmashAttack(serverplayer)) {
            ServerLevel serverlevel = (ServerLevel) attacker.level();

            // Exact vanilla Mace fall-damage impulse tracking
            if (serverplayer.isIgnoringFallDamageFromCurrentImpulse() && serverplayer.currentImpulseImpactPos != null) {
                if (serverplayer.currentImpulseImpactPos.y > serverplayer.position().y) {
                    serverplayer.currentImpulseImpactPos = serverplayer.position();
                }
            } else {
                serverplayer.currentImpulseImpactPos = serverplayer.position();
            }

            serverplayer.setIgnoreFallDamageFromCurrentImpulse(true);
            serverplayer.setDeltaMovement(serverplayer.getDeltaMovement().with(Direction.Axis.Y, 0.01));
            serverplayer.connection.send(new ClientboundSetEntityMotionPacket(serverplayer));

            // Exact vanilla Mace ground / heavy / air sound logic
            if (target.onGround()) {
                serverplayer.setSpawnExtraParticlesOnFall(true);
                SoundEvent soundevent = serverplayer.fallDistance > SMASH_ATTACK_HEAVY_THRESHOLD
                        ? SoundEvents.MACE_SMASH_GROUND_HEAVY
                        : SoundEvents.MACE_SMASH_GROUND;
                serverlevel.playSound(null, serverplayer.getX(), serverplayer.getY(), serverplayer.getZ(),
                        soundevent, serverplayer.getSoundSource(), 1.0F, 1.0F);
            } else {
                serverlevel.playSound(null, serverplayer.getX(), serverplayer.getY(), serverplayer.getZ(),
                        SoundEvents.MACE_SMASH_AIR, serverplayer.getSoundSource(), 1.0F, 1.0F);
            }

            // Guarantee the normal crit sound layers with the Mace smash (even mid-sprint/dash)
            serverlevel.playSound(null, serverplayer.getX(), serverplayer.getY(), serverplayer.getZ(),
                    SoundEvents.PLAYER_ATTACK_CRIT, serverplayer.getSoundSource(), 1.0F, 1.0F);

            knockback(serverlevel, serverplayer, target);
        }

        return true;
    }

    @Override
    public void postHurtEnemy(ItemStack stack, LivingEntity target, LivingEntity attacker) {
        super.postHurtEnemy(stack, target, attacker);
        if (canSmashAttack(attacker)) {
            attacker.resetFallDistance();
        }
    }

    public static boolean canSmashAttack(LivingEntity entity) {
        return entity.fallDistance >= SMASH_ATTACK_FALL_THRESHOLD && !entity.isFallFlying();
    }

    private static void knockback(Level level, Player player, Entity entity) {
        level.levelEvent(2013, entity.getOnPos(), 750);
        level.getEntitiesOfClass(LivingEntity.class, entity.getBoundingBox().inflate(SMASH_ATTACK_KNOCKBACK_RADIUS),
                knockbackPredicate(player, entity)).forEach(nearby -> {
            Vec3 diff = nearby.position().subtract(entity.position());
            double power = getKnockbackPower(player, nearby, diff);
            Vec3 push = diff.normalize().scale(power);
            if (power > 0.0) {
                nearby.push(push.x, SMASH_ATTACK_KNOCKBACK_POWER, push.z);
                if (nearby instanceof ServerPlayer serverplayer) {
                    serverplayer.connection.send(new ClientboundSetEntityMotionPacket(serverplayer));
                }
            }
        });
    }

    private static Predicate<LivingEntity> knockbackPredicate(Player player, Entity entity) {
        return nearby -> {
            if (nearby.isSpectator()) return false;
            if (nearby == player || nearby == entity) return false;
            if (player.isAlliedTo(nearby)) return false;
            if (nearby instanceof TamableAnimal tamable
                    && tamable.isTame()
                    && player.getUUID().equals(tamable.getOwnerUUID())) {
                return false;
            }
            if (nearby instanceof ArmorStand armorStand && armorStand.isMarker()) return false;
            return entity.distanceToSqr(nearby) <= SMASH_ATTACK_KNOCKBACK_RADIUS * SMASH_ATTACK_KNOCKBACK_RADIUS;
        };
    }

    private static double getKnockbackPower(Player player, LivingEntity entity, Vec3 diff) {
        return (SMASH_ATTACK_KNOCKBACK_RADIUS - diff.length())
                * SMASH_ATTACK_KNOCKBACK_POWER
                * (player.fallDistance > SMASH_ATTACK_HEAVY_THRESHOLD ? 2 : 1)
                * (1.0 - entity.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
    }

    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slotId, boolean isSelected) {
        if (level.isClientSide || !(entity instanceof ServerPlayer player)) return;

        // Auto-apply enchantments if received bare (e.g. via /give or Creative tab)
        if (!stack.isEnchanted()) {
            applyDefaultEnchantments(stack, level);
        }

        // Infinite Dolphin's Grace (no swirl particles; swap last arg to false to hide the HUD icon too)
        if (!player.hasEffect(MobEffects.DOLPHINS_GRACE)) {
            player.addEffect(new MobEffectInstance(
                    MobEffects.DOLPHINS_GRACE,
                    MobEffectInstance.INFINITE_DURATION,
                    0,
                    false,
                    false,
                    true
            ));
        }

        // One-time awakening event triggers on pickup/obtain, even in Creative
        if (!player.getData(ModAttachments.AWAKENED.get())) {
            ModEvents.triggerSwordAwakening(player);
        }
    }

    public static void applyDefaultEnchantments(ItemStack stack, Level level) {
        var enchants = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.SHARPNESS), 5);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.SWEEPING_EDGE), 3);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.FIRE_ASPECT), 2);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.LOOTING), 3);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.KNOCKBACK), 2);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.UNBREAKING), 3);
        stack.enchant(enchants.getHolderOrThrow(Enchantments.MENDING), 1);
    }
}