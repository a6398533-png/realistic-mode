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

/** Клиент: клавиша H, анимация век и индикатор сухости глаз. */
public class RealismClient implements ClientModInitializer {
    private static final int BLINK_LIMIT = 600;     // как на сервере: 30 секунд
    private static final long BLINK_MS = 260;       // длительность анимации моргания

    private static KeyBinding blinkKey;
    private static int sinceBlink = 0;              // тиков без моргания (<0 = слепота)
    private static long blinkStartMs = -1000;

    @Override
    public void onInitializeClient() {
        KeyBinding.Category category = KeyBinding.Category.create(Identifier.of(RealismMod.MOD_ID, "main"));
        blinkKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.realism.blink",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_H,
                category));

        // Синхронизация с сервером
        ClientPlayNetworking.registerGlobalReceiver(DrynessPayload.ID,
                (payload, context) -> sinceBlink = payload.since());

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
                (context, tickCounter) -> renderEyes(context));
    }

    // ---------------------------------------------------------------- рендер

    private static void renderEyes(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.player.isCreative() || client.player.isSpectator()) {
            return;
        }

        int percent = sinceBlink < 0 ? 100 : Math.min(100, sinceBlink * 100 / BLINK_LIMIT);
        long now = System.currentTimeMillis();

        // 1) Веки: моргание + тяжесть век при сухих глазах
        float cover = blinkCover(now);
        if (percent >= 70) {
            float heavy = (percent - 70) / 30f * 0.10f;
            float flicker = 0.015f * (float) Math.sin(now / 180.0);
            cover = Math.max(cover, Math.max(0f, heavy + flicker));
        }
        if (cover > 0.001f) {
            drawLids(context, cover);
        }

        // 2) Индикатор в правом верхнем углу
        if (!client.options.hudHidden) {
            drawIndicator(context, client, percent);
        }
    }

    /** 0 = глаза открыты, 1 = полностью закрыты. Закрытие быстрее, открытие плавнее. */
    private static float blinkCover(long now) {
        float t = (now - blinkStartMs) / (float) BLINK_MS;
        if (t < 0f || t > 1f) return 0f;
        float x = t < 0.4f ? t / 0.4f : 1f - (t - 0.4f) / 0.6f;
        return x * x * (3f - 2f * x); // smoothstep
    }

    private static void drawLids(DrawContext context, float cover) {
        int w = context.getScaledWindowWidth();
        int h = context.getScaledWindowHeight();
        int half = Math.round(h / 2f * cover);
        if (half <= 0) return;

        context.fill(0, 0, w, half, 0xFF000000);
        context.fill(0, h - half, w, h, 0xFF000000);

        // мягкий край века
        for (int i = 0; i < 8; i++) {
            int alpha = (int) (200 * (1f - i / 8f));
            int color = alpha << 24;
            context.fill(0, half + i * 2, w, half + i * 2 + 2, color);
            context.fill(0, h - half - i * 2 - 2, w, h - half - i * 2, color);
        }
    }

    private static void drawIndicator(DrawContext context, MinecraftClient client, int percent) {
        int color;
        if (percent < 50) color = 0xFF55FF55;       // зелёный
        else if (percent < 80) color = 0xFFFFFF55;  // жёлтый
        else color = 0xFFFF5555;                    // красный

        Text text = Text.translatable("hud.realism.dryness", percent);
        int w = context.getScaledWindowWidth();
        int textW = client.textRenderer.getWidth(text);
        int x = w - textW - 6;
        int y = 6;
        context.drawTextWithShadow(client.textRenderer, text, x, y, color);

        // полоска под текстом
        int barW = Math.max(textW, 60);
        int barX = w - barW - 6;
        int barY = y + 12;
        context.fill(barX - 1, barY - 1, barX + barW + 1, barY + 4, 0xAA000000);
        context.fill(barX, barY, barX + barW * percent / 100, barY + 3, color);
    }
}
