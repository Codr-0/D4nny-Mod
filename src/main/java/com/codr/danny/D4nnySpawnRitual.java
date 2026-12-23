package com.codr.danny;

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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class D4nnySpawnRitual {

    public static final String PROGRESSION_SPAWN_TAG = "d4nny_progression_spawn";
    public static final String FORCED_RETURN_TAG = "d4nny_forced_return";
    public static final String RITUAL_DONE_TAG = "d4nny_ritual_done";

    private static final int SPEAK_DELAY_TICKS = 40;        // 2.0s after lightning
    private static final int FIGHT_PROMPT_DELAY_TICKS = 90; // 2.5s stare after first line
    private static final int REPLY_DELAY_TICKS = 14;        // 0.7s so reply appears below player chat
    private static final int VANISH_DELAY_TICKS = 45;       // ~1.5s pause after mercy line before vanish

    private static final long TEN_MINECRAFT_DAYS_TICKS = 240_000L; // 10 * 24,000 ticks
    private static final double FX_RADIUS = 64.0;
    private static final double SHOCKWAVE_RADIUS = 10.0;
    private static final double SHOCKWAVE_PUSH = 1.45;

    private static final String PROGRESSION_LINE =
            "seriously? a shield and a mace? what happened to this game";
    private static final String BOW_SCALED_PROGRESSION_LINE =
            "I know what you did to my brother, I will not hold back on you...";
    private static final String[] CASUAL_LINES = {
            "stop pulling me back in here.",
            "what version even is this.",
            "great. more 1.9+ garbage.",
            "alright. let's get this over with."
    };
    private static final String FIGHT_PROMPT_LINE = "fight?";
    private static final String YES_REPLY_LINE = "finally. don't cry when you get quickdropped.";
    private static final String NO_REPLY_LINE = "you're lucky I have mercy, I'll give you 10 days";
    private static final String FORCED_RETURN_LINE = "time's up. 10 days are over. fight.";

    private static final String[] HIT_FIGHT_PROMPT_LINES = {
            "guess that's a yes. don't cry when you get quickdropped.",
            "alright, taking that as a yes.",
            "didn't even bother typing huh. bet."
    };
    private static final String[] HIT_AFTER_MERCY_LINES = {
            "oh we're doing cheap shots now? forget the 10 days.",
            "nah you're not getting 10 days after that."
    };
    private static final String[] HIT_AFTER_NO_EARLY_LINES = {
            "said no and still swung? alright.",
            "typed no just to hit me anyway huh. bet."
    };
    private static final String HIT_RUSHED_YES_LINE = "couldn't even wait a second. alright.";
    private static final String HIT_FORCED_RETURN_LINE = "oh you're eager. alright, 10 days are up anyway.";
    private static final String[] HIT_IDLE_SUMMON_LINES = {
            "alright, guess we're doing this now.",
            "oh so you actually want to fight. bet.",
            "fair enough. let's go."
    };

    private static final Set<String> YES_WORDS = Set.of(
            "y", "yes", "yeah", "yea", "yep", "yup", "sure", "ok", "okay", "bet", "fight"
    );
    private static final Set<String> NO_WORDS = Set.of(
            "n", "no", "nah", "nope", "pass", "wait", "later"
    );
    private static final String[] YES_PREFIXES = {"yes", "yeah", "yea", "yep", "yup", "sure"};
    private static final String[] NO_PREFIXES = {"no", "nah", "nope"};

    private static int casualLineIndex = 0;
    private static int hitFightPromptIndex = 0;
    private static int hitAfterMercyIndex = 0;
    private static int hitAfterNoEarlyIndex = 0;
    private static int hitIdleSummonIndex = 0;
    private static final List<PendingRitual> PENDING = new ArrayList<>();
    private static final Map<UUID, StareSession> STARE_SESSIONS = new HashMap<>();
    private static final List<PendingReply> PENDING_REPLIES = new ArrayList<>();

    private static class PendingRitual {
        final ResourceKey<Level> dimension;
        final UUID entityId;
        final boolean progressionSpawn;
        final boolean forcedReturn;
        UUID targetPlayerId;
        Vec3 lastPos;
        int ticks = 0;

        PendingRitual(ResourceKey<Level> dimension, UUID entityId, Vec3 initialPos,
                      boolean progressionSpawn, boolean forcedReturn) {
            this.dimension = dimension;
            this.entityId = entityId;
            this.lastPos = initialPos;
            this.progressionSpawn = progressionSpawn;
            this.forcedReturn = forcedReturn;
        }
    }

    private static class StareSession {
        final ResourceKey<Level> dimension;
        final UUID dannyId;
        Vec3 lastDannyPos;

        StareSession(ResourceKey<Level> dimension, UUID dannyId, Vec3 lastDannyPos) {
            this.dimension = dimension;
            this.dannyId = dannyId;
            this.lastDannyPos = lastDannyPos;
        }
    }

    private static class PendingReply {
        final ResourceKey<Level> dimension;
        final UUID playerId;
        final UUID dannyId;
        final boolean accepted;
        Vec3 lastDannyPos;
        int ticks = 0;

        PendingReply(ResourceKey<Level> dimension, UUID playerId, UUID dannyId,
                     boolean accepted, Vec3 lastDannyPos) {
            this.dimension = dimension;
            this.playerId = playerId;
            this.dannyId = dannyId;
            this.accepted = accepted;
            this.lastDannyPos = lastDannyPos;
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        PENDING.clear();
        STARE_SESSIONS.clear();
        PENDING_REPLIES.clear();
    }

    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!(event.getEntity() instanceof D4nnyEntity danny)) return;

        if (event.loadedFromDisk()) {
            if (danny.isAlive()) {
                FakePlayerTabPresence.join(level, FakePlayerTabPresence.DANNY, false);
            }
            return;
        }
        if (danny.getPersistentData().getBoolean(RITUAL_DONE_TAG)) return;

        danny.getPersistentData().putBoolean(RITUAL_DONE_TAG, true);
        boolean progression = danny.getPersistentData().getBoolean(PROGRESSION_SPAWN_TAG);
        boolean forcedReturn = danny.getPersistentData().getBoolean(FORCED_RETURN_TAG);
        if (progression || forcedReturn) {
            danny.setPersistenceRequired();
        }
        // Task 1.4: fake-hit protected throughout the entire entrance phase
        BossCombatCore.setEntranceProtected(danny, true);
        PENDING.add(new PendingRitual(level.dimension(), danny.getUUID(), danny.position(),
                progression, forcedReturn));
    }

    @SubscribeEvent
    public static void onServerChat(ServerChatEvent event) {
        ServerPlayer player = event.getPlayer();
        if (!player.getData(ModAttachments.AWAITING_FIGHT_REPLY.get())) return;

        Boolean choice = parseFightChoice(event.getRawText());
        if (choice == null) return;

        if (!(player.level() instanceof ServerLevel level)) return;

        player.setData(ModAttachments.AWAITING_FIGHT_REPLY.get(), false);

        if (!choice) {
            long dueTime = level.getDayTime() + TEN_MINECRAFT_DAYS_TICKS;
            player.setData(ModAttachments.FIGHT_DUE_DAY_TIME.get(), dueTime);
        }

        UUID dannyId = null;
        Vec3 lastPos = player.position();
        StareSession session = STARE_SESSIONS.get(player.getUUID());
        if (session != null && session.dimension.equals(level.dimension())) {
            dannyId = session.dannyId;
            lastPos = session.lastDannyPos;
        } else {
            D4nnyEntity nearby = findNearestDanny(level, player.position(), FX_RADIUS);
            if (nearby != null) {
                dannyId = nearby.getUUID();
                lastPos = nearby.position();
            }
        }

        PENDING_REPLIES.add(new PendingReply(level.dimension(), player.getUUID(), dannyId, choice, lastPos));
    }

    @SubscribeEvent
    public static void onLivingDamagePost(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof D4nnyEntity danny)) return;
        if (!danny.isAlive()) return;
        if (!(danny.level() instanceof ServerLevel level)) return;
        if (!(event.getSource().getEntity() instanceof ServerPlayer attacker)) return;
        if (!attacker.isAlive() || attacker.isSpectator()) return;
        if (D4nnyCombatCore.isInFight(danny)) return;
        if (D4nnyFinale.isFinaleActor(danny)) return;

        // Ignore provocation during his opening entrance monologue so fake hits play cleanly without skipping it
        if (isInPendingIntro(level, danny.getUUID())) return;

        triggerHitProvocation(level, danny, attacker);
    }

    private static boolean isInPendingIntro(ServerLevel level, UUID dannyId) {
        for (PendingRitual r : PENDING) {
            if (r.dimension.equals(level.dimension()) && r.entityId.equals(dannyId)) {
                return true;
            }
        }
        return false;
    }

    private static void triggerHitProvocation(ServerLevel level, D4nnyEntity danny, ServerPlayer attacker) {
        UUID dannyId = danny.getUUID();

        boolean interruptedForcedReturn = false;
        Iterator<PendingRitual> pendingIt = PENDING.iterator();
        while (pendingIt.hasNext()) {
            PendingRitual r = pendingIt.next();
            if (r.dimension.equals(level.dimension()) && r.entityId.equals(dannyId)) {
                if (r.forcedReturn) {
                    interruptedForcedReturn = true;
                }
                pendingIt.remove();
            }
        }

        boolean wasAwaitingFightReply = false;
        var stareIt = STARE_SESSIONS.entrySet().iterator();
        while (stareIt.hasNext()) {
            Map.Entry<UUID, StareSession> entry = stareIt.next();
            StareSession session = entry.getValue();
            if (session.dimension.equals(level.dimension()) && session.dannyId.equals(dannyId)) {
                wasAwaitingFightReply = true;
                ServerPlayer waiting = level.getServer().getPlayerList().getPlayer(entry.getKey());
                if (waiting != null) {
                    waiting.setData(ModAttachments.AWAITING_FIGHT_REPLY.get(), false);
                }
                stareIt.remove();
            }
        }

        if (!wasAwaitingFightReply
                && !STARE_SESSIONS.containsKey(attacker.getUUID())
                && attacker.getData(ModAttachments.AWAITING_FIGHT_REPLY.get())) {
            wasAwaitingFightReply = true;
            attacker.setData(ModAttachments.AWAITING_FIGHT_REPLY.get(), false);
        }

        boolean brokeMercyAfterLine = false;
        boolean brokeMercyEarly = false;
        boolean rushedYes = false;
        Iterator<PendingReply> replyIt = PENDING_REPLIES.iterator();
        while (replyIt.hasNext()) {
            PendingReply pr = replyIt.next();
            if (pr.dimension.equals(level.dimension()) && dannyId.equals(pr.dannyId)) {
                if (pr.accepted) {
                    rushedYes = true;
                } else {
                    if (pr.ticks >= REPLY_DELAY_TICKS) {
                        brokeMercyAfterLine = true;
                    } else {
                        brokeMercyEarly = true;
                    }
                    ServerPlayer refuser = level.getServer().getPlayerList().getPlayer(pr.playerId);
                    if (refuser != null) {
                        refuser.removeData(ModAttachments.FIGHT_DUE_DAY_TIME.get());
                    }
                }
                replyIt.remove();
            }
        }

        String line;
        if (brokeMercyAfterLine) {
            line = HIT_AFTER_MERCY_LINES[hitAfterMercyIndex++ % HIT_AFTER_MERCY_LINES.length];
        } else if (brokeMercyEarly) {
            line = HIT_AFTER_NO_EARLY_LINES[hitAfterNoEarlyIndex++ % HIT_AFTER_NO_EARLY_LINES.length];
        } else if (rushedYes) {
            line = HIT_RUSHED_YES_LINE;
        } else if (wasAwaitingFightReply) {
            line = HIT_FIGHT_PROMPT_LINES[hitFightPromptIndex++ % HIT_FIGHT_PROMPT_LINES.length];
        } else if (interruptedForcedReturn) {
            line = HIT_FORCED_RETURN_LINE;
        } else {
            line = HIT_IDLE_SUMMON_LINES[hitIdleSummonIndex++ % HIT_IDLE_SUMMON_LINES.length];
        }

        lookAt(danny, attacker);
        sayLine(level, danny.position(), line);
        beginFight(level, danny, attacker);
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;

        tickPendingRituals(level);
        tickStareSessions(level);
        tickPendingReplies(level);
    }

    private static void tickPendingRituals(ServerLevel level) {
        if (PENDING.isEmpty()) return;

        Iterator<PendingRitual> it = PENDING.iterator();
        while (it.hasNext()) {
            PendingRitual r = it.next();
            if (!r.dimension.equals(level.dimension())) continue;

            Entity entity = level.getEntity(r.entityId);
            D4nnyEntity danny = (entity instanceof D4nnyEntity d && d.isAlive()) ? d : null;

            if (danny != null) {
                r.lastPos = danny.position();
                if (r.ticks == 0) {
                    ServerPlayer nearest = runImpact(level, danny);
                    if (nearest != null) {
                        r.targetPlayerId = nearest.getUUID();
                    }
                } else if (r.progressionSpawn) {
                    ServerPlayer target = r.targetPlayerId != null
                            ? level.getServer().getPlayerList().getPlayer(r.targetPlayerId)
                            : findNearestPlayer(level, r.lastPos, FX_RADIUS);
                    if (target != null && target.level() == level) {
                        danny.getNavigation().stop();
                        lookAt(danny, target);
                    }
                }
            } else if (r.ticks == 0) {
                it.remove();
                continue;
            }

            if (r.ticks == SPEAK_DELAY_TICKS) {
                sayLine(level, r.lastPos, pickIntroLine(danny, r.progressionSpawn, r.forcedReturn));

                if (!r.progressionSpawn) {
                    if (r.forcedReturn && danny != null) {
                        ServerPlayer target = findNearestPlayer(level, r.lastPos, FX_RADIUS);
                        beginFight(level, danny, target);
                    } else if (danny != null) {
                        // Casual non-progression summon finished its entrance line
                        BossCombatCore.setEntranceProtected(danny, false);
                    }
                    it.remove();
                    continue;
                }
            }

            if (r.progressionSpawn && r.ticks == FIGHT_PROMPT_DELAY_TICKS) {
                sayLine(level, r.lastPos, FIGHT_PROMPT_LINE);

                ServerPlayer target = r.targetPlayerId != null
                        ? level.getServer().getPlayerList().getPlayer(r.targetPlayerId)
                        : findNearestPlayer(level, r.lastPos, FX_RADIUS);
                if (target != null) {
                    target.setData(ModAttachments.AWAITING_FIGHT_REPLY.get(), true);
                    if (danny != null) {
                        STARE_SESSIONS.put(target.getUUID(),
                                new StareSession(level.dimension(), danny.getUUID(), danny.position()));
                    }
                }

                it.remove();
                continue;
            }

            r.ticks++;
        }
    }

    private static void tickStareSessions(ServerLevel level) {
        if (STARE_SESSIONS.isEmpty()) return;

        var it = STARE_SESSIONS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, StareSession> entry = it.next();
            StareSession session = entry.getValue();
            if (!session.dimension.equals(level.dimension())) continue;

            Entity entity = level.getEntity(session.dannyId);
            if (entity instanceof D4nnyEntity danny) {
                if (!danny.isAlive()) {
                    ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.getKey());
                    if (player != null) {
                        player.setData(ModAttachments.AWAITING_FIGHT_REPLY.get(), false);
                    }
                    FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, false);
                    it.remove();
                    continue;
                }
                session.lastDannyPos = danny.position();
                ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.getKey());
                if (player != null && player.level() == level && player.isAlive()) {
                    danny.getNavigation().stop();
                    lookAt(danny, player);
                }
            }
        }
    }

    private static void tickPendingReplies(ServerLevel level) {
        if (PENDING_REPLIES.isEmpty()) return;

        Iterator<PendingReply> it = PENDING_REPLIES.iterator();
        while (it.hasNext()) {
            PendingReply pr = it.next();
            if (!pr.dimension.equals(level.dimension())) continue;

            Entity entity = pr.dannyId != null ? level.getEntity(pr.dannyId) : null;
            D4nnyEntity danny = (entity instanceof D4nnyEntity d && d.isAlive()) ? d : null;
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(pr.playerId);

            if (danny != null) {
                pr.lastDannyPos = danny.position();
            }

            if (pr.ticks == REPLY_DELAY_TICKS) {
                sayLine(level, pr.lastDannyPos, pr.accepted ? YES_REPLY_LINE : NO_REPLY_LINE);
                if (pr.accepted) {
                    STARE_SESSIONS.remove(pr.playerId);
                    if (danny != null) {
                        beginFight(level, danny, player);
                    }
                    it.remove();
                    continue;
                }
            }

            if (!pr.accepted && pr.ticks >= VANISH_DELAY_TICKS) {
                STARE_SESSIONS.remove(pr.playerId);
                if (danny != null) {
                    vanishDanny(level, danny);
                }
                it.remove();
                continue;
            }

            pr.ticks++;
        }
    }

    private static void beginFight(ServerLevel level, D4nnyEntity danny, ServerPlayer target) {
        if (target != null && target.isAlive()) {
            // D4nnyCombatCore keeps fake-hit protection active during EQUIPPING and clears it on NEUTRAL_PACE
            D4nnyCombatCore.startFight(level, danny, target);
        }
    }

    private static void vanishDanny(ServerLevel level, D4nnyEntity danny) {
        BossCombatCore.setEntranceProtected(danny, false);
        Vec3 pos = danny.position();
        SoundEvent teleport = BuiltInRegistries.SOUND_EVENT.get(
                ResourceLocation.fromNamespaceAndPath("minecraft", "entity.enderman.teleport"));
        if (teleport != null) {
            level.playSound(null, pos.x, pos.y, pos.z, teleport, SoundSource.HOSTILE, 1.3F, 0.7F);
        }
        level.sendParticles(ParticleTypes.PORTAL,
                pos.x, pos.y + 1.0, pos.z, 40, 0.45, 0.9, 0.45, 0.35);
        level.sendParticles(ParticleTypes.REVERSE_PORTAL,
                pos.x, pos.y + 0.8, pos.z, 25, 0.4, 0.6, 0.4, 0.15);
        level.sendParticles(ParticleTypes.LARGE_SMOKE,
                pos.x, pos.y + 0.3, pos.z, 14, 0.5, 0.3, 0.5, 0.04);
        FakePlayerTabPresence.leave(level, FakePlayerTabPresence.DANNY, true);
        danny.discard();
    }

    private static String pickIntroLine(D4nnyEntity danny, boolean progressionSpawn, boolean forcedReturn) {
        if (forcedReturn) return FORCED_RETURN_LINE;
        if (progressionSpawn) {
            return BossSummonRituals.isDannyBowScaled(danny) ? BOW_SCALED_PROGRESSION_LINE : PROGRESSION_LINE;
        }
        String line = CASUAL_LINES[casualLineIndex % CASUAL_LINES.length];
        casualLineIndex++;
        return line;
    }

    private static Boolean parseFightChoice(String raw) {
        if (raw == null) return null;
        String cleaned = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").trim();
        if (cleaned.isEmpty()) return null;

        if (YES_WORDS.contains(cleaned)) return Boolean.TRUE;
        if (NO_WORDS.contains(cleaned)) return Boolean.FALSE;

        for (String prefix : YES_PREFIXES) {
            if (cleaned.startsWith(prefix + " ")) return Boolean.TRUE;
        }
        for (String prefix : NO_PREFIXES) {
            if (cleaned.startsWith(prefix + " ")) return Boolean.FALSE;
        }
        return null;
    }

    private static ServerPlayer runImpact(ServerLevel level, D4nnyEntity danny) {
        Vec3 pos = danny.position();

        ServerPlayer nearest = findNearestPlayer(level, pos, 48.0);
        if (nearest != null) {
            lookAt(danny, nearest);
        }

        LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(pos);
            bolt.setVisualOnly(true);
            level.addFreshEntity(bolt);
            FakePlayerTabPresence.join(level, FakePlayerTabPresence.DANNY);
        }

        SoundEvent portalSpawn = BuiltInRegistries.SOUND_EVENT.get(
                ResourceLocation.fromNamespaceAndPath("minecraft", "block.end_portal.spawn"));
        if (portalSpawn != null) {
            level.playSound(null, pos.x, pos.y, pos.z, portalSpawn, SoundSource.HOSTILE, 1.4F, 0.85F);
        }
        level.sendParticles(ParticleTypes.PORTAL,
                pos.x, pos.y + 1.0, pos.z, 45, 0.6, 0.9, 0.6, 0.35);
        level.sendParticles(ParticleTypes.REVERSE_PORTAL,
                pos.x, pos.y + 0.6, pos.z, 30, 0.5, 0.5, 0.5, 0.15);
        level.sendParticles(ParticleTypes.LARGE_SMOKE,
                pos.x, pos.y + 0.2, pos.z, 18, 0.8, 0.2, 0.8, 0.05);

        PacketDistributor.sendToPlayersNear(level, null, pos.x, pos.y, pos.z, FX_RADIUS,
                new AwakeningFxPayload(AwakeningFxPayload.ACTION_DANNY_SPAWN));

        spawnShockwave(level, danny, SHOCKWAVE_RADIUS, SHOCKWAVE_PUSH);
        return nearest;
    }

    private static void spawnShockwave(ServerLevel level, D4nnyEntity danny, double radius, double pushStrength) {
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
        for (LivingEntity target : level.getEntitiesOfClass(LivingEntity.class, box)) {
            if (target == danny || target.isSpectator()) continue;
            Vec3 diff = target.position().subtract(center);
            double dist = Math.max(0.5, diff.length());
            if (dist > radius) continue;

            double falloff = 1.0 - (dist / radius);
            Vec3 flatDir = new Vec3(diff.x, 0.0, diff.z).normalize();
            Vec3 push = flatDir.scale(pushStrength * falloff);
            target.push(push.x, 0.32 + 0.25 * falloff, push.z);

            if (target instanceof ServerPlayer player) {
                player.connection.send(new ClientboundSetEntityMotionPacket(player));
            }
        }
    }

    private static void lookAt(D4nnyEntity danny, Entity target) {
        double dx = target.getX() - danny.getX();
        double dy = target.getEyeY() - danny.getEyeY();
        double dz = target.getZ() - danny.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float pitch = (float) (-(Math.atan2(dy, horiz) * (180.0 / Math.PI)));
        danny.setYRot(yaw);
        danny.setYHeadRot(yaw);
        danny.yBodyRot = yaw;
        danny.setXRot(pitch);
    }

    private static ServerPlayer findNearestPlayer(ServerLevel level, Vec3 pos, double maxDist) {
        double bestSq = maxDist * maxDist;
        ServerPlayer best = null;
        for (ServerPlayer player : level.players()) {
            if (player.isSpectator()) continue;
            double dSq = player.distanceToSqr(pos);
            if (dSq <= bestSq) {
                bestSq = dSq;
                best = player;
            }
        }
        return best;
    }

    private static D4nnyEntity findNearestDanny(ServerLevel level, Vec3 pos, double maxDist) {
        AABB box = new AABB(pos, pos).inflate(maxDist);
        double bestSq = maxDist * maxDist;
        D4nnyEntity best = null;
        for (D4nnyEntity d : level.getEntitiesOfClass(D4nnyEntity.class, box, D4nnyEntity::isAlive)) {
            double dSq = d.distanceToSqr(pos);
            if (dSq <= bestSq) {
                bestSq = dSq;
                best = d;
            }
        }
        return best;
    }

    private static void sayLine(ServerLevel level, Vec3 pos, String line) {
        Component msg = Component.literal("<D4nny_> " + line);
        double maxDistSq = FX_RADIUS * FX_RADIUS;
        for (ServerPlayer player : level.getPlayers(p -> p.distanceToSqr(pos) <= maxDistSq)) {
            player.sendSystemMessage(msg);
        }
    }
}