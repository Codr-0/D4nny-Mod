package com.codr.danny;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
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
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class D4nnyFinale {

    private static final String RITUAL_DONE_TAG = "d4nny_ritual_done";
    private static final String FINALE_ACTOR_TAG = "d4nny_finale_actor";

    private static final EquipmentSlot[] COMBAT_SLOTS = {
            EquipmentSlot.MAINHAND,
            EquipmentSlot.OFFHAND,
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
    };

    // ===== Easily tunable finale timing & text (20 ticks = 1.0s) =====
    private static final int RESPAWN_DELAY_TICKS = 40;      // 2.0s after real death
    private static final int REVIVE_STARE_TICKS = 30;       // 1.5s stare after lightning respawn
    private static final int EQUIP_SIGN_WAIT_TICKS = 6;     // brief pull-out beat before placing
    private static final int SIGN_TICKS_PER_CHAR = 2;       // speed of typing out the sign
    private static final int SIGN_DONE_PAUSE_TICKS = 14;    // beat after finishing last letter
    private static final int SPRINT_AWAY_TICKS = 46;        // ~2.3s sprint-jumping away
    private static final int SPRINT_AWAY_MAX_TICKS = 64;    // safety cap if still airborne
    private static final double SPRINT_AWAY_SPEED = 0.36;

    private static final int TURN_BACK_START_TICK = 12;     // brief hesitant pause facing away
    private static final int SAY_LINE_TICK = 24;
    private static final int DROP_SWORD_TICK = 36;
    private static final int LIGHTNING_LEAVE_TICK = 64;     // eye contact, then lightning & leave

    private static final String SIGN_LINE_1 = "yeah, this is";
    private static final String SIGN_LINE_2 = "just not fair";
    private static final int SIGN_TOTAL_CHARS = SIGN_LINE_1.length() + SIGN_LINE_2.length();

    private static final String FINALE_LINE = "if you want it so badly, you can have it.";

    private static class PendingRespawn {
        final ResourceKey<Level> dimension;
        final EntityType<?> entityType;
        final UUID deadEntityId;
        final UUID targetId;
        final Vec3 deathPos;
        final ItemStack savedFeet;
        final ItemStack savedLegs;
        final ItemStack savedChest;
        int ticks = 0;

        PendingRespawn(ResourceKey<Level> dimension, EntityType<?> entityType, UUID deadEntityId,
                       UUID targetId, Vec3 deathPos, ItemStack feet, ItemStack legs, ItemStack chest) {
            this.dimension = dimension;
            this.entityType = entityType;
            this.deadEntityId = deadEntityId;
            this.targetId = targetId;
            this.deathPos = deathPos;
            this.savedFeet = feet;
            this.savedLegs = legs;
            this.savedChest = chest;
        }
    }

    private enum Stage {
        REVIVED_STARE,
        PULL_OUT_SIGN,
        TYPING_SIGN,
        SIGN_DONE_PAUSE,
        SPRINT_JUMP_AWAY,
        STOP_AND_DROP
    }

    private static class FinaleSession {
        final ResourceKey<Level> dimension;
        final UUID dannyId;
        final UUID targetId;

        Stage stage = Stage.REVIVED_STARE;
        int stageTicks = 0;

        BlockPos signPos = null;
        int lastTypedChars = 0;
        Vec3 awayDir = new Vec3(0.0, 0.0, 1.0);
        boolean lineSent = false;
        boolean swordDropped = false;

        FinaleSession(ResourceKey<Level> dimension, UUID dannyId, UUID targetId) {
            this.dimension = dimension;
            this.dannyId = dannyId;
            this.targetId = targetId;
        }

        void enter(Stage next) {
            this.stage = next;
            this.stageTicks = 0;
        }
    }

    private static final List<PendingRespawn> PENDING_RESPAWNS = new ArrayList<>();
    private static final Map<UUID, FinaleSession> ACTIVE_FINALES = new HashMap<>();

    public static boolean isPendingRespawn(UUID entityId) {
        for (PendingRespawn r : PENDING_RESPAWNS) {
            if (r.deadEntityId.equals(entityId)) return true;
        }
        return false;
    }

    public static boolean isFinaleActor(D4nnyEntity danny) {
        return danny.getPersistentData().getBoolean(FINALE_ACTOR_TAG)
                || ACTIVE_FINALES.containsKey(danny.getUUID());
    }

    @SubscribeEvent
    public static void onLivingIncomingDamage(LivingIncomingDamageEvent event) {
        if (!(event.getEntity() instanceof D4nnyEntity danny)) return;
        if (!isFinaleActor(danny)) return;
        if (!event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onLivingDeath(LivingDeathEvent event) {
        if (!(event.getEntity() instanceof D4nnyEntity danny)) return;
        if (!(danny.level() instanceof ServerLevel level)) return;

        // If the cutscene actor itself is force-killed (/kill), clean up Tab without looping
        if (danny.getPersistentData().getBoolean(FINALE_ACTOR_TAG)) {
            ACTIVE_FINALES.remove(danny.getUUID());
            if (!hasOtherLivingDanny(level, danny.getUUID())) {
                FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
            }
            return;
        }

        // Let /kill and void deaths clear him cleanly without spawning a finale
        if (event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            if (!hasOtherLivingDanny(level, danny.getUUID())) {
                FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
            }
            return;
        }

        boolean inActiveFight = D4nnyCombatCore.isInFight(danny);
        boolean killedByPlayer = event.getSource().getEntity() instanceof ServerPlayer;

        // Avoid falsely firing the finale (or dropping the_sword) if he drowns after the fight ends
        if (D4nnyCombatCore.getPhase(danny) < 2 || (!inActiveFight && !killedByPlayer)) {
            if (!hasOtherLivingDanny(level, danny.getUUID())) {
                FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
            }
            return;
        }

        // Prevent his combat armor/tools from scattering when he actually dies
        for (EquipmentSlot slot : COMBAT_SLOTS) {
            danny.setDropChance(slot, 0.0F);
        }

        UUID targetId = D4nnyCombatCore.getTargetId(danny);
        if (targetId == null && event.getSource().getEntity() instanceof ServerPlayer killer) {
            targetId = killer.getUUID();
        }
        if (targetId == null) {
            ServerPlayer nearest = findNearestPlayer(level, danny.position(), 128.0);
            if (nearest != null) targetId = nearest.getUUID();
        }

        // Keep him in Tab during the 2-second wait — only respawn if there's a player around
        if (targetId == null) {
            if (!hasOtherLivingDanny(level, danny.getUUID())) {
                FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
            }
            return;
        }

        PENDING_RESPAWNS.add(new PendingRespawn(
                level.dimension(),
                danny.getType(),
                danny.getUUID(),
                targetId,
                danny.position(),
                danny.getItemBySlot(EquipmentSlot.FEET).copy(),
                danny.getItemBySlot(EquipmentSlot.LEGS).copy(),
                danny.getItemBySlot(EquipmentSlot.CHEST).copy()
        ));
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        tickPendingRespawns(level);
        tickActiveFinales(level);
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        PENDING_RESPAWNS.clear();
        ACTIVE_FINALES.clear();
    }

    private static void tickPendingRespawns(ServerLevel level) {
        if (PENDING_RESPAWNS.isEmpty()) return;

        Iterator<PendingRespawn> it = PENDING_RESPAWNS.iterator();
        while (it.hasNext()) {
            PendingRespawn r = it.next();
            if (!r.dimension.equals(level.dimension())) continue;

            r.ticks++;
            if (r.ticks < RESPAWN_DELAY_TICKS) continue;

            it.remove();
            spawnRevivedDanny(level, r);
        }
    }

    private static void spawnRevivedDanny(ServerLevel level, PendingRespawn r) {
        ServerPlayer target = level.getServer().getPlayerList().getPlayer(r.targetId);
        if (target == null || !target.isAlive() || target.level() != level) {
            target = findNearestPlayer(level, r.deathPos, 128.0);
        }
        if (target == null) {
            if (!hasOtherLivingDanny(level, r.deadEntityId)) {
                FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
            }
            return;
        }

        // Guarantee he shows in Tab (no duplicate chat line if already listed)
        FakePlayerTabPresence.join(level, FakePlayerTabPresence.DANNY, false);

        Entity created = r.entityType.create(level);
        if (!(created instanceof D4nnyEntity danny)) {
            if (!hasOtherLivingDanny(level, r.deadEntityId)) {
                FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
            }
            return;
        }

        // Mark before addFreshEntity so D4nnySpawnRitual ignores this entity
        danny.getPersistentData().putBoolean(RITUAL_DONE_TAG, true);
        danny.getPersistentData().putBoolean(FINALE_ACTOR_TAG, true);
        danny.getPersistentData().putInt(D4nnyCombatCore.PHASE_NBT, 2);
        danny.setPersistenceRequired();
        danny.setCanPickUpLoot(false);

        // Keep him under pure cutscene control
        danny.goalSelector.disableControlFlag(Goal.Flag.MOVE);
        danny.goalSelector.disableControlFlag(Goal.Flag.JUMP);
        danny.goalSelector.disableControlFlag(Goal.Flag.LOOK);
        danny.goalSelector.disableControlFlag(Goal.Flag.TARGET);
        danny.targetSelector.disableControlFlag(Goal.Flag.TARGET);

        Vec3 toPlayer = D4nnyCombatCore.flatDir(r.deathPos, target.position());
        float yaw = (float) (Math.atan2(toPlayer.z, toPlayer.x) * (180.0 / Math.PI)) - 90.0F;
        danny.moveTo(r.deathPos.x, r.deathPos.y, r.deathPos.z, yaw, 0.0F);
        danny.yBodyRot = yaw;
        danny.setYHeadRot(yaw);

        D4nnyPhase2AI.applyMaxHealth(danny);
        danny.setHealth(danny.getMaxHealth());

        // Respawn naked (no armor) with just a PLAIN diamond sword (never the_sword in hand)
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.FEET, ItemStack.EMPTY);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.LEGS, ItemStack.EMPTY);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.CHEST, ItemStack.EMPTY);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.HEAD, ItemStack.EMPTY);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.OFFHAND, ItemStack.EMPTY);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, D4nnyCombatCore.createSword());

        level.addFreshEntity(danny);
        spawnVisualLightning(level, r.deathPos);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                r.deathPos.x, r.deathPos.y + 1.0, r.deathPos.z,
                24, 0.5, 0.65, 0.5, 0.16);
        level.sendParticles(ParticleTypes.LARGE_SMOKE,
                r.deathPos.x, r.deathPos.y + 0.5, r.deathPos.z,
                14, 0.45, 0.35, 0.45, 0.04);
        D4nnyCombatCore.spawnPushShockwave(level, danny, 6.0, 0.85, 0.25);

        ACTIVE_FINALES.put(danny.getUUID(),
                new FinaleSession(level.dimension(), danny.getUUID(), target.getUUID()));
    }

    private static void tickActiveFinales(ServerLevel level) {
        if (ACTIVE_FINALES.isEmpty()) return;

        var it = ACTIVE_FINALES.entrySet().iterator();
        while (it.hasNext()) {
            FinaleSession f = it.next().getValue();
            if (!f.dimension.equals(level.dimension())) continue;

            Entity entity = level.getEntity(f.dannyId);
            if (!(entity instanceof D4nnyEntity danny) || !danny.isAlive()) {
                if (!hasOtherLivingDanny(level, f.dannyId)) {
                    FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
                }
                it.remove();
                continue;
            }

            ServerPlayer target = level.getServer().getPlayerList().getPlayer(f.targetId);
            if (target == null || !target.isAlive() || target.level() != level) {
                target = findNearestPlayer(level, danny.position(), 128.0);
                if (target == null) {
                    finishAndLeave(level, danny);
                    it.remove();
                    continue;
                }
            }

            boolean done = tickFinaleStage(level, danny, target, f);
            if (done) {
                it.remove();
            } else {
                f.stageTicks++;
            }
        }
    }

    private static boolean tickFinaleStage(ServerLevel level, D4nnyEntity danny, ServerPlayer target, FinaleSession f) {
        danny.getNavigation().stop();
        danny.resetFallDistance();
        danny.setAirSupply(danny.getMaxAirSupply());

        switch (f.stage) {
            case REVIVED_STARE -> {
                stopHoriz(danny);
                danny.setSprinting(false);
                D4nnyCombatCore.turnBodyToward(danny, D4nnyCombatCore.flatDir(danny.position(), target.position()), 14.0F);
                D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_NORMAL, D4nnyCombatCore.PITCH_TURN_SPEED);

                if (f.stageTicks % 5 == 0) {
                    level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                            danny.getX(), danny.getY() + 1.0, danny.getZ(),
                            2, 0.4, 0.55, 0.4, 0.04);
                }

                if (f.stageTicks >= REVIVE_STARE_TICKS) {
                    D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, new ItemStack(Items.OAK_SIGN));
                    f.enter(Stage.PULL_OUT_SIGN);
                }
            }
            case PULL_OUT_SIGN -> {
                stopHoriz(danny);
                danny.setSprinting(false);
                D4nnyCombatCore.lookHeadAt(danny, target, D4nnyCombatCore.HEAD_TURN_NORMAL, D4nnyCombatCore.PITCH_TURN_SPEED);

                if (f.stageTicks >= EQUIP_SIGN_WAIT_TICKS) {
                    f.signPos = placeEmptySignNextToDanny(level, danny, target);
                    f.lastTypedChars = 0;
                    if (f.signPos != null) {
                        f.enter(Stage.TYPING_SIGN);
                    } else {
                        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, D4nnyCombatCore.createSword());
                        f.awayDir = D4nnyCombatCore.flatDir(target.position(), danny.position());
                        f.enter(Stage.SPRINT_JUMP_AWAY);
                    }
                }
            }
            case TYPING_SIGN -> {
                stopHoriz(danny);
                danny.setSprinting(false);
                if (f.signPos != null) {
                    Vec3 signCenter = Vec3.atCenterOf(f.signPos);
                    D4nnyCombatCore.turnBodyToward(danny, D4nnyCombatCore.flatDir(danny.position(), signCenter), 16.0F);
                    D4nnyCombatCore.lookHeadAtPos(danny, signCenter, D4nnyCombatCore.HEAD_TURN_FAST, D4nnyCombatCore.PITCH_TURN_SPEED);
                }

                int chars = Math.min(SIGN_TOTAL_CHARS, 1 + (f.stageTicks / SIGN_TICKS_PER_CHAR));
                if (chars > f.lastTypedChars) {
                    f.lastTypedChars = chars;
                    updateSignTyping(level, f.signPos, chars);
                    if (f.stageTicks % 6 == 0) {
                        danny.swing(InteractionHand.MAIN_HAND);
                    }
                    char typed = charAt(chars - 1);
                    if (typed != ' ' && f.signPos != null && chars % 2 == 1) {
                        D4nnyCombatCore.playSound(level, Vec3.atCenterOf(f.signPos),
                                "block.wood.hit", SoundSource.HOSTILE, 0.35F,
                                1.25F + level.random.nextFloat() * 0.30F);
                    }
                }

                if (chars >= SIGN_TOTAL_CHARS) {
                    f.enter(Stage.SIGN_DONE_PAUSE);
                }
            }
            case SIGN_DONE_PAUSE -> {
                stopHoriz(danny);
                danny.setSprinting(false);
                if (f.signPos != null) {
                    D4nnyCombatCore.lookHeadAtPos(danny, Vec3.atCenterOf(f.signPos),
                            D4nnyCombatCore.HEAD_TURN_NORMAL, D4nnyCombatCore.PITCH_TURN_SPEED);
                }

                if (f.stageTicks >= SIGN_DONE_PAUSE_TICKS) {
                    // Fake sword: plain diamond sword in hand (never the_sword)
                    D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, D4nnyCombatCore.createSword());
                    if (f.signPos != null
                            && danny.position().subtract(Vec3.atCenterOf(f.signPos)).horizontalDistanceSqr() > 0.04) {
                        f.awayDir = D4nnyCombatCore.flatDir(Vec3.atCenterOf(f.signPos), danny.position());
                    } else {
                        f.awayDir = D4nnyCombatCore.flatDir(target.position(), danny.position());
                    }
                    f.enter(Stage.SPRINT_JUMP_AWAY);
                }
            }
            case SPRINT_JUMP_AWAY -> {
                danny.setSprinting(true);
                D4nnyCombatCore.turnBodyToward(danny, f.awayDir, 18.0F);
                D4nnyCombatCore.lookHeadAlongDirection(danny, f.awayDir, D4nnyCombatCore.HEAD_TURN_FAST, 0.0F);
                D4nnyCombatCore.steerHorizontal(danny, f.awayDir, SPRINT_AWAY_SPEED);

                // Sprint-jump on land, or lift gently onto shore if escaping through water
                if (danny.isInWater()) {
                    if (danny.horizontalCollision) {
                        Vec3 cur = danny.getDeltaMovement();
                        danny.setDeltaMovement(cur.x + f.awayDir.x * 0.14, 0.38, cur.z + f.awayDir.z * 0.14);
                    }
                } else if (danny.onGround()) {
                    D4nnyCombatCore.jumpWithBoost(danny, f.awayDir, 0.12);
                }

                boolean readyToStop = f.stageTicks >= SPRINT_AWAY_TICKS && (danny.onGround() || danny.isInWater());
                if (readyToStop || f.stageTicks >= SPRINT_AWAY_MAX_TICKS) {
                    danny.setSprinting(false);
                    stopHoriz(danny);
                    f.enter(Stage.STOP_AND_DROP);
                }
            }
            case STOP_AND_DROP -> {
                danny.setSprinting(false);
                stopHoriz(danny);

                if (f.stageTicks < TURN_BACK_START_TICK) {
                    D4nnyCombatCore.lookHeadAlongDirection(danny, f.awayDir, 10.0F, 10.0F);
                } else {
                    D4nnyCombatCore.lookHeadAt(danny, target, 18.0F, 14.0F);
                    D4nnyCombatCore.turnBodyToward(danny,
                            D4nnyCombatCore.flatDir(danny.position(), target.position()), 9.0F);
                }

                if (!f.lineSent && f.stageTicks >= SAY_LINE_TICK) {
                    f.lineSent = true;
                    D4nnyCombatCore.sayLine(level, danny.position(), FINALE_LINE);
                }

                if (!f.swordDropped && f.stageTicks >= DROP_SWORD_TICK) {
                    f.swordDropped = true;
                    dropRealTheSword(level, danny, target);
                }

                if (f.stageTicks >= LIGHTNING_LEAVE_TICK) {
                    finishAndLeave(level, danny);
                    return true;
                }
            }
        }

        return false;
    }

    private static BlockPos placeEmptySignNextToDanny(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        BlockPos signPos = findSideSignSpot(level, danny, target);
        if (signPos == null) return null;

        // Point the sign's front text straight at D4nny_ (the one placing and typing on it).
        // If the fallback dropped it on D4nny_'s own block, fall back to the direction away from the player.
        Vec3 signCenter = Vec3.atCenterOf(signPos);
        Vec3 toDanny = danny.position().subtract(signCenter).horizontalDistanceSqr() > 0.01
                ? D4nnyCombatCore.flatDir(signCenter, danny.position())
                : D4nnyCombatCore.flatDir(target.position(), danny.position());
        float yawToDanny = (float) (-Mth.atan2(toDanny.x, toDanny.z) * (180.0 / Math.PI));
        int rotation = RotationSegment.convertToSegment(yawToDanny);

        BlockState signState = Blocks.OAK_SIGN.defaultBlockState()
                .setValue(StandingSignBlock.ROTATION, rotation);
        level.setBlock(signPos, signState, Block.UPDATE_ALL);

        if (level.getBlockEntity(signPos) instanceof SignBlockEntity sign) {
            SignText blank = sign.getFrontText()
                    .setMessage(0, Component.empty())
                    .setMessage(1, Component.empty())
                    .setMessage(2, Component.empty())
                    .setMessage(3, Component.empty());
            sign.setText(blank, true);
            sign.setChanged();
            level.sendBlockUpdated(signPos, signState, signState, Block.UPDATE_ALL);
        }

        danny.swing(InteractionHand.MAIN_HAND);
        D4nnyCombatCore.playSound(level, signCenter, "block.wood.place", SoundSource.HOSTILE, 1.0F, 0.95F);
        return signPos;
    }

    private static void updateSignTyping(ServerLevel level, BlockPos signPos, int chars) {
        if (signPos == null) return;
        if (!(level.getBlockEntity(signPos) instanceof SignBlockEntity sign)) return;

        int l1Len = Math.min(chars, SIGN_LINE_1.length());
        String l1 = SIGN_LINE_1.substring(0, l1Len);
        String l2 = chars > SIGN_LINE_1.length()
                ? SIGN_LINE_2.substring(0, Math.min(chars - SIGN_LINE_1.length(), SIGN_LINE_2.length()))
                : "";

        SignText text = sign.getFrontText()
                .setMessage(0, Component.empty())
                .setMessage(1, Component.literal(l1))
                .setMessage(2, Component.literal(l2))
                .setMessage(3, Component.empty());
        sign.setText(text, true);
        sign.setChanged();
        BlockState state = level.getBlockState(signPos);
        level.sendBlockUpdated(signPos, state, state, Block.UPDATE_ALL);
    }

    private static char charAt(int index) {
        if (index < SIGN_LINE_1.length()) return SIGN_LINE_1.charAt(index);
        int i2 = index - SIGN_LINE_1.length();
        return i2 < SIGN_LINE_2.length() ? SIGN_LINE_2.charAt(i2) : ' ';
    }

    private static BlockPos findSideSignSpot(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        Vec3 toPlayer = D4nnyCombatCore.flatDir(danny.position(), target.position());
        Vec3 side = new Vec3(-toPlayer.z, 0.0, toPlayer.x);

        BlockPos right = BlockPos.containing(danny.getX() + side.x * 1.4, danny.getY(), danny.getZ() + side.z * 1.4);
        BlockPos left = BlockPos.containing(danny.getX() - side.x * 1.4, danny.getY(), danny.getZ() - side.z * 1.4);
        BlockPos ahead = BlockPos.containing(danny.getX() + toPlayer.x * 1.4, danny.getY(), danny.getZ() + toPlayer.z * 1.4);
        BlockPos base = danny.blockPosition();

        BlockPos[] candidates = {
                right, right.above(), right.below(),
                left, left.above(), left.below(),
                ahead, ahead.above(), ahead.below(),
                base.north(), base.south(), base.east(), base.west(),
                base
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

    private static void dropRealTheSword(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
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

        // Clear the fake plain diamond sword from his hand
        danny.swing(InteractionHand.MAIN_HAND);
        D4nnyCombatCore.equipNoDrop(danny, EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        D4nnyCombatCore.playSound(level, spawnPos, "entity.item.pickup", SoundSource.HOSTILE, 0.85F, 0.72F);
    }

    private static void finishAndLeave(ServerLevel level, D4nnyEntity danny) {
        Vec3 pos = danny.position();
        spawnVisualLightning(level, pos);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, pos.x, pos.y + 1.0, pos.z,
                22, 0.45, 0.6, 0.45, 0.14);
        level.sendParticles(ParticleTypes.POOF, pos.x, pos.y + 0.9, pos.z,
                16, 0.35, 0.55, 0.35, 0.04);

        FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, true);
        danny.discard();
    }

    private static void spawnVisualLightning(ServerLevel level, Vec3 pos) {
        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(pos.x, pos.y, pos.z);
            bolt.setVisualOnly(true);
            level.addFreshEntity(bolt);
        }
    }

    private static void stopHoriz(D4nnyEntity danny) {
        Vec3 cur = danny.getDeltaMovement();
        double vy;
        if (danny.isInWater()) {
            vy = danny.isUnderWater() ? Mth.lerp(0.20, cur.y, 0.05) : Mth.lerp(0.20, cur.y, 0.0);
        } else {
            vy = danny.onGround() ? 0.0 : cur.y;
        }
        danny.setDeltaMovement(0.0, vy, 0.0);
    }

    private static boolean hasOtherLivingDanny(ServerLevel level, UUID excludeId) {
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof D4nnyEntity d && d.isAlive() && !d.getUUID().equals(excludeId)) {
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
}