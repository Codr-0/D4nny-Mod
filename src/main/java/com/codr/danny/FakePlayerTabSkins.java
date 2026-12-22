package com.codr.danny;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@EventBusSubscriber(modid = D4nny.MODID, value = Dist.CLIENT)
public class FakePlayerTabSkins {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<UUID, Supplier<PlayerSkin>> SKINS = new HashMap<>();
    private static final Field SKIN_LOOKUP_FIELD = findSkinLookupField();
    private static boolean loggedReflectFailure = false;

    static {
        // Switch Model.WIDE -> Model.SLIM for any boss whose PNG uses 3px Alex arms
        register(FakePlayerTabPresence.DANNY, "textures/entity/skinfordanny.png", PlayerSkin.Model.WIDE);
        register(FakePlayerTabPresence.N0AH, "textures/entity/skinfornoah.png", PlayerSkin.Model.WIDE);
        register(FakePlayerTabPresence.RYL3Y, "textures/entity/skinforryley.png", PlayerSkin.Model.WIDE);
    }

    private static void register(String fakeName, String texturePath, PlayerSkin.Model model) {
        String key = fakeName.toLowerCase(Locale.ROOT);
        UUID uuid = UUID.nameUUIDFromBytes(("D4nnyMod_FakeTab:" + key).getBytes(StandardCharsets.UTF_8));
        ResourceLocation texture = ResourceLocation.fromNamespaceAndPath(D4nny.MODID, texturePath);
        PlayerSkin skin = new PlayerSkin(texture, null, null, null, model, true);
        SKINS.put(uuid, () -> skin);
    }

    @SubscribeEvent
    public static void onRenderGuiLayerPre(RenderGuiLayerEvent.Pre event) {
        if (VanillaGuiLayers.TAB_LIST.equals(event.getName())) {
            applySkins();
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        applySkins();
    }

    private static void applySkins() {
        if (SKIN_LOOKUP_FIELD == null || SKINS.isEmpty()) return;

        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener conn = mc.getConnection();
        if (conn == null) return;

        for (PlayerInfo info : conn.getOnlinePlayers()) {
            Supplier<PlayerSkin> custom = SKINS.get(info.getProfile().getId());
            if (custom == null) continue;

            try {
                if (SKIN_LOOKUP_FIELD.get(info) != custom) {
                    SKIN_LOOKUP_FIELD.set(info, custom);
                }
            } catch (IllegalAccessException e) {
                if (!loggedReflectFailure) {
                    loggedReflectFailure = true;
                    LOGGER.warn("Failed to apply custom Tab skin for {}", info.getProfile().getName(), e);
                }
            }
        }
    }

    private static Field findSkinLookupField() {
        for (Field field : PlayerInfo.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && field.getType() == Supplier.class) {
                field.setAccessible(true);
                return field;
            }
        }
        LOGGER.warn("Could not locate PlayerInfo skin lookup field; custom Tab skins will not render.");
        return null;
    }
}