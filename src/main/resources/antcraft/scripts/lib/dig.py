# Getting things out of the ground, for any script: `import lib.dig`, then lib.dig.stone(8), lib.dig.ore("raw_iron", 3),
# lib.dig.stairs_to(16), lib.dig.branch(32), lib.dig.stairs_up().
# A module of the mod's default library (lib/), a skill: it assumes the bot holds a pickaxe that drops what it digs
# (lib.get makes sure of that).
#
# This is the mod's default. Change it and the mod leaves your version alone;
# delete it and the default comes back when the server starts.

import lib.find
import lib.mine
import lib.shaft
import lib.tools
from lib.result import result

COBBLESTONE = "minecraft:cobblestone"
# What mining gives cobblestone from.
STONE = ["minecraft:stone", "minecraft:cobblestone"]
# The ore blocks each raw item comes from.
ORES = {
    "coal": "#c:ores/coal",
    "raw_iron": "#c:ores/iron",
    "raw_copper": "#c:ores/copper",
    "raw_gold": "#c:ores/gold",
    "redstone": "#c:ores/redstone",
    "lapis_lazuli": "#c:ores/lapis",
    "diamond": "#c:ores/diamond",
    "emerald": "#c:ores/emerald",
}
# The height where each is most common.
BEST_Y = {"coal": 96, "raw_iron": 16, "raw_copper": 48, "raw_gold": -16, "redstone": -59, "diamond": -59, "lapis_lazuli": 0}
# The highest ore branches at (dig_y): some 8 blocks under sea level, so a bot on the surface digs down into rock for
# coal rather than branch through the dirt, air and water at its feet (#1044).
ROCK_Y = 56
FACING = {"north": (0, 0, -1), "south": (0, 0, 1), "east": (1, 0, 0), "west": (-1, 0, 0)}
CLOCKWISE = {"north": "east", "east": "south", "south": "west", "west": "north"}
# How many branches ore digs at its depth at least (rounds), and how long.
ROUNDS = 4
LENGTH = 32
# The branches of LENGTH ore digs on average at dig_y for blocks of an ore, ((blocks, branches), ...), measured in
# three real seeds (1036, 989 and 7, 640 by 640 blocks each) with scripts/ore_seed.py through branches whose walls and
# ceiling are mined as lib.mine.veins, caves and all (#1036): a branch finds 0.85 diamond, 2.66 iron, 0.81 gold, 2.10
# redstone, 0.56 lapis and 5.53 copper ore on average (copper in two seeds: at 48 the third is mostly ocean). Caves
# are some 3% of the rock at -59 and 9 to 15% from -16 to 48; with no ore in them and some left out beside them, the
# ores take 0 to 25% more branches than through scripts/ore_sim.py's solid rock (#985, #989), as ore_sim.py --air
# with the measured share predicts. Coal is measured at ROCK_Y (56), where ore branches for it (#1044), in seeds 1036
# and 989 (at 56 seed 7 is mostly ocean): 6.39 coal ore a branch, none in 74%, with air and water 21 to 29% around and
# 13 to 16% of the branch, 31 to 44% more branches than ore_sim.py's solid rock (3.2 for 1 to 16 blocks, 5.4 for 32).
# Interpolated in between, within a tenth of the measure. 1 for emerald (not measured).
BRANCHES = {"diamond": ((1, 5.4), (4, 8.1), (8, 12.9), (16, 22.3), (32, 40.5)),
            "raw_iron": ((1, 2.8), (4, 3.3), (8, 4.5), (16, 7.7), (32, 13.8)),
            "raw_gold": ((1, 8.8), (4, 9.3), (8, 13.9), (16, 24.4), (32, 44.9)),
            "redstone": ((1, 3.0), (4, 3.5), (8, 5.4), (16, 9.3), (32, 16.8)),
            "lapis_lazuli": ((1, 9.1), (4, 10.8), (8, 17.9), (16, 31.7), (32, 60.2)),
            "raw_copper": ((1, 2.7), (4, 2.9), (8, 3.4), (16, 5.5), (32, 9.0)),
            "coal": ((1, 4.2), (4, 4.3), (8, 4.4), (16, 4.6), (32, 7.7))}


def short(item):
    """item without the minecraft: namespace."""
    return item[10:] if item.startswith("minecraft:") else item


def best_y(item):
    """The height where the ore of item, a raw item such as "raw_iron", is most common; None for one that is no ore."""
    return BEST_Y.get(short(item))


def dig_y(item):
    """The height ore digs down to for item: best_y(item), but no higher than ROCK_Y; None where best_y is None."""
    y = best_y(item)
    return None if y is None else min(y, ROCK_Y)


def branches(item, blocks):
    """The branches of LENGTH ore digs on average at dig_y(item) to find blocks of its ore (BRANCHES), with no limit,
    so a trip that gives no_ore counts too: the next one digs on for the rest (#985). Between two block counts of its
    table it goes along the line between them, past the last along the last stretch (#989); 1 for an ore not listed."""
    table = BRANCHES.get(short(item), ((1, 1), (2, 1)))
    for (n0, b0), (n1, b1) in zip(table, table[1:]):
        if blocks <= n1 or n1 == table[-1][0]:
            return b0 + (b1 - b0) * (max(blocks, n0) - n0) / (n1 - n0)


FORTUNE = "minecraft:fortune"


def ore_drops(level):
    """The mean bonus of the game's ore_drops loot function at a Fortune level (#754): 1, 1.33, 1.75, 2.2 for 0 to 3."""
    return 1 + level * (level + 1) / 2 / (level + 2)


# The mean drops of an ore at a Fortune level where it is not one item times ore_drops (the 26.3 loot tables, #770):
# copper 2 to 5 and lapis 4 to 9 times ore_drops, redstone 4 to 5 and a uniform 0 to level more.
ORE_DROPS = {
    "raw_copper": lambda level: 3.5 * ore_drops(level),
    "lapis_lazuli": lambda level: 6.5 * ore_drops(level),
    "redstone": lambda level: 4.5 + level / 2,
}


def blocks(item, n):
    """How many ore blocks drop n of item, by the mean drops (ORE_DROPS, else ore_drops) with the Fortune of the best
    pickaxe carried, as lib.get's Source.blocks counts them (#988)."""
    best = lib.tools.best("pickaxe")
    level = 0 if best is None else best.enchantments.get(FORTUNE, 0)
    return int(n / ORE_DROPS.get(short(item), ore_drops)(level) + 0.99)


def rounds(item, n):
    """How many branches ore digs at most for n more of item: more than twice branches(item, blocks(item, n)), at least
    ROUNDS. So it falls short of 1 or 6 diamonds some 9 and 10 times in 100 (scripts/ore_sim.py; 39 and 70 with 4,
    #985)."""
    return max(ROUNDS, int(2 * branches(item, blocks(item, n))) + 1)


def stone(n, radius=32):
    """Mines stone within radius, exposed stone first, until the bot carries n more cobblestone, then walks back to
    where it started without building with the cobblestone, out of a pit it may have dug. Gives result(): ok, no_space,
    or no_stone with missing once no stone it can mine is left."""
    target = count(COBBLESTONE) + n
    start = pos()
    skip = {}
    r = result()
    while count(COBBLESTONE) < target:
        rock = lib.find.exposed(STONE, radius, skip) or lib.find.nearest(STONE, radius, lambda p: p not in skip)
        if rock is None:
            r = result("no_stone", None, {COBBLESTONE: target - count(COBBLESTONE)})
            break
        m = mine(rock)
        if not m:
            if m.reason == "no_space":
                r = result("no_space", rock)
                break
            skip[rock] = True  # out of reach or stuck: try another
    goto(start, keep=COBBLESTONE)
    return r


def ore(item, n, radius=32, y=None, facing="north", length=LENGTH):
    """Makes the bot carry n more of item, a raw item such as "raw_iron" or "coal": mines the exposed veins of its ore
    within radius, nearest first, but for those its pickaxe does not drop (lib.tools.drops); where they give too few, digs stairs down to y (dig_y(item) where None) towards
    facing, branches of length on from there and climbs back up it, or walks back to where it started where it dug no
    staircase. Gives result(): ok, no_recipe for an item that is no ore, no_ore with missing where rounds(item, n)
    branches found too little, where its staircase can spiral no deeper (spiral_to) or its branches reach the edge of lib.find.WHERE whichever way they turn (turn), or there
    is no y to dig to (emerald),
    or where a step failed. A no_ore where it left veins also has tier, the lowest pickaxe tier that drops them all
    (#555), for lib.get to try again with."""
    key = short(item)
    if key not in ORES:
        return result("no_recipe", None, {"minecraft:" + key: n})
    target = count(key) + n
    skip = {}
    left = []
    while count(key) < target:
        p = lib.find.exposed(ORES[key], radius, skip)
        if p is None:
            break
        skip[p] = True  # once tried, whether its vein came out or not
        if not lib.tools.drops(p):
            left.append(lib.tools.tier_for(p))
            continue  # a vein its pickaxe does not drop is left (#547)
        for b in ore_vein(p):
            if not lib.find.allowed(b):
                continue  # the block of a vein lib.find.WHERE leaves out stays (#561)
            r = mine(b)
            if not r and r.reason == "no_space":
                return result("no_space", b)
    if count(key) >= target:
        return result()
    y = dig_y(key) if y is None else y
    if y is None:
        return no_ore(key, target, left)
    start = pos()
    tried = []
    r = spiral_to(y, facing)
    facing = None if r["reason"] == "outside" else r["facing"]  # stairs with no room left to spiral: no_ore below
    prior = lib.find.WHERE
    lib.find.WHERE = guarded(r["legs"], prior)
    try:
        for _ in range(rounds(key, target - count(key))):
            while r["reason"] == "outside" and facing is not None:
                # At the edge of lib.find.WHERE it goes on square to it, down or along (#561).
                tried.append(facing)
                facing = turn(facing, tried)
                r = stairs_to(y, facing) if facing is not None else result()
            if not r["ok"] or count(key) >= target or facing is None:
                break
            r = branch(length, facing=facing, left=left)
    finally:
        lib.find.WHERE = prior
    if r["reason"] == "outside":
        r = result()  # it gives no_ore below
    # Where it dug no staircase, as at y already, or remembers one it is not on (#556), it walks back to start: digging
    # up would look for a surface, which the Nether has none of.
    up = stairs_up() if stairs() is not None else back(start)
    if not r["ok"]:
        return r
    if count(key) < target:
        return no_ore(key, target, left)
    return up


def no_ore(key, target, left):
    """ore's no_ore, with tier the lowest of the tiers in left that drops every vein it left, where it left any."""
    r = result("no_ore", None, {"minecraft:" + key: target - count(key)})
    if left:
        r["tier"] = min(left, key=lib.tools.TIERS.index)
    return r


def back(p):
    """Walks to p. Gives result(): ok, or goto's reason with at."""
    r = goto(p)
    return result() if r else result(r.reason, p)


def cut(p, stand, opened):
    """Digs p standing at stand, as lib.shaft.dig does: a fluid or falling block beside it is walled off, air beside it
    is left open. None once done, else a result: outside at a block it may not mine (protected), as at the edge of
    lib.find.WHERE, so a staircase or branch turns or stops there as lib.mine does (#697, #732)."""
    b = block(p)
    if b is not None and b.is_air:
        return None
    air = [s for s in (p.north(), p.south(), p.east(), p.west(), p.up()) if lib.find.is_air(s)]
    failure = lib.shaft.dig(p, opened + air, stand)
    if failure and failure["reason"] == "protected":
        return result("outside", p)
    return failure


def turn(facing, tried):
    """A facing square to facing that is not in tried, for the branches of ore and jobs.strip_mine and dig_up to go on in where facing
    reached the edge of lib.find.WHERE (#561); None where both are tried. Never back the way it came, which would dig
    under the steps of the staircase behind it."""
    s = FACING[facing]
    for f in FACING:
        d = FACING[f]
        if d[0] * s[0] + d[2] * s[2] == 0 and f not in tried:
            return f
    return None


def outside(cells):
    """result("outside") at the first of cells lib.find.WHERE leaves out, None where it allows them all (#552)."""
    for p in cells:
        if not lib.find.allowed(p):
            return result("outside", p)
    return None


def stairs():
    """memory["stairs"] where the bot stands on or next to its bottom, or where a branch from there brought it ("at"),
    in its dimension; else forgets it (#556), as one from before the bot was moved, died or did another job, and gives
    None."""
    kept = memory.get("stairs")
    if kept is None:
        return None
    at = kept.get("at", kept["bottom"])
    if at.dimension in (None, dimension()) and pos().distance(at) <= 2:
        return kept
    memory.pop("stairs")
    return None


def stairs_to(y, facing="north"):
    """Digs a 1-wide staircase from the bot's feet down to y, one block towards facing for each block down, and walks
    down it. Each step is three blocks tall, so the bot walks back up it; it never digs straight down. Remembers the top
    in memory["stairs"] for stairs_up, also where it goes on from the bottom of a staircase it dug before (stairs()). Gives
    result(): ok, outside with at where the next step has a block lib.find.WHERE leaves out, or the reason a step failed
    with at."""
    step = FACING[facing]
    here = pos()
    kept = stairs()
    top = kept["top"] if kept is not None else here
    opened = [here, here.up(), here.up(2)]
    while here.y > y:
        down = here + (step[0], -1, step[2])
        cells = [down.up(2), down.up(), down]
        failure = outside(cells)
        if failure:
            return failure
        opened = opened + cells
        for p in cells:
            failure = cut(p, here, opened)
            if failure:
                return failure
        r = goto(down)
        if not r:
            return result(r.reason, down)
        here = down
        memory["stairs"] = {"top": top, "bottom": here}
    return result()


def spiral_to(y, facing="north"):
    """stairs_to y towards facing, turning clockwise where a leg reaches the edge of lib.find.WHERE, so in a small area
    they spiral down as deep as they must (#1003, #1009); turn gives up after four legs. Gives stairs_to's result() with
    facing, the way of the last leg, and legs, the (start, facing) of each: outside where a turned leg has no room for a
    step, as a second turn would dig back under the last steps."""
    legs = [(pos(), facing)]
    r = stairs_to(y, facing)
    while r["reason"] == "outside" and (len(legs) == 1 or pos() != legs[-1][0]):
        facing = CLOCKWISE[facing]
        legs.append((pos(), facing))
        r = stairs_to(y, facing)
    r["facing"] = facing
    r["legs"] = legs
    return r


def behind(legs, bottom):
    """The floor of every step of the stairs dug in legs, (start, facing) pairs (spiral_to), down to bottom, so no
    branch from there undermines them: the last two steps' floors are in its way, earlier legs' in its ceiling's veins
    (#1014, #1017)."""
    floors = []
    for i in range(len(legs)):
        p, way = legs[i]
        end = legs[i + 1][0] if i + 1 < len(legs) else bottom
        d = FACING[way]
        while p.y > end.y:
            p = p + (d[0], -1, d[2])
            floors.append(p.down())
    return floors


def keyed(cells):
    """cells as a dict with True for each, for a lookup per block that costs the same for any number of them."""
    d = {}
    for c in cells:
        d[c] = True
    return d


def guarded(legs, where):
    """lib.find.WHERE where, but for the floors of the steps of the stairs spiral_to dug in legs down to the bot
    (behind), so no branch from their bottom digs them out (#1014, #1017). ponytail: asks where once a position, so
    colony_edge asks colony() once a position: keep it to branches, not searches."""
    floors = keyed(behind(legs, pos()))
    return lambda p: p not in floors and (where is None or where(p))


def stairs_up(facing="north"):
    """Walks back up the staircase stairs_to dug, to its top; where it remembers none the bot is on (stairs()), digs one
    up towards facing to the surface. Gives result(): ok, no_surface in the Nether, or goto's reason or the reason a step
    failed with at."""
    kept = stairs()
    if kept is None:
        return dig_up(facing)
    r = goto(kept["top"])
    if not r:
        return result(r.reason, kept["top"])
    memory.pop("stairs")
    return result()


def surfaced(here, step):
    """Whether the bot at here walks out towards step without digging: the block ahead of its feet is air and nothing
    that blocks motion is above it but leaves (surface)."""
    top = surface(here)
    return lib.find.is_air(here + step) and (top is None or here.y >= top.y)


def is_floor(p):
    """Whether the block at p is one to stand on: loaded, neither air nor a fluid."""
    b = block(p)
    return b is not None and not b.is_air and not b.is_fluid


def bridge_block(here, step, opened):
    """Digs blocks out of the walls beside and behind the bot at here, facing step, head high first, until it carries a
    lib.shaft.FILL block to fill a pit with. None once it does, else no_blocks at here."""
    side = (step[2], 0, step[0])
    for d in (side, (-side[0], 0, -side[2]), (-step[0], 0, -step[2])):
        for p in (here.up() + d, here + d):
            if has(lib.shaft.FILL):
                return None
            if is_floor(p):
                cut(p, here, opened)  # ponytail: a block that will not come out is passed over
    return None if has(lib.shaft.FILL) else result("no_blocks", here)


def climb(here, step):
    """The block dig_up steps to from here towards step and the blocks it digs for that: a step up, or where the block
    ahead is air with a floor under it, as in a cave, the block ahead."""
    ahead = here + step
    if lib.find.is_air(ahead) and is_floor(ahead.down()):
        return ahead, [ahead.up()]  # ponytail: a long cave floor is walked to its end
    up = here + (step[0], 1, step[2])
    return up, [here.up(2), up, up.up()]


def dig_up(facing):
    """Digs a 1-wide staircase from the bot's feet up towards facing, one block on for each block up, and walks up it
    until surfaced. Where the block ahead is air with a floor under it, as in a cave, walks on along the floor instead,
    so it needs no block to build its next step with. Where the next step is over a pit, fills it, with a block dug out
    of the wall beside or behind it where it carries none (#546). Where the next step has a block lib.find.WHERE leaves
    out, it climbs on square to facing (turn), and stops where that is outside too (#561). Gives result(): ok,
    no_surface in a dimension with a roof over it (surface gives None there), no_blocks where it has none and no wall
    gives one, outside with at, or the reason a step failed with at."""
    step = FACING[facing]
    here = pos()
    if surface(here) is None:
        return result("no_surface", here)
    opened = [here, here.up()]
    tried = []
    while not surfaced(here, step):
        up, cells = climb(here, step)
        failure = outside(cells + [up])
        if failure:
            tried.append(facing)
            facing = turn(facing, tried)
            if facing is None:
                return failure
            step = FACING[facing]
            continue
        opened = opened + cells
        for p in cells:
            failure = cut(p, here, opened)
            if failure:
                return failure
        if not is_floor(up.down()):
            failure = bridge_block(here, step, opened) or lib.shaft.seal(up.down(), here)
            if failure:
                return failure
        r = goto(up)
        if not r:
            return result(r.reason, up)
        here = up
    return result()


def branch(length, every=8, facing="north", left=None, out=None):
    """Digs a tunnel two blocks tall length blocks on from the bot's feet towards facing and walks it, mining each ore
    vein in its walls and ceiling that its pickaxe drops (lib.mine.veins), within lib.find.WHERE, and putting a torch on the floor every every blocks while it carries one. Walls off a
    fluid or falling block beside it as lib.shaft does. Gives result(): ok, outside with at where the next block is one
    lib.find.WHERE leaves out, or the reason it stopped with at. The tier each vein it left needs is added to the list
    left where given (#555), and each vein block WHERE leaves out to the list out (#561). Branching from a staircase stairs() gives, it remembers where it got to there, so stairs_up
    still climbs that staircase."""
    step = FACING[facing]
    stand = pos()
    opened = [stand, stand.up()]
    kept = stairs()
    for i in range(1, length + 1):
        feet = stand + step
        head = feet.up()
        failure = outside([feet, head])
        if failure:
            return failure
        opened = opened + [feet, head]
        for p in (head, feet):
            failure = cut(p, stand, opened)
            if failure:
                return failure
        r = goto(feet)
        if not r:
            return result(r.reason, feet)
        stand = feet
        failure = lib.mine.veins([feet, head], opened, stand, left=left, out=out)
        if not failure and i % every == 0 and has("torch"):
            # Once the veins are out, so it hangs on no ore it then mines.
            failure = lib.shaft.put_block(feet, "torch", lib.shaft.TORCHES)
        if kept is not None:
            # So stairs() still takes the staircase it branched from as the one the bot is on (#556).
            kept = {"top": kept["top"], "bottom": kept["bottom"], "at": pos()}
            memory["stairs"] = kept
        if failure:
            return failure
    return result()
