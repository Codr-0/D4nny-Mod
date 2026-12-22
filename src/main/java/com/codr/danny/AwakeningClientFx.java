package com.codr.danny;

import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;

@EventBusSubscriber(modid = D4nny.MODID, value = Dist.CLIENT)
public class AwakeningClientFx {

    private static final int SHIVER_TOTAL_TICKS = 200; // 10 seconds

    private static float darkness = 0.0F;
    private static float targetDarkness = 0.0F;
    private static float silenceDim = 0.0F;
    private static float flashAlpha = 0.0F;
    private static float shakeIntensity = 0.0F;
    private static boolean inAscension = false;
    private static int shiverTicks = 0;
    private static int dannyDarkTicks = 0;

    public static void handleAction(int action) {
        Minecraft mc = Minecraft.getInstance();
        switch (action) {
            case AwakeningFxPayload.ACTION_PICKUP -> {
                dannyDarkTicks = 0;
                mc.getMusicManager().stopPlaying();
                mc.getSoundManager().stop(null, SoundSource.MUSIC);
                targetDarkness = 1.0F;
                silenceDim = 0.0F;
                shakeIntensity = 0.25F;
                inAscension = false;
            }
            case AwakeningFxPayload.ACTION_FAKEOUT -> {
                shakeIntensity = Math.max(shakeIntensity, 0.7F);
            }
            case AwakeningFxPayload.ACTION_SILENCE -> {
                // Cuts EVERY lingering echo so the half-second pause hits dead quiet
                mc.getSoundManager().stop();
                silenceDim = 0.35F;
                shakeIntensity = 0.0F;
            }
            case AwakeningFxPayload.ACTION_STRIKE -> {
                silenceDim = 0.0F;
                flashAlpha = 1.0F;
                shakeIntensity = 3.2F;
                targetDarkness = 0.9F;
                inAscension = true;
            }
            case AwakeningFxPayload.ACTION_RELEASE -> {
                inAscension = false;
                flashAlpha = 0.65F;
                shakeIntensity = 2.0F;
                targetDarkness = 0.0F;
                silenceDim = 0.0F;
            }
            case AwakeningFxPayload.ACTION_LANDING -> {
                mc.getMusicManager().stopPlaying();
                mc.getSoundManager().stop(null, SoundSource.MUSIC);
                mc.getSoundManager().stop(null, SoundSource.WEATHER);
                mc.getSoundManager().stop(null, SoundSource.AMBIENT);
                shakeIntensity = Math.max(shakeIntensity, 1.0F);
                targetDarkness = 0.0F;
                inAscension = false;
            }
            case AwakeningFxPayload.ACTION_MEGA_DASH -> {
                shakeIntensity = Math.max(shakeIntensity, 1.35F);
            }
            case AwakeningFxPayload.ACTION_SHIVER -> {
                shiverTicks = SHIVER_TOTAL_TICKS;
            }
            case AwakeningFxPayload.ACTION_SHIVER_STOP -> {
                shiverTicks = 0;
            }
            case AwakeningFxPayload.ACTION_DANNY_SPAWN -> {
                flashAlpha = Math.max(flashAlpha, 0.75F);
                shakeIntensity = Math.max(shakeIntensity, 1.6F);
                targetDarkness = Math.max(targetDarkness, 0.78F);
                dannyDarkTicks = 75; // holds ~3.75s dark before smoothly clearing
            }
            case AwakeningFxPayload.ACTION_BOW_PICKUP -> {
                dannyDarkTicks = 0;
                mc.getMusicManager().stopPlaying();
                mc.getSoundManager().stop(null, SoundSource.MUSIC);
                targetDarkness = 0.92F;
                silenceDim = 0.0F;
                shakeIntensity = Math.max(shakeIntensity, 0.22F);
                inAscension = false;
            }
            case AwakeningFxPayload.ACTION_BOW_ARROW_IMPACT -> {
                shakeIntensity = Math.max(shakeIntensity, 0.55F);
                flashAlpha = Math.max(flashAlpha, 0.16F);
            }
            case AwakeningFxPayload.ACTION_BOW_BOOM -> {
                silenceDim = 0.0F;
                flashAlpha = 1.0F;
                shakeIntensity = 3.4F;
                targetDarkness = 0.0F;
                inAscension = false;
            }
            case AwakeningFxPayload.ACTION_RESET -> {
                darkness = 0.0F;
                targetDarkness = 0.0F;
                silenceDim = 0.0F;
                flashAlpha = 0.0F;
                shakeIntensity = 0.0F;
                inAscension = false;
                shiverTicks = 0;
                dannyDarkTicks = 0;
            }
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        ModKeybinds.poll(mc);

        if (mc.level == null) {
            handleAction(AwakeningFxPayload.ACTION_RESET);
            return;
        }

        float lerpRate = targetDarkness > darkness ? 0.08F : 0.06F;
        darkness = Mth.lerp(lerpRate, darkness, targetDarkness);

        if (flashAlpha > 0.0F) {
            flashAlpha = Math.max(0.0F, flashAlpha - 0.06F);
        }

        float minShake = inAscension ? 0.35F : 0.0F;
        if (shakeIntensity > minShake) {
            shakeIntensity = Math.max(minShake, shakeIntensity - 0.1F);
        } else if (inAscension) {
            shakeIntensity = minShake;
        }

        if (shiverTicks > 0 && !mc.isPaused()) {
            shiverTicks--;
        }

        if (dannyDarkTicks > 0 && !mc.isPaused()) {
            dannyDarkTicks--;
            if (dannyDarkTicks == 0 && !inAscension) {
                targetDarkness = 0.0F;
            }
        }
    }

    @SubscribeEvent
    public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (shakeIntensity <= 0.01F && shiverTicks <= 0) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.isPaused()) return;

        float pitchOffset = 0.0F;
        float yawOffset = 0.0F;
        float rollOffset = 0.0F;

        // Impact / dash / awakening camera shake
        if (shakeIntensity > 0.01F) {
            var rand = mc.level.random;
            pitchOffset += (rand.nextFloat() * 2.0F - 1.0F) * shakeIntensity * 1.4F;
            yawOffset += (rand.nextFloat() * 2.0F - 1.0F) * shakeIntensity * 1.4F;
            rollOffset += (rand.nextFloat() * 2.0F - 1.0F) * shakeIntensity * 0.9F;
        }

        // Weak shivering tremor for 5 seconds after dropping "the sword"
        if (shiverTicks > 0) {
            double time = mc.level.getGameTime() + event.getPartialTick();
            float progress = shiverTicks / (float) SHIVER_TOTAL_TICKS;
            // Full strength for ~3.75s, then smooth fade-out over the last ~1.25s
            float envelope = Mth.clamp(progress * 4.0F, 0.0F, 1.0F);
            // Subtle chill pulses so it breathes like shivering rather than constant buzz
            float pulse = 0.55F + 0.45F * Math.abs((float) Math.sin(time * 0.22));
            float strength = envelope * pulse;

            float yawTremor = (float) (Math.sin(time * 4.1) * 0.7 + Math.sin(time * 9.3) * 0.3);
            float pitchTremor = (float) (Math.sin(time * 5.3 + 1.1) * 0.7 + Math.sin(time * 8.7) * 0.3);
            float rollTremor = (float) (Math.sin(time * 3.7 + 0.6) * 0.65 + Math.sin(time * 7.9) * 0.35);

            yawOffset += yawTremor * strength * 0.85F;
            pitchOffset += pitchTremor * strength * 0.55F;
            rollOffset += rollTremor * strength * 1.15F;
        }

        event.setPitch(event.getPitch() + pitchOffset);
        event.setYaw(event.getYaw() + yawOffset);
        event.setRoll(event.getRoll() + rollOffset);
    }

    @SubscribeEvent
    public static void onComputeFogColor(ViewportEvent.ComputeFogColor event) {
        if (darkness <= 0.01F) return;
        float factor = 1.0F - 0.86F * darkness;
        event.setRed(event.getRed() * factor);
        event.setGreen(event.getGreen() * factor);
        event.setBlue(event.getBlue() * factor * 1.08F);
    }

    @SubscribeEvent
    public static void onRenderGuiPost(RenderGuiEvent.Post event) {
        if (flashAlpha <= 0.01F && silenceDim <= 0.01F) return;
        Minecraft mc = Minecraft.getInstance();
        int width = mc.getWindow().getGuiScaledWidth();
        int height = mc.getWindow().getGuiScaledHeight();

        if (silenceDim > 0.01F) {
            int alpha = Mth.clamp((int) (silenceDim * 255.0F), 0, 255);
            event.getGuiGraphics().fill(0, 0, width, height, alpha << 24);
        }

        if (flashAlpha > 0.01F) {
            int alpha = Mth.clamp((int) (flashAlpha * 255.0F), 0, 255);
            event.getGuiGraphics().fill(0, 0, width, height, (alpha << 24) | 0xFFFFFF);
        }
    }
}
