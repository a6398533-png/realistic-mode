package com.example.realism;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

/** Клиент: клавиша H, анимация век и индикаторы (глаза, сытость, вода, высота). */
public class RealismClient implements ClientModInitializer {
    private static final int BLINK_LIMIT = 600;     // как на сервере: 30 секунд
    private static final long BLINK_MS = 260;       // длительность анимации моргания
    private static final int BAR_W = 70;

    private static KeyBinding blinkKey;
    private static int sinceBlink = 0;              // тиков без моргания (<0 = слепота)
    private static long blinkStartMs = -1000;

    // данные с сервера
    private static int food = 100;
    private static int water = 100;
    private static int altitude = 64;
    private static int risk = 0;
    private static int sick = 0;

    @Override
    public void onInitializeClient() {
        KeyBinding.Category category = KeyBinding.Category.create(Identifier.of(RealismMod.MOD_ID, "main"));
        blinkKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.realism.blink",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_H,
                category));

        ClientPlayNetworking.registerGlobalReceiver(DrynessPayload.ID,
                (payload, context) -> sinceBlink = payload.since());

        ClientPlayNetworking.registerGlobalReceiver(StatusPayload.ID, (payload, context) -> {
            food = payload.food();
            water = payload.water();
            altitude = payload.altitude();
            risk = payload.risk();
            sick = payload.sick();
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) {
                sinceBlink = 0;
                return;
            }
            if (!client.isPaused()) {
                sinceBlink++;
            }
            while (blinkKey.wasPressed()) {
                long now = System.currentTimeMillis();
                if (now - blinkStartMs > BLINK_MS && ClientPlayNetworking.canSend(BlinkPayload.ID)) {
                    blinkStartMs = now;
                    sinceBlink = 0;
                    ClientPlayNetworking.send(new BlinkPayload());
                }
            }
        });

        HudElementRegistry.addLast(Identifier.of(RealismMod.MOD_ID, "eyes"),
                (context, tickCounter) -> render(context));
    }

    // ---------------------------------------------------------------- рендер

    private static void render(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.player.isCreative() || client.player.isSpectator()) {
            return;
        }

        int dryness = sinceBlink < 0 ? 100 : Math.min(100, sinceBlink * 100 / BLINK_LIMIT);
        long now = System.currentTimeMillis();

        // 1) Веки
        float cover = blinkCover(now);
        if (dryness >= 70) {
            float heavy = (dryness - 70) / 30f * 0.10f;
            float flicker = 0.015f * (float) Math.sin(now / 180.0);
            cover = Math.max(cover, Math.max(0f, heavy + flicker));
        }
        if (cover > 0.001f) {
            drawLids(context, cover);
        }

        // 2) Индикаторы в правом верхнем углу
        if (!client.options.hudHidden) {
            int y = 6;
            drawMeter(context, client, y, Text.translatable("hud.realism.dryness", dryness),
                    dryness, colorBad(dryness));
            y += 21;
            drawMeter(context, client, y, Text.translatable("hud.realism.food", food),
                    food, colorGood(food));
            y += 21;
            drawMeter(context, client, y, Text.translatable("hud.realism.water", water),
                    water, colorGood(water));
            y += 21;
            drawAltitude(context, client, y);
        }
    }

    /** Чем больше процент, тем хуже (сухость глаз). */
    private static int colorBad(int percent) {
        if (percent < 50) return 0xFF55FF55;
        if (percent < 80) return 0xFFFFFF55;
        return 0xFFFF5555;
    }

    /** Чем больше процент, тем лучше (еда, вода). */
    private static int colorGood(int percent) {
        if (percent >= 50) return 0xFF55FF55;
        if (percent >= 25) return 0xFFFFFF55;
        return 0xFFFF5555;
    }

    private static void drawMeter(DrawContext context, MinecraftClient client, int y, Text text, int percent, int color) {
        int w = context.getScaledWindowWidth();
        int textW = client.textRenderer.getWidth(text);
        context.drawTextWithShadow(client.textRenderer, text, w - textW - 6, y, color);

        int barX = w - BAR_W - 6;
        int barY = y + 11;
        context.fill(barX - 1, barY - 1, barX + BAR_W + 1, barY + 4, 0xAA000000);
        context.fill(barX, barY, barX + BAR_W * Math.max(0, Math.min(100, percent)) / 100, barY + 3, color);
    }

    private static void drawAltitude(DrawContext context, MinecraftClient client, int y) {
        int w = context.getScaledWindowWidth();

        Text alt = Text.translatable("hud.realism.altitude", altitude);
        int color = risk > 0 ? 0xFFFF5555 : 0xFF55FF55;
        context.drawTextWithShadow(client.textRenderer, alt, w - client.textRenderer.getWidth(alt) - 6, y, color);

        int line = y + 11;
        if (risk > 0) {
            Text r = Text.translatable("hud.realism.altitude_risk", risk);
            context.drawTextWithShadow(client.textRenderer, r, w - client.textRenderer.getWidth(r) - 6, line, 0xFFFF5555);
            line += 11;
        }
        if (sick > 0) {
            Text s = Text.translatable("hud.realism.sick", sick);
            context.drawTextWithShadow(client.textRenderer, s, w - client.textRenderer.getWidth(s) - 6, line, 0xFFD36BFF);
        }
    }

    /** 0 = глаза открыты, 1 = полностью закрыты. */
    private static float blinkCover(long now) {
        float t = (now - blinkStartMs) / (float) BLINK_MS;
        if (t < 0f || t > 1f) return 0f;
        float x = t < 0.4f ? t / 0.4f : 1f - (t - 0.4f) / 0.6f;
        return x * x * (3f - 2f * x);
    }

    private static void drawLids(DrawContext context, float cover) {
        int w = context.getScaledWindowWidth();
        int h = context.getScaledWindowHeight();
        int half = Math.round(h / 2f * cover);
        if (half <= 0) return;

        context.fill(0, 0, w, half, 0xFF000000);
        context.fill(0, h - half, w, h, 0xFF000000);

        for (int i = 0; i < 8; i++) {
            int alpha = (int) (200 * (1f - i / 8f));
            int color = alpha << 24;
            context.fill(0, half + i * 2, w, half + i * 2 + 2, color);
            context.fill(0, h - half - i * 2 - 2, w, h - half - i * 2, color);
        }
    }
}
