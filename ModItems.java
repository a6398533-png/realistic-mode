package com.example.realism;

import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroups;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.util.HashMap;
import java.util.Map;

/** Одежда. Чем больше карманов, тем больше вещей можно нести без штрафа. */
public final class ModItems {
    /** Сколько карманов даёт каждый предмет одежды. Объявлено ПЕРВЫМ — до предметов. */
    public static final Map<Item, Integer> POCKETS = new HashMap<>();

    public static final Item JACKET = register("jacket", EquipmentSlot.CHEST, 4);
    public static final Item TACTICAL_VEST = register("tactical_vest", EquipmentSlot.CHEST, 8);
    public static final Item JEANS = register("jeans", EquipmentSlot.LEGS, 2);
    public static final Item CARGO_PANTS = register("cargo_pants", EquipmentSlot.LEGS, 6);

    private ModItems() {}

    private static Item register(String name, EquipmentSlot slot, int pockets) {
        RegistryKey<Item> key = RegistryKey.of(RegistryKeys.ITEM, Identifier.of(RealismMod.MOD_ID, name));
        Item item = new Item(new Item.Settings().registryKey(key).maxCount(1).equippable(slot));
        Registry.register(Registries.ITEM, key, item);
        POCKETS.put(item, pockets);
        return item;
    }

    public static void init() {
        ItemGroupEvents.modifyEntriesEvent(ItemGroups.COMBAT).register(entries -> {
            entries.add(JACKET);
            entries.add(TACTICAL_VEST);
            entries.add(JEANS);
            entries.add(CARGO_PANTS);
        });
    }

    /** Сумма карманов на надетой одежде (грудь + ноги). */
    public static int pockets(ServerPlayerEntity player) {
        int total = 0;
        total += POCKETS.getOrDefault(player.getEquippedStack(EquipmentSlot.CHEST).getItem(), 0);
        total += POCKETS.getOrDefault(player.getEquippedStack(EquipmentSlot.LEGS).getItem(), 0);
        return total;
    }
}
