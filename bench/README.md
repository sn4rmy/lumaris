# Benchmark

Starts the game, goes through fixed scenes, writes frame and GPU times to a CSV file and compares them with `baseline.csv`. It also takes a
picture of every step, to compare with reference pictures.

```
./gradlew bench           # quick: one scene, without and with Sodium, about 3 minutes
./gradlew benchFull       # all scenes at 12 and 24 chunks, about 20 minutes
./gradlew benchPlay       # Amber Hour where people play: a village full of lamps, a furnished house, a storage; about 8 minutes
./gradlew benchBaseline   # save the last results as the new baseline

./gradlew benchCompare    # compare the pictures of the last runs with the reference
./gradlew benchReference  # make the pictures of the last runs the new reference
```

Leave the machine alone while it runs. The window opens in 1920x1080 and closes by itself.

## Setup

The world, the packs and the pictures are not in the repository:

- `bench/world/`: the world itself (`level.dat` is right in this folder). Every run plays on a fresh copy, so it never changes.
- `examples/basic/`: the pack that is measured. It is not published; put any pack there, or change the name in the scenario.
- `bench/shots/`, `bench/reference/`, `bench/diff/`: pictures, see below.

To make the world again: create a normal world in creative mode, with cheats, with the seed `1305059646`, fly to the scenes in
`scenarios/full.json`, and dig the cave, a room from -24 -20 -24 to 24 -12 24 with a stone shell and a torch on the floor every 8 blocks:

```
/fill -25 -21 -25 25 -10 25 stone
/fill -24 -20 -24 24 -12 24 cave_air
```

`scenarios/play.json` builds on the village at -200 78 360, which this seed has.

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
| `packs` entry as an object | `{"pack": "showcase", "name": "showcase-high", "options": {"cloud_quality": "high"}}`: a pack with other settings, named `name` in the results. `"upscaling": "quality"` sets that too, with `"upscaler": "simple"` for the plain stretch in place of FSR |
| `sizes` | optional window sizes, `[[1920, 1080], [2560, 1440]]`; the scene column then says the size the window really got (it cannot grow past the screen) |
| `scenes` | `name`, position, `yaw`, `pitch` and `time` (ticks of the day); optional `commands`, run when the chunks are there |
| scene `fly` | optional `[x, y, z]` blocks per tick: the camera moves from the scene's place while warming up and measuring. A first flight that is not recorded loads the chunks along the way. Besides the still picture, each pack gets one taken in flight, `<scene>-moving-…`, to look for trails and noise |
| scene `turn` | optional, with `fly`: the camera turns so many degrees per second on the way. `[0, 0, 0]` turns on the spot. It stops when the measurement begins: to measure a turning camera use `swing` |
| scene `swing` | optional `[degrees, seconds]`, with `fly` or `path`: the camera looks that far to the left and right, once in so many seconds, also while it is measured |
| scene `path` | optional list of `[x, y, z]`, with `speed` in blocks per tick (0.28 is a sprint): the camera runs through these points from the scene's place and back to it, looking where it goes. No still picture, only the one taken on the run |
| scene `pause` | optional `[go, rest]` seconds, with `fly` or `path`: the camera goes and rests in turns, to see what only moving costs |
| scene `build` | optional name of a list of commands in `builds`, run like `commands`. The scenes after it with the same `build` find it standing |
| scene `meanwhile` | optional `{"ticks": 20, "commands": [...]}`: one command of the list every so many ticks while warming up and measuring, for a world in which blocks change (crops that grow) |
| scene `only` | optional pack names measured in this scene |
| scene `third_person` | optional `true`: the camera behind the player (F5), who is then in the picture |

| `builds` | optional lists of commands by name, for places that several scenes share |
| `trial` | optional `true`, for comparing packs quickly: between two packs at the same place the chunks stay as they are, no pictures are taken, and the log gets the GPU times of every half second (`Benchmark window`) |

Every scene is measured at every distance with every pack. Before that the game loads all chunks, looks around once (without a pack it builds only
what was seen) and waits until nothing changes any more. Weather, daylight cycle, mob spawning and
random ticks are off.

Don't put a scene right on the border of a chunk section (a multiple of 16): the game then changes its mind about what is visible, and the
run stops because the scene never comes to rest.

The benchmark owns `run/bench/`. Before each client starts, Gradle restores the settings from `bench/game/` and the save from
`bench/world/`, removing files left by earlier runs. Keep personal saves and settings outside this working directory.

## Results

`build/bench/<scenario>-<game|sodium>.csv`, one line per value, always milliseconds:

- `frame avg`: average time of a frame
- `frame 1% low`: average of the slowest 1% of the frames
- `GPU ...`: the lines of the F7 overlay

The comparison shows the three main values of every scene and then everything that is more than 5% off. It also says when the GPU, the
driver, the game, Sodium or the window size is not the same as in the baseline.

Runs on one machine differ by about ±1% in the average and ±2% in the 1% low.

Single passes can differ by much more. On an RTX 3060 the `lamp_rays` and `lighting` of Amber Hour jump between two costs, 1.61 and 1.92 ms or
0.90 and 1.02 ms, with nothing changed, for a second or for a whole measurement. An average mixes the two. To tell whether a change to such a
pass helps, run a `trial` with the old and the new pack in turns and compare the same levels in the half seconds of the log.

Averages hide single slow frames. `runBenchPort -Pframes` writes every measured frame to `build/bench/<results>-frames.jsonl`: its time, where the
camera was, garbage collection, the game's profiler zones on the render thread with their time and memory, and all passes on the GPU
(`FrameTrace`). The first seconds after a pack was loaded can hold about ten slow frames, so give such a run a warm-up of 8 seconds. `-Pjfr` records
Java's own profile beside it.

## Pictures

After measuring, every step is saved as `bench/shots/<scenario>/<scene>-<chunks>-<pack>_<sodium|vanilla>.png`. `-PshotsOnly` takes the
pictures without measuring. To check that a change leaves the picture alone:

```
./gradlew bench benchCompare -PshotsOnly       # or benchFull
```

`runBenchPort -Pburst=2` takes two pictures of each still scene, 1.5 seconds apart. Nothing moves in them, so what differs is noise. A scene with `fly` gets as many in flight, `-moving-again1` and so on,
one right after the other: to see what flickers on the way.

`benchCompare` does not start the game. A pixel differs when a channel is more than 6 of 255 off, and a picture is reported when more than
0.02% of its pixels differ (about 400), with the share, the biggest difference and a picture in `bench/diff/`: the new one in grey, what
differs in red. The limits are at the top of `BenchShots` in `bench.gradle`.

For the picture everything that moves by itself is held: clouds, animated textures, the time in the pack's shaders and the place
in the TAA jitter sequence; particles are removed. Two runs of the same code then differ by up to 4 of 255, and in at most 0.005% of the pixels by more.
Pictures without a pack are the exception: the game's own clouds and torch flames are not held, and two runs of the same code can
differ there in up to 2% of the pixels by up to 13 of 255. Run again before looking for a cause.
Pictures with and without Sodium are not the same, also without a pack (it stores texture coordinates differently), so each has its own
reference. `benchReference` takes only the folders that have a scenario in `scenarios/`, not those of one-off trials.

## The code

`src/bench` is a development mod of its own, `lumaris-bench`. Only the benchmark runs and `runClient` load it; it is not in the jar. It does
nothing, its mixins included, unless the game starts with `-Dlumaris.bench=<scenario file>`.
