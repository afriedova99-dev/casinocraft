package ru.casinocraft;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Vindicator;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

public final class CasinoCraft implements ModInitializer {
    private static final Map<UUID, Account> ACCOUNTS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> COLLECTOR_CLOCK = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> WORK_START = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_RAID_DAMAGE = new ConcurrentHashMap<>();
    private static final int STARTING_COINS = 500;
    private static final int MAX_LOAN = 10_000;

    private static final class Account {
        int coins = STARTING_COINS;
        int debt;
        int upgradeLevel;
    }

    private static Account account(ServerPlayer player) {
        return ACCOUNTS.computeIfAbsent(player.getUUID(), ignored -> new Account());
    }

    @Override
    public void onInitialize() {
        registerCommands();
        ServerTickEvents.END_SERVER_TICK.register(CasinoCraft::tickCollectors);
    }

    private static void registerCommands() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("casino").then(Commands.literal("balance").executes(ctx -> {
                ServerPlayer p = ctx.getSource().getPlayerOrException(); Account a = account(p);
                ctx.getSource().sendSuccess(() -> Component.literal("§6CasinoCraft §7| Баланс: §e" + a.coins + " монет §7| Долг: §c" + a.debt + " §7| Апгрейд: §b" + a.upgradeLevel), false);
                return 1;
            })));

            dispatcher.register(Commands.literal("casino").then(Commands.literal("play")
                .then(Commands.argument("ставка", IntegerArgumentType.integer(1, 1000)).executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException(); Account a = account(p); int bet = IntegerArgumentType.getInteger(ctx, "ставка");
                    if (a.coins < bet) { ctx.getSource().sendFailure(Component.literal("Недостаточно монет!")); return 0; }
                    a.coins -= bet;
                    int roll = ThreadLocalRandom.current().nextInt(100);
                    int multiplier = roll < (3 + a.upgradeLevel) ? 10 : roll < (15 + a.upgradeLevel * 2) ? 3 : roll < 48 ? 2 : 0;
                    int winnings = bet * multiplier; a.coins += winnings;
                    ctx.getSource().sendSuccess(() -> Component.literal("§6🎰 Автомат §7| " + (multiplier == 0 ? "§cПроигрыш!" : "§aВыигрыш: " + winnings + " монет (x" + multiplier + ")") + " §7Баланс: §e" + a.coins), false);
                    return 1;
                }))));

            dispatcher.register(Commands.literal("casino").then(Commands.literal("roulette")
                .then(Commands.argument("ставка", IntegerArgumentType.integer(1, 1000))
                    .then(Commands.argument("цвет", StringArgumentType.word()).suggests((ctx, b) -> { b.suggest("красное"); b.suggest("черное"); return b.buildFuture(); }).executes(ctx -> {
                        ServerPlayer p = ctx.getSource().getPlayerOrException(); Account a = account(p); int bet = IntegerArgumentType.getInteger(ctx, "ставка"); String choice = StringArgumentType.getString(ctx, "цвет").toLowerCase();
                        if (!choice.equals("красное") && !choice.equals("черное")) { ctx.getSource().sendFailure(Component.literal("Выбери красное или черное.")); return 0; }
                        if (a.coins < bet) { ctx.getSource().sendFailure(Component.literal("Недостаточно монет.")); return 0; }
                        a.coins -= bet; int spin = ThreadLocalRandom.current().nextInt(37); String color = spin == 0 ? "зеро" : (spin % 2 == 0 ? "красное" : "черное"); boolean won = choice.equals(color); if (won) a.coins += bet * 2;
                        ctx.getSource().sendSuccess(() -> Component.literal("§6🎡 Выпало: §e" + spin + " (" + color + ")§7. " + (won ? "§aВыигрыш!" : "§cПроигрыш.") + " §7Баланс: §e" + a.coins), false);
                        return 1;
                    })))));

            dispatcher.register(Commands.literal("casino").then(Commands.literal("help").executes(ctx -> {
                ctx.getSource().sendSuccess(() -> Component.literal("§6Команды: /casino balance, /casino play <ставка>, /casino roulette <ставка> <красное|черное>, /loan take <сумма>, /loan repay <сумма>, /ccbuild <bank|casino|pawnshop|factory|upgrader>, /upgrader upgrade, /work start|status|finish"), false);
                return 1;
            })));

            dispatcher.register(Commands.literal("loan").then(Commands.literal("status").executes(ctx -> {
                Account a = account(ctx.getSource().getPlayerOrException());
                ctx.getSource().sendSuccess(() -> Component.literal("§6Банк §7| Долг: §c" + a.debt + " §7| Деньги: §e" + a.coins), false); return 1;
            })));
            dispatcher.register(Commands.literal("loan").then(Commands.literal("take")
                .then(Commands.argument("сумма", IntegerArgumentType.integer(1, MAX_LOAN * 3)).executes(ctx -> {
                    Account a = account(ctx.getSource().getPlayerOrException()); int amount = IntegerArgumentType.getInteger(ctx, "сумма");
                    if (a.debt > 0) { ctx.getSource().sendFailure(Component.literal("Сначала погаси текущий займ.")); return 0; }
                    int limit = MAX_LOAN + a.upgradeLevel * 2_500;
                    if (amount > limit) { ctx.getSource().sendFailure(Component.literal("Лимит займа сейчас: " + limit)); return 0; }
                    a.coins += amount; a.debt += (int)Math.ceil(amount * 1.15);
                    ctx.getSource().sendSuccess(() -> Component.literal("§aВыдано " + amount + " монет. Вернуть: §c" + a.debt + " §7(комиссия 15%)."), false); return 1;
                }))));
            dispatcher.register(Commands.literal("loan").then(Commands.literal("repay")
                .then(Commands.argument("сумма", IntegerArgumentType.integer(1, MAX_LOAN * 10)).executes(ctx -> {
                    Account a = account(ctx.getSource().getPlayerOrException()); int amount = IntegerArgumentType.getInteger(ctx, "сумма");
                    if (a.debt == 0) { ctx.getSource().sendFailure(Component.literal("Долгов нет.")); return 0; }
                    int payment = Math.min(amount, a.debt); if (a.coins < payment) { ctx.getSource().sendFailure(Component.literal("Не хватает монет.")); return 0; }
                    a.coins -= payment; a.debt -= payment;
                    ctx.getSource().sendSuccess(() -> Component.literal("§aПлатёж: " + payment + " монет. Остаток долга: §c" + a.debt), false); return 1;
                }))));

            dispatcher.register(Commands.literal("ccbuild").then(Commands.argument("структура", StringArgumentType.word())
                .suggests((ctx, b) -> { b.suggest("bank"); b.suggest("casino"); b.suggest("pawnshop"); b.suggest("factory"); b.suggest("upgrader"); return b.buildFuture(); })
                .executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException(); String kind = StringArgumentType.getString(ctx, "структура").toLowerCase();
                    if (!kind.equals("bank") && !kind.equals("casino") && !kind.equals("pawnshop") && !kind.equals("factory") && !kind.equals("upgrader")) { ctx.getSource().sendFailure(Component.literal("Неизвестная структура.")); return 0; }
                    BlockPos origin = p.blockPosition().relative(p.getDirection(), 5).below(); buildStructure(levelOf(p), origin, kind);
                    ctx.getSource().sendSuccess(() -> Component.literal("§aСтруктура построена: §e" + kind + "§a. Она создана рядом с тобой."), false); return 1;
                })));

            dispatcher.register(Commands.literal("upgrader").then(Commands.literal("info").executes(ctx -> {
                Account a = account(ctx.getSource().getPlayerOrException());
                ctx.getSource().sendSuccess(() -> Component.literal("§bАпгрейдер §7| Уровень: §e" + a.upgradeLevel + " §7| Следующее улучшение: §6" + upgradeCost(a.upgradeLevel) + " монет. Улучшает шанс автомата и лимит кредита."), false); return 1;
            })));
            dispatcher.register(Commands.literal("upgrader").then(Commands.literal("upgrade").executes(ctx -> {
                Account a = account(ctx.getSource().getPlayerOrException()); int cost = upgradeCost(a.upgradeLevel);
                if (a.upgradeLevel >= 5) { ctx.getSource().sendFailure(Component.literal("Максимальный уровень уже достигнут.")); return 0; }
                if (a.coins < cost) { ctx.getSource().sendFailure(Component.literal("Нужно " + cost + " монет.")); return 0; }
                a.coins -= cost; a.upgradeLevel++;
                ctx.getSource().sendSuccess(() -> Component.literal("§aАпгрейд улучшен до уровня " + a.upgradeLevel + "!"), false); return 1;
            })));

            dispatcher.register(Commands.literal("work").then(Commands.literal("start").executes(ctx -> {
                ServerPlayer p = ctx.getSource().getPlayerOrException(); WORK_START.put(p.getUUID(), levelOf(p).getGameTime());
                ctx.getSource().sendSuccess(() -> Component.literal("§eСмена началась. Отработай 60 секунд игрового времени и напиши /work finish."), false); return 1;
            })));
            dispatcher.register(Commands.literal("work").then(Commands.literal("status").executes(ctx -> {
                ServerPlayer p = ctx.getSource().getPlayerOrException(); Long start = WORK_START.get(p.getUUID()); long elapsed = start == null ? 0 : Math.max(0, levelOf(p).getGameTime() - start);
                ctx.getSource().sendSuccess(() -> Component.literal("§6Работа §7| Прогресс: §e" + Math.min(60, elapsed / 20) + "/60 сек."), false); return 1;
            })));
            dispatcher.register(Commands.literal("work").then(Commands.literal("finish").executes(ctx -> {
                ServerPlayer p = ctx.getSource().getPlayerOrException(); Long start = WORK_START.get(p.getUUID());
                if (start == null || levelOf(p).getGameTime() - start < 1200) { ctx.getSource().sendFailure(Component.literal("Смена ещё не закончена. Нужно 60 секунд.")); return 0; }
                WORK_START.remove(p.getUUID()); Account a = account(p); int reward = 250; a.coins += reward; int paid = Math.min(a.debt, reward); a.debt -= paid;
                ctx.getSource().sendSuccess(() -> Component.literal("§aСмена завершена! Заработано 250 монет. §7Автоплатёж по долгу: " + paid + ". Остаток: §c" + a.debt), false); return 1;
            })));
        });
    }

    private static ServerLevel levelOf(ServerPlayer player) {
        return (ServerLevel) player.level();
    }

    private static int upgradeCost(int level) { return 1_000 + level * 1_500; }

    private static void tickCollectors(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Account a = account(player);
            if (a.debt < 2_000) continue;
            long now = levelOf(player).getGameTime();
            long last = COLLECTOR_CLOCK.getOrDefault(player.getUUID(), now);
            if (now - last >= 20L * 180L) {
                COLLECTOR_CLOCK.put(player.getUUID(), now);
                spawnCollector(player);
                player.sendSystemMessage(Component.literal("§c[Коллекторы] Ваш долг составляет " + a.debt + " монет. Коллектор уже выехал!"));
            }
            if (a.debt >= 5_000) {
                long lastDamage = LAST_RAID_DAMAGE.getOrDefault(player.getUUID(), now);
                if (now - lastDamage >= 20L * 60L) {
                    LAST_RAID_DAMAGE.put(player.getUUID(), now);
                    damageNearbyHouse(player);
                }
            }
        }
    }

    private static void spawnCollector(ServerPlayer player) {
        ServerLevel level = levelOf(player);
        Vindicator collector = EntityType.VINDICATOR.create(level, EntitySpawnReason.EVENT);
        if (collector == null) return;
        collector.setPos(player.getX() + 5, player.getY(), player.getZ() + 5);
        collector.setCustomName(Component.literal("§cКоллектор банка")); collector.setCustomNameVisible(true); collector.setTarget(player);
        level.addFreshEntity(collector);
        if (account(player).debt >= 5_000) player.sendSystemMessage(Component.literal("§4Коллектор злится! Погаси долг или попробуй договориться."));
    }


    private static void damageNearbyHouse(ServerPlayer player) {
        ServerLevel level = levelOf(player);
        BlockPos center = player.blockPosition();
        for (int attempt = 0; attempt < 18; attempt++) {
            int dx = ThreadLocalRandom.current().nextInt(-3, 4);
            int dy = ThreadLocalRandom.current().nextInt(-1, 3);
            int dz = ThreadLocalRandom.current().nextInt(-3, 4);
            BlockPos pos = center.offset(dx, dy, dz);
            BlockState state = level.getBlockState(pos);
            if (!state.isAir() && state.getDestroySpeed(level, pos) >= 0 && level.getBlockEntity(pos) == null
                    && !state.is(Blocks.BEDROCK) && !state.is(Blocks.END_PORTAL_FRAME)
                    && !state.is(Blocks.REINFORCED_DEEPSLATE)) {
                level.destroyBlock(pos, true);
                player.sendSystemMessage(Component.literal("§c[Коллекторы] Коллекторы повредили блок рядом с тобой! Погаси долг, чтобы остановить налёты."));
                return;
            }
        }
    }

    private static void buildStructure(ServerLevel level, BlockPos o, String kind) {
        switch (kind) {
            case "bank" -> buildBuilding(level, o, 15, 11, 13, Blocks.QUARTZ_BRICKS, Blocks.GOLD_BLOCK, Blocks.GLASS, true);
            case "casino" -> buildBuilding(level, o, 17, 8, 13, Blocks.RED_NETHER_BRICKS, Blocks.GOLD_BLOCK, Blocks.RED_STAINED_GLASS, false);
            case "pawnshop" -> buildBuilding(level, o, 9, 7, 9, Blocks.BRICKS, Blocks.COPPER_BLOCK, Blocks.GLASS_PANE, false);
            case "factory" -> buildBuilding(level, o, 15, 9, 11, Blocks.DEEPSLATE_BRICKS, Blocks.IRON_BLOCK, Blocks.TINTED_GLASS, false);
            case "upgrader" -> buildUpgrader(level, o);
            default -> { }
        }
    }

    private static void buildBuilding(ServerLevel level, BlockPos o, int w, int h, int d, net.minecraft.world.level.block.Block wall, net.minecraft.world.level.block.Block trim, net.minecraft.world.level.block.Block window, boolean bank) {
        int x0 = -(w / 2), z0 = -(d / 2);
        for (int x = 0; x < w; x++) for (int z = 0; z < d; z++) {
            put(level, o.offset(x0 + x, 0, z0 + z), Blocks.POLISHED_ANDESITE);
            put(level, o.offset(x0 + x, h, z0 + z), trim);
            for (int y = 1; y < h; y++) {
                boolean edge = x == 0 || z == 0 || x == w - 1 || z == d - 1;
                if (edge) {
                    boolean door = x == w / 2 && z == 0 && y <= 2;
                    boolean glass = (x == 0 || x == w - 1) && y >= 3 && y <= 5 && z % 3 != 1;
                    put(level, o.offset(x0 + x, y, z0 + z), door ? Blocks.AIR : glass ? window : wall);
                } else put(level, o.offset(x0 + x, y, z0 + z), Blocks.AIR);
            }
        }
        for (int x = -1; x <= w; x++) for (int z = -1; z <= d; z++) {
            if (x == -1 || z == -1 || x == w || z == d) put(level, o.offset(x0 + x, h + 1, z0 + z), trim);
        }
        for (int y = 1; y <= 3; y++) put(level, o.offset(0, y, z0), Blocks.AIR);
        if (bank) {
            for (int x = -3; x <= 3; x++) { put(level, o.offset(x, 1, -3), Blocks.IRON_BLOCK); put(level, o.offset(x, 2, -3), Blocks.IRON_BARS); }
            put(level, o.offset(-4, 1, 2), Blocks.ENDER_CHEST); put(level, o.offset(4, 1, 2), Blocks.ENDER_CHEST);
            put(level, o.offset(0, 1, 3), Blocks.GOLD_BLOCK);
        } else {
            put(level, o.offset(-2, 1, 2), Blocks.BARREL); put(level, o.offset(2, 1, 2), Blocks.BARREL);
            put(level, o.offset(0, 1, -2), Blocks.REDSTONE_LAMP);
        }
        put(level, o.offset(0, 1, z0 - 1), Blocks.SMOOTH_STONE_SLAB);
    }

    private static void buildUpgrader(ServerLevel level, BlockPos o) {
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) put(level, o.offset(x, 0, z), Blocks.CUT_COPPER);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) put(level, o.offset(x, 1, z), Blocks.IRON_BLOCK);
        put(level, o.offset(0, 1, 0), Blocks.SMITHING_TABLE); put(level, o.offset(0, 2, 0), Blocks.LIGHTNING_ROD);
        put(level, o.offset(-2, 1, 0), Blocks.REDSTONE_LAMP); put(level, o.offset(2, 1, 0), Blocks.REDSTONE_LAMP);
        put(level, o.offset(0, 1, -2), Blocks.AMETHYST_BLOCK); put(level, o.offset(0, 1, 2), Blocks.GOLD_BLOCK);
    }

    private static void put(ServerLevel level, BlockPos pos, net.minecraft.world.level.block.Block block) {
        BlockState state = block.defaultBlockState(); level.setBlock(pos, state, 3);
    }
}
