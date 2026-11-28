#!/usr/bin/env python3
"""What lib.dig.ore's branches find of each ore in a real 26.3 world, against scripts/ore_sim.py (#1036).

Generates a square of the overworld of a seed with the vanilla server Loom keeps (forceload, then save), unless DIR
holds one already, and reads its region files. Through it it lays branches as ore_sim.py does: rows along +x at each
ore's feet (ore_sim.ORES), 8 blocks apart in z, each row LENGTH-block branches one after the other, mined as
lib.mine.veins does. It prints the share of air (air, cave air, water, lava) from 16 below to 18 above the feet, as
ore_sim.py --air takes it, and of the branch itself, the mean ore blocks a branch finds, how often none, and BRANCHES
as ore_sim.py prints it, from every branch of every row as a start. Takes a few minutes for a --size of 320.

    scripts/ore_seed.py [ore ...] [--seed S] [--size H] [--dir DIR]
"""
import argparse
import os
import pathlib
import struct
import subprocess
import time
import zlib

from ore_sim import COUNTS, LENGTH, ORES, POINTS, SIDES, model

SERVER = pathlib.Path.home() / ".gradle/caches/fabric-loom/26.3/minecraft-server.jar"
AIRS = {"minecraft:air", "minecraft:cave_air", "minecraft:water", "minecraft:lava"}
BLOCK = {"diamond": "diamond_ore", "raw_iron": "iron_ore", "raw_gold": "gold_ore", "redstone": "redstone_ore",
         "lapis_lazuli": "lapis_ore", "coal": "coal_ore", "raw_copper": "copper_ore"}


def generate(seed, size, folder):
    """Runs the vanilla server in folder and force loads the chunks from -size to size - 1 in x and z."""
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "eula.txt").write_text("eula=true\n")
    (folder / "server.properties").write_text(f"level-seed={seed}\nonline-mode=false\nserver-port=0\n"
                                              "view-distance=3\nmax-tick-time=-1\npause-when-empty-seconds=0\n")
    log = folder / "server.log"
    with open(log, "w") as out:
        server = subprocess.Popen(["java", "-Xmx8g", "-jar", SERVER, "nogui"], cwd=folder, stdin=subprocess.PIPE,
                                  stdout=out, stderr=out, text=True)

        def until(text, after=0):
            while text not in log.read_text()[after:]:
                time.sleep(1)

        def send(line):
            mark = len(log.read_text())
            server.stdin.write(line + "\n")
            server.stdin.flush()
            return mark

        until("Done (")
        for x in range(-size, size, 256):
            for z in range(-size, size, 256):
                until("System chat", send(f"forceload add {x} {z} {min(x + 255, size - 1)} {min(z + 255, size - 1)}"))
        # Forceloaded chunks generate in the background: save until every one is full.
        want = (size // 8) ** 2
        while True:
            time.sleep(20)
            until("Saved the game", send("save-all flush"))
            full = sum(c.get("Status") == "minecraft:full" and -size <= c["xPos"] * 16 < size
                       and -size <= c["zPos"] * 16 < size for c in chunks(folder))
            print(f"{full} of {want} chunks generated", flush=True)
            if full >= want:
                break
        send("stop")
        server.wait()


def nbt(data, i=0, kind=10):
    """The NBT value of kind at i, and the index after it."""
    if kind in (1, 2, 3, 4, 5, 6):
        fmt = {1: ">b", 2: ">h", 3: ">i", 4: ">q", 5: ">f", 6: ">d"}[kind]
        return struct.unpack_from(fmt, data, i)[0], i + struct.calcsize(fmt)
    if kind == 8:
        n = struct.unpack_from(">H", data, i)[0]
        return data[i + 2:i + 2 + n].decode("utf-8", "replace"), i + 2 + n
    if kind in (7, 11, 12):
        n = struct.unpack_from(">i", data, i)[0]
        width, fmt = {7: (1, "b"), 11: (4, "i"), 12: (8, "q")}[kind]
        return struct.unpack_from(f">{n}{fmt}", data, i + 4), i + 4 + n * width
    if kind == 9:
        sub, n = struct.unpack_from(">bi", data, i)
        i += 5
        out = []
        for _ in range(n):
            v, i = nbt(data, i, sub)
            out.append(v)
        return out, i
    out = {}
    while data[i] != 0:
        sub = data[i]
        name, i = nbt(data, i + 1, 8)
        out[name], i = nbt(data, i, sub)
    return out, i + 1


def chunks(folder):
    """Each generated overworld chunk's NBT."""
    region = folder / "world/dimensions/minecraft/overworld/region"
    for path in region.glob("r.*.mca"):
        f = path.read_bytes()
        for k in range(1024):
            off = int.from_bytes(f[k * 4:k * 4 + 3], "big") * 4096
            if off == 0:
                continue
            n, kind = struct.unpack_from(">IB", f, off)
            assert kind == 2, f"compression {kind}"
            yield nbt(zlib.decompress(f[off + 5:off + 4 + n]), 3)[0]


def blocks(folder, ys):
    """The block names at heights ys of every full chunk, by (x, y, z)."""
    world = {}
    for c in chunks(folder):
        if c.get("Status") != "minecraft:full":
            continue
        for s in c["sections"]:
            states = s.get("block_states")
            if not states or not any(s["Y"] * 16 <= y < s["Y"] * 16 + 16 for y in ys):
                continue
            # A block with properties is a compound with its id; in a list with those, a string is wrapped under "".
            palette = [p if isinstance(p, str) else p.get("id", p.get("")) for p in states["palette"]]
            bits = max(4, (len(palette) - 1).bit_length())
            per = 64 // bits
            data = states.get("data", ())
            for idx in range(4096):
                y = s["Y"] * 16 + (idx >> 8)
                if y not in ys:
                    continue
                v = 0 if len(palette) == 1 else ((data[idx // per] & (2 ** 64 - 1)) >> (idx % per * bits)) & ((1 << bits) - 1)
                world[(c["xPos"] * 16 + (idx & 15), y, c["zPos"] * 16 + ((idx >> 4) & 15))] = palette[v]
    return world


def vein(p, ores, cap=32):
    seen, todo = set(), [p]
    while todo and len(seen) < cap:
        q = todo.pop(0)
        if q in seen: continue
        seen.add(q)
        for d in SIDES:
            n = (q[0] + d[0], q[1] + d[1], q[2] + d[2])
            if n in ores and n not in seen: todo.append(n)
    return seen


def main():
    a = argparse.ArgumentParser()
    a.add_argument("ores", nargs="*", default=list(ORES))
    a.add_argument("--seed", default="1036")
    a.add_argument("--size", type=int, default=320, help="half the side of the square, in blocks")
    a.add_argument("--dir", type=pathlib.Path)
    args = a.parse_args()
    folder = args.dir or pathlib.Path(os.environ.get("TMPDIR", "/tmp")) / f"ore_seed_{args.seed}_{args.size}"
    if not (folder / "world").exists():
        generate(args.seed, args.size, folder)
    lo, hi = -args.size + 16, args.size - 16  # the edge chunks lack their neighbours' features
    for name in args.ores:
        feet = ORES[name][0]
        ys = range(max(feet - 16, -64), feet + 19)  # the world's floor is -64
        world = blocks(folder, set(ys))
        box = [world.get((x, y, z)) for x in range(lo, hi) for y in ys for z in range(lo, hi)]
        assert None not in box, "a chunk is not generated"
        ore = {BLOCK[name], "deepslate_" + BLOCK[name]}
        ores = {p for p, b in world.items() if b[10:] in ore}
        rows, tunnel, cells = [], 0, 0
        for z in range(lo + 4, hi - 4, 8):
            got, found = set(), []
            for i in range(lo + 1, hi - 1):
                for c in ((i, feet, z), (i, feet + 1, z)):
                    tunnel += world[c] in AIRS
                    cells += 1
                    for p in (c, (c[0], c[1], z - 1), (c[0], c[1], z + 1), (c[0] + 1, c[1], z), (c[0], c[1] + 1, z)):
                        if p in ores and p not in got:
                            got |= vein(p, ores)
                if (i - lo) % LENGTH == 0:
                    found.append(len(got))
            rows.append([b - a for a, b in zip([0] + found, found)])
        each = [n for r in rows for n in r]
        print(f"{name} at {feet}, seed {args.seed}: air {sum(b in AIRS for b in box) / len(box):.1%} around,"
              f" {tunnel / cells:.1%} of the branches; {sum(each) / len(each):.2f} blocks a"
              f" branch, none in {sum(n == 0 for n in each) / len(each):.0%} of {len(each)}")
        need = {}
        for n in COUNTS:
            need[n] = []
            for s in range(len(each)):  # on from the first branch past the last
                total, k = 0, s
                while total < n and k < s + len(each):
                    total += each[k % len(each)]
                    k += 1
                if total >= n:
                    need[n].append(k - s)
        mean = {n: sum(b) / len(b) for n, b in need.items() if b}
        table = tuple((n, round(mean[n], 1)) for n in POINTS if n in mean)
        print(f"  BRANCHES {table}")
        for n in COUNTS:
            if n in mean and len(table) > 1:
                m = model(table, n)
                print(f"  {n:2} blocks: {mean[n]:.2f} branches (model {m:.2f}), from {len(need[n])} starts")


if __name__ == "__main__":
    main()
