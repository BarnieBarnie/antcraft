package io.github.barniebarnie.antcraft.gametest;

import io.github.barniebarnie.antcraft.colony.Colony;
import io.github.barniebarnie.antcraft.colony.ColonyManager;
import io.github.barniebarnie.antcraft.command.AntCraftCommands;
import io.github.barniebarnie.antcraft.config.AntCraftConfig;
import io.github.barniebarnie.antcraft.entity.AntBot;
import io.github.barniebarnie.antcraft.entity.SayBubble;
import io.github.barniebarnie.antcraft.network.BotNetworking;
import io.github.barniebarnie.antcraft.network.ScriptNetworking;
import io.github.barniebarnie.antcraft.registry.ModBlocks;
import io.github.barniebarnie.antcraft.registry.ModEntities;
import io.github.barniebarnie.antcraft.script.BotLog;
import io.github.barniebarnie.antcraft.script.DefaultScripts;
import io.github.barniebarnie.antcraft.script.ScriptRun;
import io.github.barniebarnie.antcraft.script.ServerScripts;
import io.github.barniebarnie.antcraft.script.lang.Output;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.CustomTestMethodInvoker;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Bots running scripts (docs/design/index.md, milestones 2 and 4): output, budget, errors, reloading, and idle.py for every bot without a script. */
public class ScriptGameTest implements CustomTestMethodInvoker {
	@Override
	public void invokeTestMethod(GameTestHelper helper, Method method) throws ReflectiveOperationException {
		GameTests.start(helper);
		AntCraftConfig.setValues(new AntCraftConfig.Values(true, 64));
		method.invoke(this, helper);
	}

	/** The messages {@code owner} got from {@code bot}, leaving out what other tests' players and bots sent. */
	private static List<BotScripts.Message> fromBot(BotScripts.RecordingPlayer owner, AntBot bot) {
		String name = bot.getName().getString();
		return owner.messages().stream().filter(m -> m.text().startsWith("<" + name + "> ") || m.text().startsWith("[" + name + "] ")).toList();
	}

	/**
	 * A bot with no AI holds its script where it is and goes on from there once its AI is back (#977): it ran its script
	 * on with no AI, as only the config's gate held scripts. The script counts a tick at a time; the bot has no AI from
	 * tick 5 to 15.
	 */
	// Measured: passes at tick 18 (red: printed 7 lines with no AI, 5 when it was taken, tick 7).
	@GameTest(maxTicks = 36)
	public void aBotWithNoAiHoldsItsScriptUntilItsAiIsBack(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		BotScripts.failOnError(helper, bot);
		BotScripts.run(bot, "n = 0\nwhile True:\n    n += 1\n    print(n)\n    wait(1)\n");
		int[] held = {-1};
		helper.onEachTick(() -> {
			long tick = helper.getTick();
			int printed = BotScripts.log(bot, Output.Level.PRINT).size();
			if (tick == 5) {
				bot.setNoAi(true);
				held[0] = printed;
			} else if (tick > 5 && tick <= 15 && printed != held[0]) {
				helper.fail("printed " + printed + " lines with no AI, " + held[0] + " when it was taken, tick " + tick);
			}
			if (tick == 15) {
				bot.setNoAi(false);
			}
		});
		helper.succeedWhen(() -> {
			List<String> printed = BotScripts.log(bot, Output.Level.PRINT);
			helper.assertTrue(helper.getTick() > 15 && printed.size() >= held[0] + 3, "printed " + printed);
			for (int i = 0; i < printed.size(); i++) {
				helper.assertTrue(printed.get(i).equals(String.valueOf(i + 1)), "the script started over: " + printed);
			}
		});
	}

	@GameTest(maxTicks = 50)
	public void saysWaitsAndPrintsAtTheRightTicks(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		BotScripts.RecordingPlayer owner = BotScripts.owner(helper, bot);
		ScriptRun run = BotScripts.run(bot, "say('hi')\nwait(20)\nprint(pos())\n");
		String name = bot.getName().getString();

		helper.succeedWhen(() -> {
			helper.assertTrue(run.state() == ScriptRun.State.FINISHED, "script " + run.state());
			List<BotLog.Entry> lines = bot.getLog().last(10, Output.Level.PRINT);
			helper.assertTrue(lines.size() == 2, "log " + lines);
			BlockPos feet = bot.blockPosition();
			String pos = "Pos(" + feet.getX() + ", " + feet.getY() + ", " + feet.getZ() + ")";
			helper.assertTrue(lines.get(0).text().equals("hi") && lines.get(1).text().equals(pos), "log " + lines + ", bot at " + pos);
			long start = lines.get(0).tick();
			helper.assertTrue(lines.get(1).tick() == start + 20, "said hi at " + start + ", printed at " + lines.get(1).tick());
			List<BotScripts.Message> chat = fromBot(owner, bot);
			helper.assertTrue(chat.equals(List.of(new BotScripts.Message(start, "<" + name + "> hi"), new BotScripts.Message(start + 20, "[" + name + "] " + pos))),
				"owner got " + chat);
		});
	}

	/** What {@code say} shows above the bot: a text display around its head, or null. */
	private static Display.@Nullable TextDisplay sayDisplay(AntBot bot) {
		return bot.level().getEntitiesOfClass(Display.TextDisplay.class, bot.getBoundingBox().inflate(0.5)).stream().findFirst().orElse(null);
	}

	/** {@code say} shows its text above the bot for {@link SayBubble#TICKS} ticks; then it is gone from the world. */
	// Full runs: passes at up to tick 101 (#861), just after the text is gone.
	@GameTest(maxTicks = 2 * SayBubble.TICKS)
	public void sayShowsTheTextAboveTheBotForAWhile(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		BotScripts.run(bot, "say('hello there')\nwhile True:\n    wait(10)\n");
		BotScripts.failOnError(helper, bot);
		long[] shown = {-1};
		Display.TextDisplay[] display = {null};
		helper.onEachTick(() -> {
			Display.TextDisplay current = sayDisplay(bot);
			if (shown[0] < 0 && current != null) {
				helper.assertTrue(current.getText().getString().equals("hello there"), "shows " + current.getText().getString());
				shown[0] = helper.getLevel().getGameTime();
				display[0] = current;
			}
		});

		helper.succeedWhen(() -> {
			helper.assertTrue(shown[0] >= 0, "nothing shown above the bot");
			helper.assertTrue(sayDisplay(bot) == null, "still shown");
			long ticks = helper.getLevel().getGameTime() - shown[0];
			helper.assertTrue(ticks >= SayBubble.TICKS - 1, "gone after " + ticks + " ticks");
			helper.assertTrue(display[0].isRemoved(), "text display left in the world");
		});
	}

	/** A bot showing what it said can still be pushed: a villager standing in it moves it aside (bots do not push each other, and animals do not push bots, #897). */
	@GameTest(maxTicks = 20)
	public void aBotShowingWhatItSaidCanBePushed(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		BotScripts.run(bot, "say('hello there')\nwhile True:\n    wait(10)\n");
		BotScripts.failOnError(helper, bot);
		Vec3 start = bot.position();
		helper.spawnWithNoFreeWill(EntityTypes.VILLAGER, new Vec3(3.6, 1, 3.5));
		helper.succeedWhen(() -> {
			double moved = bot.position().subtract(start).horizontalDistance();
			helper.assertTrue(moved > 0.2, "pushed " + moved + " blocks");
			Display.TextDisplay display = sayDisplay(bot);
			helper.assertTrue(display != null, "nothing shown above the bot");
			helper.assertTrue(display.position().distanceTo(bot.position().add(0, bot.getBbHeight(), 0)) < 0.01,
				"text at " + display.position() + ", bot at " + bot.position());
		});
	}

	/** {@code /antcraft bot status} shows the last action, with its reason when it failed. */
	@GameTest(maxTicks = 80)
	public void statusShowsTheLastActionsResult(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		BlockPos target = helper.absolutePos(new BlockPos(4, 6, 4));
		String xyz = target.getX() + ", " + target.getY() + ", " + target.getZ();
		BotScripts.run(bot, "goto((" + xyz + "))\nwhile True:\n    wait(10)\n");
		BotScripts.failOnError(helper, bot);

		helper.succeedWhen(() -> {
			List<String> status = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " status");
			helper.assertTrue(status.size() == 1 && status.getFirst().contains(", goto(Pos(" + xyz + ")) -> unreachable, "), "status " + status);
		});
	}

	/** {@code /antcraft bot status} shows what a script with no action running does, its call (#894), not an empty action. */
	@GameTest(maxTicks = 20)
	public void statusShowsTheCallWithNoActionRunning(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		BotScripts.run(bot, "n = 0\nwhile True:\n    n = n + 1\n");
		BotScripts.failOnError(helper, bot);

		helper.succeedWhen(() -> {
			List<String> status = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " status");
			helper.assertTrue(bot.getScript().action() == null, "action " + bot.getScript().action());
			helper.assertTrue(status.size() == 1 && status.getFirst().contains(", script code, "), "status " + status);
		});
	}

	/** The last action's result is saved with the bot, so {@code /antcraft bot status} still shows it after a reload. */
	@GameTest(maxTicks = 80)
	public void theLastResultSurvivesASaveAndLoad(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		BlockPos target = helper.absolutePos(new BlockPos(4, 6, 4));
		String xyz = target.getX() + ", " + target.getY() + ", " + target.getZ();
		runLibraryScript(helper, bot, "save_result_", "goto((" + xyz + "))\nwait(1000)\n");
		AntBot[] loaded = new AntBot[1];
		helper.onEachTick(() -> {
			if (loaded[0] == null && "wait(1000)".equals(bot.getScript().action())) {
				loaded[0] = saveAndLoad(helper, bot);
			}
		});
		BotScripts.failOnError(helper, () -> loaded[0]);
		helper.succeedWhen(() -> {
			helper.assertTrue(loaded[0] != null, "not saved yet");
			List<String> status = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " status");
			helper.assertTrue(status.size() == 1 && status.getFirst().contains(", goto(Pos(" + xyz + ")) -> unreachable, "), "status " + status);
		});
	}

	/** The bot's log is saved with it, so {@code /antcraft bot log} still shows it after a reload. */
	@GameTest(maxTicks = 20)
	public void theLogSurvivesASaveAndLoad(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		bot.getLog().add(5, Output.Level.PRINT, "before the reload");
		bot.getLog().add(6, Output.Level.ERROR, "test.py:1: oops");
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, helper.getLevel().registryAccess());
		bot.saveWithoutId(output);
		bot.discard();
		AntBot copy = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		copy.load(TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), output.buildResult()));
		List<String> log = copy.getLog().last(10, Output.Level.DEBUG).stream().map(BotLog.Entry::format).toList();
		helper.assertTrue(log.contains("[5 print] before the reload") && log.contains("[6 error] test.py:1: oops"), "log " + log);
		helper.succeed();
	}

	/**
	 * A player who is not an operator shares playerInstructionsPerTick between all their bots (docs/features/scripts.md,
	 * Players' scripts): ten looping bots of one player each run a tenth of it, the one bot of another its whole budget.
	 */
	@GameTest(maxTicks = 60)
	public void aPlayersBotsShareTheirOwnersBudget(GameTestHelper helper) {
		AntBot alone = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		BotScripts.owner(helper, alone);
		ScriptRun aloneRun = BotScripts.run(alone, "n = 0\nwhile True:\n    n += 1\n");
		AntBot first = helper.spawn(ModEntities.ANT_BOT, 6, 1, 6);
		BotScripts.RecordingPlayer many = BotScripts.owner(helper, first);
		List<ScriptRun> manyRuns = new java.util.ArrayList<>();
		for (int i = 0; i < 10; i++) {
			AntBot bot = i == 0 ? first : helper.spawn(ModEntities.ANT_BOT, 2 + i % 5, 1, 4 + i / 5);
			bot.setOwner(many.getUUID());
			manyRuns.add(BotScripts.run(bot, "n = 0\nwhile True:\n    n += 1\n"));
		}

		helper.runAfterDelay(20, () -> {
			long perBot = AntCraftConfig.scriptInstructionsPerTick();
			long share = Math.min(perBot, AntCraftConfig.playerInstructionsPerTick() / 10);
			helper.assertTrue(share < perBot, "the test needs a player budget below ten bots' budgets: " + share + " of " + perBot);
			helper.assertTrue(aloneRun.executed() >= 18 * perBot && aloneRun.executed() <= 21 * perBot,
				aloneRun.executed() + " instructions in 20 ticks for the lone bot at " + perBot + " a tick");
			for (ScriptRun run : manyRuns) {
				helper.assertTrue(run.executed() >= 18 * share && run.executed() <= 21 * share,
					run.executed() + " instructions in 20 ticks for one of ten bots at " + share + " a tick");
			}
			helper.succeed();
		});
	}

	/** A player who is not an operator may run a script on their own bot, not on another player's. */
	@GameTest(maxTicks = 20)
	public void aPlayerRunsScriptsOnlyOnTheirOwnBots(GameTestHelper helper) {
		String name = BotScripts.libraryScript(helper, "own_", "while True:\n    wait(20)\n");
		AntBot own = helper.spawn(ModEntities.ANT_BOT, 2, 1, 2);
		BotScripts.RecordingPlayer player = BotScripts.owner(helper, own);
		AntBot other = helper.spawn(ModEntities.ANT_BOT, 5, 1, 5);
		other.setOwner(UUID.randomUUID());

		List<String> refused = BotScripts.commandAsPlayer(helper, player, "antcraft bot " + other.getStringUUID() + " run " + name);
		helper.assertFalse(other.isRunningScript() && !other.isIdling(), "ran on another player's bot: " + refused);
		// A failure comes styled, so its text is translated.
		helper.assertTrue(refused.size() == 1 && refused.getFirst().endsWith(" is not your bot"), "answer " + refused);
		List<String> ran = BotScripts.commandAsPlayer(helper, player, "antcraft bot " + own.getStringUUID() + " run " + name);
		helper.assertTrue(own.getScript() != null && own.getScript().name().equals(name), "own bot runs " + ran);
		List<String> status = BotScripts.commandAsPlayer(helper, player, "antcraft bot " + own.getStringUUID() + " status");
		helper.assertTrue(status.size() == 1 && status.getFirst().startsWith("commands.antcraft.bot.status["), "status " + status);
		helper.succeed();
	}

	/**
	 * {@code lib.retry.retry} (#449) with {@code equip}, which is done at once: a success returns without waiting, a hard
	 * reason at once, and a passing one is tried {@code tries} times with {@code delay} ticks between tries.
	 */
	@GameTest(maxTicks = 30)
	public void retryTriesAgainOnlyOnPassingReasons(GameTestHelper helper) {
		String name = BotScripts.libraryScript(helper, "retry_", """
			import lib.retry
			calls = []
			def act(item):
			    calls.append(item)
			    return equip(item)
			print(lib.retry.retry(act, ("stone",), delay=20).ok, len(calls))
			print(lib.retry.retry(act, ("diamond",), delay=20).reason, len(calls))
			print(lib.retry.retry(act, ("diamond",), tries=3, again=("no_item",), delay=5).reason, len(calls))
			""");
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		bot.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE));
		BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run " + name);
		BotScripts.failOnError(helper, bot);
		helper.succeedWhen(() -> {
			List<BotLog.Entry> lines = bot.getLog().last(10, Output.Level.PRINT);
			helper.assertTrue(lines.size() == 3, "log " + lines);
			helper.assertTrue(lines.stream().map(BotLog.Entry::text).toList().equals(List.of("True 1", "no_item 2", "no_item 5")), "log " + lines);
			long start = lines.get(0).tick();
			helper.assertTrue(lines.get(1).tick() == start && lines.get(2).tick() == start + 10, "log " + lines);
		});
	}

	/** {@code lib.retry.retry} passes {@code kwargs} to its action as keyword arguments, on every try (#468). */
	@GameTest(maxTicks = 20)
	public void retryPassesKeywordArgumentsToItsAction(GameTestHelper helper) {
		String name = BotScripts.libraryScript(helper, "retry_kw_", """
			import lib.retry
			calls = []
			def act(item, tag="none", **rest):
			    calls.append((tag, rest))
			    return equip(item)
			print(lib.retry.retry(act, ("stone",), kwargs={"tag": "a", "x": 1}).ok, calls)
			print(lib.retry.retry(act, ("diamond",), tries=2, again=("no_item",), delay=1, kwargs={"tag": "b"}).reason, len(calls), calls[-1])
			""");
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		bot.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE));
		BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run " + name);
		BotScripts.failOnError(helper, bot);
		helper.succeedWhen(() -> {
			List<String> lines = bot.getLog().last(10, Output.Level.PRINT).stream().map(BotLog.Entry::text).toList();
			helper.assertTrue(lines.equals(List.of("True [('a', {'x': 1})]", "no_item 3 ('b', {})")), "log " + lines);
		});
	}

	@GameTest(maxTicks = 60)
	public void anEndlessLoopKeepsTheServerTickingAndShowsAsRunning(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		ScriptRun run = BotScripts.run(bot, "n = 0\nwhile True:\n    n += 1\n");

		// The test only gets this far if the server ticks on: the script pauses when its budget for the tick is used up.
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(run.state() == ScriptRun.State.RUNNING, "script " + run.state());
			long budget = AntCraftConfig.scriptInstructionsPerTick();
			helper.assertTrue(run.executed() >= 18 * budget && run.executed() <= 21 * budget,
				run.executed() + " instructions in 20 ticks at " + budget + " a tick");
			List<String> status = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " status");
			helper.assertTrue(status.size() == 1 && status.getFirst().startsWith("commands.antcraft.bot.status[")
				&& status.getFirst().contains(", test, running, "), "status " + status);
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 20)
	public void aRuntimeErrorReachesTheOwnerAndTheLogAndStopsTheScript(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		BotScripts.RecordingPlayer owner = BotScripts.owner(helper, bot);
		ScriptRun run = BotScripts.run(bot, "x = None\nprint(x.y)\nprint('after')\n");
		String error = "test.py:2: 'NoneType' object has no attribute 'y'";

		helper.succeedWhen(() -> {
			helper.assertTrue(run.state() == ScriptRun.State.FAILED, "script " + run.state());
			helper.assertTrue(BotScripts.warnings(bot).equals(List.of(error)), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			List<String> chat = fromBot(owner, bot).stream().map(BotScripts.Message::text).toList();
			helper.assertTrue(chat.equals(List.of("[" + bot.getName().getString() + "] " + error)), "owner got " + chat);
			helper.assertFalse(bot.isRunningScript(), "bot still runs its script");
		});
	}

	/** What a script says or prints is not a warning to the tests that check for none (#579). */
	@GameTest(maxTicks = 20)
	public void sayAndPrintAreNotWarnings(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		ScriptRun run = BotScripts.run(bot, "say('hello')\nprint('there')\n");
		helper.succeedWhen(() -> {
			helper.assertTrue(run.state() == ScriptRun.State.FINISHED, "script " + run.state());
			helper.assertValueEqual(BotScripts.warnings(bot), List.of(), "warnings");
		});
	}

	/** A script catches a native's error with {@code try}/{@code except} and goes on (docs/language/errors.md, Catching errors). */
	@GameTest(maxTicks = 10)
	public void aScriptCatchesARuntimeErrorAndGoesOn(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		ScriptRun run = BotScripts.run(bot, "try:\n    wait('soon')\nexcept TypeError as e:\n    print('caught', e)\nwait(1)\nprint('after')\n");

		helper.succeedWhen(() -> {
			helper.assertTrue(run.state() == ScriptRun.State.FINISHED, "script " + run.state() + ", log " + BotScripts.log(bot, Output.Level.DEBUG));
			List<String> printed = BotScripts.log(bot, Output.Level.PRINT);
			helper.assertTrue(printed.equals(List.of("caught wait() takes a number of ticks (int), not 'str'", "after")), "log " + printed);
		});
	}

	/** A bot's script defines a class with a method and an exception class of its own (docs/language/classes.md). */
	@GameTest(maxTicks = 10)
	public void aScriptDefinesAndUsesClasses(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		ScriptRun run = BotScripts.run(bot, """
				class Full(Exception):
				    pass
				class Counter:
				    def __init__(self, limit):
				        self.n = 0
				        self.limit = limit
				    def inc(self):
				        if self.n == self.limit:
				            raise Full('at ' + str(self.n))
				        self.n += 1
				c = Counter(2)
				try:
				    while True:
				        c.inc()
				        wait(1)
				except Full as e:
				    print('full', e, c.n)
				""");

		helper.succeedWhen(() -> {
			helper.assertTrue(run.state() == ScriptRun.State.FINISHED, "script " + run.state() + ", log " + BotScripts.log(bot, Output.Level.DEBUG));
			List<String> printed = BotScripts.log(bot, Output.Level.PRINT);
			helper.assertTrue(printed.equals(List.of("full at 2 2")), "log " + printed);
		});
	}

	/**
	 * {@code /antcraft script reload} after a script file changed starts the new version on the bot running it. The test
	 * writes its own script into the world script folder, under a name of its own.
	 */
	@GameTest(maxTicks = 20)
	public void reloadAfterAFileChangeRestartsTheBotsScript(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		String name = "reload_test_" + UUID.randomUUID().toString().substring(0, 8);
		Path file = ServerScripts.worldFolder(helper.getLevel().getServer()).resolve(name + ".py");
		GameTests.onEnd(helper, () -> {
			try {
				Files.deleteIfExists(file);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
		write(file, "print('one')\nwhile True:\n    wait(1)\n");
		BotScripts.command(helper, "antcraft script reload");
		List<String> started = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run " + name + " a b");
		helper.assertTrue(started.equals(List.of("commands.antcraft.bot.run[" + name + ", 1]")), "run answered " + started);

		helper.runAfterDelay(5, () -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("one")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			write(file, "print('two', ARGS)\nwhile True:\n    wait(1)\n");
			List<String> reloaded = BotScripts.command(helper, "antcraft script reload");
			helper.assertTrue(reloaded.size() == 1 && reloaded.getFirst().endsWith(", 1]"), "reload answered " + reloaded);
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("one", "two ['a', 'b']")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			helper.assertTrue(bot.isRunningScript(), "script " + bot.getScript().state());
		});
	}

	/**
	 * A script imports a module of the world script folder, and {@code /antcraft script reload} after only that module
	 * changed starts the script again with the new version. The test writes its own script and module, under names of its own.
	 */
	@GameTest(maxTicks = 20)
	public void importsALibraryModuleAndRestartsWhenOnlyTheModuleChanged(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		String id = UUID.randomUUID().toString().substring(0, 8);
		String name = "import_test_" + id;
		String library = "import_lib_" + id;
		Path folder = ServerScripts.worldFolder(helper.getLevel().getServer());
		Path script = folder.resolve(name + ".py");
		Path module = folder.resolve(library).resolve("words.py");
		GameTests.onEnd(helper, () -> {
			try {
				Files.deleteIfExists(script);
				Files.deleteIfExists(module);
				Files.deleteIfExists(module.getParent());
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
		write(module, "def word():\n    return 'one'\n");
		write(script, "from " + library + ".words import word\nprint(word())\nwhile True:\n    wait(1)\n");
		BotScripts.command(helper, "antcraft script reload");
		List<String> started = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run " + name);
		helper.assertTrue(started.equals(List.of("commands.antcraft.bot.run[" + name + ", 1]")), "run answered " + started);

		helper.runAfterDelay(5, () -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("one")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			write(module, "def word():\n    return 'two'\n");
			List<String> reloaded = BotScripts.command(helper, "antcraft script reload");
			helper.assertTrue(reloaded.size() == 1 && reloaded.getFirst().endsWith(", 1]"), "reload answered " + reloaded);
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("one", "two")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			helper.assertTrue(bot.isRunningScript(), "script " + bot.getScript().state());
		});
	}

	/**
	 * A bot runs a data pack script ({@code data/packtest/script/greet.py} of the game test mod), which imports a module of
	 * the same pack by id, and {@code script list} shows where it came from.
	 */
	@GameTest(maxTicks = 10)
	public void runsADataPackScriptThatImportsAPackModule(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		List<String> listed = BotScripts.command(helper, "antcraft script list");
		helper.assertTrue(listed.contains("packtest.greet (data pack)") && listed.contains("packtest.lib.words (data pack)"), "list answered " + listed);
		List<String> started = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run packtest.greet");
		helper.assertTrue(started.equals(List.of("commands.antcraft.bot.run[packtest.greet, 1]")), "run answered " + started);
		helper.succeedWhen(() -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("from the pack")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			helper.assertTrue(bot.isRunningScript(), "script " + bot.getScript().state());
		});
	}

	/**
	 * A reload after a data pack script changed starts the new version on the bot running it. The test stands in for
	 * {@code /reload} by giving the library a data pack script of its own, under an id of its own, and changing it.
	 */
	@GameTest(maxTicks = 15)
	public void aChangedDataPackScriptRestartsTheBot(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		Identifier id = Identifier.fromNamespaceAndPath("packtest", "reload_" + UUID.randomUUID().toString().substring(0, 8));
		String name = "packtest." + id.getPath();
		GameTests.onEnd(helper, () -> setPackScript(id, null));
		setPackScript(id, "print('one')\nwhile True:\n    wait(1)\n");
		ServerScripts.reload(helper.getLevel().getServer());
		List<String> started = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run " + name);
		helper.assertTrue(started.equals(List.of("commands.antcraft.bot.run[" + name + ", 1]")), "run answered " + started);

		helper.runAfterDelay(5, () -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("one")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			setPackScript(id, "print('two')\nwhile True:\n    wait(1)\n");
			helper.assertTrue(ServerScripts.reload(helper.getLevel().getServer()).restarted() >= 1, "no bot restarted");
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("one", "two")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			helper.assertTrue(bot.isRunningScript(), "script " + bot.getScript().state());
		});
	}

	/**
	 * A script saved from the in-game editor (docs/features/scripts.md, Editing in game) is written to the world script
	 * folder and reloaded, and the bot running it starts the new version. Only an operator may save: the server refuses the
	 * same save from a player who is not one, whatever the client sends.
	 */
	@GameTest(maxTicks = 10)
	public void anEditedScriptIsSavedAndTheRunningBotRestarts(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		BotScripts.RecordingPlayer player = BotScripts.owner(helper, bot);
		NameAndId profile = new NameAndId(player.getGameProfile());
		GameTests.onEnd(helper, () -> helper.getLevel().getServer().getPlayerList().deop(profile));
		String before = "print('one')\nwhile True:\n    wait(1)\n";
		String name = runLibraryScript(helper, bot, "edit_", before);
		Path file = ServerScripts.worldFolder(helper.getLevel().getServer()).resolve(name + ".py");
		String edited = "print('two')\nwhile True:\n    wait(1)\n";

		helper.runAfterDelay(3, () -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("one")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			ScriptNetworking.ScriptSaved refused = ScriptNetworking.save(player, new ScriptNetworking.SaveScript(name, edited));
			helper.assertFalse(refused.saved(), "a player who is not an operator saved: " + refused);
			helper.assertTrue(read(file).equals(before), "the file changed on a refused save");
			// The game test server makes operators at level 0; saving needs gamemaster, as the operator commands do.
			helper.getLevel().getServer().getPlayerList().op(profile, Optional.of(LevelBasedPermissionSet.GAMEMASTER), Optional.of(false));
			ScriptNetworking.ScriptSaved broken = ScriptNetworking.save(player, new ScriptNetworking.SaveScript(name, "x = 1\nif x\n    pass\n"));
			helper.assertTrue(!broken.saved() && broken.line() == 2, "a save that does not compile answered " + broken);
			helper.assertTrue(read(file).equals(before), "the file changed on a save that does not compile");
			ScriptNetworking.ScriptSaved saved = ScriptNetworking.save(player, new ScriptNetworking.SaveScript(name, edited));
			helper.assertTrue(saved.saved(), "save answered " + saved);
			helper.assertTrue(read(file).equals(edited), "file " + read(file));
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(BotScripts.log(bot, Output.Level.PRINT).equals(List.of("one", "two")), "log " + BotScripts.log(bot, Output.Level.DEBUG));
			helper.assertTrue(bot.isRunningScript(), "script " + bot.getScript().state());
		});
	}

	/**
	 * The bots screen (docs/features/scripts.md, The bots screen) lists the bots a player may control, each with its
	 * script, args and state, as {@code bot run} decides who may control a bot: a player their own, an operator every bot.
	 */
	@GameTest(maxTicks = 10)
	public void theBotsScreenListsTheBotsAPlayerMayControl(GameTestHelper helper) {
		String name = BotScripts.libraryScript(helper, "listed_", "while True:\n    wait(20)\n");
		AntBot own = helper.spawn(ModEntities.ANT_BOT, 2, 1, 2);
		BotScripts.RecordingPlayer player = BotScripts.owner(helper, own);
		NameAndId profile = new NameAndId(player.getGameProfile());
		GameTests.onEnd(helper, () -> helper.getLevel().getServer().getPlayerList().deop(profile));
		AntBot other = helper.spawn(ModEntities.ANT_BOT, 5, 1, 5);
		other.setOwner(UUID.randomUUID());
		BotScripts.commandAsPlayer(helper, player, "antcraft bot " + own.getStringUUID() + " run " + name + " a b");

		BotNetworking.BotList listed = BotNetworking.list(player, Component.empty());
		List<BotNetworking.BotEntry> owns = listed.bots().stream().filter(entry -> entry.id().equals(own.getUUID())).toList();
		helper.assertTrue(owns.size() == 1 && owns.getFirst().script().equals(name) && owns.getFirst().args().equals("a b")
			&& owns.getFirst().state().equals("running") && owns.getFirst().pos().equals(own.blockPosition())
			&& owns.getFirst().dimension().equals("minecraft:overworld"), "own bot listed as " + owns);
		helper.assertTrue(listed.bots().stream().noneMatch(entry -> entry.id().equals(other.getUUID())), "another player's bot listed");
		helper.assertTrue(listed.scripts().contains(name), "scripts " + listed.scripts());

		helper.getLevel().getServer().getPlayerList().op(profile, Optional.of(LevelBasedPermissionSet.GAMEMASTER), Optional.of(false));
		Set<UUID> all = BotNetworking.list(player, Component.empty()).bots().stream().map(BotNetworking.BotEntry::id)
			.collect(java.util.stream.Collectors.toSet());
		helper.assertTrue(all.containsAll(Set.of(own.getUUID(), other.getUUID())), "an operator's list misses a bot");
		helper.succeed();
	}

	/**
	 * A run request from the bots screen starts the chosen script on the player's own bot, as {@code bot run} does, and is
	 * refused, with {@code bot run}'s answer, for another player's bot, an unknown script and a bot that is not there. A
	 * status request answers with the bot's status line and the items it carries.
	 */
	@GameTest(maxTicks = 10)
	public void theBotsScreenRunsAScriptOnlyOnTheirOwnBot(GameTestHelper helper) {
		String name = BotScripts.libraryScript(helper, "picked_", "while True:\n    wait(20)\n");
		AntBot own = helper.spawn(ModEntities.ANT_BOT, 2, 1, 2);
		BotScripts.RecordingPlayer player = BotScripts.owner(helper, own);
		AntBot other = helper.spawn(ModEntities.ANT_BOT, 5, 1, 5);
		other.setOwner(UUID.randomUUID());

		String ran = answer(BotNetworking.handle(player, new BotNetworking.BotAction(own.getUUID(), BotNetworking.Action.RUN, name, " a  b ")));
		helper.assertTrue(ran.equals("commands.antcraft.bot.run[" + name + ", 1]"), "run answered " + ran);
		helper.assertTrue(own.getScript() != null && own.getScript().name().equals(name) && own.getScript().args().equals(List.of("a", "b")),
			"own bot runs " + (own.getScript() == null ? "nothing" : own.getScript().name() + own.getScript().args()));

		String refused = answer(BotNetworking.handle(player, new BotNetworking.BotAction(other.getUUID(), BotNetworking.Action.RUN, name, "")));
		helper.assertTrue(refused.endsWith(" is not your bot"), "another player's bot answered " + refused);
		helper.assertFalse(other.getScript() != null && other.getScript().name().equals(name), "ran on another player's bot");

		String unknown = answer(BotNetworking.handle(player, new BotNetworking.BotAction(own.getUUID(), BotNetworking.Action.RUN, "no_such_script", "")));
		helper.assertTrue(unknown.startsWith("No script named no_such_script"), "an unknown script answered " + unknown);
		helper.assertTrue(own.getScript().name().equals(name), "own bot runs " + own.getScript().name());
		String gone = answer(BotNetworking.handle(player, new BotNetworking.BotAction(UUID.randomUUID(), BotNetworking.Action.RUN, name, "")));
		helper.assertTrue(gone.equals("No bots found"), "a missing bot answered " + gone);

		own.getInventory().addItem(new ItemStack(Items.COBBLESTONE, 12));
		if (!(BotNetworking.handle(player, new BotNetworking.BotAction(own.getUUID(), BotNetworking.Action.STATUS, "", ""))
			instanceof BotNetworking.BotStatus status)) {
			helper.fail("status did not answer with the bot's status");
			return;
		}
		helper.assertTrue(BotScripts.text(status.status()).startsWith("commands.antcraft.bot.status["), "status " + status.status());
		helper.assertTrue(status.inventory().size() == 1 && status.inventory().getFirst().is(Items.COBBLESTONE)
			&& status.inventory().getFirst().getCount() == 12, "inventory " + status.inventory());
		helper.assertTrue(BotNetworking.handle(player, new BotNetworking.BotAction(other.getUUID(), BotNetworking.Action.STATUS, "", ""))
			instanceof BotNetworking.BotList, "another player's bot's status was sent");
		helper.succeed();
	}

	/**
	 * {@code script new} and the bots screen's New script button (docs/features/scripts.md, Editing in game) open the editor
	 * on a short template under a new name, for operators only; a name the library has and a name that is not one are
	 * refused. Saving it from the editor adds it to the library.
	 */
	@GameTest(maxTicks = 10)
	public void aNewScriptOpensTheEditorOnATemplateForOperators(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		BotScripts.RecordingPlayer player = BotScripts.owner(helper, bot);
		NameAndId profile = new NameAndId(player.getGameProfile());
		GameTests.onEnd(helper, () -> helper.getLevel().getServer().getPlayerList().deop(profile));
		String existing = BotScripts.libraryScript(helper, "existing_", "wait(1)\n");
		String name = "new_" + UUID.randomUUID().toString().substring(0, 8);
		Path file = ServerScripts.worldFolder(helper.getLevel().getServer()).resolve(name + ".py");
		GameTests.onEnd(helper, () -> {
			try {
				Files.deleteIfExists(file);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});

		List<String> notOperator = BotScripts.commandAsPlayer(helper, player, "antcraft script new " + name);
		helper.assertTrue(notOperator.equals(List.of("Only operators may write new scripts")),
			"a player who is not an operator was answered " + notOperator);
		String button = answer(BotNetworking.newScript(player, new BotNetworking.NewScript(name)));
		helper.assertTrue(button.equals("Only operators may write new scripts"), "the button answered a player who is not an operator with " + button);
		helper.assertFalse(BotNetworking.list(player, Component.empty()).mayEdit(), "the bots screen shows New script to a player who is not an operator");

		helper.getLevel().getServer().getPlayerList().op(profile, Optional.of(LevelBasedPermissionSet.GAMEMASTER), Optional.of(false));
		helper.assertTrue(BotNetworking.list(player, Component.empty()).mayEdit(), "the bots screen hides New script from an operator");
		List<String> taken = BotScripts.command(helper, player, "antcraft script new " + existing);
		helper.assertTrue(taken.equals(List.of("There is a script named " + existing + " already; open it with /antcraft script edit")), "an existing name was answered " + taken);
		String bad = answer(BotNetworking.newScript(player, new BotNetworking.NewScript("../evil")));
		helper.assertTrue(bad.equals("not a script name: ../evil"), "a bad name was answered " + bad);

		if (!(BotNetworking.newScript(player, new BotNetworking.NewScript(name)) instanceof ScriptNetworking.OpenScriptEditor editor)) {
			helper.fail("New script did not open the editor");
			return;
		}
		helper.assertTrue(editor.name().equals(name) && editor.mayEdit() && editor.log().isEmpty()
			&& editor.source().equals(AntCraftCommands.newScriptTemplate(name)), "the editor opened as " + editor);
		ScriptNetworking.ScriptSaved saved = ScriptNetworking.save(player, new ScriptNetworking.SaveScript(name, editor.source()));
		helper.assertTrue(saved.saved(), "save answered " + saved);
		List<String> listed = BotScripts.command(helper, "antcraft script list");
		helper.assertTrue(listed.stream().anyMatch(line -> line.startsWith(name + " (")), "script list " + listed);
		helper.succeed();
	}

	/** The answer in the bot list a bots screen request was answered with. */
	private static String answer(@Nullable Object reply) {
		return reply instanceof BotNetworking.BotList list ? BotScripts.text(list.message()) : "not a bot list: " + reply;
	}

	private static String read(Path file) {
		try {
			return Files.readString(file);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Adds, changes or with a null {@code source} removes the data pack script {@code id}, keeping the others. */
	private static void setPackScript(Identifier id, @Nullable String source) {
		Map<Identifier, String> scripts = new HashMap<>(ServerScripts.packScripts());
		if (source == null) {
			scripts.remove(id);
		} else {
			scripts.put(id, source);
		}
		ServerScripts.setPackScripts(scripts);
	}

	/**
	 * Writes {@code source} as a script of the world script folder under a name of its own, reloads the library and starts
	 * it on {@code bot}; gives the script's name. The file is deleted when the test ends.
	 */
	private static String runLibraryScript(GameTestHelper helper, AntBot bot, String prefix, String source) {
		String name = prefix + UUID.randomUUID().toString().substring(0, 8);
		Path script = ServerScripts.worldFolder(helper.getLevel().getServer()).resolve(name + ".py");
		GameTests.onEnd(helper, () -> {
			try {
				Files.deleteIfExists(script);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
		write(script, source);
		BotScripts.command(helper, "antcraft script reload");
		List<String> started = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run " + name);
		helper.assertTrue(started.equals(List.of("commands.antcraft.bot.run[" + name + ", 1]")), "run answered " + started);
		return name;
	}

	/** Saves {@code bot} as a world save does, removes it and loads the save as a new bot, as loading the world does. */
	static AntBot saveAndLoad(GameTestHelper helper, AntBot bot) {
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, helper.getLevel().registryAccess());
		bot.saveWithoutId(output);
		bot.discard();
		// Loaded before it joins the level, as from a chunk, so the level looks it up by the UUID it loaded.
		AntBot copy = Objects.requireNonNull(ModEntities.ANT_BOT.create(helper.getLevel(), EntitySpawnReason.LOAD));
		copy.load(TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), output.buildResult()));
		helper.getLevel().addFreshEntity(copy);
		return copy;
	}

	/** The log lines of {@code bot} at print level, with the tick of each. */
	private static List<BotLog.Entry> prints(AntBot bot) {
		return bot.getLog().last(BotLog.CAPACITY, Output.Level.PRINT).stream().filter(e -> e.level() == Output.Level.PRINT).toList();
	}

	/**
	 * A bot saved in the middle of a {@code wait} and loaded again goes on with the ticks it had left (docs/features/scripts.md,
	 * Save and resume): it prints once before and once after, 30 ticks apart, as without the save.
	 */
	@GameTest(maxTicks = 60)
	public void aBotSavedInAWaitResumesItWithTheTicksItHadLeft(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		runLibraryScript(helper, bot, "save_wait_", "n = 2\nprint('before', n)\nwait(30)\nprint('after', n)\n");
		AntBot[] loaded = new AntBot[1];
		helper.runAfterDelay(10, () -> {
			helper.assertTrue("wait(30)".equals(bot.getScript().action()), "action " + bot.getScript().action());
			loaded[0] = saveAndLoad(helper, bot);
		});
		BotScripts.failOnError(helper, () -> loaded[0]);
		helper.succeedWhen(() -> {
			helper.assertTrue(loaded[0] != null, "not saved yet");
			List<BotLog.Entry> prints = prints(loaded[0]);
			helper.assertTrue(prints.size() == 2 && prints.get(0).text().equals("before 2") && prints.get(1).text().equals("after 2"),
				"log " + BotScripts.log(loaded[0], Output.Level.DEBUG));
			helper.assertTrue(prints.get(1).tick() == prints.get(0).tick() + 30, "printed at " + prints.get(0).tick() + " and " + prints.get(1).tick());
			helper.assertTrue(loaded[0].getScript() != null && loaded[0].getScript().state() == ScriptRun.State.FINISHED, "script not finished");
		});
	}

	/**
	 * A bot saved half-way through a {@code build} and loaded again builds the rest, the blocks already placed counting as
	 * done and in its value.
	 */
	@GameTest(maxTicks = 60)
	public void aBotSavedInABuildFinishesIt(GameTestHelper helper) {
		helper.setBlock(4, 2, 3, Blocks.DIRT);
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 6);
		WorkGameTest.carryCobbleStep(bot, 2);
		runLibraryScript(helper, bot, "save_build_", "r = build('antcraft:cobble_step', " + WorkGameTest.at(helper, 3, 1, 3) + ")\nprint(r.ok, r.reason, r.value)\n");
		AntBot[] loaded = new AntBot[1];
		helper.onEachTick(() -> {
			if (loaded[0] == null && helper.getBlockState(new BlockPos(3, 1, 3)).is(Blocks.COBBLESTONE)) {
				helper.assertTrue(bot.getScript().action().startsWith("build("), "action " + bot.getScript().action());
				loaded[0] = saveAndLoad(helper, bot);
			}
		});
		BotScripts.failOnError(helper, () -> loaded[0]);
		helper.succeedWhen(() -> {
			helper.assertTrue(loaded[0] != null, "not saved yet");
			List<String> prints = prints(loaded[0]).stream().map(BotLog.Entry::text).toList();
			helper.assertValueEqual(prints, List.of("True None 3"), "printed");
			WorkGameTest.assertCobbleStep(helper, 0);
		});
	}

	/**
	 * A bot saved once it pillared up with dirt and placed the high block, before the pillar is down, takes the whole
	 * pillar down when loaded again: the scaffold it placed is saved with the build's progress.
	 */
	@GameTest(maxTicks = 110)
	public void aBotSavedInABuildTakesItsScaffoldDown(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 6);
		bot.getInventory().addItem(new ItemStack(Items.COBBLESTONE));
		bot.getInventory().addItem(new ItemStack(Items.DIRT, 16));
		runLibraryScript(helper, bot, "save_scaffold_", "r = build('antcraft-gametest:two_palettes', " + WorkGameTest.at(helper, 3, 7, 3)
			+ ")\nprint(r.ok, r.reason, r.value, count('dirt'))\n");
		AntBot[] loaded = new AntBot[1];
		helper.onEachTick(() -> {
			if (loaded[0] == null && helper.getBlockState(new BlockPos(3, 7, 3)).is(Blocks.COBBLESTONE)) {
				loaded[0] = saveAndLoad(helper, bot);
			}
		});
		BotScripts.failOnError(helper, () -> loaded[0]);
		helper.succeedWhen(() -> {
			helper.assertTrue(loaded[0] != null, "not saved yet");
			List<String> prints = prints(loaded[0]).stream().map(BotLog.Entry::text).toList();
			helper.assertValueEqual(prints, List.of("True None 1 16"), "printed");
			for (BlockPos pos : BlockPos.betweenClosed(0, 1, 0, 7, 6, 7)) {
				helper.assertFalse(helper.getBlockState(pos).is(Blocks.DIRT), "dirt left at " + pos);
			}
		});
	}

	/**
	 * A build stopped once it pillared up with dirt and placed the high block, before the pillar is down, leaves the
	 * pillar with the bot, which is saved with it: the same build called again on the loaded bot takes the pillar down.
	 */
	@GameTest(maxTicks = 110)
	public void aStoppedBuildCalledAgainTakesItsScaffoldDown(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 6);
		bot.getInventory().addItem(new ItemStack(Items.COBBLESTONE));
		bot.getInventory().addItem(new ItemStack(Items.DIRT, 16));
		String build = "r = build('antcraft-gametest:two_palettes', " + WorkGameTest.at(helper, 3, 7, 3) + ")\n";
		BotScripts.run(bot, build);
		AntBot[] loaded = new AntBot[1];
		ScriptRun[] again = new ScriptRun[1];
		BotScripts.failOnError(helper, () -> loaded[0]);
		helper.onEachTick(() -> {
			if (loaded[0] == null && helper.getBlockState(new BlockPos(3, 7, 3)).is(Blocks.COBBLESTONE)) {
				bot.stopScript();
				loaded[0] = saveAndLoad(helper, bot);
				again[0] = BotScripts.run(loaded[0], build + "print(r.ok, r.reason, r.value, count('dirt'))\n");
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(again[0] != null && again[0].state() == ScriptRun.State.FINISHED, "not built again yet");
			List<String> printed = prints(loaded[0]).stream().map(BotLog.Entry::text).toList();
			helper.assertValueEqual(printed, List.of("True None 0 16"), "printed");
			for (BlockPos pos : BlockPos.betweenClosed(0, 1, 0, 7, 6, 7)) {
				helper.assertFalse(helper.getBlockState(pos).is(Blocks.DIRT), "dirt left at " + pos);
			}
		});
	}

	/**
	 * The scaffold a cancelled build left with the bot, kept through a save, expires {@link AntBot#BUILD_SCAFFOLD_TICKS}
	 * later when no build is called again (#391): the bot takes the dirt in its reach down into its inventory at once. The
	 * dirt out of reach it keeps, saved, for its next build, wherever that is, to take down (#396).
	 */
	// Measured: passes at tick 54.
	@GameTest(maxTicks = 110)
	public void aLeftBuildScaffoldExpires(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 6);
		helper.setBlock(2, 1, 6, Blocks.DIRT);
		helper.setBlock(2, 2, 6, Blocks.DIRT);
		helper.setBlock(6, 1, 1, Blocks.DIRT);
		bot.leaveBuildScaffold("build('antcraft:cobble_step', " + WorkGameTest.at(helper, 1, 1, 1) + ")",
			Set.of(helper.absolutePos(new BlockPos(2, 1, 6)), helper.absolutePos(new BlockPos(2, 2, 6)), helper.absolutePos(new BlockPos(6, 1, 1))));
		AntBot loaded = saveAndLoad(helper, bot);
		helper.assertTrue(saved(helper, loaded).contains("BuildScaffold"), "not saved: " + saved(helper, loaded));
		loaded.tickCount += AntBot.BUILD_SCAFFOLD_TICKS;
		ScriptRun[] build = new ScriptRun[1];
		BotScripts.failOnError(helper, () -> build[0] == null ? null : loaded);
		helper.onEachTick(() -> {
			if (build[0] == null && helper.getBlockState(new BlockPos(2, 1, 6)).isAir()) {
				helper.assertBlockPresent(Blocks.AIR, 2, 2, 6);
				helper.assertBlockPresent(Blocks.DIRT, 6, 1, 1);
				helper.assertValueEqual(GameTests.carried(loaded, Items.DIRT), 2, "dirt carried");
				helper.assertTrue(saved(helper, loaded).contains("BuildScaffold"), "the dirt out of reach is forgotten: " + saved(helper, loaded));
				WorkGameTest.carryCobbleStep(loaded, 2);
				build[0] = BotScripts.run(loaded, "r = build('antcraft:cobble_step', " + WorkGameTest.at(helper, 3, 1, 3) + ")\nprint(r.ok, r.reason)\n");
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(build[0] != null && build[0].state() == ScriptRun.State.FINISHED, "not built yet");
			helper.assertValueEqual(prints(loaded).stream().map(BotLog.Entry::text).toList(), List.of("True None"), "printed");
			WorkGameTest.assertCobbleStep(helper, 0);
			helper.assertBlockPresent(Blocks.AIR, 6, 1, 1);
			helper.assertFalse(saved(helper, loaded).contains("BuildScaffold"), "still saved: " + saved(helper, loaded));
		});
	}

	/**
	 * A bot unloaded with scaffold standing gets it back from placed_scaffold() once it loads again (#550), but only the
	 * blocks that are still what it placed: one replaced while it was unloaded is no longer its own, so take_back leaves
	 * it (#1045).
	 */
	@GameTest(maxTicks = 50)
	public void aResumedRunGetsBackOnlyTheScaffoldThatIsStillWhatItPlaced(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		runLibraryScript(helper, bot, "save_scaffold_", "wait(20)\nprint('scaffold', placed_scaffold(False))\n");
		BlockPos kept = helper.absolutePos(new BlockPos(3, 1, 3));
		BlockPos replaced = helper.absolutePos(new BlockPos(4, 1, 3));
		AntBot[] loaded = new AntBot[1];
		helper.runAfterDelay(5, () -> {
			helper.setBlock(new BlockPos(3, 1, 3), Blocks.DIRT);
			helper.setBlock(new BlockPos(4, 1, 3), Blocks.DIRT);
			bot.addPathScaffold(kept);
			bot.addPathScaffold(replaced);
			TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, helper.getLevel().registryAccess());
			bot.saveWithoutId(output);
			bot.discard();
			helper.setBlock(new BlockPos(4, 1, 3), Blocks.COBBLESTONE);
			AntBot copy = Objects.requireNonNull(ModEntities.ANT_BOT.create(helper.getLevel(), EntitySpawnReason.LOAD));
			copy.load(TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), output.buildResult()));
			helper.getLevel().addFreshEntity(copy);
			loaded[0] = copy;
		});
		BotScripts.failOnError(helper, () -> loaded[0]);
		helper.succeedWhen(() -> {
			helper.assertTrue(loaded[0] != null, "not saved yet");
			List<String> printed = prints(loaded[0]).stream().map(BotLog.Entry::text).toList();
			String expected = "scaffold [Pos(" + kept.getX() + ", " + kept.getY() + ", " + kept.getZ() + ")]";
			helper.assertValueEqual(printed, List.of(expected), "printed");
		});
	}

	private static CompoundTag saved(GameTestHelper helper, AntBot bot) {
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, helper.getLevel().registryAccess());
		bot.saveWithoutId(output);
		return output.buildResult();
	}

	/**
	 * A bot saved in the middle of a {@code goto} and loaded again walks on to the same target, and the script goes on
	 * after the call with its result, without starting again.
	 */
	@GameTest(maxTicks = 120)
	public void aBotSavedInAGotoResumesItAndArrives(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		BlockPos target = helper.absolutePos(new BlockPos(6, 1, 6));
		runLibraryScript(helper, bot, "save_goto_", "print('start')\nr = goto((" + target.getX() + ", " + target.getY() + ", " + target.getZ()
			+ "))\nprint(r.ok, pos())\n");
		AntBot[] loaded = new AntBot[1];
		helper.runAfterDelay(8, () -> {
			String action = bot.getScript().action();
			helper.assertTrue(action != null && action.startsWith("goto("), "action " + action);
			helper.assertFalse(bot.blockPosition().equals(target), "already there");
			loaded[0] = saveAndLoad(helper, bot);
		});
		BotScripts.failOnError(helper, () -> loaded[0]);
		helper.succeedWhen(() -> {
			helper.assertTrue(loaded[0] != null, "not saved yet");
			String arrived = "True Pos(" + target.getX() + ", " + target.getY() + ", " + target.getZ() + ")";
			List<String> prints = prints(loaded[0]).stream().map(BotLog.Entry::text).toList();
			helper.assertTrue(prints.equals(List.of("start", arrived)), "log " + BotScripts.log(loaded[0], Output.Level.DEBUG));
		});
	}

	private static void write(Path file, String source) {
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, source);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}



	/** Succeeds once {@code bot} runs {@code idle.py} and has stood at {@code home} for 20 ticks. */
	private static void succeedWhenIdleAtHome(GameTestHelper helper, AntBot bot, BlockPos home) {
		int[] homeTicks = {0};
		helper.onEachTick(() -> {
			ScriptRun run = bot.getScript();
			boolean idle = run != null && run.name().equals(DefaultScripts.IDLE) && run.running();
			homeTicks[0] = idle && bot.blockPosition().equals(home) ? homeTicks[0] + 1 : 0;
		});
		helper.succeedWhen(() -> {
			ScriptRun run = bot.getScript();
			helper.assertTrue(run != null && run.name().equals(DefaultScripts.IDLE), "bot runs " + (run == null ? "nothing" : run.name()));
			helper.assertTrue(homeTicks[0] >= 20, "bot not home 20 ticks, at " + TestPositions.relative(helper, bot.blockPosition()).toShortString());
		});
	}

	/** A bot that never ran a script runs {@code idle.py}: it walks home and waits there. */
	// Full runs: passes at up to tick 73 (#861).
	@GameTest(maxTicks = 150)
	public void aBotThatNeverRanAScriptWalksHomeAndWaits(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		BlockPos home = helper.absolutePos(new BlockPos(6, 1, 6));
		bot.setHome(home);
		BotScripts.failOnError(helper, bot);
		succeedWhenIdleAtHome(helper, bot, home);
	}

	/** A colony member whose script is stopped with {@code /antcraft bot stop} runs {@code idle.py} and walks home. */
	@GameTest(maxTicks = 140)
	public void aColonyBotWhoseScriptIsStoppedRunsIdle(GameTestHelper helper) {
		helper.setBlock(1, 1, 1, ModBlocks.COLONY_CORE);
		Colony colony = ColonyManager.get(helper.getLevel()).byCore(helper.absolutePos(new BlockPos(1, 1, 1))).orElseThrow();
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 3, 1, 3);
		BlockPos home = helper.absolutePos(new BlockPos(6, 1, 6));
		ColonyManager.get(helper.getLevel()).join(bot, colony);
		bot.setHome(home);
		BotScripts.run(bot, "while True:\n    wait(10)\n");
		BotScripts.failOnError(helper, bot);
		helper.runAfterDelay(10, () -> {
			helper.assertTrue(bot.isRunningScript() && bot.getScript().name().equals("test"), "bot runs " + bot.getScript().name());
			BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " stop");
		});
		succeedWhenIdleAtHome(helper, bot, home);
	}

	/**
	 * A bot saved by an older version, in a colony and with a job's role, its scaffold and a walk target, loads and runs
	 * {@code idle.py}; the fields it no longer knows are ignored.
	 */
	// Full runs: passes at up to tick 73 (#861).
	@GameTest(maxTicks = 150)
	public void aBotSavedWithColonyWorkLoadsAndRunsIdle(GameTestHelper helper) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		BlockPos home = helper.absolutePos(new BlockPos(6, 1, 6));
		bot.setHome(home);
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, helper.getLevel().registryAccess());
		bot.saveWithoutId(output);
		bot.discard();
		CompoundTag saved = output.buildResult();
		saved.store("Colony", UUIDUtil.CODEC, UUID.randomUUID());
		saved.putString("Role", "miner");
		saved.putBoolean("RoleSetByPlayer", true);
		saved.store("WalkTarget", BlockPos.CODEC, helper.absolutePos(new BlockPos(1, 1, 6)));
		saved.store("Scaffold", BlockPos.CODEC.listOf(), List.of(helper.absolutePos(new BlockPos(3, 1, 3))));
		AntBot copy = helper.spawn(ModEntities.ANT_BOT, 1, 1, 1);
		copy.load(TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), saved));
		BotScripts.failOnError(helper, copy);
		succeedWhenIdleAtHome(helper, copy, home);
	}
}
