package com.codr.danny;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.Arrays;

@EventBusSubscriber(modid = D4nny.MODID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public class ModKeybinds {

    public static final String CATEGORY = "key.categories.d4nny";

    public static final KeyMapping ABILITY_1 = make("key.d4nny.ability_1", GLFW.GLFW_KEY_R);
    public static final KeyMapping ABILITY_2 = make("key.d4nny.ability_2", GLFW.GLFW_KEY_G);
    public static final KeyMapping ABILITY_3 = make("key.d4nny.ability_3", GLFW.GLFW_KEY_V);
    public static final KeyMapping ABILITY_4 = make("key.d4nny.ability_4", GLFW.GLFW_KEY_X);

    // Order must match ModAbilityRouter.ABILITY_1 .. ABILITY_4
    public static final KeyMapping[] ALL = { ABILITY_1, ABILITY_2, ABILITY_3, ABILITY_4 };
    private static final boolean[] LAST_DOWN = new boolean[ALL.length];

    private static KeyMapping make(String translationKey, int glfwKey) {
        return new KeyMapping(
                translationKey,
                KeyConflictContext.IN_GAME,
                InputConstants.Type.KEYSYM,
                glfwKey,
                CATEGORY
        );
    }

    @SubscribeEvent
    public static void registerKeyMappings(RegisterKeyMappingsEvent event) {
        for (KeyMapping mapping : ALL) {
            event.register(mapping);
        }
    }

    public static void poll(Minecraft mc) {
        if (mc.player == null || mc.getConnection() == null) {
            Arrays.fill(LAST_DOWN, false);
            return;
        }

        if (mc.screen != null) {
            for (int i = 0; i < ALL.length; i++) {
                while (ALL[i].consumeClick()) { }
                if (LAST_DOWN[i]) {
                    LAST_DOWN[i] = false;
                    PacketDistributor.sendToServer(new ModAbilityPayload(i, false));
                }
            }
            return;
        }

        for (int i = 0; i < ALL.length; i++) {
            boolean clicked = false;
            while (ALL[i].consumeClick()) {
                clicked = true;
            }
            boolean down = ALL[i].isDown();

            if (down != LAST_DOWN[i]) {
                LAST_DOWN[i] = down;
                PacketDistributor.sendToServer(new ModAbilityPayload(i, down));
            } else if (clicked && !down) {
                // Catches quick press+release taps that happen between two client ticks
                PacketDistributor.sendToServer(new ModAbilityPayload(i, true));
                PacketDistributor.sendToServer(new ModAbilityPayload(i, false));
            }
        }
    }
}