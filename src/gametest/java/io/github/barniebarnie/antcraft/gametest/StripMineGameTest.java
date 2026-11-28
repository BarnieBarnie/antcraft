package io.github.barniebarnie.antcraft.gametest;

import io.github.barniebarnie.antcraft.colony.Colony;
import io.github.barniebarnie.antcraft.colony.ColonyManager;
import io.github.barniebarnie.antcraft.config.AntCraftConfig;
import io.github.barniebarnie.antcraft.entity.AntBot;
import io.github.barniebarnie.antcraft.registry.ModBlocks;
import io.github.barniebarnie.antcraft.registry.ModEntities;
import io.github.barniebarnie.antcraft.script.ScriptRun;
import io.github.barniebarnie.antcraft.script.lang.Output;
import java.lang.reflect.Method;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.CustomTestMethodInvoker;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * {@code jobs/strip_mine.py} (#514): a bot at the south edge of the area stairs three blocks
 * down north, through stone filled under the floor, and branches north under the area, past its north edge, for the coal
 * seeded beside the tunnel; then it climbs back up. The bot carries the MINER kit (a stone pickaxe, a crafting table and
 * 16 torches) so the run does not bootstrap one; a neighbouring test's chests are out of every scan
 * (GameTests.hides).
 */
public class StripMineGameTest implements CustomTestMethodInvoker {
	private static final BlockPos START = new BlockPos(3, 1, 7);

	@Override
	public void invokeTestMethod(GameTestHelper helper, Method method) throws ReflectiveOperationException {
		GameTests.start(helper);
		AntCraftConfig.setValues(new AntCraftConfig.Values(true, 64));
		// Stone under the floor for the stairs and a branch of 8 north from z=4 to z=-4, past the area's north edge.
		for (BlockPos pos : BlockPos.betweenClosed(0, -4, -6, 7, -1, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		// Three coal ore beside the branch, at y=-2 (feet) and y=-1 (head).
		helper.setBlock(4, -2, 2, Blocks.COAL_ORE);
		helper.setBlock(4, -1, 2, Blocks.COAL_ORE);
		helper.setBlock(2, -1, 0, Blocks.COAL_ORE);
		method.invoke(this, helper);
	}

	/** The bot with the kit, y passed: it ends back at the surface with the 3 coal. */
	// Full runs: passes at up to tick 608 (#861).
	@GameTest(maxTicks = 1300)
	public void minesTheSeededCoalAndComesBackUp(GameTestHelper helper) {
		AntBot bot = miner(helper, START, new ItemStack(Items.STONE_PICKAXE));
		ScriptRun job = run(helper, bot, "coal 3 %d");
		helper.succeedWhen(() -> mined(helper, job, bot, START, 3));
	}

	/**
	 * Facing east from the west edge (#523): the stairs go down east and the branch runs east, past the area's east edge
	 * through stone filled under it, beside the two coal at x=4; the coal north of the branch's line is left.
	 */
	// Full runs: passes at up to tick 582 (#861).
	@GameTest(maxTicks = 1200)
	public void facingEastDigsEast(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(8, -4, 2, 12, -1, 4)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		BlockPos start = new BlockPos(0, 1, 3);
		AntBot bot = miner(helper, start, new ItemStack(Items.STONE_PICKAXE));
		ScriptRun job = run(helper, bot, "coal 2 %d 32 east");
		helper.succeedWhen(() -> {
			mined(helper, job, bot, start, 2);
			helper.assertBlockPresent(Blocks.AIR, 4, -2, 2);
			helper.assertBlockPresent(Blocks.COAL_ORE, 2, -1, 0);
		});
	}

	/**
	 * At the edge of lib.find.WHERE the job turns square to it (#561, #576), run by a script that imports it (#594): with
	 * WHERE the area's columns from z 3 south,
	 * the branch north stops after one block and the job branches east, along the edge, to the area's east edge (x 7),
	 * mining the two coal in its south wall; then it turns again, has its coal and climbs back up. Nothing north of the
	 * edge is dug, the seeded coal there neither.
	 */
	@GameTest(maxTicks = 1000)
	public void turnsAtTheEdgeOfWhere(GameTestHelper helper) {
		helper.setBlock(5, -2, 4, Blocks.COAL_ORE);
		helper.setBlock(6, -1, 4, Blocks.COAL_ORE);
		AntBot bot = miner(helper, START, new ItemStack(Items.STONE_PICKAXE));
		BlockPos corner = helper.absolutePos(BlockPos.ZERO);
		// A script that sets WHERE and runs the job with its own arguments (#594): its y is the script's ARGS.
		String name = BotScripts.libraryScript(helper, "strip_", """
			import lib.find
			import jobs.strip_mine
			lib.find.WHERE = lambda p: %d <= p.x <= %d and p.z >= %d
			jobs.strip_mine.run("coal", 2, int(ARGS[0]))
			""".formatted(corner.getX(), corner.getX() + 7, corner.getZ() + 3));
		ScriptRun job = run(helper, bot, name, "%d");
		helper.succeedWhen(() -> {
			mined(helper, job, bot, START, 2);
			helper.assertBlockPresent(Blocks.AIR, 7, -2, 3);
			helper.assertBlockPresent(Blocks.STONE, 3, -2, 2);
			helper.assertBlockPresent(Blocks.STONE, 3, -1, 2);
			helper.assertBlockPresent(Blocks.COAL_ORE, 4, -2, 2);
		});
	}

	/**
	 * Fenced into the 3x3 columns x 2 to 4, z 2 to 4 (#1009), the stairs from (2, 1, 4) spiral clockwise down to y -10,
	 * two steps a leg: north, east, south, west, north and east again, past the four legs lib.dig.turn gave up after
	 * (y -7). The branch east from their bottom mines the coal in its south wall, and the bot climbs back up.
	 */
	// Measured: passes at tick 774 (red: strip mine: no_ore, the stairs gave up at y -6 after four legs).
	@GameTest(maxTicks = 1600)
	public void stairsInASmallAreaSpiralDownPastFourLegs(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(0, -12, 0, 7, -1, 7)) {
			helper.setBlock(pos, Blocks.STONE);  // the seeded coal too: the stairs dig through (4, -2, 2)
		}
		helper.setBlock(4, -10, 3, Blocks.COAL_ORE);
		BlockPos start = new BlockPos(2, 1, 4);
		AntBot bot = miner(helper, start, new ItemStack(Items.STONE_PICKAXE));
		BlockPos corner = helper.absolutePos(BlockPos.ZERO);
		String name = BotScripts.libraryScript(helper, "strip_", """
			import lib.find
			import jobs.strip_mine
			lib.find.WHERE = lambda p: %d <= p.x <= %d and %d <= p.z <= %d
			jobs.strip_mine.run("coal", 1, int(ARGS[0]) - 8)
			""".formatted(corner.getX() + 2, corner.getX() + 4, corner.getZ() + 2, corner.getZ() + 4));
		ScriptRun job = run(helper, bot, name, "%d");
		helper.succeedWhen(() -> {
			mined(helper, job, bot, start, 1);
			helper.assertBlockPresent(Blocks.AIR, 3, -10, 2);
		});
	}

	/**
	 * The same spiral with the coal at (3, -10, 3) (#1014): the branch east from the bottom (3, -10, 2) stops at the edge,
	 * north stops at once, and the branch turns west, back under the stairs. It mines the coal from (3, -10, 2) but never
	 * digs the columns of the last two steps, (2, -9, 2) and (2, -8, 3), so their floors stay and the bot climbs back up.
	 */
	// Measured: passes at tick 775 (red: the branch dug the floor of the step (2, -9, 2), at (2, -10, 2)).
	@GameTest(maxTicks = 1600)
	public void aBranchTurnedBackLeavesTheLastStepsStanding(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(0, -12, 0, 7, -1, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		helper.setBlock(3, -10, 3, Blocks.COAL_ORE);
		BlockPos start = new BlockPos(2, 1, 4);
		AntBot bot = miner(helper, start, new ItemStack(Items.STONE_PICKAXE));
		BlockPos corner = helper.absolutePos(BlockPos.ZERO);
		String name = BotScripts.libraryScript(helper, "strip_", """
			import lib.find
			import jobs.strip_mine
			lib.find.WHERE = lambda p: %d <= p.x <= %d and %d <= p.z <= %d
			jobs.strip_mine.run("coal", 1, int(ARGS[0]) - 8)
			""".formatted(corner.getX() + 2, corner.getX() + 4, corner.getZ() + 2, corner.getZ() + 4));
		ScriptRun job = run(helper, bot, name, "%d");
		helper.succeedWhen(() -> {
			mined(helper, job, bot, start, 1);
			helper.assertBlockPresent(Blocks.STONE, 2, -10, 2);
			helper.assertBlockPresent(Blocks.STONE, 2, -9, 3);
		});
	}

	/**
	 * A colony member running the job keeps to the colony (#594): with the core at the area's south-east corner and radius
	 * 5, the stairs end at the edge (z 4), so the branch north stops at once and the job branches east along the edge,
	 * through stone filled past the area's east edge, mining the two coal in its north wall. Nothing past the edge is dug,
	 * the seeded coal there neither.
	 */
	// Full runs: passes at up to tick 595 (#861).
	@GameTest(maxTicks = 1200)
	public void aColonyMemberStopsAtTheColonyEdge(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(8, -4, 2, 12, -1, 4)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		helper.setBlock(5, -2, 3, Blocks.COAL_ORE);
		helper.setBlock(6, -1, 3, Blocks.COAL_ORE);
		helper.setBlock(7, 1, 7, ModBlocks.COLONY_CORE);
		Colony colony = ColonyManager.get(helper.getLevel()).byCore(helper.absolutePos(new BlockPos(7, 1, 7))).orElseThrow();
		colony.setRadius(5);
		AntBot bot = miner(helper, START, new ItemStack(Items.STONE_PICKAXE));
		ColonyManager.get(helper.getLevel()).join(bot, colony);
		ScriptRun job = run(helper, bot, "coal 2 %d");
		helper.succeedWhen(() -> {
			mined(helper, job, bot, START, 2);
			helper.assertBlockPresent(Blocks.STONE, 3, -2, 3);
			helper.assertBlockPresent(Blocks.STONE, 3, -1, 3);
			helper.assertBlockPresent(Blocks.COAL_ORE, 4, -2, 2);
		});
	}

	/**
	 * The kit's pickaxe has 10 uses left, enough for the stairs but not for a branch: before the branch the job makes a
	 * new stone one from the cobblestone the stairs gave and the two sticks it carries, and the old one breaks.
	 */
	// Full runs: passes at up to tick 710 (#861).
	@GameTest(maxTicks = 1500)
	public void aNearlyBrokenPickaxeIsReplaced(GameTestHelper helper) {
		ItemStack worn = new ItemStack(Items.STONE_PICKAXE);
		worn.setDamageValue(worn.getMaxDamage() - 10);
		AntBot bot = miner(helper, START, worn);
		bot.getInventory().addItem(new ItemStack(Items.STICK, 2));
		ScriptRun job = run(helper, bot, "coal 3 %d");
		helper.succeedWhen(() -> {
			mined(helper, job, bot, START, 3);
			helper.assertTrue(GameTests.carried(bot, Items.STONE_PICKAXE) == 1, "carries " + GameTests.carried(bot, Items.STONE_PICKAXE)
				+ " stone pickaxes: " + bot.getMainHandItem() + " in hand, " + bot.getInventory().getItems());
			helper.assertTrue(GameTests.carried(bot, Items.STICK) == 0, "the sticks are left: no pickaxe was made");
		});
	}

	/** Emerald without y (#534): it has no best_y to dig to, so the job says no_ore with what is missing, as lib.dig.ore does. */
	@GameTest(maxTicks = 20)
	public void emeraldWithoutYIsNoOre(GameTestHelper helper) {
		AntBot bot = miner(helper, START, new ItemStack(Items.STONE_PICKAXE));
		List<String> started = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run jobs.strip_mine emerald 2");
		helper.assertTrue(started.equals(List.of("commands.antcraft.bot.run[jobs.strip_mine, 1]")), "run answered " + started);
		helper.succeedWhen(() -> {
			List<String> log = BotScripts.warnings(bot);
			helper.assertTrue(log.equals(List.of("strip mine: no_ore None {'minecraft:emerald': 2}")), "warned " + log);
		});
	}

	/**
	 * Coal without y mines at lib.dig.dig_y, 56, not its best_y of 96 (#1044): the stairs only go down, so from the
	 * surface near sea level it branched at the bot's feet through dirt, air and water. strip_mine is stubbed to see the
	 * height run passes it. Red: printed y 96.
	 */
	@GameTest(maxTicks = 20)
	public void coalWithoutYMinesInRock(GameTestHelper helper) {
		AntBot bot = miner(helper, START, new ItemStack(Items.STONE_PICKAXE));
		String name = BotScripts.libraryScript(helper, "strip_", """
			import jobs.strip_mine
			from lib.result import result
			jobs.strip_mine.strip_mine = lambda item, n, y, radius, facing: print("y", y) or result()
			jobs.strip_mine.run("coal", 1)
			""");
		List<String> started = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run " + name);
		helper.assertTrue(started.equals(List.of("commands.antcraft.bot.run[" + name + ", 1]")), "run answered " + started);
		BotScripts.failOnError(helper, bot);
		helper.succeedWhen(() -> {
			List<String> log = BotScripts.log(bot, Output.Level.PRINT);
			helper.assertTrue(log.equals(List.of("y 56", "strip mined 0 coal")), "printed " + log);
		});
	}

	private static AntBot miner(GameTestHelper helper, BlockPos start, ItemStack pickaxe) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, start.getX(), start.getY(), start.getZ());
		bot.setItemSlot(EquipmentSlot.MAINHAND, pickaxe);
		bot.getInventory().addItem(new ItemStack(Items.CRAFTING_TABLE));
		bot.getInventory().addItem(new ItemStack(Items.TORCH, 16));
		return bot;
	}

	/** The job finished and said so, the bot stands back at start, the top of its stairs, and carries n coal. */
	private static void mined(GameTestHelper helper, ScriptRun run, AntBot bot, BlockPos start, int n) {
		List<String> log = BotScripts.log(bot, Output.Level.PRINT);
		helper.assertTrue(log.equals(List.of("strip mined " + n + " coal")), "printed " + log);
		helper.assertTrue(run != null && run.state() == ScriptRun.State.FINISHED, "the job " + (run == null ? null : run.state()));
		helper.assertTrue(bot.blockPosition().equals(helper.absolutePos(start)), "the bot is at " + TestPositions.relative(helper, bot.blockPosition()));
		helper.assertTrue(GameTests.carried(bot, Items.COAL) == n, "carries " + GameTests.carried(bot, Items.COAL) + " coal");
	}

	/**
	 * Runs jobs.strip_mine with args, %d in them the absolute y of y=-2, and fails the test at once when it fails or
	 * warns.
	 */
	private static ScriptRun run(GameTestHelper helper, AntBot bot, String args) {
		return run(helper, bot, "jobs.strip_mine", args);
	}

	/** As {@link #run(GameTestHelper, AntBot, String)}, running the script {@code script} that runs the job. */
	private static ScriptRun run(GameTestHelper helper, AntBot bot, String script, String args) {
		int y = helper.absolutePos(new BlockPos(0, -2, 0)).getY();
		List<String> started = BotScripts.command(helper, "antcraft bot " + bot.getStringUUID() + " run " + script + " " + args.formatted(y));
		helper.assertTrue(started.equals(List.of("commands.antcraft.bot.run[" + script + ", 1]")), "run answered " + started);
		BotScripts.failOnError(helper, bot);
		helper.onEachTick(() -> {
			List<String> log = BotScripts.log(bot, Output.Level.DEBUG);
			if (log.stream().anyMatch(l -> l.startsWith("strip mine:"))) {
				helper.fail("job failed: " + log + ", " + BotScripts.carries(bot));
			}
		});
		return bot.getScript();
	}
}
