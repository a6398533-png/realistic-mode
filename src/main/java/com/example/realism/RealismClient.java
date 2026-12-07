package com.example.realism;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

/** Клиентская часть: клавиша H = моргнуть. */
public class RealismClient implements ClientModInitializer {
    private static KeyBinding blinkKey;

    @Override
    public void onInitializeClient() {
        KeyBinding.Category category = KeyBinding.Category.create(Identifier.of(RealismMod.MOD_ID, "main"));
        blinkKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.realism.blink",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_H,
                category));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (blinkKey.wasPressed()) {
                if (client.player != null && ClientPlayNetworking.canSend(BlinkPayload.ID)) {
                    ClientPlayNetworking.send(new BlinkPayload());
                }
            }
        });
    }
}
