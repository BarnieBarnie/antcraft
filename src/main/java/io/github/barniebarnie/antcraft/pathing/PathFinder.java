package io.github.barniebarnie.antcraft.pathing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.food.FoodConstants;
import org.jspecify.annotations.Nullable;

/**
 * A* over block positions for a 1x2 bot. Positions are feet positions. Costs are
 * roughly in game ticks, so digging and placing compete fairly with walking around.
 */
public final class PathFinder {
	public static final double WALK_COST = 5.0;
	public static final double JUMP_COST = 2.0;
	/** How far up a bot walks without a jump: a player's step height, as the follower's move control (see PathFollower.moveTo). */
	static final float STEP_HEIGHT = 0.6f;
	public static final double FALL_COST_PER_BLOCK = 1.0;
	public static final double BREAK_OVERHEAD = 5.0;
	public static final double PLACE_COST = 20.0;
	/** Opening a door or fence gate on the way (see {@link WorldView#canOpen}). */
	public static final double OPEN_COST = 2.0;
	/**
	 * Swimming a block at the surface: slow, so routes keep to dry land unless water saves a long way round.
	 * Measured at about 33 ticks a block (see {@code PathingGameTest.swimCostMatchesTheTimeASwimTakes}).
	 */
	public static final double SWIM_COST = 33.0;
	/**
	 * How far a drop into water may fall, past {@link Options#maxDrop()}: water breaks the fall. Game-tested for the
	 * full drop into water a block deep ({@code PathingGameTest.dropsFarIntoWaterUnhurt}); the limit keeps bots from
	 * leaping off cliffs they cannot swim back up.
	 */
	public static final int MAX_WATER_DROP = 8;
	/** How far a drop past its limit may fall, for a bot with a {@link Death} to cost: any fall in a world. */
	public static final int FALL_ANY = 384;
	/**
	 * Swimming one block up a water column, such as a waterfall. Measured at about 6 ticks a block (see
	 * {@code PathingGameTest.swimUpCostMatchesTheTimeARiseTakes}), so a climb up a long waterfall is not mistaken for
	 * a shortcut.
	 */
	public static final double SWIM_UP_COST = 6.0;

	/**
	 * The walk back after a death, for a bot whose home is in another dimension (#688): what it dropped despawns 6000
	 * ticks after it died (lib.cost.DESPAWN), so the walk back costs at most that, items and all.
	 */
	// ponytail: a fixed guess, not the way through a portal (#716): the walk back costs at most this anyway, as the drops
	// are gone by then, and an estimate needs the two ends of a portal paired (portals() lists them unpaired) and
	// passed into Death. Estimate it if bots with a home in another dimension drop where they should not.
	public static final double AWAY_WALK = 6000;

	/** Climbing a block up or down a ladder: vanilla climbs at 0.2 blocks a tick and slides down at 0.15. */
	public static final double CLIMB_COST = 6.0;

	/**
	 * Ending a move beside a {@link WorldView#isPrickly prickly} block, such as a cactus, which hurts a bot that brushes
	 * it (#830), where the search has no {@link Death} to cost its point of hurt by ({@link #pricklyCost pricklyCost},
	 * #844): paths go a few blocks round rather than past one. About what a fed bot pays to heal the point (17.5).
	 */
	public static final double PRICKLY_COST = 20.0;

	/**
	 * Ending a path afloat rather than on land, for a goal that {@link Goal#mayEndAfloat may}: a path ends on land where
	 * one does for as much again as two blocks of swimming (#840), so a bot works a pool from its bank where it can.
	 */
	// ponytail: a flat guess; a strict land-first search costs a whole failed search where no land end is near.
	public static final double AFLOAT_END_COST = 2 * SWIM_COST;

	private static final double BLOCKED = Double.POSITIVE_INFINITY;

	/**
	 * {@code death}, where the bot would come back from one, lets a path drop past {@code maxDrop} (and past
	 * {@link #MAX_WATER_DROP} into water) at its cost (see {@link Death#hurt}); without it a path never does.
	 * {@code scaffold}: the scaffold blocks the bot carries, the most a path places (#749).
	 */
	public record Options(boolean canBreak, boolean canPlace, int maxNodes, int maxDrop, @Nullable Death death, int scaffold) {
		public Options(boolean canBreak, boolean canPlace, int maxNodes, int maxDrop) {
			this(canBreak, canPlace, maxNodes, maxDrop, null);
		}

		public Options(boolean canBreak, boolean canPlace, int maxNodes, int maxDrop, @Nullable Death death) {
			this(canBreak, canPlace, maxNodes, maxDrop, death, Integer.MAX_VALUE);
		}
	}

	/**
	 * What a death costs the bot, to cost a drop that hurts (#682): the bot has {@code health} left, and after a death
	 * comes back at {@code home} {@code respawnTicks} later, then walks back for what it dropped, as
	 * {@code lib.cost.death} counts it (docs/features/death.md); {@code home} is null where it is in another dimension,
	 * and the walk back then costs {@link #AWAY_WALK} (#688). A death costs no more, so dying is a move like any other
	 * where it is cheaper. Its food heals {@code quickHeal} health at {@link #QUICK_HEAL_TICKS} a point, then
	 * {@code slowHeal} at {@link #SLOW_HEAL_TICKS} (#708, docs/features/bots.md, Hunger), each point also costing the food
	 * it uses, {@link #HEAL_FOOD} (#730); none where it does not heal. On {@code peaceful} its food refills for free and
	 * it heals every point it is not quick to heal at {@link #PEACEFUL_HEAL_TICKS}, using no food (#738).
	 */
	// ponytail: the items lost past their despawn are not counted; food costs a flat FOOD_POINT_TICKS, not what it takes to make
// (#738 left that out: cost it by what the colony has if bots pick drops badly by their food).
	public record Death(float health, @Nullable BlockPos home, int respawnTicks, float quickHeal, float slowHeal, boolean peaceful) {
		/** Healing a point full with saturation, as a player's FoodData. */
		public static final int QUICK_HEAL_TICKS = 10;
		/** Healing a point at 18 food or more without saturation. */
		public static final int SLOW_HEAL_TICKS = 80;
		/** Healing a point on peaceful, as a player's: {@code ServerPlayer.tickRegeneration}, every 20 ticks (#738). */
		public static final int PEACEFUL_HEAL_TICKS = 20;
		/**
		 * A point of food or saturation, a flat guess at getting and eating it: eating bread takes 32 ticks for its 11
		 * points, a steak 32 for 20.8, and growing or hunting it more. At 10 a well-fed bot digs 12 dirt down rather than
		 * jump (PathingGameTest aWellFedBotJumpsOffAPillarWithItsHomeFarOff).
		 */
		public static final double FOOD_POINT_TICKS = 5;
		/** The food a healed point uses: 6 exhaustion, and every 4 takes a point of saturation or food. */
		public static final double HEAL_FOOD = FOOD_POINT_TICKS * FoodConstants.EXHAUSTION_HEAL / FoodConstants.EXHAUSTION_DROP;

		/** A bot that does not heal. */
		public Death(float health, @Nullable BlockPos home, int respawnTicks) {
			this(health, home, respawnTicks, 0, 0);
		}

		/** A bot whose food heals as given, not on peaceful. */
		public Death(float health, @Nullable BlockPos home, int respawnTicks, float quickHeal, float slowHeal) {
			this(health, home, respawnTicks, quickHeal, slowHeal, false);
		}

		/** A death at {@code at}: the respawn and the walk from home back to it. */
		double cost(BlockPos at) {
			return this.respawnTicks + (this.home == null ? AWAY_WALK : WALK_COST * this.home.distManhattan(at));
		}

		/**
		 * {@code damage} at {@code at}: a fatal one a death; else each point the ticks it takes to heal and the food that
		 * uses, its quick points first, but at most its share of a death, which is what a point it does not heal costs (a
		 * death refills the food).
		 */
		double hurt(int damage, BlockPos at) {
			double death = this.cost(at);
			if (damage >= this.health) {
				return death;
			}
			double share = death / this.health;
			if (this.peaceful) {
				double quick = Math.min(damage, this.quickHeal);
				return quick * Math.min(QUICK_HEAL_TICKS, share) + (damage - quick) * Math.min(PEACEFUL_HEAL_TICKS, share);
			}
			double quick = Math.min(damage, this.quickHeal);
			double slow = Math.min(damage - quick, this.slowHeal);
			return quick * Math.min(QUICK_HEAL_TICKS + HEAL_FOOD, share) + slow * Math.min(SLOW_HEAL_TICKS + HEAL_FOOD, share)
				+ (damage - quick - slow) * share;
		}
	}

	/**
	 * What ending a move at {@code to}, beside a prickly block, costs a search with {@code options}: the point of hurt a
	 * brush does, as a drop's ({@link Death#hurt}: the ticks healing it takes and its food, or its share of a death), else
	 * {@link #PRICKLY_COST} (#844). A bot that heals slowly goes further round a cactus than a fed one.
	 */
	private static double pricklyCost(Options options, BlockPos to) {
		Death death = options.death();
		return death != null ? death.hurt(1, to) : PRICKLY_COST;
	}

	/**
	 * {@code edited}: the nearest node before this one whose step broke or placed a block, to look back along (see
	 * {@link #edited}); {@code placed}: the scaffold blocks the path to it used, those it placed less those it broke
	 * that drop one, which the follower picks up (#771).
	 */
	private record Node(BlockPos pos, double cost, Node parent, Step step, @Nullable Node edited, int placed) {
		Node(BlockPos pos, double cost, Node parent, Step step, int placed) {
			this(pos, cost, parent, step, parent == null ? null : parent.edits() ? parent : parent.edited, placed);
		}

		boolean edits() {
			return this.step != null && (!this.step.breaks().isEmpty() || !this.step.places().isEmpty());
		}
	}

	/** An open node, its cost kept beside it so the queue's order reads no node (see {@link #compareTo}). */
	/** {@code end}: the node ends the path afloat, queued at its cost and {@link #AFLOAT_END_COST}. */
	private record Entry(Node node, double priority, double cost, long seq, boolean end) implements Comparable<Entry> {
		Entry(Node node, double priority, long seq) {
			this(node, priority, node.cost(), seq, false);
		}

		/**
		 * The open set's order: the lowest priority first; among equals the farthest along (the least left to go), then the
		 * first added. Ties so broken do not hang on what else is in the queue: a heap's own order among equals did, so a move
		 * a search never takes, such as a costly drop (#682), changed which of two equal paths it found, and with it how a
		 * giant spruce's felling went. Among equals the first added alone, settling a base made no bucket of its chest's iron, as lib.get planned again from the chest out of the table's reach (fixed there, #692).
		 * Written out rather than a chain of {@link java.util.Comparator}s, which cost some 10% of a node (#791, #797).
		 */
		@Override
		public int compareTo(Entry other) {
			int order = Double.compare(this.priority, other.priority);
			if (order == 0) {
				order = Double.compare(other.cost, this.cost);
			}
			return order != 0 ? order : Long.compare(this.seq, other.seq);
		}
	}


	/** How many nodes a search expands between asking whether to stop (see {@link Search#run(int, BooleanSupplier)}): a look at the clock costs some 20 ns, a node some 10 µs. */
	static final int CHECK_EVERY = 16;

	private PathFinder() {
	}

	/**
	 * Plans a path from {@code start} to {@code goal}. A path never ends hanging on a ladder, where a bot does not
	 * stand to work, nor in water deeper than a block: a bot swims only to get somewhere it stands, dry or wading in
	 * water a block deep (#1040), and a partial path stops where it stands, wading counted (#1046), rather than out in the water.
	 * Only a goal that {@link Goal#mayEndAfloat may end afloat} is reached swimming at the surface too, and
	 * a path to one breaks a block only where there is no way without: the bot swims out rather than dig down
	 * into the bank, but digs in to water with none at the surface to swim in, such as a pond under a lid.
	 * {@code live} must not change during the search (see {@link CachedWorldView}).
	 */
	public static Path find(WorldView live, BlockPos start, Goal goal, Options options) {
		Search search = search(live, start, goal, options);
		while (search.path().isEmpty()) {
			search.run(Integer.MAX_VALUE);
		}
		return search.path().get();
	}

	/**
	 * The search {@link #find} runs, to run a slice of nodes at a time (see {@link Search#run}), such as when bots share
	 * each tick's nodes (see {@link PathBudget}). {@code live} must not change while it runs, as {@link CachedWorldView}
	 * remembers its answers: between ticks it may, and the path then holds what the world was as the search started.
	 */
	public static Search search(WorldView live, BlockPos start, Goal goal, Options options) {
		return new Search(new CachedWorldView(live), start, goal, options);
	}

	/**
	 * A search for a path, run a slice of nodes at a time until it has found one (see {@link #find}). For a goal that may
	 * end afloat and a bot that may break blocks, a search without breaking first, and only where it finds no way, one
	 * with. A drop that hurts is a move like any other, at its cost (see {@link Death}), so a bot left on a floating
	 * platform of its own scaffold drops off (#674) in the same search, not a second one (#684).
	 */
	// ponytail: a second search where the first finds no way; one search with a cost per break if it shows in profiles.
	public static final class Search {
		private final WorldView world;
		private final BlockPos start;
		private final Goal goal;
		private final Options options;
		private Phase phase;
		/** Whether {@link #phase} is the search without breaking, to be followed by one with. */
		private boolean swimFirst;
		/** The nodes the searches before {@link #phase} expanded. */
		private int expandedBefore;
		private @Nullable Path path;

		private Search(WorldView world, BlockPos start, Goal goal, Options options) {
			this.world = world;
			this.start = start;
			this.goal = goal;
			this.options = options;
			this.swimFirst = goal.mayEndAfloat() && options.canBreak();
			this.phase = new Phase(world, start, goal,
				this.swimFirst ? new Options(false, options.canPlace(), options.maxNodes(), options.maxDrop(), options.death(), options.scaffold()) : options);
		}

		/** The path, once the search has found it: a complete one, or one toward the goal once it ran out of nodes. */
		public Optional<Path> path() {
			return Optional.ofNullable(this.path);
		}

		/** Expands up to {@code nodes} more nodes. Returns how many it expanded. */
		public int run(int nodes) {
			return this.run(nodes, () -> false);
		}

		/**
		 * Expands up to {@code nodes} more nodes, or fewer where {@code stop} says so, as asked every {@link #CHECK_EVERY}
		 * nodes, such as once a tick's time for paths is used up (see {@link PathBudget#run}). Returns how many it expanded.
		 */
		public int run(int nodes, BooleanSupplier stop) {
			int expanded = 0;
			while (this.path == null && expanded < nodes) {
				int before = this.phase.expanded;
				Path found = this.phase.run(nodes - expanded, stop);
				expanded += this.phase.expanded - before;
				if (found == null) {
					break; // out of nodes, or stopped
				}
				int total = this.expandedBefore + found.expanded();
				if (this.swimFirst && !found.complete()) {
					this.swimFirst = false;
					this.expandedBefore = total;
					this.phase = new Phase(this.world, this.start, this.goal, this.options);
				} else {
					this.path = new Path(found.start(), found.steps(), found.complete(), found.cost(), total);
				}
			}
			return expanded;
		}
	}

	/** One A* search, run a slice at a time. */
	private static final class Phase {
		private final WorldView world;
		private final BlockPos start;
		private final Goal goal;
		private final Options options;
		private final Planner planner;
		private final Map<BlockPos, Double> bestCost = new HashMap<>();
		/**
		 * Where the bot carries few scaffold blocks, the cheapest way found to each block among those that used the
		 * fewest (placed less broken back), so a cheaper way that used more does not keep it from the way on that needs
		 * them (#749). A third way a block is not kept (#771): the rest of a path that fits the scaffold left after any
		 * way there fits after the one that used the fewest too, so a path ends partial only where its rest leans on a
		 * block a dearer way placed or broke, a face to place against or a way dug through. Every such way a block is a
		 * search over whole paths, not blocks, for a layout no test or game run has shown.
		 */
		private final @Nullable Map<BlockPos, Least> least;
		private final PriorityQueue<Entry> open = new PriorityQueue<>();
		private long added;
		private Node closest;
		private double closestHeuristic;
		private boolean closestInWater;
		private int expanded;

		Phase(WorldView world, BlockPos start, Goal goal, Options options) {
			this.world = world;
			this.start = start;
			this.goal = goal;
			this.options = options;
			this.planner = new Planner(world, options, goal);
			Node startNode = new Node(start, 0, null, null, 0);
			this.open.add(new Entry(startNode, goal.heuristic(start), this.added++));
			this.bestCost.put(start, 0.0);
			// A path that places nothing needs no second way, though it breaks blocks that count back (#771).
			this.least = options.scaffold() == Integer.MAX_VALUE || !options.canPlace() ? null : new HashMap<>(Map.of(start, new Least(0, 0)));
			this.closest = startNode;
			this.closestHeuristic = goal.heuristic(start);
			this.closestInWater = world.isWater(start);
		}

		/** Expands up to {@code nodes} more nodes, or until {@code stop}; the path once found or out of nodes, else null. */
		@Nullable Path run(int nodes, BooleanSupplier stop) {
			int first = this.expanded;
			int limit = this.expanded + Math.min(nodes, this.options.maxNodes() - this.expanded);
			while (!this.open.isEmpty() && this.expanded < limit) {
				if (this.expanded > first && (this.expanded - first) % CHECK_EVERY == 0 && stop.getAsBoolean()) {
					return null;
				}
				Entry entry = this.open.poll();
				Node node = entry.node;
				if (node.cost > this.bestCost.getOrDefault(node.pos, BLOCKED) && !this.least(node.pos, node.cost, node.placed, false)) {
					continue; // stale queue entry
				}
				if (entry.end) {
					return toPath(this.start, node, true, this.expanded);
				}
				this.planner.node = node;
				boolean inWater = this.world.isWater(node.pos);
				// Afloat in water whose cover the path broke, such as a pond under a lid it dug into, counts as at the surface.
				boolean afloat = this.planner.swimmable(node.pos) || inWater && brokenOnTheWay(node, node.pos.above());
				// Water a block deep, a floor under the feet and the head out, a bot wades in and stands as on land (#1040).
				boolean wading = inWater && afloat && this.planner.canStand(node.pos.below());
				boolean dry = (!inWater || wading) && !this.planner.hanging(node.pos);
				if ((dry || this.goal.mayEndAfloat() && afloat) && this.goal.isReached(node.pos, pos -> brokenOnTheWay(node, pos))) {
					if (dry) {
						return toPath(this.start, node, true, this.expanded);
					}
					// Afloat: ends here once nothing cheaper than this end and its cost is left, such as an end on land.
					this.open.add(new Entry(node, node.cost + AFLOAT_END_COST, node.cost, this.added++, true));
				}
				this.expanded++;

				// A partial path ends where the bot stands, wading counted (#1046), not hanging on vines it slides off (#726).
				double h = this.goal.heuristic(node.pos);
				boolean swimming = inWater && !wading;
				if (!this.planner.hanging(node.pos)
						&& (this.closestInWater && !swimming || swimming == this.closestInWater && h < this.closestHeuristic)) {
					this.closest = node;
					this.closestHeuristic = h;
					this.closestInWater = swimming;
				}

				for (Candidate move : this.planner.moves(node)) {
					double prickly = this.world.besidePrickly(move.step.to()) ? pricklyCost(this.options, move.step.to()) : 0;
					double cost = node.cost + move.cost + prickly;
					int placed = node.placed + move.scaffold;
					boolean least = this.least(move.step.to(), cost, placed, true);
					if (cost < this.bestCost.getOrDefault(move.step.to(), BLOCKED)) {
						this.bestCost.put(move.step.to(), cost);
					} else if (!least) {
						continue;
					}
					Node next = new Node(move.step.to(), cost, node, move.step, placed);
					this.open.add(new Entry(next, cost + this.goal.heuristic(next.pos), this.added++));
				}
			}
			return this.open.isEmpty() || this.expanded >= this.options.maxNodes() ? toPath(this.start, this.closest, false, this.expanded) : null;
		}

		/**
		 * Whether a way to {@code pos} that placed {@code placed} blocks at {@code cost} is the cheapest of those that
		 * placed the fewest; {@code record} keeps it as such where it is better.
		 */
		private boolean least(BlockPos pos, double cost, int placed, boolean record) {
			if (this.least == null) {
				return false;
			}
			Least best = this.least.get(pos);
			if (best != null && (placed > best.placed || placed == best.placed && cost > best.cost)) {
				return false;
			}
			if (record && (best == null || placed < best.placed || cost < best.cost)) {
				this.least.put(pos, new Least(placed, cost));
				return true;
			}
			return !record;
		}
	}

	private record Least(int placed, double cost) {
	}

	/** Whether the path to {@code node} broke {@code pos} and left it broken, so a goal's sight sees through it. */
	private static boolean brokenOnTheWay(Node node, BlockPos pos) {
		return edited(node, pos) == Boolean.FALSE;
	}

	/**
	 * What the path to {@code node} left at {@code pos}: true where it last placed a block, false where it last broke
	 * one, null where it did neither and the world's block stands.
	 */
	// ponytail: walks back the steps that broke or placed a block, per block asked; a per-node set if it ever shows in profiles.
	private static @Nullable Boolean edited(Node node, BlockPos pos) {
		for (Node n = node.edits() ? node : node.edited; n != null; n = n.edited) {
			if (n.step.places().contains(pos)) {
				return true;
			}
			if (n.step.breaks().contains(pos)) {
				return false;
			}
		}
		return null;
	}

	private static Path toPath(BlockPos start, Node end, boolean complete, int expanded) {
		List<Step> steps = new ArrayList<>();
		for (Node n = end; n.step != null; n = n.parent) {
			steps.add(n.step);
		}
		Collections.reverse(steps);
		return new Path(start, List.copyOf(steps), complete, end.cost, expanded);
	}

	/** {@code scaffold}: the scaffold blocks the move uses, those it places less those it breaks that drop one. */
	private record Candidate(Step step, double cost, int scaffold) {
		Candidate(Step step, double cost) {
			this(step, cost, step.places().size());
		}
	}

	/** Generates the possible moves from a position. */
	private static final class Planner {
		private final WorldView world;
		private final Options options;
		/** Whether a path may dig down into water (see {@link #digDown}): only one that may end afloat, so others never wade into a hidden pocket. */
		private final boolean intoWater;
		/** The goal, which may keep the path from breaking some blocks (see {@link Goal#mayBreak}). */
		private final Goal goal;
		/** The node whose moves are being generated; its path so far tells which blocks it placed and broke. */
		private Node node;

		Planner(WorldView world, Options options, Goal goal) {
			this.world = world;
			this.options = options;
			this.intoWater = goal.mayEndAfloat();
			this.goal = goal;
		}

		List<Candidate> moves(Node node) {
			this.node = node;
			BlockPos feet = node.pos;
			List<Candidate> moves = new ArrayList<>();
			for (Direction dir : Direction.Plane.HORIZONTAL) {
				this.add(moves, this.walk(feet, dir));
				this.add(moves, this.stepUp(feet, dir));
				this.add(moves, this.drop(feet, dir));
				this.add(moves, this.swim(feet, dir));
				this.add(moves, this.enterColumn(feet, dir));
			}
			this.add(moves, this.surface(feet));
			this.add(moves, this.climb(feet, MoveType.CLIMB_UP));
			this.add(moves, this.climb(feet, MoveType.CLIMB_DOWN));
			this.add(moves, this.pillar(feet));
			this.add(moves, this.digDown(feet));
			return moves;
		}

		private void add(List<Candidate> moves, Candidate move) {
			if (move != null) {
				moves.add(move);
			}
		}

		private Candidate walk(BlockPos feet, Direction dir) {
			BlockPos to = feet.relative(dir);
			// From a low floor, such as a carpet, a full block beside it may be more than a step up: a jump (#794).
			float top = this.world.stairUp(to.below(), dir) ? 0.5f : this.world.floorTop(to.below());
			if (top - this.world.floorTop(feet.below()) <= STEP_HEIGHT) {
				Builder b = new Builder(MoveType.WALK, to, WALK_COST);
				b.pass(to, dir).pass(to.above(), dir).support(to.below());
				return b.build();
			}
			if (this.world.jumpTop(feet.below()) < top) {
				return null;
			}
			Builder b = new Builder(MoveType.STEP_UP, to, WALK_COST + JUMP_COST);
			b.clear(feet.above(2)).pass(to, dir).pass(to.above(), dir).support(to.below());
			return b.build();
		}

		private Candidate stepUp(BlockPos feet, Direction dir) {
			BlockPos to = feet.relative(dir).above();
			// From a low floor or honey, a jump may fall short of the top it lands on: a stair's low front is half a block up.
			if (this.world.jumpTop(feet.below()) < 1 + (this.world.stairUp(to.below(), dir) ? 0.5f : this.world.floorTop(to.below()))) {
				return null;
			}
			// Onto a stair block from its low front a bot walks up without jumping.
			Builder b = new Builder(MoveType.STEP_UP, to, this.world.stairUp(to.below(), dir) ? WALK_COST : WALK_COST + JUMP_COST);
			b.clear(feet.above(2)).pass(to, dir).pass(to.above(), dir).support(to.below());
			return b.build();
		}

		private Candidate drop(BlockPos feet, Direction dir) {
			BlockPos edge = feet.relative(dir);
			if (!this.open(edge, dir) || !this.open(edge.above(), dir) || this.canStand(edge.below())) {
				return null;
			}
			// A door on the way, such as one the bot drops into the doorway of, costs its opening once.
			double opening = this.world.canOpen(edge, dir) || this.world.canOpen(edge.above(), dir) ? OPEN_COST : 0;
			return this.fall(edge, dir, WALK_COST + opening);
		}

		/**
		 * Falls from {@code from} onto the first floor or into the first water under it, moving {@code dir}, for
		 * {@code cost} and its fall: one past maxDrop at what it hurts (see {@link Death}), else not at all.
		 */
		private Candidate fall(BlockPos from, Direction dir, double cost) {
			Death death = this.options.death();
			int maxFall = death != null ? FALL_ANY : Math.max(this.options.maxDrop(), MAX_WATER_DROP);
			for (int fall = 1; fall <= maxFall; fall++) {
				BlockPos to = from.below(fall);
				boolean water = this.swimmable(to);
				if (!water && !this.open(to, dir)) {
					return null;
				}
				if (!water && !this.canStand(to.below())) {
					continue;
				}
				int limit = water ? MAX_WATER_DROP : this.options.maxDrop();
				double hurt = fall <= limit ? 0 : death != null ? death.hurt(fall - limit, to) : BLOCKED;
				// ponytail: water breaks a fall of any height, but one past MAX_WATER_DROP is costed as if it hurt, as a
				// bot may not swim back up such a cliff.
				if (hurt == BLOCKED) {
					return null;
				}
				double total = cost + (water ? SWIM_COST - WALK_COST : 0) + fall * FALL_COST_PER_BLOCK + hurt;
				return new Candidate(new Step(water ? MoveType.SWIM : MoveType.DROP, to, List.of(), List.of()), total);
			}
			return null;
		}

		/** Swims one block sideways at the surface, from water or from the bank. */
		private Candidate swim(BlockPos feet, Direction dir) {
			BlockPos to = feet.relative(dir);
			return this.swimmable(to) ? new Candidate(new Step(MoveType.SWIM, to, List.of(), List.of()), SWIM_COST) : null;
		}

		/**
		 * Swims into the foot of a waterfall or other water column, to swim up it with {@link #surface}. Only with the
		 * head out of water, on land or at the surface, so bots still never swim sideways under water.
		 */
		private Candidate enterColumn(BlockPos feet, Direction dir) {
			BlockPos to = feet.relative(dir);
			if (this.world.isWater(feet.above()) || !this.world.isWater(to) || !this.world.isWater(to.above())) {
				return null;
			}
			return new Candidate(new Step(MoveType.SWIM, to, List.of(), List.of()), SWIM_COST);
		}

		/** Rises one block from under water, toward the surface. */
		private Candidate surface(BlockPos feet) {
			BlockPos to = feet.above();
			if (!this.world.isWater(feet) || !this.world.isWater(to) || !this.open(to.above()) && !this.world.isWater(to.above())) {
				return null;
			}
			return new Candidate(new Step(MoveType.SWIM, to, List.of(), List.of()), SWIM_UP_COST);
		}

		/** Water with open air above it, where a bot floats with its head out. Bots do not dive, but rise up water columns (see {@link #enterColumn}). */
		private boolean swimmable(BlockPos pos) {
			return this.world.isWater(pos) && this.open(pos.above());
		}

		/**
		 * One block up or down a ladder, from one climbable block to the next, or down into one, or up out of the top of a
		 * climbable block a bot stands on, such as scaffolding. Breaks nothing on the way. Down into the bottom of a
		 * column that ends in the air, such as vines, it is a fall from there: vanilla slides a mob down anything it
		 * climbs, so the bot slides off its end (#714). From that bottom block it lets go and falls straight down (#726).
		 */
		private Candidate climb(BlockPos feet, MoveType type) {
			boolean up = type == MoveType.CLIMB_UP;
			BlockPos to = up ? feet.above() : feet.below();
			if (!up && this.hanging(feet) && !this.isClimbable(to)) {
				return this.fall(feet, Direction.DOWN, CLIMB_COST);
			}
			if (!up && this.isClimbable(to) && !this.isClimbable(to.below()) && !this.canStand(to.below())) {
				return this.fall(to, Direction.DOWN, CLIMB_COST);
			}
			boolean held = up
				? this.isClimbable(feet) && (this.isClimbable(to) && this.climbable(to.above()) || this.onTop(feet) && this.open(to) && this.open(to.above()))
				: this.isClimbable(to);
			return held ? new Candidate(new Step(type, to, List.of(), List.of()), CLIMB_COST) : null;
		}

		/**
		 * Climbable in the world as the path so far left it: not a block it broke or placed, and still held on one of its
		 * faces: a ladder by the block behind it, a vine by a block beside it or the vine above it on that face, as vines
		 * on a block the path broke drop with it (#714), and so do those hanging from them (#726, #735); weeping and cave
		 * vines by the block above, twisting vines and scaffolding by the block below (#752).
		 */
		private boolean isClimbable(BlockPos pos) {
			if (!this.world.isClimbable(pos) || edited(this.node, pos) != null) {
				return false;
			}
			int faces = this.world.climbFaces(pos);
			if (faces == 0) {
				return true;
			}
			for (Direction face : Direction.values()) {
				if ((faces & 1 << face.get3DDataValue()) != 0 && this.holds(pos, face)) {
					return true;
				}
			}
			return false;
		}

		/**
		 * The climbable at {@code pos} still holds on to {@code face}: the block there stands, or, up or down, is a
		 * climbable still held that does not hold on back to this one, such as the weeping vine above a weeping vine or
		 * the scaffolding under scaffolding; or for a vine, the vine above holds that face.
		 */
		private boolean holds(BlockPos pos, Direction face) {
			BlockPos next = pos.relative(face);
			if (face.getAxis().isVertical() && this.world.isClimbable(next) && edited(this.node, next) == null
				&& (this.world.climbFaces(next) & 1 << face.getOpposite().get3DDataValue()) == 0) {
				return this.isClimbable(next);
			}
			if (this.solid(next, List.of())) {
				return true;
			}
			BlockPos above = pos.above();
			return face.getAxis().isHorizontal() && this.world.isVine(pos) && this.world.isVine(above) && edited(this.node, above) == null
				&& (this.world.climbFaces(above) & 1 << face.get3DDataValue()) != 0 && this.holds(above, face);
		}

		/**
		 * A climbable block a bot stands on once it is out of its top, such as scaffolding on the ground or on more of it.
		 * Not a shut hatch, which stands on a ladder: the bot opens it to climb through, and then nothing holds it up.
		 */
		private boolean onTop(BlockPos climbable) {
			return this.canStand(climbable) && this.canStand(climbable.below());
		}

		/** In a ladder or other climbable block with nothing to stand on under it, where a bot holds on rather than stands. */
		boolean hanging(BlockPos feet) {
			return this.isClimbable(feet) && !this.canStand(feet.below());
		}

		/** Open, or a ladder or hatch a bot climbs through. */
		private boolean climbable(BlockPos pos) {
			return this.open(pos) || this.isClimbable(pos);
		}

		/**
		 * Jumps and places a block under its feet. Never from water, even a block deep: afloat, a bot only strokes up, which
		 * in flowing water never lifts its feet out to place the block, and out of a source only just; it wades out first (#1041).
		 */
		private Candidate pillar(BlockPos feet) {
			if (this.isClimbable(feet) || this.world.isWater(feet) || !this.options.canPlace() || !this.world.mayPlace(feet)
					|| this.world.jumpTop(feet.below()) < 2) {
				return null;
			}
			BlockPos to = feet.above();
			Builder b = new Builder(MoveType.PILLAR, to, JUMP_COST + PLACE_COST);
			b.clear(to.above());
			if (!this.hasFace(feet, b.breaks)) {
				return null;
			}
			b.places.add(feet);
			return b.build();
		}

		/**
		 * Breaks the block underfoot and lands on the one under it, or for a goal that may end afloat drops into water
		 * under it, such as a pond under a lid, with its head out where the block was.
		 */
		private Candidate digDown(BlockPos feet) {
			BlockPos below = feet.below();
			if (this.world.isPassable(below) || this.world.isClimbable(below)) {
				return null;
			}
			if (this.world.isWater(below.below())) {
				if (!this.intoWater || !this.breakable(below, true)) {
					return null;
				}
				Builder b = new Builder(MoveType.SWIM, below.below(), SWIM_COST + this.world.breakTicks(below) + BREAK_OVERHEAD);
				b.breaks.add(below);
				return b.build();
			}
			if (!this.canStand(below.below())) {
				return null;
			}
			Builder b = new Builder(MoveType.DIG_DOWN, below, FALL_COST_PER_BLOCK);
			b.clear(below);
			return b.build();
		}

		/** Open in the world as the path so far left it (see {@link PathFinder#edited}). */
		private boolean open(BlockPos pos) {
			Boolean edited = edited(this.node, pos);
			if (edited != null) {
				return !edited;
			}
			return this.world.isPassable(pos) && (!this.world.isHazard(pos) || this.world.isPortal(pos) && this.entersPortal(pos));
		}

		/**
		 * A path enters a nether portal only at its feet and head standing on a goal of one block, as {@code travel}
		 * walks to the portal's floor block (see MoveApi); any other walk goes round, or finds no way.
		 */
		private boolean entersPortal(BlockPos pos) {
			BlockPos target = switch (this.goal) {
				case Goal.Block(BlockPos at) -> at;
				case Goal.Near(BlockPos at, int range) when range == 0 -> at;
				default -> null;
			};
			return pos.equals(target) || pos.below().equals(target);
		}

		/** Open, or a door or fence gate a bot moving {@code dir} opens by hand. */
		private boolean open(BlockPos pos, Direction dir) {
			return this.open(pos) || this.world.canOpen(pos, dir);
		}

		/**
		 * A floor in the world as the path so far left it: not one it broke, such as the block over its head as it
		 * stepped up, which a later step up stood on (#687), but one it placed.
		 */
		private boolean canStand(BlockPos pos) {
			Boolean edited = edited(this.node, pos);
			if (edited != null) {
				return edited;
			}
			return this.world.canStandOn(pos) && !this.world.isHazard(pos);
		}

		/**
		 * A block placed at {@code pos} has a face to be placed against, as in vanilla: a side neighbour that is a block,
		 * not air or fluid. Blocks the path so far placed count; those it broke, or this move breaks first, do not.
		 */
		private boolean hasFace(BlockPos pos, List<BlockPos> breaking) {
			for (Direction dir : Direction.values()) {
				if (this.solid(pos.relative(dir), breaking)) {
					return true;
				}
			}
			return false;
		}

		private boolean solid(BlockPos pos, List<BlockPos> breaking) {
			if (breaking.contains(pos)) {
				return false;
			}
			Boolean edited = edited(this.node, pos);
			if (edited != null) {
				return edited;
			}
			return !this.world.isPassable(pos) && !this.world.isHazard(pos);
		}

		/**
		 * Whether a path may break the block at {@code pos}: never one beside a fluid, which would flow in, but for
		 * {@code overWater} one with water only under it, which stays put. Nor one the goal keeps the path from breaking
		 * from where it stands.
		 */
		private boolean breakable(BlockPos pos, boolean overWater) {
			if (!this.options.canBreak() || !this.goal.mayBreak(this.node.pos, pos) || this.world.isHazard(pos) || this.world.breakTicks(pos) < 0) {
				return false;
			}
			for (Direction dir : Direction.values()) {
				if (this.world.isHazard(pos.relative(dir)) && !(overWater && dir == Direction.DOWN && this.world.isWater(pos.below()))) {
					return false;
				}
			}
			return true;
		}

		/** Accumulates the cost, breaks and placements of one move. */
		private final class Builder {
			private final MoveType type;
			private final BlockPos to;
			private double cost;
			private final List<BlockPos> breaks = new ArrayList<>();
			private final List<BlockPos> places = new ArrayList<>();

			Builder(MoveType type, BlockPos to, double cost) {
				this.type = type;
				this.to = to;
				this.cost = cost;
			}

			/** The bot must be able to occupy this block, breaking it if needed. */
			Builder clear(BlockPos pos) {
				if (Planner.this.climbable(pos)) {
					return this;
				}
				if (Planner.this.breakable(pos, false)) {
					this.breaks.add(pos);
					this.cost += Planner.this.world.breakTicks(pos) + BREAK_OVERHEAD;
				} else {
					this.cost = BLOCKED;
				}
				return this;
			}

			/** Like {@link #clear}, but through a door or fence gate the bot opens rather than breaks. */
			Builder pass(BlockPos pos, Direction dir) {
				if (Planner.this.world.canOpen(pos, dir)) {
					this.cost += OPEN_COST;
					return this;
				}
				return this.clear(pos);
			}

			/** The bot must be able to stand on this block, placing one if needed. */
			Builder support(BlockPos pos) {
				if (Planner.this.canStand(pos)) {
					return this;
				}
				if (Planner.this.options.canPlace() && Planner.this.open(pos) && Planner.this.world.mayPlace(pos)
						&& Planner.this.hasFace(pos, this.breaks)) {
					this.places.add(pos);
					this.cost += PLACE_COST;
				} else {
					this.cost = BLOCKED;
				}
				return this;
			}

			Candidate build() {
				if (this.cost == BLOCKED) {
					return null;
				}
				// A block broken that drops a scaffold block counts back, as the follower breaks into its inventory (#771);
				// the follower breaks before it places, so it may place it in the same step.
				// ponytail: one the path placed and breaks again is not counted back, nor drops a full inventory spills.
				// ponytail: a move that places more than is left is built in full and dropped only here. Cutting it short in
				// support and pillar, and asking the bot's own floor top once per node in walk, won back 0.1 of 0.14 µs a
				// node that placing with no scaffold adds (#806: 5.29 µs without placing, 5.43 with, 5.33 with both), too
				// little to see in the benchmark. 0.14 µs is 0.3 ms of a tick's 2000 nodes, so most of the 1.7 ms #798 put on
				// #778 is not the moves' own work but the world's answers about the nodes the search then expands.
				int scaffold = this.places.size();
				if (Planner.this.options.scaffold() != Integer.MAX_VALUE && Planner.this.options.canPlace()) {
					for (BlockPos pos : this.breaks) {
						if (Planner.this.world.dropsScaffold(pos)) {
							scaffold--;
						}
					}
					if (Planner.this.node.placed + scaffold > Planner.this.options.scaffold()) {
						return null;
					}
				}
				return new Candidate(new Step(this.type, this.to, List.copyOf(this.breaks), List.copyOf(this.places)), this.cost, scaffold);
			}
		}
	}
}
