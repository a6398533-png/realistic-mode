package com.example.realism;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.registry.tag.DamageTypeTags;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Realism: серверная логика (работает и в одиночной игре, клиентам мод не обязателен на сервере).
 *
 * 1) Выносливость: бег тратит стамину, при нуле бежать нельзя, пока не отдохнёшь.
 * 2) Вес брони: чем выше показатель брони, тем ниже скорость.
 * 3) Вес инвентаря: много занятых слотов — игрок медленнее.
 * 4) Травмы: сильное падение даёт «перелом» (медлительность), при <3 сердцах — хромота и нет бега.
 * 5) Бег быстрее расходует голод.
 * 6) Моргание: клавиша H. Не моргать 30 секунд = слепота на 10 секунд.
 */
public class RealismMod implements ModInitializer {
    public static final String MOD_ID = "realism";

    // --- настройки (меняйте под себя) ---
    private static final int MAX_STAMINA = 200;          // 10 секунд бега
    private static final int STAMINA_REGEN = 2;          // за тик в покое
    private static final int EXHAUSTED_UNTIL = 60;       // после обнуления бег доступен при стамине >= 60
    private static final double ARMOR_SLOW_PER_POINT = 0.004;   // -0.4% скорости за 1 очко брони
    private static final int FREE_SLOTS = 20;            // сколько слотов можно занять без штрафа
    private static final double INVENTORY_SLOW_PER_SLOT = 0.003;
    private static final float BROKEN_LEG_DAMAGE = 6.0f; // от 3 сердец урона от падения
    private static final float SPRINT_EXHAUSTION = 0.004f;
    private static final float LOW_HEALTH = 6.0f;        // 3 сердца
    private static final int BLINK_LIMIT = 600;          // 30 секунд без моргания
    private static final int BLINK_WARN = 500;           // предупреждение за 5 секунд
    private static final int BLINDNESS_TICKS = 200;      // 10 секунд слепоты
    private static final int BLINK_MIN_INTERVAL = 10;    // защита от спама клавишей

    private static final Identifier ARMOR_ID = Identifier.of(MOD_ID, "armor_weight");
    private static final Identifier LOAD_ID = Identifier.of(MOD_ID, "inventory_weight");

    private static final Map<UUID, Integer> STAMINA = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> EXHAUSTED = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_BLINK = new ConcurrentHashMap<>();

    @Override
    public void onInitialize() {
        PayloadTypeRegistry.playC2S().register(BlinkPayload.ID, BlinkPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(DrynessPayload.ID, DrynessPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(BlinkPayload.ID, (payload, context) -> {
            ServerPlayerEntity player = context.player();
            int now = context.server().getTicks();
            Integer last = LAST_BLINK.get(player.getUuid());
            // не чаще раза в полсекунды
            if (last != null && now - last < BLINK_MIN_INTERVAL && now >= last) {
                return;
            }
            LAST_BLINK.put(player.getUuid(), now);
            ServerPlayNetworking.send(player, new DrynessPayload(0));
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            int ticks = server.getTicks();
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                tickPlayer(player, ticks);
            }
        });

        // Травма от сильного падения
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamage, damageTaken, blocked) -> {
            if (entity instanceof ServerPlayerEntity player) {
                onDamaged(player, source, damageTaken);
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.getPlayer().getUuid();
            STAMINA.remove(id);
            EXHAUSTED.remove(id);
            LAST_BLINK.remove(id);
        });
    }

    private static void tickPlayer(ServerPlayerEntity player, int ticks) {
        if (player.isCreative() || player.isSpectator()) {
            clearModifiers(player);
            return;
        }

        UUID id = player.getUuid();
        int stamina = STAMINA.getOrDefault(id, MAX_STAMINA);
        boolean exhausted = EXHAUSTED.getOrDefault(id, false);

        // --- выносливость ---
        if (player.isSprinting()) {
            stamina = Math.max(0, stamina - 1);
            player.addExhaustion(SPRINT_EXHAUSTION);
            if (stamina == 0) {
                exhausted = true;
                player.setSprinting(false);
                player.sendMessage(Text.literal("§cВы выдохлись!"), true);
            }
        } else {
            stamina = Math.min(MAX_STAMINA, stamina + STAMINA_REGEN);
            if (exhausted && stamina >= EXHAUSTED_UNTIL) {
                exhausted = false;
            }
        }

        boolean limping = player.getHealth() < LOW_HEALTH;
        if ((exhausted || limping) && player.isSprinting()) {
            player.setSprinting(false);
        }
        if (limping && player.age % 20 == 0) {
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 40, 0, true, false, false));
        }
        if (stamina < MAX_STAMINA / 4 && !exhausted && player.isSprinting() && player.age % 10 == 0) {
            player.sendMessage(Text.literal("§eВыносливость на исходе: " + (stamina * 100 / MAX_STAMINA) + "%"), true);
        }

        STAMINA.put(id, stamina);
        EXHAUSTED.put(id, exhausted);

        // --- моргание ---
        int lastBlink = LAST_BLINK.computeIfAbsent(id, k -> ticks);
        int since = ticks - lastBlink;
        if (since >= BLINK_LIMIT) {
            player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.BLINDNESS, BLINDNESS_TICKS, 0, false, false, true));
            player.sendMessage(Text.literal("§cГлаза пересохли! Вы ничего не видите."), true);
            // новый отсчёт начнётся после окончания слепоты
            LAST_BLINK.put(id, ticks + BLINDNESS_TICKS);
            ServerPlayNetworking.send(player, new DrynessPayload(-BLINDNESS_TICKS));
        } else if (since >= BLINK_WARN && ticks % 20 == 0) {
            player.sendMessage(Text.literal("§eГлаза сохнут — моргните (H)"), true);
        }
        if (ticks % 20 == 0) {
            ServerPlayNetworking.send(player, new DrynessPayload(since));
        }

        // --- вес брони и инвентаря (пересчёт раз в секунду) ---
        if (player.age % 20 == 0) {
            applyWeight(player);
        }
    }

    private static void applyWeight(ServerPlayerEntity player) {
        EntityAttributeInstance speed = player.getAttributeInstance(EntityAttributes.MOVEMENT_SPEED);
        if (speed == null) return;

        double armorPenalty = -player.getArmor() * ARMOR_SLOW_PER_POINT;
        setModifier(speed, ARMOR_ID, armorPenalty);

        int used = 0;
        for (int i = 0; i < player.getInventory().size(); i++) {
            if (!player.getInventory().getStack(i).isEmpty()) used++;
        }
        double loadPenalty = -Math.max(0, used - FREE_SLOTS) * INVENTORY_SLOW_PER_SLOT;
        setModifier(speed, LOAD_ID, loadPenalty);
    }

    private static void setModifier(EntityAttributeInstance attr, Identifier id, double value) {
        attr.removeModifier(id);
        if (value != 0.0) {
            attr.addTemporaryModifier(new EntityAttributeModifier(
                    id, value, EntityAttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        }
    }

    private static void clearModifiers(ServerPlayerEntity player) {
        EntityAttributeInstance speed = player.getAttributeInstance(EntityAttributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(ARMOR_ID);
            speed.removeModifier(LOAD_ID);
        }
    }

    private static void onDamaged(ServerPlayerEntity player, DamageSource source, float damageTaken) {
        if (source.isIn(DamageTypeTags.IS_FALL) && damageTaken >= BROKEN_LEG_DAMAGE) {
            // Перелом: Медлительность II на 30 секунд
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 600, 1, false, true, true));
            player.sendMessage(Text.literal("§4Вы повредили ногу!"), true);
        }
    }
}
