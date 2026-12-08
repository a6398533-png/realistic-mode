package com.example.realism;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * Сервер -> клиент: данные для индикаторов.
 * food, water — проценты 0..100; altitude — координата Y; risk — шанс горной болезни (%);
 * sick — сколько секунд осталось тошноты.
 */
public record StatusPayload(int food, int water, int altitude, int risk, int sick) implements CustomPayload {
    public static final CustomPayload.Id<StatusPayload> ID =
            new CustomPayload.Id<>(Identifier.of(RealismMod.MOD_ID, "status"));
    public static final PacketCodec<RegistryByteBuf, StatusPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.INTEGER, StatusPayload::food,
            PacketCodecs.INTEGER, StatusPayload::water,
            PacketCodecs.INTEGER, StatusPayload::altitude,
            PacketCodecs.INTEGER, StatusPayload::risk,
            PacketCodecs.INTEGER, StatusPayload::sick,
            StatusPayload::new);

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return ID;
    }
}
