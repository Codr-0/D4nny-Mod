package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class D4nnyFinale {

    // ===== Easily tunable finale timing & text (20 ticks = 1.0s) =====
    private static final int FAKE_DEATH_TICKS = 40;      // 2.0s "dead" before lightning
    private static final int REVIVE_STARE_TICKS = 22;    // 1.1s pause after lightning
    private static final int PLACE_SIGN_ACTION_TICK = 6;
    private static final int EQUIP_SWORD_BACK_TICK = 14;
    private static final int PLACE_SIGN_TOTAL_TICKS = 26;
    private static final int WALK_AWAY_TICKS = 55;       // ~2.75s walking away
    private static final int TURN_BACK_START_TICK = 10;  // 0.5s hesitant pause
    private static final int SAY_LINE_TICK = 24;
    private static final int DROP_SWORD_TICK = 36;
    private static final int LEAVE_TICK = 68;            // brief eye contact, then disconnect

    private static final String FINALE_LINE = "if you want it so badly, you can have it.";

    // Match these 4 lines to your D4nnySpawnRitual.java sign if you want them identical
    private static final String SIGN_LINE_1 = "";
    private static final String SIGN_LINE_2 = "gg.";
    private static final String SIGN_LINE_3 = "done with this.";
    private static final String SIGN_LINE_4 = "- D4nny_";

    private enum Stage {
        FAKE_DEAD,
        REVIVED_STARE,
        PLACE_SIGN,
        WALK_AWAY,
        STOP_AND_TURN
    }

    private static class FinaleSession {
        Stage stage = Stage.FAKE_DEAD;
        int stageTicks = 0;

        Vec3 deathPos = Vec3.ZERO;
        Vec3 awayDir = new Vec3(0.0, 0.0, 1.0);
        float lockedYaw = 0.0F;

        ItemStack savedFeet = ItemStack.EMPTY;
        ItemStack savedLegs = ItemStack.EMPTY;
        ItemStack savedChest = ItemStack.EMPTY;

        boolean signPlaced = false;
        boolean swordDrawn = false;
        boolean lineSent = false;
        boolean swordDropped = false;
    }

    private static final Map<UUID, FinaleSession> FINALES = new HashMap<>();

    static void begin(ServerLevel level, D4nnyEntity danny, D4nnyCombatCore.CombatSession s) {
        D4nnyCombatCore.cleanupUtilityState(level, danny, s);

        FinaleSession f = new FinaleSession();
        f.deathPos = danny.position();
        f.lockedYaw = danny.yBodyRot;
        f.savedFeet = danny.getItemBySlot(EquipmentSlot.FEET).copy();
        f.savedLegs = danny.getItemBySlot(EquipmentSlot.LEGS).copy();
        f.savedChest = danny.getItemBySlot(EquipmentSlot.CHEST).copy();

        danny.stopUsingItem();
        danny.clearFire();
        danny.getNavigation().stop();
        danny.setSprinting(false);
        danny.setSwimming(false);
        danny.setShiftKeyDown(false);
        danny.resetFallDistance();
        danny.removeAllEffects();
        danny.setHealth(1.0F);
        s.fallImmuneTicks = FAKE_DEATH_TICKS + 40;

        // Play death audio + vanilla-style puff, then clear equipment so armor doesn't float while invisible
        Vec3 center = danny.position();
        D4nnyCombatCore.playSound(level, center, "entity.player.death", SoundSource.HOSTILE, 1.35F, 1.0F);
        level.sendParticles(ParticleTypes.POOF, center.x, center.y + 0.9, center.z, 26, 0.35, 0.55, 0.35, 0.04);
        level.sendParticles(ParticleTypes.CLOUD, center.x, center.y + 0.5, center.z, 10, 0.35, 0.25, 0.35, 0.06);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, center.x, center.y + 0.9, center.z, 8, 0.35, 0.35, 0.35, 0.12);

        clearAllEquipment(danny);
        danny.setInvisible(true);
        danny.setSilent(true);
        danny.setNoGravity(true);
        danny.setDeltaMovement(Vec3.ZERO);
        danny.hurtMarked = true;

        FINALES.put(danny.getUUID(), f);
        s.enter(D4nnyCombatCore.State.FINALE_CUTSCENE);
    }

    static void tick(ServerLevel level, D4nnyEntity danny, ServerPlayer target, D4nnyCombatCore.CombatSession s) {
        FinaleSession f = FINALES.get(danny.getUUID());
        if (f == null) {
            finishAndLeave(level, danny);
            return;
        }

        danny.getNavigation().stop();
        s.fallImmuneTicks = Math.max(s.fallImmuneTicks, 20);

        switch (f.stage) {
            case FAKE_DEAD -> {
                danny.setDeltaMovement(Vec3.ZERO);
                if (danny.distanceToSqr(f.deathPos) > 0.01) {
                    danny.teleportTo(f.deathPos.x, f.deathPos.y, f.deathPos.z);
                }
                if (f.stageTicks >= FAKE_DEATH_TICKS) {
                    triggerLightningRevive(level, danny, target, f);
                    enterStage(f, Stage.REVIVED_STARE);
                }
            }
            case REVIVED_STARE -> {
                danny.setSprinting(false);
                Vec3 cur = danny.getDeltaMovement();
                danny.setDeltaMovement(0.0, danny.onGround() ? 0.0 : cur.y, 0.0);
                D4nnyCombatCore.turnBodyToward(danny, D4nnyCombatCore.flatDir(danny.position(), target.position()), 14.0F);
                D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_NORMAL, D4nnyCombatCore.PITCH_TURN_SPEED);

                if (f.stageTicks % 5 == 0) {
                    level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                            danny.getX(), danny.getY() + 1.0, danny.getZ(),
                            2, 0.4, 0.55, 0.4, 0.04);
                }

                if (f.stageTicks >= REVIVE_STARE_TICKS) {
                    D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.OAK_SIGN));
                    enterStage(f, Stage.PLACE_SIGN);
                }
            }
            case PLACE_SIGN -> {
                danny.setSprinting(false);
                Vec3 cur = danny.getDeltaMovement();
                danny.setDeltaMovement(0.0, danny.onGround() ? 0.0 : cur.y, 0.0);
                D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_NORMAL, D4nnyCombatCore.PITCH_TURN_SPEED);

                if (!f.signPlaced && f.stageTicks >= PLACE_SIGN_ACTION_TICK) {
                    f.signPlaced = true;
                    placeFinaleSign(level, danny, target);
                }

                if (!f.swordDrawn && f.stageTicks >= EQUIP_SWORD_BACK_TICK) {
                    f.swordDrawn = true;
                    ItemStack sword = new ItemStack(ModItems.THE_SWORD.get());
                    if (!sword.isEnchanted()) {
                        TheSwordItem.applyDefaultEnchantments(sword, level);
                    }
                    D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, sword);
                }

                if (f.stageTicks >= PLACE_SIGN_TOTAL_TICKS) {
                    f.awayDir = D4nnyCombatCore.flatDir(target.position(), danny.position());
                    enterStage(f, Stage.WALK_AWAY);
                }
            }
            case WALK_AWAY -> {
                danny.setSprinting(false);
                D4nnyCombatCore.turnBodyToward(danny, f.awayDir, 12.0F);
                D4nnyCombatCore.lookHeadAlongDirection(danny, f.awayDir, D4nnyCombatCore.HEAD_TURN_NORMAL, 8.0F);
                D4nnyCombatCore.steerHorizontal(danny, f.awayDir, 0.17);
                if (!danny.isInWater() && danny.onGround() && danny.horizontalCollision) {
                    D4nnyCombatCore.jumpWithBoost(danny, f.awayDir, 0.06);
                }

                if (f.stageTicks >= WALK_AWAY_TICKS) {
                    Vec3 cur = danny.getDeltaMovement();
                    danny.setDeltaMovement(0.0, cur.y, 0.0);
                    enterStage(f, Stage.STOP_AND_TURN);
                }
            }
            case STOP_AND_TURN -> {
                danny.setSprinting(false);
                Vec3 cur = danny.getDeltaMovement();
                danny.setDeltaMovement(0.0, danny.onGround() ? 0.0 : cur.y, 0.0);

                if (f.stageTicks < TURN_BACK_START_TICK) {
                    // Brief hesitant pause still facing away
                    D4nnyCombatCore.lookHeadAlongDirection(danny, f.awayDir, 10.0F, 12.0F);
                } else {
                    D4nnyCombatCore.lookHeadAt(danny, target, 18.0F, 14.0F);
                    D4nnyCombatCore.turnBodyToward(danny, D4nnyCombatCore.flatDir(danny.position(), target.position()), 8.5F);
                }

                if (!f.lineSent && f.stageTicks >= SAY_LINE_TICK) {
                    f.lineSent = true;
                    D4nnyCombatCore.sayLine(level, danny.position(), FINALE_LINE);
                }

                if (!f.swordDropped && f.stageTicks >= DROP_SWORD_TICK) {
                    f.swordDropped = true;
                    dropTheSword(level, danny, target);
                }

                if (f.stageTicks >= LEAVE_TICK) {
                    finishAndLeave(level, danny);
                    return;
                }
            }
        }

        f.stageTicks++;
    }

    static void abort(D4nnyEntity danny) {
        FinaleSession f = FINALES.remove(danny.getUUID());
        if (f != null) {
            danny.setInvisible(false);
            danny.setSilent(false);
            danny.setNoGravity(false);
        }
    }

    private static void triggerLightningRevive(ServerLevel level, D4nnyEntity danny, ServerPlayer target, FinaleSession f) {
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(f.deathPos.x, f.deathPos.y, f.deathPos.z);
            bolt.setVisualOnly(true);
            level.addFreshEntity(bolt);
        }

        danny.setInvisible(false);
        danny.setSilent(false);
        danny.setNoGravity(false);
        danny.setHealth(danny.getMaxHealth());

        // Restore Phase 2 armor (no helmet — it shattered entering Phase 2)
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.FEET, f.savedFeet);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.LEGS, f.savedLegs);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.CHEST, f.savedChest);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.HEAD, ItemStack.EMPTY);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, D4nnyCombatCore.createSword());

        Vec3 toPlayer = D4nnyCombatCore.flatDir(danny.position(), target.position());
        float yaw = (float) (Math.atan2(toPlayer.z, toPlayer.x) * (180.0 / Math.PI)) - 90.0F;
        danny.yBodyRot = yaw;
        danny.setYRot(yaw);
        danny.setYHeadRot(yaw);
        danny.setXRot(18.0F);
        f.lockedYaw = yaw;

        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, f.deathPos.x, f.deathPos.y + 1.0, f.deathPos.z,
                24, 0.5, 0.65, 0.5, 0.16);
        level.sendParticles(ParticleTypes.LARGE_SMOKE, f.deathPos.x, f.deathPos.y + 0.5, f.deathPos.z,
                14, 0.45, 0.35, 0.45, 0.04);
        D4nnyCombatCore.spawnPushShockwave(level, danny, 6.0, 0.90, 0.25);
    }

    private static void placeFinaleSign(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        BlockPos signPos = findSignSpot(level, danny, target);
        if (signPos == null) return;

        Vec3 toPlayer = D4nnyCombatCore.flatDir(Vec3.atCenterOf(signPos), target.position());
        float yawToPlayer = (float) (Math.atan2(toPlayer.z, toPlayer.x) * (180.0 / Math.PI)) - 90.0F;
        int rotation = RotationSegment.convertToSegment(yawToPlayer);

        BlockState signState = Blocks.OAK_SIGN.defaultBlockState()
                .setValue(StandingSignBlock.ROTATION, rotation);
        level.setBlock(signPos, signState, Block.UPDATE_ALL);

        if (level.getBlockEntity(signPos) instanceof SignBlockEntity sign) {
            SignText text = sign.getFrontText()
                    .setMessage(0, Component.literal(SIGN_LINE_1))
                    .setMessage(1, Component.literal(SIGN_LINE_2))
                    .setMessage(2, Component.literal(SIGN_LINE_3))
                    .setMessage(3, Component.literal(SIGN_LINE_4));
            sign.setText(text, true);
            sign.setChanged();
            level.sendBlockUpdated(signPos, signState, signState, Block.UPDATE_ALL);
        }

        danny.swing(InteractionHand.MAIN_HAND);
        D4nnyCombatCore.playSound(level, Vec3.atCenterOf(signPos), "block.wood.place", SoundSource.HOSTILE, 1.0F, 0.95F);
    }

    private static BlockPos findSignSpot(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        Vec3 fwd = D4nnyCombatCore.flatDir(danny.position(), target.position());
        BlockPos base = danny.blockPosition();
        BlockPos ahead1 = BlockPos.containing(danny.getX() + fwd.x, danny.getY(), danny.getZ() + fwd.z);
        BlockPos ahead2 = BlockPos.containing(danny.getX() + fwd.x * 2.0, danny.getY(), danny.getZ() + fwd.z * 2.0);
        BlockPos[] candidates = {
                ahead1, ahead1.above(), ahead1.below(),
                ahead2, base, base.above(),
                base.north(), base.south(), base.east(), base.west()
        };

        for (BlockPos pos : candidates) {
            BlockState at = level.getBlockState(pos);
            BlockState below = level.getBlockState(pos.below());
            if ((at.isAir() || at.canBeReplaced()) && below.isFaceSturdy(level, pos.below(), Direction.UP)) {
                return pos.immutable();
            }
        }
        return null;
    }

    private static void dropTheSword(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        ItemStack reward = new ItemStack(ModItems.THE_SWORD.get());
        if (!reward.isEnchanted()) {
            TheSwordItem.applyDefaultEnchantments(reward, level);
        }

        Vec3 spawnPos = new Vec3(danny.getX(), danny.getEyeY() - 0.3, danny.getZ());
        ItemEntity drop = new ItemEntity(level, spawnPos.x, spawnPos.y, spawnPos.z, reward);
        Vec3 toPlayer = D4nnyCombatCore.flatDir(danny.position(), target.position());
        drop.setDeltaMovement(toPlayer.x * 0.36, 0.24, toPlayer.z * 0.36);
        drop.setPickUpDelay(10);
        drop.setInvulnerable(true);
        drop.setUnlimitedLifetime();
        level.addFreshEntity(drop);

        danny.swing(InteractionHand.MAIN_HAND);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        D4nnyCombatCore.playSound(level, spawnPos, "entity.item.pickup", SoundSource.HOSTILE, 0.85F, 0.72F);
    }

    private static void finishAndLeave(ServerLevel level, D4nnyEntity danny) {
        FINALES.remove(danny.getUUID());
        FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, true);
        danny.discard();
    }

    private static void clearAllEquipment(D4nnyEntity danny) {
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            D4nnyCombatCore.equipNoDrop(danny, slot, ItemStack.EMPTY);
        }
    }

    private static void enterStage(FinaleSession f, Stage next) {
        f.stage = next;
        f.stageTicks = 0;
    }
}