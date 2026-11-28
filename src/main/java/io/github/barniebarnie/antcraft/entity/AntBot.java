package io.github.barniebarnie.antcraft.entity;

import io.github.barniebarnie.antcraft.colony.ColonyManager;
import io.github.barniebarnie.antcraft.command.AntCraftCommands;
import io.github.barniebarnie.antcraft.config.AntCraftConfig;
import io.github.barniebarnie.antcraft.item.CoreScript;
import io.github.barniebarnie.antcraft.item.RememberedBot;
import io.github.barniebarnie.antcraft.registry.ModComponents;
import io.github.barniebarnie.antcraft.registry.ModItems;
import net.minecraft.util.Prediction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import io.github.barniebarnie.antcraft.entity.navigation.PathFollower;
import io.github.barniebarnie.antcraft.profile.TickProfiler;
import io.github.barniebarnie.antcraft.registry.ModEntities;
import io.github.barniebarnie.antcraft.script.BotLog;
import io.github.barniebarnie.antcraft.script.Memory;
import io.github.barniebarnie.antcraft.script.DefaultScripts;
import io.github.barniebarnie.antcraft.script.MoveApi;
import io.github.barniebarnie.antcraft.script.ServerScripts;
import io.github.barniebarnie.antcraft.script.Pos;
import io.github.barniebarnie.antcraft.script.ScriptLibrary;
import io.github.barniebarnie.antcraft.script.PlayerLimits;
import io.github.barniebarnie.antcraft.script.ScriptRun;
import io.github.barniebarnie.antcraft.script.lang.Code;
import io.github.barniebarnie.antcraft.script.lang.Output;
import io.github.barniebarnie.antcraft.script.lang.PyDict;
import io.github.barniebarnie.antcraft.script.lang.PyNone;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.ChatFormatting;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.Difficulty;
import net.minecraft.world.food.FoodConstants;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.npc.InventoryCarrier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * A bot. Carries an inventory, picks up items and defends itself against hostile mobs. What it does is up to the script it
 * runs ({@link #runScript}); without one, or once its script ended, stopped or failed, it runs {@code idle.py} (walk home,
 * wait), whether or not it is in a colony.
 */
public class AntBot extends PathfinderMob implements InventoryCarrier {
	private static final int INVENTORY_SIZE = 27;
	/**
	 * Path scaffold stays protected while the bot is within this many blocks of it, measured flat, so a
	 * pillar the bot stands on counts as near however tall it is.
	 * ponytail: a distance stands in for "still needed"; a bot coming back over a bridge it left may have to bridge again.
	 */
	private static final int PATH_SCAFFOLD_RANGE = 8;

	private final SimpleContainer inventory = new SimpleContainer(INVENTORY_SIZE);
	private @Nullable BlockPos home;
	/** The dimension of {@link #home}: where the bot respawns. Saved; a bot saved without one has it in the dimension it loads in. */
	private @Nullable ResourceKey<Level> homeDimension;
	private @Nullable UUID colonyId;
	/** The player who placed the bot's Bot Core, or who last started a script on it; gets the script's chat. Saved. */
	private @Nullable UUID owner;
	/** The script the bot runs or ran last; a running one is saved and resumed (docs/features/scripts.md, Save and resume). */
	private @Nullable ScriptRun script;
	/**
	 * The script the bot ran itself last, with its args, once it ended, stopped or failed and {@code idle.py} took over: a
	 * core the bot is picked up into remembers it (#922). Saved.
	 */
	private @Nullable CoreScript lastRun;
	/** The running script the bot was saved with, resumed on its first tick, once the script library is loaded. */
	private ScriptRun.@Nullable Saved savedScript;
	/** {@link #idling} as saved with {@link #savedScript}. */
	private boolean savedIdling;
	/**
	 * Where {@link #savedScript}'s walks placed scaffold, with the block each held when it was saved: it resumes with only
	 * those that still hold it, so a block someone put there while the bot was unloaded is left alone (#1045).
	 */
	private List<ScaffoldLeft> savedPlaced = List.of();
	/**
	 * Whether {@link #script} is the {@code idle.py} that {@link #idleIfDone} started: then the bot holds its chunks loaded
	 * only while it walks (docs/features/scripts.md, Chunk loading).
	 */
	private boolean idling;
	/** The source of {@link #script} when it came from the script library, so a reload can tell whether it changed. */
	private @Nullable String scriptSource;
	/** The compiled code of {@link #script}, so it can start again from the top when the bot respawns. */
	private @Nullable Code scriptCode;
	/** How often the bot has died ({@code deaths()} in a script). Saved. */
	private int deaths;
	/** Where the bot last died ({@code last_death()} in a script), or null if it never died. Saved. */
	private @Nullable GlobalPos lastDeath;
	/** The scripts' {@code memory}: outlives each script run, and is saved. */
	private PyDict memory = Memory.create();
	private final BotLog log = new BotLog();
	/** What the bot said last, shown above it for a while. */
	private final SayBubble sayBubble = new SayBubble(this);
	/** What keeps the bot out of danger whatever its script does; see {@link Reflexes}. */
	private final Reflexes reflexes = new Reflexes(this);
	/** How many ways off its kite goal planned, for {@link #getKitePlans}. */
	int kitePlans;
	/** What the script's move actions walk with; made when a script first moves. */
	private MoveApi.@Nullable Body body;
	/** Until which {@link #tickCount} currents leave the bot alone; see {@link #holdAgainstCurrent()}. Not saved. */
	private int holdAgainstCurrentUntil = -1;
	/**
	 * Every block the bot placed while following a path, which other bots leave alone until the bot
	 * has moved on (see {@link #PATH_SCAFFOLD_RANGE}). Not saved: after loading they are left standing, unprotected.
	 */
	private final Set<BlockPos> pathScaffold = new HashSet<>();
	private final Map<BlockPos, Long> opened = new HashMap<>();
	/**
	 * The scaffold of builds that ended before taking it down (cancelled), by the build ({@code build(...)} as it was
	 * called), for the next build to take down. Saved; what of it is in reach is taken down at {@link #buildScaffoldUntil}.
	 */
	private final Map<String, Set<BlockPos>> buildScaffold = new HashMap<>();
	/** How long, in ticks, the bot keeps the scaffold a build left before it takes down what it can reach: five minutes. */
	public static final int BUILD_SCAFFOLD_TICKS = 6000;
	/** The {@link #tickCount} at which the bot takes down what of {@link #buildScaffold} is in its reach. Saved as the ticks left. */
	private int buildScaffoldUntil;
	/** The game time the bot last worked on a build; see {@link #noteBuilding()}. Not saved. */
	private long lastBuilt;
	/** The nether portals the bot went through, both ends, newest first ({@link MoveApi#remember}). Saved. */
	private List<Pos> portals = List.of();
	/**
	 * Where the walks of the script the bot died running placed scaffold that still stands, which the run it respawns with
	 * gets from {@code placed_scaffold()} to take back (#679), with the block each held then: the run gets back only those
	 * that still hold it, so a block someone put there while the bot waited is left alone (#1038). Saved, as the bot waits
	 * to respawn.
	 * ponytail: the same block mined and put back while it waits counts as unchanged.
	 */
	private List<ScaffoldLeft> scaffoldLeft = List.of();

	/**
	 * A block of {@link #scaffoldLeft} or {@link #savedPlaced}: where, and the block there when the bot died or was saved.
	 */
	private record ScaffoldLeft(GlobalPos pos, BlockState block) {
		static final Codec<ScaffoldLeft> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			GlobalPos.CODEC.fieldOf("Pos").forGetter(ScaffoldLeft::pos),
			BlockState.CODEC.fieldOf("Block").forGetter(ScaffoldLeft::block)).apply(instance, ScaffoldLeft::new));

		/** The block at {@code pos} now, or null where its dimension is gone. */
		static @Nullable BlockState at(MinecraftServer server, GlobalPos pos) {
			ServerLevel level = server.getLevel(pos.dimension());
			return level == null ? null : level.getBlockState(pos.pos());
		}

		/** {@code positions} with the block at each now, leaving out those whose dimension is gone. */
		static List<ScaffoldLeft> of(MinecraftServer server, List<Pos> positions) {
			return globalPositions(positions.stream().filter(pos -> pos.dimension() != null).toList()).stream()
				.map(pos -> new ScaffoldLeft(pos, at(server, pos))).filter(left -> left.block() != null).toList();
		}

		/** The positions of {@code left} that still hold their block: another block put there since is not the bot's. */
		static List<Pos> standing(MinecraftServer server, List<ScaffoldLeft> left) {
			return positions(left.stream().filter(at -> at.block().equals(at(server, at.pos()))).map(ScaffoldLeft::pos).toList());
		}
	}
	/** Whether the bot came through a nether portal and has yet to remember where it came out, on its first tick. Not saved. */
	private boolean arriving;
	/** The bot's food, saturation and exhaustion, a player's (#702, docs/features/bots.md, Hunger). Saved; full again on respawn. */
	private BotFood food = new BotFood();

	public AntBot(EntityType<? extends AntBot> type, Level level) {
		super(type, level);
		this.setCanPickUpLoot(true);
		// Always drop what is in hand, as the rest of the inventory, when it dies.
		this.setGuaranteedDrop(EquipmentSlot.MAINHAND);
	}

	public static AttributeSupplier.Builder createAttributes() {
		return Mob.createMobAttributes()
			.add(Attributes.MAX_HEALTH, 20.0)
			.add(Attributes.MOVEMENT_SPEED, 0.3)
			.add(Attributes.ATTACK_DAMAGE, 1.0)
			.add(Attributes.FOLLOW_RANGE, 32.0);
	}

	public static int countIn(ServerLevel level) {
		return level.getEntities(ModEntities.ANT_BOT, AntBot::isAlive).size();
	}

	/**
	 * The entities of {@code type} in {@code box} that pass {@code test}: what the bot sees of them, its entities(), its
	 * goals and its reflexes alike. In game tests only those in its test's area (EntityAreaMixin, #742, #899, #907).
	 */
	public <T extends Entity> List<T> entitiesNear(Class<T> type, AABB box, Predicate<? super T> test) {
		return this.level().getEntitiesOfClass(type, box, test);
	}

	/**
	 * Vanilla's ground navigation, which also plans while the bot falls a short way, as just spawned or mid-jump, from
	 * the block it lands on: vanilla plans only on the ground, so a bot spawned with a creeper's fuse lit beside it got no
	 * path for its first ticks (#901). Following a path in the air stays vanilla's.
	 */
	@Override
	protected PathNavigation createNavigation(Level level) {
		return new GroundPathNavigation(this, level) {
			private boolean planning;

			@Override
			protected @Nullable Path createPath(Set<BlockPos> targets, int regionOffset, boolean offsetUpward, int reachRange, float followRange) {
				this.planning = true;
				try {
					return super.createPath(targets, regionOffset, offsetUpward, reachRange, followRange);
				} finally {
					this.planning = false;
				}
			}

			@Override
			protected boolean canUpdatePath() {
				return super.canUpdatePath() || this.planning && AntBot.this.landsWithin(PathFollower.MAX_DROP);
			}
		};
	}

	/** Whether a block to stand on, or a fluid, is within {@code drop} blocks under the bot's feet. */
	private boolean landsWithin(int drop) {
		BlockPos feet = this.blockPosition();
		for (int down = 0; down <= drop; down++) {
			BlockPos below = feet.below(down + 1);
			BlockState state = this.level().getBlockState(below);
			if (!state.getCollisionShape(this.level(), below).isEmpty() || !state.getFluidState().isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/** Whether the bot can back {@code dir} straight: no wall there, nor a drop (#964). */
	private boolean room(Vec3 dir) {
		return this.level().noCollision(this, this.getBoundingBox().move(dir))
			&& this.getNavigation().isStableDestination(BlockPos.containing(this.position().add(dir)));
	}

	@Override
	protected void registerGoals() {
		this.goalSelector.addGoal(0, new FloatGoal(this));
		// Before the melee goal, which fights a creeper only while its fuse is out (#706).
		KiteGoal kite = new KiteGoal(this);
		this.goalSelector.addGoal(1, kite);
		// Before the melee goal: a hostile mob is safer shot than struck or kited, where the bot carries a bow and arrows (#724, #734).
		this.goalSelector.addGoal(2, new ShootGoal(this));
		// Holds back from a creeper, outside where its fuse lights, while the weapon cools after another blow: walked up, it
		// lit the fuse with no blow ready (#949). It stands within a block beyond HOLD_BACK and backs straight away inside
		// it, as a creeper walking at it would otherwise light anyway (#955). With a wall or a drop right behind it, it walks
		// the way off the kite goal plans from a lit creeper instead, such as along the wall (#964).
		this.goalSelector.addGoal(3, new MeleeAttackGoal(this, 1.2, true) {
			private boolean held;
			private @Nullable Path backOff;
			private final Replan replan = new Replan();

			@Override
			public void tick() {
				LivingEntity target = AntBot.this.getTarget();
				double distance = target == null ? Double.MAX_VALUE : AntBot.this.distanceTo(target);
				if (target instanceof Creeper creeper && !BotHands.weaponReady(AntBot.this) && distance <= KiteGoal.HOLD_BACK + 1) {
					this.held = true;
					AntBot.this.getLookControl().setLookAt(target);
					Vec3 away = AntBot.this.position().subtract(target.position()).horizontal().normalize();
					boolean room = AntBot.this.room(away);
					if (distance < KiteGoal.HOLD_BACK && room) {
						// Straight away, no path, so near.
						this.backOff = null;
						AntBot.this.getNavigation().stop();
						Vec3 to = AntBot.this.position().add(away.scale(2));
						AntBot.this.getMoveControl().setWantedPosition(to.x, AntBot.this.getY(), to.z, 1.2);
					} else if (!room && (this.backOff == null || AntBot.this.getNavigation().isDone()) && this.replan.due(AntBot.this, creeper)) {
						// Already from a block beyond HOLD_BACK, as a way to the side starts slower than straight away. Planned
						// again ever less often where it found no way off, as the kite goal does (#759, #975).
						this.backOff = kite.away(creeper);
						if (this.backOff != null) {
							this.replan.reset();
							AntBot.this.getNavigation().moveTo(this.backOff, 1.2);
						} else {
							this.replan.failed(AntBot.this, creeper);
						}
					} else if (this.backOff == null) {
						AntBot.this.getNavigation().stop();
					}
					return;
				}
				this.backOff = null;
				this.replan.reset();
				// The goal's own path waits for its next recalculation, up to a few ticks off.
				if (this.held && target != null) {
					AntBot.this.getNavigation().moveTo(target, 1.2);
				}
				this.held = false;
				super.tick();
			}
		});
		this.goalSelector.addGoal(6, new LookAtPlayerGoal(this, Player.class, 8.0F));
		this.goalSelector.addGoal(7, new RandomLookAroundGoal(this));
		this.targetSelector.addGoal(1, new HurtByTargetGoal(this, Player.class, AntBot.class));
		// A hurt bot running a script of its own starts no fight: the script decides, such as to retreat home and heal
		// (jobs.guard), and a mob that hurts it is still fought back (HurtByTargetGoal) (#718). Nor does it take on a
		// creeper with its fuse lit, such as one it kited out of the kite goal's range: the melee goal would walk it back
		// into the blast (#733). Nor a neutral mob, one of leftAlone: an enderman, which arrows do not hit, a
		// zombified piglin or piglin, which a blow turns on the bot with their kin, the warden or the wither; it fights
		// one only once hurt by it (#750).
		this.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Monster.class, true,
			(target, level) -> !(target instanceof Creeper creeper && KiteGoal.lit(creeper)) && !leftAlone(target)) {
			@Override
			public boolean canUse() {
				return !this.startsNoFight() && super.canUse();
			}

			/**
			 * Also once running: TargetGoal sets its own target back where the mob's is null, so a target it took at full
			 * health would undo attack's letting go once hurt (#718).
			 */
			@Override
			public boolean canContinueToUse() {
				return !this.startsNoFight() && super.canContinueToUse();
			}

			/**
			 * Also at flee health, where the bot would walk at the mob only to flee it within 8 blocks, and take it again
			 * past 8, over and over, rather than heal (#908).
			 */
			private boolean startsNoFight() {
				return AntBot.this.getHealth() <= AntCraftConfig.botFleeHealth()
					|| AntBot.this.getHealth() < AntBot.this.getMaxHealth() && AntBot.this.isRunningScript() && !AntBot.this.isIdling();
			}
		});
	}

	/**
	 * Whether the bot takes on {@code mob} only once hurt by it (#750): neutral mobs, piglins, the warden and the bosses.
	 * Scripts read it as an Entity's {@code neutral}, so jobs.guard leaves the same mobs alone (#772). The ender dragon is
	 * no {@link Monster}, so the target goal never sees it, but jobs.guard does.
	 */
	public static boolean leftAlone(Entity mob) {
		return mob instanceof NeutralMob || mob instanceof Piglin || mob instanceof Warden || mob instanceof WitherBoss
			|| mob instanceof EnderDragon;
	}

	/**
	 * Bots do not push each other, so they pass in a one-wide shaft or tunnel: a bot standing idle there, such as in
	 * the corner of a landing, would otherwise push one climbing past it back for good. Other entities they push as usual.
	 */
	@Override
	protected void doPush(Entity entity) {
		if (!(entity instanceof AntBot)) {
			this.shoving = entity instanceof Animal;
			try {
				super.doPush(entity);
			} finally {
				this.shoving = false;
			}
		}
	}

	/** Set while an animal and the bot push each other apart: only the animal moves ({@link #push(Entity)}). */
	private boolean shoving;
	/** Takes the AI away while bots are not allowed, leaving a {@code setNoAi} alone. */
	private final AiGate aiGate = new AiGate();

	/**
	 * Animals do not push bots back, though bots push them (#897): chickens crowded against a pen's door, which stays
	 * shut to them while the bot walks through it (PathFollower.shutTo), could go nowhere and pushed the bot back until
	 * its goto gave up. An animal pushing the bot comes here, the bot pushing one goes through {@link #doPush}.
	 */
	@Override
	public void push(Entity entity) {
		this.shoving = entity instanceof Animal;
		try {
			super.push(entity);
		} finally {
			this.shoving = false;
		}
	}

	@Override
	public boolean isPushable() {
		return !this.shoving && super.isPushable();
	}

	@Override
	public void tick() {
		long begin = TickProfiler.SERVER.begin();
		this.botTick();
		TickProfiler.SERVER.end("bot.tick", begin);
	}

	private void botTick() {
		if (this.level() instanceof ServerLevel level) {
			// Bots on a server that has not opted in stand still instead of being deleted,
			// so enabling the mod again later restores them.
			boolean allowed = AntCraftConfig.botsAllowed(level.getServer());
			boolean noAi = this.aiGate.noAi(this.isNoAi(), allowed);
			if (noAi != this.isNoAi()) {
				this.setNoAi(noAi);
			}
			if (!this.buildScaffold.isEmpty() && this.tickCount > this.buildScaffoldUntil) {
				this.takeDownExpiredScaffold(level);
			}
			if (this.home == null) {
				this.home = this.blockPosition(); // where it was first spawned
				this.homeDimension = level.dimension();
			}
			if (this.arriving) {
				// Vanilla places the bot on the exit portal only after it made it anew (restoreFrom).
				this.arriving = false;
				this.rememberPortal(level, portalIn(this).orElse(this.blockPosition()));
			}
			this.sayBubble.tick();
			// A dead bot lies there for a second before it is gone; it does nothing meanwhile. Nor does one with no AI, by the
			// gate or a setNoAi (#977): its script holds where it is and goes on once the AI is back.
			if (!noAi && !this.isDeadOrDying()) {
				this.resumeSavedScript();
				// Before the script, which a reflex holds while it lasts.
				TickProfiler.time("bot.reflexes", () -> {
					this.reflexes.tick(level);
				});
				this.idleIfDone();
				if (this.script != null && this.script.running()) {
					ScriptRun run = this.script;
					TickProfiler.time("bot.script", () -> run.tick(PlayerLimits.budget(this.owner)));
					if (!run.running() && !this.isDeadOrDying()) {
						this.releaseJobs(); // it ended, failed or stopped itself
					}
				}
			}
			// Before the goals, which open the door ahead again this tick if the bot is still on its way through.
			PathFollower.closeBehind(this, level);
		}
		super.tick();
		this.sayBubble.follow();
		// After the move, so the ticket goes along with the bot into the next chunk before it stops ticking there.
		// An idle bot holds its chunks only while it walks (home): waiting there, it lets them unload. One with no AI holds
		// none (#983): its script waits for the AI, and if the chunk unloads meanwhile the bot is saved with it and resumes.
		ScriptRun running = this.isRunningScript() && !this.isNoAi() ? this.script : null;
		if (running != null && (!this.idling || running.walking()) && AntCraftConfig.botsLoadChunks()) {
			BotChunks.keep(this);
		}
		if (this.level() instanceof ServerLevel level && !this.isNoAi() && !this.isDeadOrDying() && AntCraftConfig.botHunger()) {
			long food = TickProfiler.SERVER.begin();
			this.tickFood(level);
			TickProfiler.SERVER.end("bot.food", food);
		}
		BlockPos feet = this.blockPosition();
		this.pathScaffold.removeIf(pos -> Math.max(Math.abs(pos.getX() - feet.getX()), Math.abs(pos.getZ() - feet.getZ())) > PATH_SCAFFOLD_RANGE);
	}

	/**
	 * A tick of the bot's hunger, a player's (#702): swimming and the hunger effect add exhaustion as they do for a player
	 * (walking costs a player none), the Saturation effect feeds it and peaceful regenerates it as a player (#730), then
	 * {@link BotFood#tick} heals or starves the bot.
	 */
	private void tickFood(ServerLevel level) {
		if (this.isInWater()) {
			double dx = this.getX() - this.xo, dy = this.getY() - this.yo, dz = this.getZ() - this.zo;
			this.exhaust(FoodConstants.EXHAUSTION_SWIM * (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
		}
		MobEffectInstance hunger = this.getEffect(MobEffects.HUNGER);
		if (hunger != null) {
			this.exhaust(0.005F * (hunger.getAmplifier() + 1)); // HungerMobEffect, which feeds only players
		}
		MobEffectInstance saturation = this.getEffect(MobEffects.SATURATION);
		if (saturation != null) {
			this.food.saturate(saturation.getAmplifier()); // SaturationMobEffect, likewise (#730)
		}
		boolean regeneration = level.getGameRules().get(GameRules.NATURAL_HEALTH_REGENERATION);
		if (regeneration && level.getDifficulty() == Difficulty.PEACEFUL) {
			float heal = this.food.peaceful(this.tickCount, this.getHealth(), this.getMaxHealth());
			if (heal > 0) {
				this.heal(heal);
			}
		}
		float change = this.food.tick(this.getHealth(), this.getMaxHealth(), regeneration, level.getDifficulty());
		if (change > 0) {
			this.heal(change);
		} else if (change < 0) {
			this.hurtServer(level, this.damageSources().starve(), 1);
		}
	}

	public BotFood getFood() {
		return this.food;
	}

	/** Adds exhaustion, as {@code Player.causeFoodExhaustion}; none with {@code botHunger} off. */
	public void exhaust(float amount) {
		if (AntCraftConfig.botHunger()) {
			this.food.exhaust(amount);
		}
	}

	/** A jump costs a player's exhaustion for one. */
	@Override
	public void jumpFromGround() {
		super.jumpFromGround();
		this.exhaust(FoodConstants.EXHAUSTION_JUMP);
	}

	/** Damage taken costs the exhaustion of its kind, as a player's. */
	@Override
	protected void actuallyHurt(ServerLevel level, DamageSource source, float amount) {
		super.actuallyHurt(level, source, amount);
		if (amount > 0 && !this.isInvulnerableTo(level, source)) {
			this.exhaust(source.getFoodExhaustion());
		}
	}

	/**
	 * Swims against the current this tick and the next: flowing water does not push the bot while it follows a
	 * path through it. A mob's swim stroke is weaker than a current, which would otherwise wash it into a corner.
	 */
	public void holdAgainstCurrent() {
		this.holdAgainstCurrentUntil = this.tickCount + 1;
	}

	@Override
	public boolean isPushedByFluid() {
		return super.isPushedByFluid() && this.tickCount > this.holdAgainstCurrentUntil;
	}

	/** After the goals and the navigation, so a reflex's move wins over theirs. */
	@Override
	protected void customServerAiStep(ServerLevel level) {
		super.customServerAiStep(level);
		this.reflexes.move();
	}

	/**
	 * Asks the bot to step out of {@code spots}, where another bot builds: its reflexes (see {@link Reflexes}) take it
	 * out of them for a second, ending its script's current action with {@code interrupted} if it stands in them. An
	 * idle bot keeps off them while {@code building} holds.
	 */
	public void makeWay(Set<BlockPos> spots, BooleanSupplier building) {
		this.reflexes.makeWay(spots, building);
	}

	/** How many times its reflexes made way for another bot's build (see {@link Reflexes}), for the game tests. */
	public int getWaysMade() {
		return this.reflexes.waysMade();
	}

	/** Its reflexes, which the kite goal asks whether it may move the bot (#725). */
	Reflexes reflexes() {
		return this.reflexes;
	}

	/** How many ways off from a lit creeper its kite goal planned (see {@link KiteGoal}), for the game tests (#759). */
	public int getKitePlans() {
		return this.kitePlans;
	}

	/** How many flights from a hostile mob its reflexes planned (see {@link Reflexes}), for the game tests. */
	public int getFlightPlans() {
		return this.reflexes.flightPlans();
	}

	/**
	 * A weapon put in the hand this tick counts, as for a player: the game only applies a held item's attribute modifiers
	 * on the bot's next tick, so every blow brings them up to date first: {@link BotHands#strike} (#425) and the melee
	 * goal's, which strikes on the tick {@link #setTarget} takes the weapon out (#427).
	 */
	@Override
	public boolean doHurtTarget(ServerLevel level, Entity target) {
		this.detectEquipmentUpdates();
		boolean hit = super.doHurtTarget(level, target);
		if (hit) {
			this.exhaust(FoodConstants.EXHAUSTION_ATTACK);
		}
		return hit;
	}

	/**
	 * A bot fleeing a hostile mob (see {@link Reflexes}) takes on no target, nor one shooting from range ({@code shoot}),
	 * whose melee goal would run at the mob and swap the bow for a sword (#707).
	 */
	@Override
	public void setTarget(@Nullable LivingEntity target) {
		if (target != null && (this.reflexes.fleeing() || this.script != null && this.script.aiming())) {
			return;
		}
		if (target != null && target != this.getTarget()) {
			Tools.equipBestWeapon(this);
		}
		super.setTarget(target);
	}

	/**
	 * Doors and fence gates the bot opened on its way, each with the game time a path step last walked through it, to
	 * shut again once the bot is through and clear of them (see {@link PathFollower#closeBehind}). Callers change it in place.
	 */
	public Map<BlockPos, Long> getOpened() {
		return this.opened;
	}

	/**
	 * Records a block placed while following a path, so other bots leave it alone while this bot is near it, and for the
	 * running script's {@code placed_scaffold()} (#533).
	 */
	public void addPathScaffold(BlockPos pos) {
		this.pathScaffold.add(pos.immutable());
		ScriptRun running = this.isRunningScript() ? this.script : null;
		if (running != null) {
			running.notePlaced(new Pos(pos.getX(), pos.getY(), pos.getZ(), this.level().dimension().identifier().toString()));
		}
	}

	/**
	 * Leaves {@code scaffold}, put up by {@code build} and not taken down, for the next build ({@link #takeBuildScaffold})
	 * in the next {@link #BUILD_SCAFFOLD_TICKS} ticks.
	 */
	public void leaveBuildScaffold(String build, Set<BlockPos> scaffold) {
		if (!scaffold.isEmpty()) {
			this.buildScaffold.computeIfAbsent(build, key -> new HashSet<>()).addAll(scaffold);
			this.buildScaffoldUntil = this.tickCount + BUILD_SCAFFOLD_TICKS;
		}
	}

	/** The scaffold builds left ({@link #leaveBuildScaffold}), which the caller now takes down; none left after. */
	public Set<BlockPos> takeBuildScaffold() {
		Set<BlockPos> scaffold = new HashSet<>();
		this.buildScaffold.values().forEach(scaffold::addAll);
		this.buildScaffold.clear();
		return scaffold;
	}

	/**
	 * Takes the scaffold no build came by to take down ({@link #BUILD_SCAFFOLD_TICKS}) down: the blocks in the bot's reach
	 * that are still scaffold go at once, into its inventory. The rest it keeps for its next build, wherever that is, to
	 * walk to and take down ({@link #takeBuildScaffold}), and looks again in {@link #BUILD_SCAFFOLD_TICKS}.
	 */
	// ponytail: no walking off to it outside a build: only builds leave scaffold, so the bot is a builder and builds again.
	private void takeDownExpiredScaffold(ServerLevel level) {
		for (Set<BlockPos> scaffold : this.buildScaffold.values()) {
			scaffold.removeIf(pos -> {
				BlockState state = level.getBlockState(pos);
				if (!state.getBlock().asItem().getDefaultInstance().is(PathFollower.FAST_SCAFFOLD_BLOCKS)) {
					return true;
				}
				if (this.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) > MoveApi.REACH * MoveApi.REACH) {
					return false;
				}
				for (ItemStack drop : Block.getDrops(state, level, pos, null)) {
					ItemStack rest = this.getInventory().addItem(drop);
					if (!rest.isEmpty()) {
						Block.popResource(level, pos, rest);
					}
				}
				level.destroyBlock(pos, false, this);
				return true;
			});
		}
		this.buildScaffold.values().removeIf(Set::isEmpty);
		this.buildScaffoldUntil = this.tickCount + BUILD_SCAFFOLD_TICKS;
	}

	/** Notes that the bot works on a build this tick: the bots it asked to make way keep off a while after ({@link #getLastBuilt}). */
	public void noteBuilding() {
		this.lastBuilt = this.level().getGameTime();
	}

	/** Whether the bot holds a job of {@code kind} it took off its colony's job board. */
	public boolean holdsJob(String kind) {
		return this.getColony().map(found -> found.colony().jobs().jobs(kind).stream()
			.anyMatch(job -> job.taker().filter(this.getUUID()::equals).isPresent())).orElse(false);
	}

	/** Whether the bot holds job {@code id}, taken off its colony's job board. */
	public boolean holdsJob(long id) {
		return this.getColony().map(found -> found.colony().jobs().jobs(null).stream()
			.anyMatch(job -> job.id() == id && job.taker().filter(this.getUUID()::equals).isPresent())).orElse(false);
	}

	/** The game time the bot last worked on a build ({@link #noteBuilding}). */
	public long getLastBuilt() {
		return this.lastBuilt;
	}

	/** Blocks other bots must not break: path scaffold this bot is still near. */
	public Set<BlockPos> getProtectedScaffold() {
		return Set.copyOf(this.pathScaffold);
	}

	/** The bot's home ({@code home()} in a script): where it was first spawned, until a script sets it ({@code set_home}). */
	public @Nullable BlockPos getHome() {
		return this.home;
	}

	/** The home a script sees: {@link #getHome()}, or where the bot stands before its first tick has set it. */
	public BlockPos getScriptHome() {
		return this.home != null ? this.home : this.blockPosition();
	}

	/** The dimension of the bot's home: where it was set, or where the bot is before it has one. */
	public ResourceKey<Level> getHomeDimension() {
		return this.homeDimension != null ? this.homeDimension : this.level().dimension();
	}

	/** Sets the bot's home in the dimension the bot is in. */
	public void setHome(@Nullable BlockPos home) {
		this.setHome(home, this.level().dimension());
	}

	/** Sets the bot's home in {@code dimension}. */
	public void setHome(@Nullable BlockPos home, ResourceKey<Level> dimension) {
		this.home = home;
		this.homeDimension = dimension;
	}

	public @Nullable UUID getColonyId() {
		return this.colonyId;
	}

	/** The bot's colony, with the level of its core, which can be another dimension than the bot's (#353). */
	public Optional<ColonyManager.Found> getColony() {
		return this.level() instanceof ServerLevel level ? ColonyManager.find(level.getServer(), this.colonyId) : Optional.empty();
	}

	/** Set through {@link ColonyManager#join} and {@link ColonyManager#leave}, which also keep the member list in sync. */
	public void setColonyId(@Nullable UUID colonyId) {
		this.colonyId = colonyId;
	}

	public @Nullable UUID getOwner() {
		return this.owner;
	}

	public void setOwner(@Nullable UUID owner) {
		this.owner = owner;
	}

	/** Starts {@code script} from the script library, replacing the script the bot runs; it must compile. */
	public void runScript(ScriptLibrary.Script script, List<String> args) {
		this.runScript(script.name(), Objects.requireNonNull(script.code(), script.name() + " does not compile"), args);
		this.scriptSource = script.source();
	}

	/**
	 * Starts the compiled script {@code code} under {@code name}, replacing the script the bot runs; its first instructions
	 * run next tick. It imports its modules from the server's script library.
	 */
	public void runScript(String name, Code code, List<String> args) {
		this.stopScript();
		this.log.add(this.level().getGameTime(), Output.Level.INFO, "run " + name + (args.isEmpty() ? "" : " " + String.join(" ", args)));
		this.script = new ScriptRun(name, code, args, new ScriptHost(), this.log, this.memory, ServerScripts.library());
		this.scriptCode = code;
		this.scriptSource = null;
		this.idling = false;
		this.savedScript = null; // a script started now replaces one the bot was saved running
	}

	/**
	 * Starts {@code idle.py} when the bot runs no script: it never ran one, or the one it ran ended, stopped or failed
	 * (docs/features/death.md, Idle, home and death). Not after {@code idle.py} itself ended, so a broken one is not started
	 * over and over.
	 */
	private void idleIfDone() {
		if (this.script == null || (!this.script.running() && !this.script.name().equals(DefaultScripts.IDLE))) {
			if (this.script != null && !this.idling) {
				this.lastRun = new CoreScript(this.script.name(), this.script.args());
			}
			ServerScripts.idle().ifPresent(idle -> {
				this.runScript(idle, List.of());
				this.idling = true;
			});
		}
	}

	/** Resumes the script the bot was saved running, if any; one that is gone from the library is not, with a log line. */
	private void resumeSavedScript() {
		ScriptRun.Saved saved = this.savedScript;
		if (saved == null) {
			return;
		}
		Optional<ScriptLibrary.Script> found = saved.name().equals(DefaultScripts.IDLE) ? ServerScripts.idle()
			: ServerScripts.library().get(saved.name()).filter(script -> script.code() != null);
		if (found.isEmpty()) {
			this.savedScript = null;
			this.log.add(this.level().getGameTime(), Output.Level.WARN, saved.name() + " is gone or does not compile: not resumed");
			return;
		}
		this.resumeSavedScript(found.get().code(), found.get().source());
	}

	/** Resumes the script the bot was saved running, compiled to {@code code}. */
	private void resumeSavedScript(Code code, @Nullable String source) {
		// Only what is still the block it placed: another block put there while it was unloaded is not its own (#1045).
		ScriptRun.Saved saved = Objects.requireNonNull(this.savedScript).withPlaced(ScaffoldLeft.standing(this.level().getServer(), this.savedPlaced));
		this.savedScript = null;
		this.savedPlaced = List.of();
		this.script = ScriptRun.resume(saved, code, new ScriptHost(), this.log, this.memory, ServerScripts.library());
		this.memory = this.script.memory();
		this.scriptCode = code;
		this.scriptSource = source;
		this.idling = this.savedIdling;
	}

	/**
	 * Going through a portal, vanilla makes the bot anew in the other dimension from {@code old}'s save; the new bot goes on
	 * with the script the old one ran, at once and with its code, so one not from the script library goes on too.
	 */
	@Override
	public void restoreFrom(Entity old) {
		super.restoreFrom(old);
		// Only through a nether portal, not a command's teleport or an end portal.
		portalIn(old).ifPresent(entry -> {
			this.rememberPortal(old.level(), entry);
			this.arriving = true;
		});
		if (old instanceof AntBot from && this.savedScript != null && from.scriptCode != null) {
			this.resumeSavedScript(from.scriptCode, from.scriptSource);
		}
	}

	/** Stops the script the bot runs, if any, and gives back the colony jobs it took (#368). */
	public void stopScript() {
		if (this.stopScriptKeepingJobs()) {
			this.releaseJobs();
		}
	}

	/** Stops the script the bot runs, if any; whether it ran one. A bot that dies keeps its jobs, to see them again once back. */
	private boolean stopScriptKeepingJobs() {
		if (this.script != null && this.script.running()) {
			this.script.stop();
			this.log.add(this.level().getGameTime(), Output.Level.INFO, "stopped " + this.script.name());
			return true;
		}
		return false;
	}

	/** Gives back the jobs the bot took from its colony's job board, as when its script ended, failed or was stopped. */
	private void releaseJobs() {
		this.getColony().ifPresent(found -> found.colony().jobs().release(this.getUUID()::equals));
	}

	/**
	 * Whether the bot runs the {@code idle.py} it fell back to without a script of its own: it then keeps its chunks loaded
	 * only while it walks.
	 */
	public boolean isIdling() {
		return this.idling && this.isRunningScript();
	}

	/** Whether the bot runs a script. */
	public boolean isRunningScript() {
		return this.script != null && this.script.running();
	}

	/** The script the bot runs or ran last, or null. */
	public @Nullable ScriptRun getScript() {
		return this.script;
	}

	/** The library source of {@link #getScript()}, or null for a script that did not come from the library. */
	public @Nullable String getScriptSource() {
		return this.scriptSource;
	}

	/** Reports a script error outside a running script, such as a compile error: to the log and the owner's chat. */
	public void reportError(String message) {
		this.log.add(this.level().getGameTime(), Output.Level.ERROR, message);
		new ScriptHost().chat(Output.Level.ERROR, message);
	}

	/** What the script's move actions walk with: the bot's path follower, chunks and home. */
	public MoveApi.Body getBody() {
		if (this.body == null) {
			this.body = new BotBody(this);
		}
		return this.body;
	}

	/** Puts {@code body} in place of {@link #getBody()}, as game tests do to stand in for parts of it. */
	public void setBody(MoveApi.Body body) {
		this.body = body;
	}

	/** The nether portals the bot went through ({@code portals()} in a script). */
	public List<Pos> getPortals() {
		return this.portals;
	}

	/** Sets the nether portals the bot remembers, newest first, each with its dimension. */
	public void setPortals(List<Pos> portals) {
		this.portals = List.copyOf(portals);
	}

	/** Forgets the portals remembered as the same portal as {@code portal} in the bot's dimension: one found gone ({@code travel}). */
	public void forgetPortal(Pos portal) {
		this.portals = MoveApi.forget(this.portals, portal, this.level().dimension().identifier().toString());
	}

	/**
	 * A nether portal block {@code entity} overlaps, if any: a bot is in the portal it goes through, and on the one it comes
	 * out of, though the block at its feet may be the one beside.
	 */
	private static Optional<BlockPos> portalIn(Entity entity) {
		return BlockPos.betweenClosedStream(entity.getBoundingBox()).filter(at -> entity.level().getBlockState(at).is(Blocks.NETHER_PORTAL))
			.findFirst().map(BlockPos::immutable);
	}

	private void rememberPortal(Level level, BlockPos at) {
		this.portals = MoveApi.remember(this.portals, new Pos(at.getX(), at.getY(), at.getZ()).in(level.dimension().identifier().toString()));
	}

	public BotLog getLog() {
		return this.log;
	}

	/** The scripts' {@code memory}. */
	public PyDict getMemory() {
		return this.memory;
	}

	/** Replaces the scripts' {@code memory}, such as with what a picked-up bot's core remembers; before any script runs. */
	public void setMemory(PyDict memory) {
		this.memory = memory;
	}

	/** How often the bot has died. */
	public int getDeaths() {
		return this.deaths;
	}

	/** Where the bot last died, or null if it never died. */
	public @Nullable GlobalPos getLastDeath() {
		return this.lastDeath;
	}

	/** Sends {@code message} to the bot's owner, if online. */
	private void tellOwner(Component message) {
		if (this.owner != null && this.level() instanceof ServerLevel level) {
			ServerPlayer player = level.getServer().getPlayerList().getPlayer(this.owner);
			if (player != null) {
				player.sendSystemMessage(message);
			}
		}
	}

	/** What a script sees of this bot. */
	private final class ScriptHost implements ScriptRun.Host {
		@Override
		public boolean reflex() {
			return AntBot.this.reflexes.active();
		}

		@Override
		public MoveApi.Body body() {
			return AntBot.this.getBody();
		}

		@Override
		public long gameTime() {
			return AntBot.this.level().getGameTime();
		}

		@Override
		public @Nullable Entity entity(UUID uuid) {
			return AntBot.this.level() instanceof ServerLevel level ? level.getEntity(uuid) : null;
		}

		@Override
		public Pos pos() {
			BlockPos feet = AntBot.this.blockPosition();
			return new Pos(feet.getX(), feet.getY(), feet.getZ(), AntBot.this.level().dimension().identifier().toString());
		}

		@Override
		public Output.Level chatLevel() {
			return AntCraftConfig.scriptChatLevel();
		}

		@Override
		public void chat(Output.Level level, String line) {
			ChatFormatting color = switch (level) {
				case DEBUG, INFO -> ChatFormatting.GRAY;
				case WARN -> ChatFormatting.YELLOW;
				case ERROR -> ChatFormatting.RED;
				case PRINT -> ChatFormatting.WHITE;
			};
			AntBot.this.tellOwner(Component.literal("[" + AntBot.this.getName().getString() + "] " + line).withStyle(color));
		}

		@Override
		public void say(String text) {
			AntBot.this.tellOwner(Component.literal("<" + AntBot.this.getName().getString() + "> " + text));
			AntBot.this.sayBubble.show(text);
		}

		@Override
		public AntBot bot() {
			return AntBot.this;
		}

		@Override
		public Object colonyMemory() {
			return AntBot.this.getColony().<Object>map(found -> found.colony().memory()).orElse(PyNone.NONE);
		}
	}

	/**
	 * Drops what the bot carries, tells its log and owner where and how it died, and with {@code botRespawn} on lets it wait
	 * to come back at its home ({@link BotRespawns}), running the script it ran again from the top.
	 */
	@Override
	public void die(DamageSource source) {
		boolean dying = !this.isRemoved() && !this.dead;
		Component how = this.getCombatTracker().getDeathMessage();
		super.die(source);
		if (!dying || !(this.level() instanceof ServerLevel level)) {
			return;
		}
		OptionalLong respawnTime = BotRespawns.respawnTime(AntCraftConfig.values(), level.getGameTime());
		// A bot that comes back stays a member, and respawns one (#353); one that does not leaves its colony.
		if (respawnTime.isEmpty()) {
			ColonyManager.get(level).leave(this);
		}
		this.deaths++;
		BlockPos at = this.blockPosition();
		this.lastDeath = GlobalPos.of(level.dimension(), at);
		String line = "died at " + at.getX() + ", " + at.getY() + ", " + at.getZ() + ": " + how.getString();
		this.log.add(level.getGameTime(), Output.Level.WARN, line);
		this.tellOwner(Component.literal("[" + this.getName().getString() + "] " + line).withStyle(ChatFormatting.RED));
		// A bot that dies before it resumed the script it was saved running comes back running that one, from the top.
		this.resumeSavedScript();
		// The script it ran itself, not the idle.py it fell back to, which it runs anyway once back. Not lastRun: a script
		// that had already finished is not run again after a death, only after a pickup (docs/features/death.md, Death; #929).
		ScriptRun last = this.idling ? null : this.script;
		boolean library = this.scriptSource != null;
		Code code = this.scriptCode;
		this.scaffoldLeft = last == null ? List.of() : ScaffoldLeft.of(level.getServer(), last.peekPlaced());
		this.stopScriptKeepingJobs();
		respawnTime.ifPresent(time -> {
			TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
			this.saveWithoutId(output);
			// Waits in its home's dimension, which may not be the one it died in.
			ServerLevel homeLevel = Objects.requireNonNullElse(level.getServer().getLevel(this.getHomeDimension()), level);
			BotRespawns.get(homeLevel).add(new BotRespawns.Pending(this.getUUID(), this.getScriptHome(), time, output.buildResult(),
				Optional.ofNullable(last).map(ScriptRun::name), last != null ? last.args() : List.of(), library, last != null ? code : null));
		});
	}

	/**
	 * Where a bot at {@code home} stands, respawning there or going home (home() in a script): the home itself when a bot can
	 * stand in it, with nothing higher than a slab there and its head clear, else the nearest spot within 3 blocks with feet
	 * and head clear and a floor, else the first such spot up the home's column, on the ground over a home buried deeper
	 * (#696, #711, docs/features/death.md). Only loaded blocks.
	 */
	static BlockPos freeSpotNear(ServerLevel level, BlockPos home) {
		if (level.isLoaded(home) && clear(level, home.above())) {
			VoxelShape feet = level.getBlockState(home).getCollisionShape(level, home);
			if (feet.isEmpty() || feet.max(Direction.Axis.Y) <= 0.5) {
				return home;
			}
		}
		for (BlockPos pos : BlockPos.withinManhattan(home, 3)) { // nearest first
			if (clear(level, pos) && clear(level, pos.above())
				&& level.isLoaded(pos.below()) && !level.getBlockState(pos.below()).getCollisionShape(level, pos.below()).isEmpty()) {
				return pos.immutable();
			}
		}
		for (BlockPos pos = home.above(); level.isLoaded(pos) && pos.getY() < level.getMaxY(); pos = pos.above()) {
			if (clear(level, pos) && clear(level, pos.above())) {
				return pos; // over what it stood on
			}
		}
		return home;
	}

	private static boolean clear(ServerLevel level, BlockPos pos) {
		return level.isLoaded(pos) && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
	}

	/**
	 * Brings back the bot of {@code respawn} at its home, with full health, and starts the script it ran when it died again
	 * from the top: from the script library when it came from there, as it is now. Whether the bot is back, or its wait is
	 * over anyway because it cannot be made from what was saved.
	 */
	static boolean respawn(ServerLevel level, BotRespawns.Pending respawn) {
		AntBot bot = ModEntities.ANT_BOT.create(level, new EntitySpawnRequest(EntitySpawnReason.LOAD, true));
		if (bot == null) {
			ColonyManager.leave(level.getServer(), respawn.id()); // it never comes back
			return true;
		}
		bot.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), respawn.bot()));
		// It starts its script again from the top below, never where a script saved with it was.
		bot.savedScript = null;
		BlockPos home = respawn.home();
		bot.snapTo(Vec3.atBottomCenterOf(freeSpotNear(level, home)), bot.getYRot(), bot.getXRot());
		bot.setDeltaMovement(Vec3.ZERO);
		bot.resetFallDistance();
		bot.clearFire();
		bot.removeAllEffects();
		bot.setAirSupply(bot.getMaxAirSupply());
		bot.deathTime = 0;
		bot.setHealth(bot.getMaxHealth());
		bot.food = new BotFood();
		if (!level.addFreshEntity(bot)) {
			return false;
		}
		bot.log.add(level.getGameTime(), Output.Level.INFO, "respawned at home " + home.getX() + ", " + home.getY() + ", " + home.getZ());
		respawn.script().ifPresent(name -> {
			Optional<ScriptLibrary.Script> fromLibrary = respawn.library()
				? ServerScripts.library().get(name).filter(script -> script.code() != null) : Optional.empty();
			if (fromLibrary.isPresent()) {
				bot.runScript(fromLibrary.get(), respawn.args());
			} else if (respawn.code() != null) {
				bot.runScript(name, respawn.code(), respawn.args());
			} else {
				bot.log.add(level.getGameTime(), Output.Level.WARN, "cannot run " + name + " again: it is not in the script library");
			}
		});
		if (bot.isRunningScript()) {
			// Only what is still the block it placed: another block put there while it waited is not its own (#1038).
			ScaffoldLeft.standing(level.getServer(), bot.scaffoldLeft).forEach(bot.script::notePlaced);
		}
		bot.scaffoldLeft = List.of();
		return true;
	}

	/** A bot that is removed, for good or only unloaded, takes what it said with it: the text is never saved. */
	@Override
	public void remove(RemovalReason reason) {
		this.sayBubble.remove();
		if (reason == RemovalReason.DISCARDED) {
			this.releaseJobs(); // gone for good; one that died is KILLED, and keeps its jobs to respawn with
		}
		super.remove(reason);
	}

	@Override
	public SimpleContainer getInventory() {
		return this.inventory;
	}

	@Override
	public boolean wantsToPickUp(ServerLevel level, ItemStack itemStack) {
		return this.inventory.canAddItem(itemStack);
	}

	@Override
	protected void pickUpItem(ServerLevel level, ItemEntity entity) {
		// What a bot dropped on purpose (a script's drop) every bot leaves lying; pick_up still takes it (see BotHands.collect).
		if (entity.getOwner() instanceof AntBot) {
			return;
		}
		InventoryCarrier.pickUpItem(level, this, this, entity);
	}

	/**
	 * Removes the bot for good ({@code /antcraft bot remove}, #458): stops its script, drops what it carries where it
	 * stands, takes it out of its colony, which gives its jobs back, and drops any respawn it waits for, in every dimension.
	 */
	public void removeForGood(ServerLevel level) {
		this.stopScript();
		this.dropCarried(level);
		ColonyManager.get(level).leave(this);
		MinecraftServer server = level.getServer();
		server.getAllLevels().forEach(each -> BotRespawns.get(each).forget(server, this.getUUID()));
		this.discard();
	}

	/**
	 * Picks the bot up (#916; docs/features/bots.md, Picking a bot up): removes it as {@link #removeForGood} does and gives
	 * the Bot Core that remembers it, its name, the script it runs or ran last, finished, stopped or failed
	 * ({@link ModComponents#CORE_SCRIPT}, #922; none if it never ran one of its own)
	 * and its memory ({@link ModComponents#REMEMBERED_BOT}).
	 */
	public ItemStack pickUp(ServerLevel level) {
		ItemStack core = new ItemStack(ModItems.BOT_CORE);
		CoreScript last = this.script != null && !this.idling ? new CoreScript(this.script.name(), this.script.args()) : this.lastRun;
		if (last != null) {
			core.set(ModComponents.CORE_SCRIPT, last);
		}
		core.set(ModComponents.REMEMBERED_BOT, RememberedBot.remember(level.getServer(), this.getName().getString(),
			Memory.toTag(this.memory, problem -> this.log.add(level.getGameTime(), Output.Level.WARN, problem))));
		this.removeForGood(level);
		return core;
	}

	/** Sneak-using the bot with an empty hand picks it up ({@link #pickUp}), for a player who may control it. */
	@Override
	protected InteractionResult mobInteract(Player player, InteractionHand hand) {
		if (hand != InteractionHand.MAIN_HAND || !player.isSecondaryUseActive() || !player.getMainHandItem().isEmpty()) {
			return super.mobInteract(player, hand);
		}
		if (!(this.level() instanceof ServerLevel level) || !(player instanceof ServerPlayer serverPlayer)) {
			return InteractionResult.SUCCESS;
		}
		if (!AntCraftCommands.mayControl(serverPlayer.createCommandSourceStack(), this)) {
			player.sendOverlayMessage(Component.translatable("commands.antcraft.bot.not_yours", this.getName()));
			return InteractionResult.FAIL;
		}
		player.getInventory().placeItemBackInInventory(this.pickUp(level), Prediction.SERVER_ONLY);
		return InteractionResult.SUCCESS;
	}

	/** Drops everything the bot carries, like a player: its inventory and whatever it holds or wears. */
	@Override
	protected void dropCustomDeathLoot(ServerLevel level, DamageSource source, boolean killedByPlayer) {
		super.dropCustomDeathLoot(level, source, killedByPlayer);
		this.dropCarried(level);
	}

	private void dropCarried(ServerLevel level) {
		for (EquipmentSlot slot : EquipmentSlot.VALUES) {
			ItemStack stack = this.getItemBySlot(slot);
			if (!stack.isEmpty()) {
				this.spawnAtLocation(level, stack);
				this.setItemSlot(slot, ItemStack.EMPTY);
			}
		}
		for (ItemStack stack : this.inventory.removeAllItems()) {
			this.spawnAtLocation(level, stack);
		}
	}

	@Override
	public boolean requiresCustomPersistence() {
		return true;
	}

	@Override
	public boolean removeWhenFarAway(double distSqr) {
		return false;
	}

	@Override
	protected void addAdditionalSaveData(ValueOutput output) {
		super.addAdditionalSaveData(output);
		this.writeInventoryToTag(output);
		output.storeNullable("Home", BlockPos.CODEC, this.home);
		output.storeNullable("HomeDimension", Level.RESOURCE_KEY_CODEC, this.homeDimension);
		output.storeNullable("Colony", UUIDUtil.CODEC, this.colonyId);
		output.storeNullable("Owner", UUIDUtil.CODEC, this.owner);
		if (this.deaths > 0) {
			output.putInt("Deaths", this.deaths);
		}
		output.storeNullable("LastDeath", GlobalPos.CODEC, this.lastDeath);
		output.storeNullable("LastScript", CoreScript.CODEC, this.lastRun);
		this.food.save(output);
		output.putBoolean("NoAiByConfig", this.aiGate.tookAi());
		ScriptRun.Saved running = this.isRunningScript() ? this.script.save() : this.savedScript;
		// The script's saved state holds memory too, so it is saved on its own only when that does not (#341).
		if (running == null || running.vm() == null || !Memory.isPlain(this.memory)) {
			Memory.save(this.memory, output, problem -> this.log.add(this.level().getGameTime(), Output.Level.WARN, problem));
		}
		this.log.save(output);
		if (running != null) {
			running.store(output);
			output.putBoolean("ScriptIdling", this.isRunningScript() ? this.idling : this.savedIdling);
			List<ScaffoldLeft> placed = this.isRunningScript() ? ScaffoldLeft.of(this.level().getServer(), running.placed()) : this.savedPlaced;
			if (!placed.isEmpty()) {
				output.store("ScriptPlacedBlocks", ScaffoldLeft.CODEC.listOf(), placed);
			}
		}
		if (!this.scaffoldLeft.isEmpty()) {
			output.store("ScaffoldLeftBlocks", ScaffoldLeft.CODEC.listOf(), this.scaffoldLeft);
		}
		if (!this.portals.isEmpty()) {
			output.store("Portals", GlobalPos.CODEC.listOf(), globalPositions(this.portals));
		}
		if (!this.opened.isEmpty()) {
			output.store("Opened", BlockPos.CODEC.listOf(), List.copyOf(this.opened.keySet()));
		}
		if (!this.buildScaffold.isEmpty()) {
			output.store("BuildScaffold", BUILD_SCAFFOLD_CODEC, this.buildScaffold.entrySet().stream()
				.collect(Collectors.toMap(Map.Entry::getKey, entry -> List.copyOf(entry.getValue()))));
			output.putInt("BuildScaffoldTicks", this.buildScaffoldUntil - this.tickCount);
		}
	}

	/** {@code positions}, each with its dimension, as saved. */
	private static List<GlobalPos> globalPositions(List<Pos> positions) {
		return positions.stream().map(at -> GlobalPos.of(ResourceKey.create(Registries.DIMENSION, Identifier.parse(Objects.requireNonNull(at.dimension()))),
			new BlockPos((int) at.x(), (int) at.y(), (int) at.z()))).toList();
	}

	/** The positions {@link #globalPositions} saved. */
	private static List<Pos> positions(List<GlobalPos> saved) {
		return saved.stream().map(at -> new Pos(at.pos().getX(), at.pos().getY(), at.pos().getZ()).in(at.dimension().identifier().toString())).toList();
	}

	private static final Codec<Map<String, List<BlockPos>>> BUILD_SCAFFOLD_CODEC = Codec.unboundedMap(Codec.STRING, BlockPos.CODEC.listOf());

	/**
	 * Fields older versions saved and this one ignores: a role ({@code Role}, {@code RoleSetByPlayer}, {@code ScaffoldRole}),
	 * the walk target ({@code WalkTarget}), the goal-driven colony's scaffold to take down ({@code Scaffold}) and the
	 * dead run's scaffold without its blocks ({@code ScaffoldLeft}, #1038). A saved script's scaffold, its {@code placed}
	 * without {@code ScriptPlacedBlocks} (from before #1045), is not given back either.
	 */
	@Override
	protected void readAdditionalSaveData(ValueInput input) {
		super.readAdditionalSaveData(input);
		this.readInventoryFromTag(input);
		this.home = input.read("Home", BlockPos.CODEC).orElse(null);
		this.homeDimension = input.read("HomeDimension", Level.RESOURCE_KEY_CODEC).orElse(this.level().dimension());
		this.colonyId = input.read("Colony", UUIDUtil.CODEC).orElse(null);
		this.owner = input.read("Owner", UUIDUtil.CODEC).orElse(null);
		this.deaths = input.getIntOr("Deaths", 0);
		this.lastDeath = input.read("LastDeath", GlobalPos.CODEC).orElse(null);
		this.lastRun = input.read("LastScript", CoreScript.CODEC).orElse(null);
		this.food.load(input);
		// Older versions saved no flag, and only the config took a bot's AI away.
		this.aiGate.tookAi(input.getBooleanOr("NoAiByConfig", this.isNoAi()));
		this.log.load(input);
		this.savedScript = ScriptRun.Saved.read(input).orElse(null);
		this.memory = Memory.load(input, this.savedScript == null ? null : this.savedScript.vm());
		this.savedIdling = input.getBooleanOr("ScriptIdling", false);
		this.savedPlaced = input.read("ScriptPlacedBlocks", ScaffoldLeft.CODEC.listOf()).orElse(List.of());
		this.portals = positions(input.read("Portals", GlobalPos.CODEC.listOf()).orElse(List.of()));
		this.scaffoldLeft = input.read("ScaffoldLeftBlocks", ScaffoldLeft.CODEC.listOf()).orElse(List.of());
		this.opened.clear();
		// Walked through long ago, as far as a loaded bot knows: shut once it is clear of them.
		input.read("Opened", BlockPos.CODEC.listOf()).ifPresent(doors -> doors.forEach(pos -> this.opened.put(pos, Long.MIN_VALUE)));
		this.buildScaffold.clear();
		input.read("BuildScaffold", BUILD_SCAFFOLD_CODEC).ifPresent(left -> left.forEach((build, scaffold) -> this.buildScaffold.put(build, new HashSet<>(scaffold))));
		this.buildScaffoldUntil = this.tickCount + input.getIntOr("BuildScaffoldTicks", BUILD_SCAFFOLD_TICKS);
	}
}
