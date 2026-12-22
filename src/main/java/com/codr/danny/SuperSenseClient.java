package com.codr.danny;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

@EventBusSubscriber(modid = D4nny.MODID, value = Dist.CLIENT)
public class SuperSenseClient {

    private static final String TEAM_NAME = "d4nny_supersense_red";
    private static final Map<String, SavedTeam> ACTIVE_TARGETS = new HashMap<>();

    private record SavedTeam(String previousTeamName, long expireGameTime) {}

    public static void activate(SuperSensePayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        Scoreboard sb = mc.level.getScoreboard();
        PlayerTeam redTeam = sb.getPlayerTeam(TEAM_NAME);
        if (redTeam == null) {
            redTeam = sb.addPlayerTeam(TEAM_NAME);
        }
        redTeam.setColor(ChatFormatting.RED);

        long expireAt = mc.level.getGameTime() + payload.durationTicks();
        for (int entityId : payload.entityIds()) {
            Entity entity = mc.level.getEntity(entityId);
            if (entity == null) continue;

            String scoreboardName = entity.getScoreboardName();
            SavedTeam existing = ACTIVE_TARGETS.get(scoreboardName);
            if (existing != null) {
                ACTIVE_TARGETS.put(scoreboardName,
                        new SavedTeam(existing.previousTeamName(), expireAt));
                continue;
            }

            PlayerTeam current = sb.getPlayersTeam(scoreboardName);
            String prevName = (current != null && !TEAM_NAME.equals(current.getName()))
                    ? current.getName()
                    : null;

            sb.addPlayerToTeam(scoreboardName, redTeam);
            ACTIVE_TARGETS.put(scoreboardName, new SavedTeam(prevName, expireAt));
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            ACTIVE_TARGETS.clear();
            return;
        }
        if (ACTIVE_TARGETS.isEmpty()) return;

        long now = mc.level.getGameTime();
        Scoreboard sb = mc.level.getScoreboard();
        PlayerTeam redTeam = sb.getPlayerTeam(TEAM_NAME);

        Iterator> it = ACTIVE_TARGETS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, SavedTeam> entry = it.next();
            SavedTeam saved = entry.getValue();
            if (now < saved.expireGameTime()) continue;

            String name = entry.getKey();
            PlayerTeam current = sb.getPlayersTeam(name);
            if (redTeam != null && current == redTeam) {
                sb.removePlayerFromTeam(name, redTeam);
            }
            if (saved.previousTeamName() != null) {
                PlayerTeam prev = sb.getPlayerTeam(saved.previousTeamName());
                if (prev != null && sb.getPlayersTeam(name) == null) {
                    sb.addPlayerToTeam(name, prev);
                }
            }
            it.remove();
        }
    }
}