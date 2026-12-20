package skadistats.clarity.examples.seek;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import skadistats.clarity.processor.entities.UsesEntities;
import skadistats.clarity.processor.runner.ControllableRunner;
import skadistats.clarity.source.MappedFileSource;

import java.util.Random;
import skadistats.clarity.examples.shared.ReplayChooser;
import skadistats.clarity.examples.shared.Category;
import skadistats.clarity.examples.shared.Example;

/**
 * Benchmarks random seeking with {@link ControllableRunner}.
 *
 * <p>Unlike {@code SimpleRunner}, which runs the whole replay once from start to end, a
 * {@link ControllableRunner} processes the replay in a background thread and can be moved to arbitrary ticks.
 * After {@code runWith} it waits at the end of tick 0. {@link ControllableRunner#seek(int)} blocks until the
 * runner is at the end of the requested tick, so the state of the processors (here: entities) is consistent
 * when it returns. A small forward step is simply processed; a backward or far-forward seek repositions the
 * source to a restore point and processes from there. The restore point depends on the seek mode:</p>
 * <ul>
 * <li>full packet (default): the nearest preceding full packet. Fast, as it jumps without playing the replay, but
 * not exact on every engine.</li>
 * <li>snapshot (second argument, the interval in ticks, e.g. {@code 1000}): the runner snapshots its state while
 * playing forward and restores the nearest snapshot. Exact, but a tick is first reached by playing the replay
 * forward, and every snapshot costs about 0.6 to 3.7 MB.</li>
 * </ul>
 *
 * <p>The example performs {@code N_SEEKS} (1000) seeks to random ticks between 0 and the last tick and logs the
 * total time and the time per seek. No entity data is printed. The example code is not
 * engine-specific; it needs a source that can be repositioned, such as {@link MappedFileSource}.</p>
 *
 * <p>Run: {@code ./gradlew :examples:seekRun --args "path/to/replay.dem [snapshotIntervalTicks]"}</p>
 */
// Registers the Entities processor so that every seek includes rebuilding the entity state.
@UsesEntities
@Example(name = "seek", description = "Benchmark random seeking performance on a replay", category = Category.DOCS)
public class Main {

    private final int N_SEEKS = 1000;

    private final Logger log = LoggerFactory.getLogger(Main.class);

    public void runSeek(String[] args) throws Exception {
        String replay = ReplayChooser.choose(args);
        if (replay == null) return;
        try (MappedFileSource source = new MappedFileSource(replay)) {
            ControllableRunner runner = new ControllableRunner(source);
            if (args.length > 1) {
                runner.withSnapshotSeek(Integer.parseInt(args[1]));
            } else {
                runner.withFullPacketSeek();
            }
            // Starts the runner thread; it stops at the end of tick 0 and waits for seek()/tick() calls.
            runner.runWith(this);
            try {
                int lastTick = runner.getLastTick();
                Random r = new Random(42);
                int i = N_SEEKS;
                long tStart = System.nanoTime();
                while (i-- > 0) {
                    int nextTick = r.nextInt(lastTick);
                    log.info("seeking to {}", nextTick);
                    runner.seek(nextTick); // blocks until the end of nextTick is reached
                }
                long tTick = System.nanoTime() - tStart;
                double tMs = tTick / 1000000.0d;
                log.info("{} seek operations took {}ms, {}ms/seek", N_SEEKS, tMs, tMs / N_SEEKS);
            } finally {
                // The runner thread does not end by itself: halt it and wait for it before the source is closed.
                runner.halt();
                runner.join();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        new Main().runSeek(args);
    }

}
