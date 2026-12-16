# Benchmark

Starts the game, goes through fixed scenes, writes frame and GPU times to a CSV file and compares them with `baseline.csv`.

```
./gradlew bench           # quick: one scene, without and with Sodium, about 3 minutes
./gradlew benchFull       # all scenes at 12 and 24 chunks, about 20 minutes
./gradlew benchBaseline   # save the last results as the new baseline
```

Leave the machine alone while it runs. The window opens in 1920x1080 and closes by itself.

## Setup

The world and the packs are not in the repository:

- `bench/world/`: the world itself (`level.dat` is right in this folder). Every run plays on a fresh copy, so it never changes.
- `examples/basic/`: the pack that is measured.

To make the world again: create a normal world in creative mode, with cheats, with the seed `1305059646`, fly to the scenes in
`scenarios/full.json`, and dig the cave, a room from -24 -20 -24 to 24 -12 24 with a stone shell and a torch on the floor every 8 blocks:

```
/fill -25 -21 -25 25 -10 25 stone
/fill -24 -20 -24 24 -12 24 cave_air
```

Copy the save to `bench/world/` and run `./gradlew benchWorld`. It visits all scenes, so that no run has to generate chunks, and saves the
world back. Results from different worlds can't be compared: make a new baseline after that.

## Scenarios

`scenarios/*.json`:

| Key | Meaning |
|---|---|
| `warmup_seconds` | wait between the last chunk and the measurement |
| `measure_seconds` | length of the measurement |
| `chunks` | render distances |
| `packs` | pack ids, `null` for no pack |
| `scenes` | `name`, position, `yaw`, `pitch` and `time` (ticks of the day) |

Every scene is measured at every distance with every pack. Before that the game loads all chunks, looks around once (it builds only what
was seen, and the shadow map shows everything built) and waits until nothing changes any more. Weather, daylight cycle, mob spawning and
random ticks are off.

Don't put a scene right on the border of a chunk section (a multiple of 16): the game then changes its mind about what is visible, and the
run stops because the scene never comes to rest.

The settings of the game are in `game/`, they are copied to `run/bench/` for every run. Your own `run/` is not touched.

## Results

`build/bench/<scenario>-<game|sodium>.csv`, one line per value, always milliseconds:

- `frame avg`: average time of a frame
- `frame 1% low`: average of the slowest 1% of the frames
- `GPU ...`: the lines of the F7 overlay

The comparison shows the three main values of every scene and then everything that is more than 5% off. It also says when the GPU, the
driver, the game, Sodium or the window size is not the same as in the baseline.

Runs on one machine differ by about ±1% in the average and ±2% in the 1% low.

## Without Gradle

The mod does this when the game starts with `-Drefract.bench=<scenario file>`, and writes to `-Drefract.bench.out=<csv file>`. It needs a
save called `refract-bench`. Without that property none of it is active.
