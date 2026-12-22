package com.codr.danny;

import com.mojang.authlib.GameProfile;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class FakePlayerTabPresence {

    public static final String DANNY = "D4nny_";
    public static final String RYL3Y = "Ryl3y_";
    public static final String N0AH = "N0ah_";

    private static final EnumSet<ClientboundPlayerInfoUpdatePacket.Action> TAB_ACTIONS = EnumSet.of(
            ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LATENCY,
            ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME
    );

    private record TabEntry(String key, String name, UUID uuid, GameProfile profile) {}

    private static final Map<String, TabEntry> CACHE = new HashMap<>();
    private static final Map<String, TabEntry> ACTIVE = new LinkedHashMap<>();

    private static TabEntry entryFor(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        return CACHE.computeIfAbsent(key, k -> {
            UUID uuid = UUID.nameUUIDFromBytes(("D4nnyMod_FakeTab:" + k).getBytes(StandardCharsets.UTF_8));
            return new TabEntry(k, name, uuid, new GameProfile(uuid, name));
        });
    }

    /** Announces "<name> joined the game" (yellow) and adds them to everyone's Tab list. */
    public static void join(ServerLevel level, String name) {
        join(level, name, true);
    }

    /** Adds "<name>" to Tab; set announceChat = false to restore silently (e.g. chunk reload). */
    public static void join(ServerLevel level, String name, boolean announceChat) {
        if (name == null || name.isBlank()) return;
        TabEntry entry = entryFor(name);
        if (ACTIVE.putIfAbsent(entry.key(), entry) != null) return;

        FakePlayer fake = FakePlayerFactory.get(level, entry.profile());
        ClientboundPlayerInfoUpdatePacket packet =
                new ClientboundPlayerInfoUpdatePacket(TAB_ACTIONS, List.of(fake));
        for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
            player.connection.send(packet);
        }

        if (announceChat) {
            Component msg = Component.translatable("multiplayer.player.joined", entry.name())
                    .withStyle(ChatFormatting.YELLOW);
            level.getServer().getPlayerList().broadcastSystemMessage(msg, false);
        }
    }

    /** Removes "<name>" from Tab, optionally broadcasting "<name> left the game" (yellow). */
    public static void leave(ServerLevel level, String name, boolean announceChat) {
        if (name == null || name.isBlank()) return;
        TabEntry entry = ACTIVE.remove(name.toLowerCase(Locale.ROOT));
        if (entry == null) return;

        ClientboundPlayerInfoRemovePacket packet =
                new ClientboundPlayerInfoRemovePacket(List.of(entry.uuid()));
        for (ServerPlayer player : level.getServer().getPlayerList().getPlayers()) {
            player.connection.send(packet);
        }

        if (announceChat) {
            Component msg = Component.translatable("multiplayer.player.left", entry.name())
                    .withStyle(ChatFormatting.YELLOW);
            level.getServer().getPlayerList().broadcastSystemMessage(msg, false);
        }
    }

    public static void leaveAll(ServerLevel level, boolean announceChat) {
        for (TabEntry entry : new ArrayList<>(ACTIVE.values())) {
            leave(level, entry.name(), announceChat);
        }
    }

    public static boolean isListed(String name) {
        return name != null && !name.isBlank() && ACTIVE.containsKey(name.toLowerCase(Locale.ROOT));
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (ACTIVE.isEmpty() || !(event.getEntity() instanceof ServerPlayer player)) return;

        ServerLevel level = player.serverLevel();
        List<ServerPlayer> bots = new ArrayList<>(ACTIVE.size());
        for (TabEntry entry : ACTIVE.values()) {
            bots.add(FakePlayerFactory.get(level, entry.profile()));
        }
        player.connection.send(new ClientboundPlayerInfoUpdatePacket(TAB_ACTIONS, bots));
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        ACTIVE.clear();
    }
}