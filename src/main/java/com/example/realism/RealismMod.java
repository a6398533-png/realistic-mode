package com.example.realism;

import com.mojang.serialization.Codec;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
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
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.DamageTypeTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Realism: серверная логика.
 *
 * 1) Выносливость при беге.
 * 2) Вес брони и перегруз инвентаря (вместимость зависит от карманов одежды).
 * 3) Травмы: перелом от падения, хромота при <3 сердцах.
 * 4) Моргание (клавиша H): не моргать 30 с = слепота 10 с.
 * 5) Голод: без еды можно прожить только 7 игровых суток, затем смерть. Запас сохраняется в мире.
 * 6) Усталость: долго без сна — замедление, микросон, невозможность бегать. Сон восстанавливает силы.
 * 7) Вода: запас на 3 игровых суток, пить нужно (бутылки, зелья, молоко, мёд, суп, арбуз; или присесть в воде и посмотреть вниз).
 * 8) Горная болезнь: на высоте Y >= 200 в Верхнем мире каждые 10 с шанс 25% получить тошноту на 15 с.
 * 9) Индикаторы на экране (сухость глаз, сытость, вода, высота) и команда /realism.
 */
public class RealismMod implements ModInitializer {
    public static final String MOD_ID = "realism";

    // ---------------- настройки ----------------
    // Выносливость
    private static final int MAX_STAMINA = 200;
    private static final int STAMINA_REGEN = 2;
    private static final int EXHAUSTED_UNTIL = 60;
    private static final float SPRINT_EXHAUSTION = 0.004f;

    // Броня / инвентарь
    private static final double ARMOR_SLOW_PER_POINT = 0.004;
    private static final int BASE_CAPACITY = 14;          // слотов без одежды с карманами
    private static final int SLOTS_PER_POCKET = 2;        // сколько слотов даёт один карман
    private static final double OVERLOAD_SLOW_PER_SLOT = 0.015;
    private static final double OVERLOAD_MAX_SLOW = 0.5;
    private static final int OVERLOAD_NO_SPRINT = 6;      // перегруз, при котором нельзя бегать

    // Травмы
    private static final float BROKEN_LEG_DAMAGE = 6.0f;
    private static final float LOW_HEALTH = 6.0f;

    // Моргание
    private static final int BLINK_LIMIT = 600;
    private static final int BLINK_WARN = 500;
    private static final int BLINDNESS_TICKS = 200;
    private static final int BLINK_MIN_INTERVAL = 10;

    // Голод: 7 игровых суток (1 сутки = 24000 тиков)
    private static final int DAY_TICKS = 24000;
    private static final int MAX_FOOD_RESERVE = 7 * DAY_TICKS;
    private static final int RESERVE_PER_FOOD_POINT = 3000; // 1 очко еды/насыщения = 1/8 суток
    private static final int SLEEP_FOOD_COST = 60;           // за каждый тик «ночного» сна (метаболизм медленнее)
    private static final int SLEEP_SKIP_TICKS = 110;         // первые тики сна = пропуск ночи

    // Вода: 3 игровых суток
    private static final int MAX_WATER = 3 * DAY_TICKS;
    private static final int WATER_SLEEP_COST = 30;          // за тик «ночного» сна
    private static final int WATER_PER_SIP = 2000;           // глоток из водоёма (присесть в воде и смотреть вниз)
    private static final int DRINK_FINISH_TICKS = 30;        // сколько тиков надо пить, чтобы засчиталось

    // Горная болезнь
    private static final int ALTITUDE_Y = 200;
    private static final int ALTITUDE_SICK_CHANCE = 25;      // %
    private static final int ALTITUDE_CHECK_TICKS = 200;     // раз в 10 секунд
    private static final int ALTITUDE_SICK_TICKS = 300;      // 15 секунд тошноты

    // Усталость
    private static final int TIRED_AFTER = 2 * DAY_TICKS;    // 2 суток без сна: замедление
    private static final int MICROSLEEP_AFTER = 3 * DAY_TICKS;
    private static final int COLLAPSE_AFTER = 5 * DAY_TICKS; // нельзя бегать, усталость рук
    private static final int SLEEP_REST = 600;               // восстановление за тик «ночного» сна

    private static final Identifier ARMOR_ID = Identifier.of(MOD_ID, "armor_weight");
    private static final Identifier LOAD_ID = Identifier.of(MOD_ID, "inventory_weight");

    // ---------------- данные, сохраняемые в мире ----------------
    public static final AttachmentType<Integer> FOOD_RESERVE = AttachmentRegistry.create(
            Identifier.of(MOD_ID, "food_reserve"),
            builder -> builder.initializer(() -> MAX_FOOD_RESERVE).persistent(Codec.INT));

    public static final AttachmentType<Integer> AWAKE_TICKS = AttachmentRegistry.create(
            Identifier.of(MOD_ID, "awake_ticks"),
            builder -> builder.initializer(() -> 0).persistent(Codec.INT));

    public static final AttachmentType<Integer> WATER_RESERVE = AttachmentRegistry.create(
            Identifier.of(MOD_ID, "water_reserve"),
            builder -> builder.initializer(() -> MAX_WATER).persistent(Codec.INT));

    /** Сколько тиков воды даёт напиток/еда. */
    private static final Map<Item, Integer> HYDRATION = new HashMap<>();
    static {
        HYDRATION.put(Items.POTION, 12000);
        HYDRATION.put(Items.MILK_BUCKET, 8000);
        HYDRATION.put(Items.HONEY_BOTTLE, 3000);
        HYDRATION.put(Items.MUSHROOM_STEW, 4000);
        HYDRATION.put(Items.BEETROOT_SOUP, 4000);
        HYDRATION.put(Items.RABBIT_STEW, 4000);
        HYDRATION.put(Items.MELON_SLICE, 2500);
        HYDRATION.put(Items.APPLE, 1500);
        HYDRATION.put(Items.SWEET_BERRIES, 1000);
        HYDRATION.put(Items.GLOW_BERRIES, 1000);
    }

    // ---------------- временные данные ----------------
    private static final Map<UUID, Item> USE_ITEM = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> USE_TICKS = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> DRINK_PROGRESS = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> WATER_STAGE = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> STAMINA = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> EXHAUSTED = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_BLINK = new ConcurrentHashMap<>();
    private static final Map<UUID, Float> LAST_FOOD_TOTAL = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> SLEEP_SESSION = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> HUNGER_STAGE = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> TIRED_STAGE = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> OVERLOAD = new ConcurrentHashMap<>();

    @Override
    public void onInitialize() {
        ModItems.init();

        PayloadTypeRegistry.playC2S().register(BlinkPayload.ID, BlinkPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(DrynessPayload.ID, DrynessPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(StatusPayload.ID, StatusPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(BlinkPayload.ID, (payload, context) -> {
            ServerPlayerEntity player = context.player();
            int now = context.server().getTicks();
            Integer last = LAST_BLINK.get(player.getUuid());
            if (last != null && now - last < BLINK_MIN_INTERVAL && now >= last) {
                return;
            }
            LAST_BLINK.put(player.getUuid(), now);
            ServerPlayNetworking.send(player, new DrynessPayload(0));
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            int ticks = server.getTicks();
            for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
                tickPlayer(server, player, ticks);
            }
        });

        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamage, damageTaken, blocked) -> {
            if (entity instanceof ServerPlayerEntity player) {
                onDamaged(player, source, damageTaken);
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> clearTemp(handler.getPlayer().getUuid()));
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> clearTemp(newPlayer.getUuid()));

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(CommandManager.literal("realism").executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                    ctx.getSource().sendFeedback(() -> Text.literal(statusText(p)), false);
                    return 1;
                })));
    }

    private static void clearTemp(UUID id) {
        STAMINA.remove(id);
        EXHAUSTED.remove(id);
        LAST_BLINK.remove(id);
        LAST_FOOD_TOTAL.remove(id);
        SLEEP_SESSION.remove(id);
        HUNGER_STAGE.remove(id);
        TIRED_STAGE.remove(id);
        OVERLOAD.remove(id);
        USE_ITEM.remove(id);
        USE_TICKS.remove(id);
        DRINK_PROGRESS.remove(id);
        WATER_STAGE.remove(id);
    }

    // ================================================================ главный цикл

    private static void tickPlayer(MinecraftServer server, ServerPlayerEntity player, int ticks) {
        if (player.isCreative() || player.isSpectator()) {
            clearModifiers(player);
            return;
        }

        UUID id = player.getUuid();
        boolean mustWalk = tickSurvival(server, player);

        // --- выносливость ---
        int stamina = STAMINA.getOrDefault(id, MAX_STAMINA);
        boolean exhausted = EXHAUSTED.getOrDefault(id, false);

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
        boolean overloaded = OVERLOAD.getOrDefault(id, 0) >= OVERLOAD_NO_SPRINT;
        if ((exhausted || limping || mustWalk || overloaded) && player.isSprinting()) {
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
            LAST_BLINK.put(id, ticks + BLINDNESS_TICKS);
            ServerPlayNetworking.send(player, new DrynessPayload(-BLINDNESS_TICKS));
        } else if (since >= BLINK_WARN && ticks % 20 == 0) {
            player.sendMessage(Text.literal("§eГлаза сохнут — моргните (H)"), true);
        }
        if (ticks % 20 == 0) {
            ServerPlayNetworking.send(player, new DrynessPayload(since));
        }

        // --- вес брони и инвентаря (раз в секунду) ---
        if (player.age % 20 == 0) {
            applyWeight(player);
        }
    }

    // ================================================================ голод и усталость

    /** @return true, если игрок слишком слаб, чтобы бегать. */
    private static boolean tickSurvival(MinecraftServer server, ServerPlayerEntity player) {
        UUID id = player.getUuid();
        boolean sleeping = player.isSleeping();
        int session = sleeping ? SLEEP_SESSION.merge(id, 1, Integer::sum) : 0;
        if (!sleeping) SLEEP_SESSION.remove(id);
        boolean nightSkip = sleeping && session <= SLEEP_SKIP_TICKS;

        // ---------- запас сил (голод) ----------
        int reserve = player.getAttachedOrElse(FOOD_RESERVE, MAX_FOOD_RESERVE);

        float total = player.getHungerManager().getFoodLevel() + player.getHungerManager().getSaturationLevel();
        Float prev = LAST_FOOD_TOTAL.put(id, total);
        if (prev != null && total > prev + 0.01f) {
            reserve += Math.round((total - prev) * RESERVE_PER_FOOD_POINT);
        }
        reserve = Math.min(MAX_FOOD_RESERVE, reserve);
        reserve -= nightSkip ? SLEEP_FOOD_COST : 1;
        reserve = Math.max(0, reserve);
        player.setAttached(FOOD_RESERVE, reserve);

        int hungerStage = reserve == 0 ? 4
                : reserve < MAX_FOOD_RESERVE * 0.10 ? 3
                : reserve < MAX_FOOD_RESERVE * 0.25 ? 2
                : reserve < MAX_FOOD_RESERVE * 0.50 ? 1 : 0;

        Integer prevStage = HUNGER_STAGE.put(id, hungerStage);
        if (hungerStage > 0 && (prevStage == null || hungerStage > prevStage)) {
            String left = hungerStage == 4 ? "§4Вы умираете от голода!"
                    : "§6Вы голодаете. Запасов сил хватит примерно на " + days(reserve) + " сут.";
            player.sendMessage(Text.literal(left), true);
        }

        if (player.age % 20 == 0 && hungerStage > 0) {
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS, 60,
                    hungerStage >= 3 ? 1 : 0, true, false, true));
            if (hungerStage >= 2) {
                player.addStatusEffect(new StatusEffectInstance(StatusEffects.MINING_FATIGUE, 60, 0, true, false, false));
                player.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 60,
                        hungerStage >= 3 ? 1 : 0, true, false, false));
            }
            if (hungerStage >= 3 && player.getRandom().nextInt(60) == 0) {
                player.addStatusEffect(new StatusEffectInstance(StatusEffects.NAUSEA, 200, 0, true, false, true));
            }
        }
        if (hungerStage == 4 && player.age % 40 == 0) {
            ServerWorld world = server.getOverworld();
            player.damage(world, world.getDamageSources().starve(), 1.0f);
        }

        // ---------- вода ----------
        World world = player.getEntityWorld();
        boolean overworld = world.getRegistryKey() == World.OVERWORLD;
        boolean nether = world.getRegistryKey() == World.NETHER;

        int water = player.getAttachedOrElse(WATER_RESERVE, MAX_WATER);
        water += trackDrinking(player);

        if (!sleeping && player.isSneaking() && player.isTouchingWater() && player.getPitch() > 60f) {
            int progress = DRINK_PROGRESS.merge(id, 1, Integer::sum);
            if (progress >= 20) {
                DRINK_PROGRESS.put(id, 0);
                water += WATER_PER_SIP;
                player.sendMessage(Text.literal("§bВы пьёте воду…"), true);
            }
        } else {
            DRINK_PROGRESS.remove(id);
        }
        water = Math.min(MAX_WATER, water);
        int drain = nightSkip ? WATER_SLEEP_COST : 1 + (player.isSprinting() ? 1 : 0) + (nether ? 1 : 0);
        water = Math.max(0, water - drain);
        player.setAttached(WATER_RESERVE, water);

        int waterStage = water == 0 ? 4
                : water < MAX_WATER * 0.10 ? 3
                : water < MAX_WATER * 0.20 ? 2
                : water < MAX_WATER * 0.40 ? 1 : 0;
        Integer prevWater = WATER_STAGE.put(id, waterStage);
        if (waterStage > 0 && (prevWater == null || waterStage > prevWater)) {
            String msg = switch (waterStage) {
                case 1 -> "§bВам хочется пить.";
                case 2 -> "§bВы сильно хотите пить.";
                case 3 -> "§3Обезвоживание! Найдите воду.";
                default -> "§4Вы умираете от жажды!";
            };
            player.sendMessage(Text.literal(msg), true);
        }
        if (player.age % 20 == 0 && waterStage >= 2) {
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS, 60,
                    waterStage >= 3 ? 1 : 0, true, false, true));
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 60,
                    waterStage >= 3 ? 1 : 0, true, false, false));
            if (waterStage >= 3) {
                player.addStatusEffect(new StatusEffectInstance(StatusEffects.MINING_FATIGUE, 60, 0, true, false, false));
                if (player.getRandom().nextInt(60) == 0) {
                    player.addStatusEffect(new StatusEffectInstance(StatusEffects.NAUSEA, 200, 0, true, false, true));
                }
            }
        }
        if (waterStage == 4 && player.age % 30 == 0) {
            ServerWorld sw = server.getOverworld();
            player.damage(sw, sw.getDamageSources().generic(), 1.0f);
        }

        // ---------- высота (горная болезнь) ----------
        int y = (int) Math.floor(player.getY());
        boolean high = overworld && y >= ALTITUDE_Y;
        if (high && player.age % ALTITUDE_CHECK_TICKS == 0
                && !player.hasStatusEffect(StatusEffects.NAUSEA)
                && player.getRandom().nextInt(100) < ALTITUDE_SICK_CHANCE) {
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.NAUSEA, ALTITUDE_SICK_TICKS, 0, false, false, true));
            player.sendMessage(Text.literal("§5Вам стало плохо от высоты…"), true);
        }

        // ---------- усталость ----------
        int awake = player.getAttachedOrElse(AWAKE_TICKS, 0);
        if (sleeping) {
            awake -= nightSkip ? SLEEP_REST : 3;
        } else {
            awake += 1;
        }
        awake = Math.max(0, awake);
        player.setAttached(AWAKE_TICKS, awake);

        int tiredStage = awake >= COLLAPSE_AFTER ? 3 : awake >= MICROSLEEP_AFTER ? 2 : awake >= TIRED_AFTER ? 1 : 0;
        Integer prevTired = TIRED_STAGE.put(id, tiredStage);
        if (tiredStage > 0 && (prevTired == null || tiredStage > prevTired)) {
            String msg = switch (tiredStage) {
                case 1 -> "§eВы устали. Пора поспать.";
                case 2 -> "§6Вы валитесь с ног — бессонница даёт о себе знать.";
                default -> "§cВы на грани обморока. Срочно спать!";
            };
            player.sendMessage(Text.literal(msg), true);
        }
        if (player.age % 20 == 0 && tiredStage > 0) {
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 60, 0, true, false, false));
            if (tiredStage >= 2 && player.getRandom().nextInt(30) == 0) {
                // микросон
                player.addStatusEffect(new StatusEffectInstance(StatusEffects.BLINDNESS, 60, 0, true, false, true));
                player.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 100, 2, true, false, false));
                player.sendMessage(Text.literal("§7Вы на секунду засыпаете на ходу…"), true);
            }
            if (tiredStage >= 3) {
                player.addStatusEffect(new StatusEffectInstance(StatusEffects.MINING_FATIGUE, 60, 0, true, false, false));
            }
        }

        if (player.age % 20 == 0) {
            StatusEffectInstance nausea = player.getStatusEffect(StatusEffects.NAUSEA);
            int sick = nausea == null ? 0 : (nausea.getDuration() + 19) / 20;
            ServerPlayNetworking.send(player, new StatusPayload(
                    reserve * 100 / MAX_FOOD_RESERVE,
                    water * 100 / MAX_WATER,
                    y,
                    high ? ALTITUDE_SICK_CHANCE : 0,
                    sick));
        }

        return hungerStage >= 3 || tiredStage >= 3 || waterStage >= 3;
    }

    /** Отслеживает питьё/еду с водой. Возвращает, сколько воды игрок только что получил. */
    private static int trackDrinking(ServerPlayerEntity player) {
        UUID id = player.getUuid();
        if (player.isUsingItem()) {
            Item item = player.getActiveItem().getItem();
            Item prev = USE_ITEM.put(id, item);
            if (prev != item) {
                USE_TICKS.put(id, 1);
            } else {
                USE_TICKS.merge(id, 1, Integer::sum);
            }
            return 0;
        }
        Item prev = USE_ITEM.remove(id);
        Integer ticks = USE_TICKS.remove(id);
        if (prev != null && ticks != null && ticks >= DRINK_FINISH_TICKS) {
            return HYDRATION.getOrDefault(prev, 0);
        }
        return 0;
    }

    private static String days(int ticks) {
        return String.format(Locale.US, "%.1f", ticks / (double) DAY_TICKS);
    }

    // ================================================================ вес и карманы

    private static void applyWeight(ServerPlayerEntity player) {
        EntityAttributeInstance speed = player.getAttributeInstance(EntityAttributes.MOVEMENT_SPEED);
        if (speed == null) return;

        setModifier(speed, ARMOR_ID, -player.getArmor() * ARMOR_SLOW_PER_POINT);

        int overload = Math.max(0, usedSlots(player) - capacity(player));
        OVERLOAD.put(player.getUuid(), overload);
        double penalty = -Math.min(OVERLOAD_MAX_SLOW, overload * OVERLOAD_SLOW_PER_SLOT);
        setModifier(speed, LOAD_ID, penalty);

        if (overload > 0 && player.age % 100 == 0) {
            player.sendMessage(Text.literal("§6Вы перегружены: карманов не хватает (лишних слотов: " + overload + ")"), true);
        }
    }

    private static int capacity(ServerPlayerEntity player) {
        return BASE_CAPACITY + ModItems.pockets(player) * SLOTS_PER_POCKET;
    }

    private static int usedSlots(ServerPlayerEntity player) {
        int used = 0;
        int size = Math.min(36, player.getInventory().size());
        for (int i = 0; i < size; i++) {
            if (!player.getInventory().getStack(i).isEmpty()) used++;
        }
        return used;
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

    // ================================================================ травмы и команда

    private static void onDamaged(ServerPlayerEntity player, DamageSource source, float damageTaken) {
        if (source.isIn(DamageTypeTags.IS_FALL) && damageTaken >= BROKEN_LEG_DAMAGE) {
            player.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 600, 1, false, true, true));
            player.sendMessage(Text.literal("§4Вы повредили ногу!"), true);
        }
    }

    private static String statusText(ServerPlayerEntity p) {
        int reserve = p.getAttachedOrElse(FOOD_RESERVE, MAX_FOOD_RESERVE);
        int water = p.getAttachedOrElse(WATER_RESERVE, MAX_WATER);
        int awake = p.getAttachedOrElse(AWAKE_TICKS, 0);
        int pockets = ModItems.pockets(p);
        int cap = capacity(p);
        int used = usedSlots(p);
        return "§6=== Состояние ===\n"
                + "§fЗапас сил: §e" + (reserve * 100 / MAX_FOOD_RESERVE) + "% §7(≈ " + days(reserve) + " сут. без еды)\n"
                + "§fВода: §b" + (water * 100 / MAX_WATER) + "% §7(≈ " + days(water) + " сут. без питья)\n"
                + "§fБез сна: §e" + days(awake) + " сут.\n"
                + "§fКарманы: §e" + pockets + " §7→ вместимость §e" + cap + " §7слотов, занято §e" + used
                + (used > cap ? " §c(перегруз)" : "");
    }
}
