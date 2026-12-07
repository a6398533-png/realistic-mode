package com.example.realism;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/** Пакет «игрок моргнул» (клиент -> сервер). Данных не несёт. */
public record BlinkPayload() implements CustomPayload {
    public static final CustomPayload.Id<BlinkPayload> ID =
            new CustomPayload.Id<>(Identifier.of(RealismMod.MOD_ID, "blink"));
    public static final PacketCodec<RegistryByteBuf, BlinkPayload> CODEC =
            PacketCodec.unit(new BlinkPayload());

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return ID;
    }
}
