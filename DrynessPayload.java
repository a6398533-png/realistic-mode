package com.example.realism;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * Сервер -> клиент: сколько тиков игрок не моргал.
 * Отрицательное значение = идёт принудительная слепота (отсчёт начнётся после неё).
 */
public record DrynessPayload(int since) implements CustomPayload {
    public static final CustomPayload.Id<DrynessPayload> ID =
            new CustomPayload.Id<>(Identifier.of(RealismMod.MOD_ID, "dryness"));
    public static final PacketCodec<RegistryByteBuf, DrynessPayload> CODEC =
            PacketCodec.tuple(PacketCodecs.INTEGER, DrynessPayload::since, DrynessPayload::new);

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return ID;
    }
}
