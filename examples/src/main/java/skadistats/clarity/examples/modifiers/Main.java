package skadistats.clarity.examples.modifiers;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import skadistats.clarity.processor.modifiers.Modifier;
import skadistats.clarity.processor.modifiers.OnModifierAdded;
import skadistats.clarity.processor.modifiers.OnModifierChanged;
import skadistats.clarity.processor.modifiers.OnModifierRemoved;
import skadistats.clarity.processor.runner.Context;
import skadistats.clarity.processor.runner.SimpleRunner;
import skadistats.clarity.source.MappedFileSource;
import skadistats.clarity.examples.shared.ReplayChooser;
import skadistats.clarity.examples.shared.Category;
import skadistats.clarity.examples.shared.Example;


/**
 * Prints the lifecycle of every modifier (buff/debuff) of a Dota 2 or Deadlock replay.
 *
 * <p>Demonstrates {@link OnModifierAdded}, {@link OnModifierChanged} and {@link OnModifierRemoved}, which Clarity
 * raises when a modifier appears, when something but its renewal changes (for example the stack count), and when it
 * ends. Each line shows the tick, the modifier name, the handle of the entity it is on, the stack count and the
 * duration. Deadlock has no modifier names; there the type id is printed in hex.
 *
 * <p>Logs the total run time.
 *
 * <p>Run:
 * <pre>
 * ./gradlew :examples:modifiersRun --args "path/to/replay.dem"
 * </pre>
 */
@Example(name = "modifiers", description = "Print modifier/buff lifecycle events from replay", category = Category.DOCS)
public class Main {

    // Handler signature: ([Context ctx,] Modifier modifier)
    @OnModifierAdded
    public void onAdded(Context ctx, Modifier m) {
        print(ctx, "ADDED  ", m);
    }

    // Handler signature: ([Context ctx,] Modifier previous, Modifier current)
    @OnModifierChanged
    public void onChanged(Context ctx, Modifier previous, Modifier current) {
        print(ctx, "CHANGED", current);
    }

    @OnModifierRemoved
    public void onRemoved(Context ctx, Modifier m) {
        print(ctx, "REMOVED", m);
    }

    private static void print(Context ctx, String what, Modifier m) {
        System.out.printf("[%d] %s %s parent=%d stacks=%d duration=%.1f%n",
                ctx.getTick(), what, m.getName() != null ? m.getName() : String.format("0x%x", m.getTypeId()),
                m.getParent(), m.getStackCount(), m.getDuration());
    }

    private final Logger log = LoggerFactory.getLogger(Main.class);

    public void run(String[] args) throws Exception {
        long tStart = System.currentTimeMillis();
        String replay = ReplayChooser.choose(args);
        if (replay == null) return;
        try (MappedFileSource source = new MappedFileSource(replay)) {
            new SimpleRunner(source).runWith(this);
        }
        long tMatch = System.currentTimeMillis() - tStart;
        log.info("total time taken: {}s", (tMatch) / 1000.0);
    }

    public static void main(String[] args) throws Exception {
        new Main().run(args);
    }

}
