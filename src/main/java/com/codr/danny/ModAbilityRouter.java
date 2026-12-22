package com.codr.danny;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@EventBusSubscriber(modid = D4nny.MODID)
public class ModAbilityRouter {

    public static final int ABILITY_1 = 0; // R - Weapon active (Bow Slice Arrow)
    public static final int ABILITY_2 = 1; // G - Hold Laser Eyes
    public static final int ABILITY_3 = 2; // V - Toggle Creative-style Flight (10s)
    public static final int ABILITY_4 = 3; // X - Super-Sense (40-block red outline, 20s)

    public static final int SLOT_COUNT = 4;

    private static final Map<UUID, BitSet> HELD_SLOTS = new HashMap<>();

    public static void handle(ServerPlayer player, int slot, boolean pressed) {
        if (slot < 0 || slot >= SLOT_COUNT) return;

        BitSet held = HELD_SLOTS.computeIfAbsent(player.getUUID(), id -> new BitSet(SLOT_COUNT));
        boolean wasHeld = held.get(slot);
        held.set(slot, pressed);

        if (pressed == wasHeld) return;

        switch (slot) {
            case ABILITY_1 -> handleAbility1(player, pressed);
            case ABILITY_2 -> SuperSteveManager.onLaserInput(player, pressed);
            case ABILITY_3 -> SuperSteveManager.onFlightInput(player, pressed);
            case ABILITY_4 -> SuperSteveManager.onSuperSenseInput(player, pressed);
            default -> { }
        }
    }

    public static boolean isHeld(UUID playerId, int slot) {
        if (slot < 0 || slot >= SLOT_COUNT) return false;
        BitSet held = HELD_SLOTS.get(playerId);
        return held != null && held.get(slot);
    }

    private static void handleAbility1(ServerPlayer player, boolean pressed) {
        if (!pressed || !player.isAlive()) return;
        if (player.getMainHandItem().is(ModItems.THE_BOW.get())
                || player.getOffhandItem().is(ModItems.THE_BOW.get())) {
            BowAbilityManager.tryArmSliceArrow(player);
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        HELD_SLOTS.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        HELD_SLOTS.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        HELD_SLOTS.clear();
    }
}
