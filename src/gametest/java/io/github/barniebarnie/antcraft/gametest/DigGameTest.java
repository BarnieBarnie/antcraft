package io.github.barniebarnie.antcraft.gametest;

import static io.github.barniebarnie.antcraft.gametest.WorkGameTest.at;
import static io.github.barniebarnie.antcraft.gametest.WorkGameTest.expect;

import io.github.barniebarnie.antcraft.config.AntCraftConfig;
import io.github.barniebarnie.antcraft.entity.AntBot;
import io.github.barniebarnie.antcraft.entity.BotChunks;
import io.github.barniebarnie.antcraft.registry.ModEntities;
import io.github.barniebarnie.antcraft.script.ScriptRun;
import io.github.barniebarnie.antcraft.script.lang.Output;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import net.fabricmc.fabric.api.gametest.v1.CustomTestMethodInvoker;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code lib/dig.py} and {@code lib/find.py} (#509): ore from an exposed vein, a staircase down and back up, and a 1x2
 * branch tunnel that takes the ore it uncovers and puts torches; a staircase up from a pocket with none remembered, and
 * ore's deep fallback under the floor (#523). Each bot holds a stone pickaxe.
 */
public class DigGameTest implements CustomTestMethodInvoker {
	private static final AtomicInteger NETHER_SPOTS = new AtomicInteger();
	private static final Logger LOGGER = LoggerFactory.getLogger("AntCraft game tests");

	@Override
	public void invokeTestMethod(GameTestHelper helper, Method method) throws ReflectiveOperationException {
		GameTests.start(helper);
		AntCraftConfig.setValues(new AntCraftConfig.Values(true, 64));
		method.invoke(this, helper);
	}

	private static AntBot miner(GameTestHelper helper, int x, int y, int z) {
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, x, y, z);
		bot.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_PICKAXE));
		return bot;
	}

	/** Fills the area with stone from the floor up to {@code top}. */
	private static void stone(GameTestHelper helper, int top) {
		for (BlockPos pos : BlockPos.betweenClosed(0, 1, 0, 7, top, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
	}

	/** nearest takes a filter; exposed leaves out an ore walled in by stone. */
	@GameTest(maxTicks = 20)
	public void findNearestAndExposed(GameTestHelper helper) {
		helper.setBlock(2, 1, 2, Blocks.IRON_ORE);
		for (BlockPos pos : List.of(new BlockPos(1, 1, 2), new BlockPos(3, 1, 2), new BlockPos(2, 1, 1), new BlockPos(2, 1, 3),
			new BlockPos(2, 2, 2))) {
			helper.setBlock(pos, Blocks.STONE);
		}
		helper.setBlock(6, 1, 6, Blocks.IRON_ORE);
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 2, 1, 5);
		String buried = at(helper, 2, 1, 2);
		String open = at(helper, 6, 1, 6);
		expect(helper, bot, """
			import lib.find
			print(lib.find.nearest("iron_ore", 8) == Pos%s)
			print(lib.find.nearest("iron_ore", 8, lambda p: p.x > %d) == Pos%s)
			print(lib.find.exposed("#c:ores/iron", 8) == Pos%s)
			print(lib.find.exposed("diamond_ore", 8))
			""".formatted(buried, helper.absolutePos(new BlockPos(4, 0, 0)).getX(), open, open),
			List.of("True", "True", "True", "None"));
	}

	/**
	 * With lib.find.LIMIT 8, ten gold blocks next to the bot outside lib.find.WHERE and one inside it across the area: the
	 * finders widen the scan past the 8 nearest and find the one inside (#552).
	 */
	@GameTest(maxTicks = 20)
	public void findersLookPastTheLimitForOneWhereAllows(GameTestHelper helper) {
		for (int z = 0; z < 5; z++) {
			helper.setBlock(0, 1, z, Blocks.GOLD_BLOCK);
			helper.setBlock(1, 1, z, Blocks.GOLD_BLOCK);
		}
		helper.setBlock(7, 1, 7, Blocks.GOLD_BLOCK);
		AntBot bot = helper.spawn(ModEntities.ANT_BOT, 2, 1, 1);
		String inside = at(helper, 7, 1, 7);
		expect(helper, bot, """
			import lib.find
			lib.find.LIMIT = 8
			lib.find.WHERE = lambda p: p.x >= %d
			print(lib.find.nearest("gold_block", 16) == Pos%s, lib.find.exposed("gold_block", 16) == Pos%s)
			""".formatted(helper.absolutePos(new BlockPos(6, 0, 0)).getX(), inside, inside),
			List.of("True True"));
	}

	/** An exposed iron vein of two blocks gives two raw iron. */
	@GameTest(maxTicks = 150)
	public void oreFromAnExposedVein(GameTestHelper helper) {
		helper.setBlock(5, 1, 5, Blocks.IRON_ORE);
		helper.setBlock(5, 2, 5, Blocks.IRON_ORE);
		AntBot bot = miner(helper, 1, 1, 1);
		expect(helper, bot, """
			import lib.dig
			r = lib.dig.ore("raw_iron", 2)
			print(r["ok"], count("raw_iron"))
			""", List.of("True 2"),
			() -> {
				helper.assertBlockPresent(Blocks.AIR, 5, 1, 5);
				helper.assertBlockPresent(Blocks.AIR, 5, 2, 5);
			});
	}

	/** Four steps down east through stone and back up: each step has stone under it, no hole straight down. */
	@GameTest(maxTicks = 500)
	public void stairsDownFourAndBackUp(GameTestHelper helper) {
		stone(helper, 5);
		AntBot bot = miner(helper, 1, 6, 3);
		expect(helper, bot, """
			import lib.dig
			s = pos()
			r = lib.dig.stairs_to(s.y - 4, "east")
			print(r["ok"], pos().x - s.x, pos().y - s.y)
			r = lib.dig.stairs_up()
			print(r["ok"], pos().x - s.x, pos().y - s.y)
			""", List.of("True 4 -4", "True 0 0"),
			() -> {
				for (int k = 1; k <= 4; k++) {
					helper.assertBlockPresent(Blocks.AIR, 1 + k, 6 - k, 3);
					helper.assertBlockPresent(Blocks.STONE, 1 + k, 5 - k, 3);
				}
				helper.assertBlockPresent(Blocks.STONE, 1, 5, 3);
			});
	}

	/**
	 * The trip lib.get.deep costs (#555, #564): stairs 4 down east, a branch of 2 on and back up, with a stone pickaxe through
	 * stone. It logs the tick each part ends on, as {@code Deep trip: <part> at tick <n>}, for the comment of lib.get.STEP_DOWN.
	 */
	@GameTest(maxTicks = 700)
	public void aTripDownABranchAndBackUp(GameTestHelper helper) {
		stone(helper, 5);
		AntBot bot = miner(helper, 1, 6, 3);
		String[] parts = {"stairs_to", "branch", "stairs_up"};
		int[] logged = {0};
		helper.onEachTick(() -> {
			int n = BotScripts.log(bot, Output.Level.PRINT).size();
			for (; logged[0] < Math.min(n, parts.length); logged[0]++) {
				LOGGER.info("Deep trip: {} at tick {}", parts[logged[0]], helper.getTick());
			}
		});
		expect(helper, bot, """
			import lib.dig
			s = pos()
			print(lib.dig.stairs_to(s.y - 4, "east")["ok"])
			print(lib.dig.branch(2, facing="east")["ok"])
			r = lib.dig.stairs_up()
			print(r["ok"], pos() == s)
			""", List.of("True", "True", "True True"));
	}

	/** A branch of 6 east, torches every 3, takes the two coal veins beside it (three ore). */
	@GameTest(maxTicks = 700)
	public void branchTakesTheCoalBesideItAndPutsTorches(GameTestHelper helper) {
		stone(helper, 4);
		helper.setBlock(1, 1, 3, Blocks.AIR);
		helper.setBlock(1, 2, 3, Blocks.AIR);
		helper.setBlock(4, 1, 2, Blocks.COAL_ORE);
		helper.setBlock(4, 2, 2, Blocks.COAL_ORE);
		helper.setBlock(5, 2, 4, Blocks.COAL_ORE);
		AntBot bot = miner(helper, 1, 1, 3);
		bot.getInventory().addItem(new ItemStack(Items.TORCH, 4));
		expect(helper, bot, """
			import lib.dig
			r = lib.dig.branch(6, 3, "east")
			print(r["ok"], count("coal"), count("torch"))
			""", List.of("True 3 2"),
			() -> {
				for (int x = 2; x <= 7; x++) {
					helper.assertBlockNotPresent(Blocks.STONE, x, 1, 3);
					helper.assertBlockPresent(Blocks.AIR, x, 2, 3);
				}
				helper.assertBlockPresent(Blocks.TORCH, 4, 1, 3);
				helper.assertBlockPresent(Blocks.TORCH, 7, 1, 3);
				helper.assertBlockPresent(Blocks.AIR, 4, 2, 2);
				helper.assertBlockPresent(Blocks.AIR, 5, 2, 4);
			});
	}

	/**
	 * With lib.find.WHERE true only up to x 4, a branch of 6 east stops at its edge with outside, digging nothing past it
	 * (#552).
	 */
	@GameTest(maxTicks = 260)
	public void branchStaysWhereAllowed(GameTestHelper helper) {
		stone(helper, 4);
		helper.setBlock(1, 1, 3, Blocks.AIR);
		helper.setBlock(1, 2, 3, Blocks.AIR);
		AntBot bot = miner(helper, 1, 1, 3);
		expect(helper, bot, """
			import lib.dig
			import lib.find
			lib.find.WHERE = lambda p: p.x <= %d
			r = lib.dig.branch(6, 3, "east")
			print(r["ok"], r["reason"], r["at"] == Pos%s)
			""".formatted(helper.absolutePos(new BlockPos(4, 0, 0)).getX(), at(helper, 5, 1, 3)),
			List.of("False outside True"),
			() -> {
				helper.assertBlockPresent(Blocks.AIR, 4, 1, 3);
				helper.assertBlockPresent(Blocks.STONE, 5, 1, 3);
				helper.assertBlockPresent(Blocks.STONE, 5, 2, 3);
			});
	}

	/**
	 * A branch of 6 east with a block it may not mine ahead (spawn protection at x 5) stops short of it with outside, as
	 * at the edge of lib.find.WHERE, so ore turns there rather than give protected (#732).
	 */
	@GameTest(maxTicks = 260)
	public void branchStopsAtABlockItMayNotMineAsAtTheEdge(GameTestHelper helper) {
		stone(helper, 4);
		helper.setBlock(1, 1, 3, Blocks.AIR);
		helper.setBlock(1, 2, 3, Blocks.AIR);
		GameTests.protect(helper, new BlockPos(5, 2, 3));
		AntBot bot = miner(helper, 1, 1, 3);
		expect(helper, bot, """
			import lib.dig
			r = lib.dig.branch(6, 3, "east")
			print(r["ok"], r["reason"], r["at"] == Pos%s)
			""".formatted(at(helper, 5, 2, 3)),
			List.of("False outside True"),
			() -> {
				helper.assertBlockPresent(Blocks.AIR, 4, 1, 3);
				helper.assertBlockPresent(Blocks.STONE, 5, 2, 3);
			});
	}

	/**
	 * With lib.find.WHERE true only up to x 4, a branch east to its edge takes the coal in its wall inside WHERE but not
	 * the block of the same vein outside it, nor the coal in the wall ahead, outside it; both are added to the list out
	 * (#561).
	 */
	@GameTest(maxTicks = 300)
	public void aVeinAcrossTheEdgeOfWhereStaysOutsideIt(GameTestHelper helper) {
		stone(helper, 4);
		helper.setBlock(1, 1, 3, Blocks.AIR);
		helper.setBlock(1, 2, 3, Blocks.AIR);
		helper.setBlock(4, 1, 2, Blocks.COAL_ORE);
		helper.setBlock(5, 1, 2, Blocks.COAL_ORE);
		helper.setBlock(5, 2, 3, Blocks.COAL_ORE);
		AntBot bot = miner(helper, 1, 1, 3);
		expect(helper, bot, """
			import lib.dig
			import lib.find
			lib.find.WHERE = lambda p: p.x <= %d
			out = []
			r = lib.dig.branch(6, 3, "east", out=out)
			print(r["reason"], count("coal"), len(out))
			""".formatted(helper.absolutePos(new BlockPos(4, 0, 0)).getX()),
			List.of("outside 1 2"),
			() -> {
				helper.assertBlockPresent(Blocks.AIR, 4, 1, 2);
				helper.assertBlockPresent(Blocks.COAL_ORE, 5, 1, 2);
				helper.assertBlockPresent(Blocks.COAL_ORE, 5, 2, 3);
			});
	}

	/**
	 * At the edge of lib.find.WHERE (x 4) facing east, ore, already at its y, turns north and branches along the edge,
	 * where it finds the buried coal, instead of giving no_ore (#561).
	 */
	@GameTest(maxTicks = 300)
	public void oreAtTheEdgeOfWhereTurnsAndBranchesAlongIt(GameTestHelper helper) {
		stone(helper, 4);
		helper.setBlock(4, 1, 3, Blocks.AIR);
		helper.setBlock(4, 2, 3, Blocks.AIR);
		helper.setBlock(3, 1, 1, Blocks.COAL_ORE);
		AntBot bot = miner(helper, 4, 1, 3);
		expect(helper, bot, """
			import lib.dig
			import lib.find
			lib.find.WHERE = lambda p: p.x <= %d
			r = lib.dig.ore("coal", 1, radius=2, y=pos().y, facing="east", length=3)
			print(r["ok"], r["reason"], count("coal"))
			""".formatted(helper.absolutePos(new BlockPos(4, 0, 0)).getX()),
			List.of("True None 1"),
			() -> {
				helper.assertBlockPresent(Blocks.AIR, 4, 1, 1);
				helper.assertBlockPresent(Blocks.STONE, 5, 1, 3);
				helper.assertBlockPresent(Blocks.STONE, 5, 2, 3);
			});
	}

	/**
	 * A branch of 6 east with a stone pickaxe takes the coal vein beside it and leaves the lodestone vein after it, which
	 * the game test tags put in needs_iron_tool and c:ores, in its wall rather than fail on it (#547).
	 */
	@GameTest(maxTicks = 560)
	public void branchLeavesAVeinItsPickaxeDoesNotDrop(GameTestHelper helper) {
		stone(helper, 4);
		helper.setBlock(1, 1, 3, Blocks.AIR);
		helper.setBlock(1, 2, 3, Blocks.AIR);
		helper.setBlock(3, 1, 2, Blocks.COAL_ORE);
		helper.setBlock(5, 2, 4, Blocks.LODESTONE);
		AntBot bot = miner(helper, 1, 1, 3);
		expect(helper, bot, """
			import lib.dig
			r = lib.dig.branch(6, 3, "east")
			print(r["ok"], r["reason"], count("coal"), count("lodestone"))
			""", List.of("True None 1 0"),
			() -> {
				helper.assertBlockPresent(Blocks.AIR, 3, 1, 2);
				helper.assertBlockPresent(Blocks.LODESTONE, 5, 2, 4);
				helper.assertBlockPresent(Blocks.AIR, 7, 2, 3);
			});
	}

	/**
	 * From a pocket in stone with no staircase remembered, stairs_up digs a staircase east up to the open air. The area
	 * has sky access: no barrier ceiling over it.
	 */
	@GameTest(maxTicks = 500, skyAccess = true)
	public void stairsUpWithoutStairsDigsToTheSurface(GameTestHelper helper) {
		stone(helper, 5);
		helper.setBlock(1, 1, 3, Blocks.AIR);
		helper.setBlock(1, 2, 3, Blocks.AIR);
		AntBot bot = miner(helper, 1, 1, 3);
		expect(helper, bot, """
			import lib.dig
			s = pos()
			r = lib.dig.stairs_up("east")
			print(r["ok"], pos().x - s.x, pos().y - s.y)
			""", List.of("True 5 5"),
			() -> {
				for (int k = 1; k <= 5; k++) {
					helper.assertBlockPresent(Blocks.STONE, 1 + k, k, 3);
				}
			});
	}

	/**
	 * From a pocket at the edge of lib.find.WHERE (x 1), stairs_up east turns north and climbs to the surface along the
	 * edge, digging nothing east of it (#561).
	 */
	@GameTest(maxTicks = 500, skyAccess = true)
	public void stairsUpAtTheEdgeOfWhereClimbsAlongIt(GameTestHelper helper) {
		stone(helper, 5);
		helper.setBlock(1, 1, 6, Blocks.AIR);
		helper.setBlock(1, 2, 6, Blocks.AIR);
		AntBot bot = miner(helper, 1, 1, 6);
		expect(helper, bot, """
			import lib.dig
			import lib.find
			lib.find.WHERE = lambda p: p.x <= %d
			s = pos()
			r = lib.dig.stairs_up("east")
			print(r["ok"], pos().x - s.x, pos().y - s.y, pos().z - s.z)
			""".formatted(helper.absolutePos(new BlockPos(1, 0, 0)).getX()),
			List.of("True 0 5 -5"),
			() -> {
				for (int y = 1; y <= 5; y++) {
					helper.assertBlockPresent(Blocks.STONE, 2, y, 6);
				}
			});
	}

	/**
	 * A remembered staircase the bot is not on (#556), far away or in another dimension, is forgotten: stairs_up digs up
	 * east from where the bot is, as with none remembered, instead of walking to the old one's top.
	 */
	@GameTest(maxTicks = 500, skyAccess = true)
	public void stairsUpForgetsAFarStaircase(GameTestHelper helper) {
		stairsUpForgets(helper, "Pos(s.x + 100, s.y + 4, s.z)", "Pos(s.x + 100, s.y, s.z)");
	}

	@GameTest(maxTicks = 500, skyAccess = true)
	public void stairsUpForgetsAStaircaseInAnotherDimension(GameTestHelper helper) {
		stairsUpForgets(helper, "Pos(s.x, s.y + 4, s.z, \"minecraft:the_nether\")",
			"Pos(s.x, s.y, s.z, \"minecraft:the_nether\")");
	}

	private static void stairsUpForgets(GameTestHelper helper, String top, String bottom) {
		stone(helper, 5);
		helper.setBlock(1, 1, 3, Blocks.AIR);
		helper.setBlock(1, 2, 3, Blocks.AIR);
		AntBot bot = miner(helper, 1, 1, 3);
		expect(helper, bot, """
			import lib.dig
			s = pos()
			memory["stairs"] = {"top": %s, "bottom": %s}
			r = lib.dig.stairs_up("east")
			print(r["ok"], r["reason"], pos().x - s.x, pos().y - s.y, memory.get("stairs"))
			""".formatted(top, bottom), List.of("True None 5 5 None"));
	}

	/**
	 * Out of a cave 17 blocks tall (#534): air ahead and 16 blocks of it overhead are not the surface while the cave's
	 * roof is over the bot. Carrying no blocks to bridge with (#538), stairs_up walks on along the cave's floor to the
	 * wall of stone 4 high east of it and digs up through it, out from under the roof, to its top. The area has sky
	 * access; the roof is above it, at y=18.
	 */
	@GameTest(maxTicks = 320, skyAccess = true)
	public void stairsUpOutOfATallCaveDigsToTheRealSurface(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(3, 1, 0, 7, 4, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		for (BlockPos pos : BlockPos.betweenClosed(0, 18, 0, 2, 18, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		AntBot bot = miner(helper, 1, 1, 3);
		expect(helper, bot, """
			import lib.dig
			s = pos()
			r = lib.dig.stairs_up("east")
			print(r["ok"], pos().x - s.x, pos().y - s.y)
			""", List.of("True 5 4"),
			() -> {
				for (int k = 1; k <= 4; k++) {
					helper.assertBlockPresent(Blocks.STONE, 2 + k, k, 3);
				}
			});
	}

	/**
	 * Carrying no blocks, with the first step up over a pit (#546): the bot stands in a cave 3 tall whose block ahead,
	 * east, has air under it, and the cells of the first step are air, so digging them gives no block either. It digs one
	 * out of the wall beside it, fills the pit with it and digs on up to the surface.
	 */
	@GameTest(maxTicks = 400, skyAccess = true)
	public void stairsUpOverAPitWithNoBlocksDigsABlockToBridgeWith(GameTestHelper helper) {
		stone(helper, 5);
		for (BlockPos pos : BlockPos.betweenClosed(1, 1, 3, 2, 3, 3)) {
			helper.setBlock(pos, Blocks.AIR);
		}
		helper.setBlock(2, 0, 3, Blocks.AIR); // the pit, a barrier under it
		AntBot bot = miner(helper, 1, 1, 3);
		expect(helper, bot, """
			import lib.dig
			s = pos()
			r = lib.dig.stairs_up("east")
			print(r["ok"], r["reason"], pos().x - s.x, pos().y - s.y)
			""", List.of("True None 5 5"));
	}

	/**
	 * In the Nether the bedrock roof is over every column (#538): surface gives None there, and stairs_up with no
	 * staircase remembered gives no_surface at once instead of digging up into the roof.
	 */
	@GameTest(maxTicks = GameTests.PACED_WAIT_TICKS + 40)
	public void stairsUpInTheNetherGivesNoSurface(GameTestHelper helper) {
		inTheNether(helper, (nether, feet) -> pocket(nether, feet.offset(-1, -1, -1), feet.offset(1, 2, 1), feet), """
			import lib.dig
			s = pos()
			print(surface(s))
			r = lib.dig.stairs_up("east")
			print(r["ok"], r["reason"], pos() == s)
			""", List.of("None", "False no_surface True"),
			(nether, feet) -> helper.assertTrue(nether.getBlockState(feet.offset(1, 1, 0)).is(Blocks.STONE), "dug east"));
	}

	/**
	 * ore in the Nether with no staircase remembered (#546): already at y, it digs none, branches 4 north past buried
	 * coal and walks back to where it started, instead of climbing to a surface the Nether has none of.
	 */
	@GameTest(maxTicks = GameTests.PACED_WAIT_TICKS + 400)
	public void oreInTheNetherWalksBackToWhereItStarted(GameTestHelper helper) {
		inTheNether(helper, (nether, feet) -> {
			pocket(nether, feet.offset(-2, -1, -6), feet.offset(2, 2, 1), feet);
			nether.setBlockAndUpdate(feet.offset(1, 0, -2), Blocks.COAL_ORE.defaultBlockState());
		}, """
			import lib.dig
			s = pos()
			r = lib.dig.ore("coal", 1, 1, s.y, length=4)
			print(r["ok"], r["reason"], count("coal"), pos() == s)
			""", List.of("True None 1 True"), (nether, feet) -> { });
	}

	/** Fills from to to with stone, then makes feet and the block above it air. */
	private static void pocket(ServerLevel level, BlockPos from, BlockPos to, BlockPos feet) {
		for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
			level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
		}
		level.setBlockAndUpdate(feet, Blocks.AIR.defaultBlockState());
		level.setBlockAndUpdate(feet.above(), Blocks.AIR.defaultBlockState());
	}

	/**
	 * Runs script on a miner at a far Nether spot of the test's own: once the chunk ticks entities, build makes the
	 * blocks round feet, the bot is put at feet and its script runs there. Passes once it printed expected and check
	 * holds.
	 */
	private static void inTheNether(GameTestHelper helper, BiConsumer<ServerLevel, BlockPos> build, String script,
		List<String> expected, BiConsumer<ServerLevel, BlockPos> check) {
		ServerLevel nether = Objects.requireNonNull(helper.getLevel().getServer().getLevel(Level.NETHER));
		ChunkPos spot = new ChunkPos(-3000, 3000 + 16 * NETHER_SPOTS.getAndIncrement());
		BlockPos feet = new BlockPos(spot.getMinBlockX() + 8, 100, spot.getMinBlockZ() + 8);
		AntBot bot = miner(helper, 1, 1, 1);
		UUID id = bot.getUUID();
		GameTests.onEnd(helper, () -> {
			if (nether.getEntity(id) instanceof AntBot there) {
				there.discard();
			}
		});
		ScriptRun[] run = {null};
		BotScripts.failOnError(helper, () -> run[0] == null ? null : (AntBot) nether.getEntity(id));
		GameTests.waitAtMost(helper, () -> run[0] == null, () -> "Nether chunk not ticking entities");
		helper.onEachTick(() -> {
			BotChunks.keep(nether, spot);
			if (run[0] == null && nether.isPositionEntityTicking(feet)) {
				build.accept(nether, feet);
				bot.teleportTo(nether, feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, Set.of(), 0, 0, false);
				run[0] = BotScripts.run((AntBot) Objects.requireNonNull(nether.getEntity(id)), script);
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(run[0] != null && run[0].state() == ScriptRun.State.FINISHED, "script not done");
			List<String> printed = BotScripts.log((AntBot) nether.getEntity(id), Output.Level.PRINT);
			helper.assertTrue(printed.equals(expected), "printed " + printed);
			check.accept(nether, feet);
		});
	}

	/**
	 * Coal buried under the floor, none exposed: ore digs stairs down to y, branches north (4 blocks, so it stays under
	 * the area) past the coal and climbs back up to where it started. Stone is filled under the floor, y -4 to -1.
	 */
	@GameTest(maxTicks = 700)
	public void oreDigsDownForBuriedCoal(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(0, -4, 0, 7, -1, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		helper.setBlock(4, -2, 2, Blocks.COAL_ORE);
		AntBot bot = miner(helper, 3, 1, 7);
		expect(helper, bot, """
			import lib.dig
			s = pos()
			r = lib.dig.ore("coal", 1, 1, s.y - 3, length=4)
			print(r["ok"], count("coal"), pos() == s)
			""", List.of("True 1 True"),
			() -> helper.assertBlockPresent(Blocks.AIR, 4, -2, 2));
	}

	/**
	 * ore's branches leave every step of its stairs standing (#1017): fenced into the 3x3 columns x 2 to 4, z 2 to 4, the
	 * stairs from (2, 1, 4) spiral down to (3, -10, 2) as in StripMineGameTest. The branches east and north stop at the
	 * edge, west at the guarded last steps, and south runs under the earlier leg west at z 4: the coal in its wall at
	 * (2, -9, 4) is mined, but not the coal above it, (2, -8, 4), the floor of the step (2, -7, 4). The bot climbs back up.
	 */
	// Measured: passes at tick 844 in a class run (red: printed True 2 True, the vein's (2, -8, 4) mined too).
	@GameTest(maxTicks = 1600)
	public void oreBranchesLeaveEveryStepStanding(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(0, -12, 0, 7, -1, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		helper.setBlock(2, -9, 4, Blocks.COAL_ORE);
		helper.setBlock(2, -8, 4, Blocks.COAL_ORE);
		AntBot bot = miner(helper, 2, 1, 4);
		BlockPos corner = helper.absolutePos(BlockPos.ZERO);
		expect(helper, bot, """
			import lib.dig
			import lib.find
			lib.find.WHERE = lambda p: %d <= p.x <= %d and %d <= p.z <= %d
			s = pos()
			r = lib.dig.ore("coal", 1, 1, s.y - 11)
			print(r["ok"], count("coal"), pos() == s)
			""".formatted(corner.getX() + 2, corner.getX() + 4, corner.getZ() + 2, corner.getZ() + 4), List.of("True 1 True"),
			() -> {
				helper.assertBlockPresent(Blocks.AIR, 2, -9, 4);
				helper.assertBlockPresent(Blocks.COAL_ORE, 2, -8, 4);
			});
	}

	/**
	 * ore at y with a staircase remembered far away (#556): it digs none, branches 4 north past coal beside the tunnel
	 * and walks back to where it started instead of to the old staircase.
	 */
	@GameTest(maxTicks = 400)
	public void oreWithAFarStaircaseRememberedWalksBackToWhereItStarted(GameTestHelper helper) {
		stone(helper, 2);
		helper.setBlock(3, 1, 7, Blocks.AIR);
		helper.setBlock(3, 2, 7, Blocks.AIR);
		helper.setBlock(4, 1, 4, Blocks.COAL_ORE);
		AntBot bot = miner(helper, 3, 1, 7);
		expect(helper, bot, """
			import lib.dig
			s = pos()
			memory["stairs"] = {"top": Pos(s.x + 100, s.y + 4, s.z), "bottom": Pos(s.x + 100, s.y, s.z)}
			r = lib.dig.ore("coal", 1, 1, s.y, length=4)
			print(r["ok"], r["reason"], count("coal"), pos() == s, memory.get("stairs"))
			""", List.of("True None 1 True None"));
	}

	/**
	 * ore digs no higher than lib.dig.ROCK_Y (56) for coal, though coal's best_y is 96 (#1044): a bot on the surface near
	 * sea level digs stairs down into rock and branches there, not through the dirt, air and water at its feet. Deeper
	 * ores still dig to their best_y; emerald has none. spiral_to is stubbed to see the height it is asked for. Red:
	 * printed [96].
	 */
	@GameTest(maxTicks = 20)
	public void oreBranchesForCoalInRock(GameTestHelper helper) {
		AntBot bot = miner(helper, 1, 1, 1);
		expect(helper, bot, """
			import lib.dig
			from lib.result import result
			ys = []
			def spiral(y, facing="north"):
			    ys.append(y)
			    r = result("stub", None)
			    r["facing"] = facing
			    r["legs"] = [(pos(), facing)]
			    return r
			lib.dig.spiral_to = spiral
			r = lib.dig.ore("coal", 1, 1)
			print(ys, r["reason"], lib.dig.dig_y("coal"), lib.dig.dig_y("diamond"), lib.dig.dig_y("emerald"))
			""", List.of("[56] stub 56 -59 None"));
	}

	/**
	 * ore digs more branches for a rarer ore and for more of it before it gives no_ore (#985): more than twice the
	 * branches it digs on average for them (lib.dig.branches, scripts/ore_sim.py), at least 4. With 4 for any (before),
	 * it fell short of one diamond some 4 times in 10 and of six some 7 in 10. Six diamonds are 22 branches (10.5 on
	 * average in real seeds, #1036; 19 with ore_sim.py's 9.45 through solid rock, 20 on the line of #985), coal 9 (4.2
	 * on average in real seeds at lib.dig.ROCK_Y, #1044; 6 with ore_sim.py's 2.7 at sea level, #1037; 5 with #989's 2.1
	 * at y 96, 4 before it was measured).
	 */
	@GameTest(maxTicks = 20)
	public void oreDigsMoreBranchesForARarerOreAndMoreOfIt(GameTestHelper helper) {
		AntBot bot = miner(helper, 1, 1, 1);
		expect(helper, bot, """
			import lib.dig
			print(lib.dig.rounds("diamond", 1), lib.dig.rounds("diamond", 6), lib.dig.rounds("coal", 1))
			""", List.of("11 22 9"));
	}

	/**
	 * lib.dig.branches follows the table of BRANCHES by block count (#989), not a line through 1 and 12 blocks, which
	 * cost up to a quarter too much in between: gold finds 4 blocks in 9.3 branches as it finds 1 in 8.8 (one vein of 9
	 * holds them), 6 blocks are halfway to 8's 13.9, and past 32 it goes on as from 16 to 32. Measured in three real
	 * seeds (scripts/ore_seed.py, #1036; 7.5, 7.7, 12.2 through ore_sim.py's solid rock). Copper is 2.7 for one (2.5),
	 * coal 4.2 in real seeds at lib.dig.ROCK_Y (56), where ore branches for it (#1044; 2.7 from ore_sim.py at sea level,
	 * #1037); emerald, not measured, stays 1.
	 */
	@GameTest(maxTicks = 20)
	public void branchesFollowTheMeasuredTable(GameTestHelper helper) {
		AntBot bot = miner(helper, 1, 1, 1);
		expect(helper, bot, """
			import lib.dig
			b = lib.dig.branches
			print(b("raw_gold", 1), b("raw_gold", 4), round(b("raw_gold", 6), 2), round(b("raw_gold", 48), 2))
			print(b("coal", 1), b("raw_copper", 1), b("emerald", 5))
			""", List.of("8.8 9.3 11.6 65.4", "4.2 2.7 1.0"));
	}

	/**
	 * rounds counts the blocks that drop n, as lib.get's Source.blocks does (#988): a redstone ore drops 4.5 without
	 * Fortune, so 20 redstone are 5 blocks, 8 branches (21 when it counted 20 blocks, 10 on the line of #985).
	 */
	@GameTest(maxTicks = 20)
	public void roundsCountTheBlocksThatDropTheItems(GameTestHelper helper) {
		AntBot bot = miner(helper, 1, 1, 1);
		expect(helper, bot, """
			import lib.dig
			print(lib.dig.rounds("redstone", 20), lib.dig.blocks("redstone", 20))
			""", List.of("8 5"));
	}

	/** With a Fortune III pickaxe a redstone ore drops 6 (#988): 20 redstone are 4 blocks, 8 branches (3.5 on average, #1036). */
	@GameTest(maxTicks = 20)
	public void roundsCountTheFortuneOfThePickaxeCarried(GameTestHelper helper) {
		AntBot bot = miner(helper, 1, 1, 1);
		ItemStack pickaxe = new ItemStack(Items.IRON_PICKAXE);
		pickaxe.enchant(helper.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.FORTUNE), 3);
		bot.setItemSlot(EquipmentSlot.MAINHAND, pickaxe);
		expect(helper, bot, """
			import lib.dig
			print(lib.dig.rounds("redstone", 20), lib.dig.blocks("redstone", 20))
			""", List.of("8 4"));
	}

	/** Emerald has no best_y (it is only in mountains): without y, and no exposed vein, ore gives no_ore at once. */
	@GameTest(maxTicks = 20)
	public void emeraldWithoutYGivesNoOre(GameTestHelper helper) {
		AntBot bot = miner(helper, 1, 1, 1);
		expect(helper, bot, """
			import lib.dig
			r = lib.dig.ore("emerald", 1, 1)
			print(r["reason"], r["missing"])
			""", List.of("no_ore {'minecraft:emerald': 1}"));
	}
}
