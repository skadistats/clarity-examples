package skadistats.clarity.examples.dev.seekcheck;

import skadistats.clarity.examples.shared.Category;
import skadistats.clarity.examples.shared.Example;
import skadistats.clarity.model.EngineId;
import skadistats.clarity.model.Entity;
import skadistats.clarity.model.FieldPath;
import skadistats.clarity.model.s2.S2FieldPath;
import skadistats.clarity.model.s2.Serializer;
import skadistats.clarity.model.s2.field.VectorField;
import skadistats.clarity.processor.entities.Entities;
import skadistats.clarity.processor.entities.OnEntityCreated;
import skadistats.clarity.processor.entities.OnEntityDeleted;
import skadistats.clarity.processor.entities.OnEntityEntered;
import skadistats.clarity.processor.entities.OnEntityLeft;
import skadistats.clarity.processor.entities.OnEntityPropertyCountChanged;
import skadistats.clarity.processor.entities.OnEntityUpdated;
import skadistats.clarity.processor.entities.UsesEntities;
import skadistats.clarity.processor.reader.OnTickEnd;
import skadistats.clarity.processor.runner.Context;
import skadistats.clarity.processor.runner.ControllableRunner;
import skadistats.clarity.processor.runner.SimpleRunner;
import skadistats.clarity.util.FieldPathUtil;
import skadistats.clarity.source.MappedFileSource;
import skadistats.clarity.state.s2.S2EntityState;
import skadistats.clarity.state.s2.S2EntityStateType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Regression check for seeking. Plays the replay linearly and records the complete entity state (class, serial and
 * every property value of every entity) at every {@code step}th tick, then seeks to those ticks in random order with
 * a {@link ControllableRunner} and compares. The string tables, resources and player infos are recorded and compared
 * as well (see {@link ProcessorState}). Prints one line per inexact seek and a summary per replay, with the
 * differing entities grouped by kind (missing, extra, other class, other activity, other values), activity and
 * class. Entities that are inactive (out of PVS) are not part of a full packet, so after a seek they may be missing.
 * In full packet mode (default) a seek starts from the largest full packet at or below the target, so it is inexact
 * where the replay's full packets are incomplete. With {@code --snapshot} the runner seeks in snapshot mode: a seek
 * starts from the latest snapshot at or below the target, and 0 mismatches are expected. The compared state covers
 * entities, the event mirror, string tables, {@code Resources} and {@code PlayerInfo}; {@code --play-after} also
 * compares after playing forward from a seek.
 * <p>An event mirror attached to the seeking runner rebuilds identity, activity and property values of all entities
 * purely from created, updated, entered, left, property-count-changed and deleted events and is compared with the
 * real entity state after every seek; differences are reported as separate "mirror" kinds, with the real state as
 * the expected side. A count change only drops mirror paths that no longer exist in the real state, because paths
 * that appeared are announced by the updated event that follows it. A path exists in the real state if the state's
 * field path iterator lists it, or if the value getter returns non-null for it; the second criterion covers vector
 * length paths, which the iterator does not enumerate, and the getter returns null for everything unset, out of
 * range or below an absent sub state. A mirror length of 0 for a vector path the real state no longer resolves
 * is not a difference: a vector without a length is empty, and dropping an element that holds no leaf paths raises
 * no property count change that would prune the mirror, in linear playback either. Events that violate the expected sequence (create over an existing entity,
 * any other event for an unknown one) are counted as "mirror sequence" kinds.
 * <p>Arguments: {@code [--step N] [--snapshot INTERVAL] [--linear-mirror] [--mirror-detail N] [--seed N] [--order shuffled|ascending|descending] [--play-after] replay...}, default step 3000. With
 * {@code --linear-mirror} the mirror also runs during the linear pass and is compared at the same ticks. Clarity
 * does not emit updates for inactive entities and emits only entered when one becomes active again, so in linear
 * mode the mirror takes a fresh baseline of an entity's values on entered; seek mode stays strict, because the seek
 * completion announces every change. {@code --mirror-detail N} prints the differing field paths of the first N
 * value-mismatching entities per check. {@code --seed} and {@code --order} choose the seek order (default shuffled,
 * seed 42). With {@code --play-after}, after each seek to one of the first third of the checkpoints the runner plays
 * forward tick by tick through every later checkpoint and compares state and mirror (which rebaselines on entered, as
 * in linear playback) at each of them.
 * <p>Run: {@code ./gradlew :dev:seekcheckRun --args "path/to/replay.dem"}
 */
@Example(name = "seekcheck", description = "Compare entity state after seeking with linear playback", category = Category.DEV)
public class Main {

    @UsesEntities
    public static class Recorder {
        final int step;
        final EngineId engine;
        final Map<Integer, Map<Integer, Snapshot>> states = new TreeMap<>();
        final Map<Integer, ProcessorState> processorStates = new TreeMap<>();

        Recorder(int step, EngineId engine) {
            this.step = step;
            this.engine = engine;
        }

        @OnTickEnd
        public void onTickEnd(Context ctx, boolean synthetic) {
            var tick = ctx.getTick();
            if (tick > 0 && tick % step == 0) {
                states.put(tick, snapshot(ctx.getProcessor(Entities.class)));
                processorStates.put(tick, ProcessorState.capture(ctx, engine));
            }
        }
    }

    @UsesEntities
    public static class Seeker {
    }

    @UsesEntities
    public static class LinearMirror extends Mirror {
        final int step;
        final int detail;
        int checks;
        int inexact;

        LinearMirror(int step, Map<String, Integer> kinds, int detail) {
            super(kinds, true);
            this.step = step;
            this.detail = detail;
        }

        @OnTickEnd
        public void onTickEnd(Context ctx, boolean synthetic) {
            var tick = ctx.getTick();
            if (tick > 0 && tick % step == 0) {
                checks++;
                var differing = compareMirror(this, ctx.getProcessor(Entities.class), detail);
                if (differing > 0) {
                    inexact++;
                    System.out.println("linear tick " + tick + " mirror differing " + differing);
                }
            }
        }
    }

    record MirrorEntity(String dtName, int serial, int handle, boolean active, Map<FieldPath, Integer> values) {
    }

    @UsesEntities
    public static class Mirror {
        final Map<Integer, MirrorEntity> entities = new TreeMap<>();
        volatile Map<String, Integer> kinds;
        volatile boolean rebaselineOnEnter;

        Mirror(Map<String, Integer> kinds, boolean rebaselineOnEnter) {
            phase(kinds, rebaselineOnEnter);
        }

        void phase(Map<String, Integer> kinds, boolean rebaselineOnEnter) {
            this.kinds = kinds;
            this.rebaselineOnEnter = rebaselineOnEnter;
        }

        @OnEntityCreated
        public void onCreated(Entity e) {
            if (entities.containsKey(e.getIndex())) sequenceViolation("create over existing", e);
            entities.put(e.getIndex(), new MirrorEntity(e.getDtClass().getDtName(), e.getSerial(), e.getHandle(), false, valueHashes(e)));
        }

        @OnEntityUpdated
        public void onUpdated(Entity e, FieldPath[] fps, int n) {
            var m = known("update", e);
            if (m == null) return;
            for (var i = 0; i < n; i++) {
                m.values().put(fps[i], valueHash(peek(e, fps[i])));
            }
        }

        @OnEntityPropertyCountChanged
        public void onPropertyCountChanged(Entity e) {
            var m = known("count change", e);
            if (m == null) return;
            var real = valueHashes(e);
            m.values().keySet().removeIf(fp -> !exists(real, e, fp));
        }

        @OnEntityEntered
        public void onEntered(Entity e) {
            var m = known("enter", e);
            if (m == null) return;
            var values = rebaselineOnEnter ? valueHashes(e) : m.values();
            entities.put(e.getIndex(), new MirrorEntity(m.dtName(), m.serial(), m.handle(), true, values));
        }

        @OnEntityLeft
        public void onLeft(Entity e) {
            var m = known("leave", e);
            if (m == null) return;
            entities.put(e.getIndex(), new MirrorEntity(m.dtName(), m.serial(), m.handle(), false, m.values()));
        }

        @OnEntityDeleted
        public void onDeleted(Entity e) {
            if (entities.remove(e.getIndex()) == null) sequenceViolation("delete unknown", e);
        }

        private MirrorEntity known(String what, Entity e) {
            var m = entities.get(e.getIndex());
            if (m == null) sequenceViolation(what + " unknown", e);
            return m;
        }

        private void sequenceViolation(String what, Entity e) {
            kinds.merge("mirror sequence " + what + " " + e.getDtClass().getDtName(), 1, Integer::sum);
        }
    }

    record Snapshot(String dtName, boolean active, long hash) {
    }

    static Map<Integer, Snapshot> snapshot(Entities entities) {
        var result = new HashMap<Integer, Snapshot>();
        for (var it = entities.stream().iterator(); it.hasNext(); ) {
            Entity e = it.next();
            long hash = e.getSerial();
            for (var value : valueHashes(e).entrySet()) {
                hash += (value.getKey().hashCode() * 31L + value.getValue()) * 0x9E3779B97F4A7C15L;
            }
            result.put(e.getIndex(), new Snapshot(e.getDtClass().getDtName(), e.isActive(), hash));
        }
        return result;
    }

    static int valueHash(Object v) {
        if (v == null) return 0;
        if (v instanceof Object[] a) return Arrays.deepHashCode(a);
        if (v instanceof int[] a) return Arrays.hashCode(a);
        if (v instanceof long[] a) return Arrays.hashCode(a);
        if (v instanceof float[] a) return Arrays.hashCode(a);
        if (v instanceof byte[] a) return Arrays.hashCode(a);
        if (v instanceof Serializer s) return Objects.hash(s.getId().toString(), s.getFieldCount());
        if (v instanceof Float f) return Float.floatToIntBits(f);
        if (v.hashCode() == System.identityHashCode(v)) return v.getClass().getName().hashCode();
        return v.hashCode();
    }

    static Object peek(Entity e, FieldPath fp) {
        try {
            return e.getPropertyForFieldPath(fp);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static boolean exists(Map<FieldPath, Integer> real, Entity e, FieldPath fp) {
        return real.containsKey(fp) || peek(e, fp) != null;
    }

    static Map<FieldPath, Integer> valueHashes(Entity e) {
        var values = new HashMap<FieldPath, Integer>();
        for (var fpi = e.getState().fieldPathIterator(); fpi.hasNext(); ) {
            var fp = fpi.next();
            values.put(fp, valueHash(e.getPropertyForFieldPath(fp)));
        }
        return values;
    }

    record View(String dtName, long identity, boolean active) {
    }

    static String state(boolean active) {
        return active ? "active " : "inactive ";
    }

    static String structuralKind(String prefix, View expected, View actual) {
        if (actual == null) return prefix + "missing " + state(expected.active()) + expected.dtName();
        if (expected == null) return prefix + "extra " + state(actual.active()) + actual.dtName();
        if (!expected.dtName().equals(actual.dtName())) return prefix + "class " + expected.dtName() + " -> " + actual.dtName();
        if (expected.identity() != actual.identity()) return prefix + "identity " + expected.dtName();
        if (expected.active() != actual.active()) {
            return prefix + "activity " + state(expected.active()) + "-> " + state(actual.active()) + expected.dtName();
        }
        return null;
    }

    static String valuesKind(String prefix, View view) {
        return prefix + "values " + state(view.active()) + view.dtName();
    }

    record PathDifference(FieldPath fp, String kind) {
    }

    static boolean isEmptyVectorLength(Entity e, FieldPath fp, int mirrorHash) {
        try {
            return e.getState() instanceof S2EntityState s2
                    && s2.getFieldForFieldPath((S2FieldPath) fp) instanceof VectorField
                    && mirrorHash == valueHash(0);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static List<PathDifference> pathDifferences(MirrorEntity m, Entity e) {
        var real = valueHashes(e);
        var paths = new TreeSet<FieldPath>(FieldPathUtil::compare);
        paths.addAll(m.values().keySet());
        paths.addAll(real.keySet());
        var result = new ArrayList<PathDifference>();
        for (var fp : paths) {
            var mirrorHash = m.values().get(fp);
            if (mirrorHash == null) {
                result.add(new PathDifference(fp, "unannounced in real"));
                continue;
            }
            var realHash = real.get(fp);
            var listed = realHash != null;
            if (!listed) {
                var value = peek(e, fp);
                if (value == null) {
                    if (!isEmptyVectorLength(e, fp, mirrorHash)) {
                        result.add(new PathDifference(fp, "stale in mirror"));
                    }
                    continue;
                }
                realHash = valueHash(value);
            }
            if (!mirrorHash.equals(realHash)) {
                result.add(new PathDifference(fp, listed ? "changed unannounced" : "changed unannounced, not listed by iterator"));
            }
        }
        return result;
    }

    static void describeValueDifferences(MirrorEntity m, Entity e, List<PathDifference> differences, Map<String, Integer> kinds, boolean print) {
        var shown = 0;
        for (var d : differences) {
            kinds.merge("  path " + d.kind(), 1, Integer::sum);
            if (print && shown++ < 8) {
                String name;
                try {
                    name = e.getNameForFieldPath(d.fp());
                } catch (RuntimeException ex) {
                    name = "?";
                }
                System.out.println("    " + e.getDtClass().getDtName() + "#" + e.getIndex() + " " + d.fp() + " " + name + ": " + d.kind()
                        + ", mirror " + m.values().get(d.fp()) + " real value " + display(peek(e, d.fp())));
            }
        }
    }

    static String display(Object v) {
        if (v instanceof Object[] a) return Arrays.deepToString(a);
        if (v instanceof int[] a) return Arrays.toString(a);
        if (v instanceof long[] a) return Arrays.toString(a);
        if (v instanceof float[] a) return Arrays.toString(a);
        return String.valueOf(v);
    }

    static void printKinds(Map<String, Integer> kinds) {
        kinds.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .forEach(e -> System.out.println("  " + e.getValue() + " " + e.getKey()));
    }

    static int compareMirror(Mirror mirror, Entities entities, int detail) {
        var detailed = 0;
        var actual = new TreeMap<Integer, Entity>();
        for (var it = entities.stream().iterator(); it.hasNext(); ) {
            Entity e = it.next();
            actual.put(e.getIndex(), e);
        }
        var indices = new TreeSet<>(mirror.entities.keySet());
        indices.addAll(actual.keySet());
        var differing = 0;
        for (var idx : indices) {
            var m = mirror.entities.get(idx);
            var e = actual.get(idx);
            var expected = e == null ? null : new View(e.getDtClass().getDtName(), Objects.hash(e.getSerial(), e.getHandle()), e.isActive());
            var observed = m == null ? null : new View(m.dtName(), Objects.hash(m.serial(), m.handle()), m.active());
            var kind = structuralKind("mirror ", expected, observed);
            if (kind == null) {
                var differences = pathDifferences(m, e);
                if (!differences.isEmpty()) {
                    kind = valuesKind("mirror ", expected);
                    describeValueDifferences(m, e, differences, mirror.kinds, detailed++ < detail);
                }
            }
            if (kind != null) {
                differing++;
                mirror.kinds.merge(kind, 1, Integer::sum);
            }
        }
        return differing;
    }

    enum Order {
        SHUFFLED, ASCENDING, DESCENDING
    }

    record Options(int step, int detail, boolean linearMirror, int snapshotInterval, long seed, Order order, boolean playAfter, S2EntityStateType s2State) {
    }

    static final class Tally {
        final String stateLabel;
        final String mirrorLabel;
        final Map<String, Integer> kinds = new TreeMap<>();
        final String processorLabel;
        final Map<String, Integer> mirrorKinds = new TreeMap<>();
        final Map<String, Integer> processorKinds = new TreeMap<>();
        int checks;
        int inexact;
        int mirrorInexact;
        int processorInexact;

        Tally(String stateLabel, String mirrorLabel, String processorLabel) {
            this.stateLabel = stateLabel;
            this.mirrorLabel = mirrorLabel;
            this.processorLabel = processorLabel;
        }

        void report(String replay) {
            System.out.println(replay + " " + stateLabel + " " + checks + " inexact " + inexact);
            printKinds(kinds);
            System.out.println(replay + " " + mirrorLabel + " " + checks + " inexact " + mirrorInexact);
            printKinds(mirrorKinds);
            System.out.println(replay + " " + processorLabel + " " + checks + " inexact " + processorInexact);
            printKinds(processorKinds);
        }
    }

    static final class Verifier {
        final String replay;
        final Recorder recorder;
        final Mirror mirror;
        final int detail;
        final EngineId engine;
        ControllableRunner runner;

        Verifier(String replay, Recorder recorder, Mirror mirror, int detail, EngineId engine) {
            this.replay = replay;
            this.recorder = recorder;
            this.mirror = mirror;
            this.detail = detail;
            this.engine = engine;
        }

        void verify(int tick, String what, Tally tally) {
            tally.checks++;
            var entities = runner.getContext().getProcessor(Entities.class);
            var mirrorDiffering = compareMirror(mirror, entities, detail);
            if (mirrorDiffering > 0) {
                tally.mirrorInexact++;
                System.out.println(replay + " " + what + "tick " + tick + " mirror differing " + mirrorDiffering);
            }
            var processorState = ProcessorState.capture(runner.getContext(), engine);
            if (ProcessorState.compare(replay + " " + what + "tick " + tick, recorder.processorStates.get(tick), processorState, tally.processorKinds) > 0) {
                tally.processorInexact++;
            }
            var actual = snapshot(entities);
            var expected = recorder.states.get(tick);
            var indices = new TreeSet<>(expected.keySet());
            indices.addAll(actual.keySet());
            var differing = 0;
            for (var idx : indices) {
                var exp = expected.get(idx);
                var act = actual.get(idx);
                if (Objects.equals(exp, act)) continue;
                differing++;
                var kind = structuralKind("", view(exp), view(act));
                tally.kinds.merge(kind != null ? kind : valuesKind("", view(exp)), 1, Integer::sum);
            }
            if (differing > 0) {
                tally.inexact++;
                System.out.println(replay + " " + what + "tick " + tick + " entities " + expected.size() + " differing " + differing);
            }
        }
    }

    static void check(String replay, Options options) throws Exception {
        EngineId engine;
        try (var source = new MappedFileSource(replay)) {
            engine = source.determineEngineType().getId();
        }
        var recorder = new Recorder(options.step(), engine);
        var probes = ProcessorState.probes(engine);
        var linearKinds = new TreeMap<String, Integer>();
        var linear = new LinearMirror(options.step(), linearKinds, options.detail());
        try (var source = new MappedFileSource(replay)) {
            var processors = new ArrayList<Object>(probes);
            processors.add(recorder);
            if (options.linearMirror()) {
                processors.add(linear);
            }
            var linearRunner = new SimpleRunner(source);
            if (options.s2State() != null) linearRunner.withS2EntityState(options.s2State());
            linearRunner.runWith(processors.toArray());
        }
        if (options.linearMirror()) {
            System.out.println(replay + " linear mirror checks " + linear.checks + " inexact " + linear.inexact);
            printKinds(linearKinds);
        }
        var checkpoints = new ArrayList<>(recorder.states.keySet());
        var ticks = new ArrayList<>(checkpoints);
        switch (options.order()) {
            case SHUFFLED -> Collections.shuffle(ticks, new Random(options.seed()));
            case DESCENDING -> Collections.reverse(ticks);
            case ASCENDING -> {
            }
        }
        var playAfterCount = Math.max(1, checkpoints.size() / 3);
        var seeks = new Tally("seeks", "mirror checks", "processor checks");
        var play = new Tally("play-after checks", "play-after mirror checks", "play-after processor checks");
        var mirror = new Mirror(seeks.mirrorKinds, false);
        var verifier = new Verifier(replay, recorder, mirror, options.detail(), engine);
        try (var source = new MappedFileSource(replay)) {
            var runner = new ControllableRunner(source);
            if (options.s2State() != null) {
                runner.withS2EntityState(options.s2State());
            }
            if (options.snapshotInterval() > 0) {
                runner.withSnapshotSeek(options.snapshotInterval());
            }
            var seekProcessors = new ArrayList<Object>(probes);
            seekProcessors.add(new Seeker());
            seekProcessors.add(mirror);
            runner.runWith(seekProcessors.toArray());
            verifier.runner = runner;
            try {
                for (var tick : ticks) {
                    mirror.phase(seeks.mirrorKinds, false);
                    runner.seek(tick);
                    verifier.verify(tick, "", seeks);
                    if (options.playAfter() && checkpoints.indexOf(tick) < playAfterCount) {
                        mirror.phase(play.mirrorKinds, true);
                        for (var later : checkpoints.subList(checkpoints.indexOf(tick) + 1, checkpoints.size())) {
                            while (runner.getTick() < later) {
                                runner.tick();
                            }
                            verifier.verify(later, "play-after " + tick + " -> ", play);
                        }
                    }
                }
            } finally {
                runner.halt();
                runner.join();
            }
        }
        seeks.report(replay);
        if (options.playAfter()) {
            play.report(replay);
        }
    }

    static View view(Snapshot s) {
        return s == null ? null : new View(s.dtName(), 0, s.active());
    }

    static int intArg(String[] args, int i, int min) {
        if (i >= args.length) {
            fail("missing value for " + args[i - 1]);
        }
        try {
            var value = Integer.parseInt(args[i]);
            if (value < min) {
                fail(args[i - 1] + " must be at least " + min);
            }
            return value;
        } catch (NumberFormatException ex) {
            fail("invalid value for " + args[i - 1] + ": " + args[i]);
            return 0;
        }
    }

    static void fail(String message) {
        System.err.println(message);
        System.err.println("usage: [--step N] [--snapshot INTERVAL] [--linear-mirror] [--mirror-detail N] [--seed N] [--order shuffled|ascending|descending] [--play-after] [--s2-state FLAT|NESTED_ARRAY|TREE_MAP] replay...");
        System.exit(2);
    }

    public static void main(String[] args) throws Exception {
        var step = 3000;
        var detail = 0;
        var linearMirror = false;
        var snapshotInterval = 0;
        var seed = 42L;
        var order = Order.SHUFFLED;
        var playAfter = false;
        S2EntityStateType s2State = null;
        var i = 0;
        for (; i < args.length && args[i].startsWith("--"); i++) {
            switch (args[i]) {
                case "--step" -> step = intArg(args, ++i, 1);
                case "--mirror-detail" -> detail = intArg(args, ++i, 0);
                case "--snapshot" -> snapshotInterval = intArg(args, ++i, 1);
                case "--seed" -> seed = intArg(args, ++i, Integer.MIN_VALUE);
                case "--order" -> {
                    try {
                        order = Order.valueOf(args[++i].toUpperCase());
                    } catch (RuntimeException ex) {
                        fail("invalid value for --order");
                    }
                }
                case "--linear-mirror" -> linearMirror = true;
                case "--play-after" -> playAfter = true;
                case "--s2-state" -> {
                    try {
                        s2State = S2EntityStateType.valueOf(args[++i].toUpperCase());
                    } catch (RuntimeException ex) {
                        fail("invalid value for --s2-state");
                    }
                }
                default -> fail("unknown option " + args[i]);
            }
        }
        var options = new Options(step, detail, linearMirror, snapshotInterval, seed, order, playAfter, s2State);
        for (; i < args.length; i++) {
            check(args[i], options);
        }
    }

}
