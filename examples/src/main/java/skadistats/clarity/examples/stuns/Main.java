package skadistats.clarity.examples.stuns;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import skadistats.clarity.examples.shared.Category;
import skadistats.clarity.examples.shared.Example;
import skadistats.clarity.examples.shared.ReplayChooser;
import skadistats.clarity.event.Insert;
import skadistats.clarity.model.CombatLogEntry;
import skadistats.clarity.model.Entity;
import skadistats.clarity.model.FieldPath;
import skadistats.clarity.processor.entities.Entities;
import skadistats.clarity.processor.entities.OnEntityCreated;
import skadistats.clarity.processor.entities.OnEntityPropertyChanged;
import skadistats.clarity.processor.entities.UsesEntities;
import skadistats.clarity.processor.gameevents.OnCombatLogEntry;
import skadistats.clarity.processor.modifiers.Modifier;
import skadistats.clarity.processor.modifiers.OnModifierAdded;
import skadistats.clarity.processor.modifiers.OnModifierRemoved;
import skadistats.clarity.processor.modifiers.UsesModifiers;
import skadistats.clarity.processor.reader.OnTickEnd;
import skadistats.clarity.processor.runner.SimpleRunner;
import skadistats.clarity.source.MappedFileSource;
import skadistats.clarity.util.TextTable;
import skadistats.clarity.wire.dota.common.proto.DOTACombatLog;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Measures how long each Dota 2 hero was stunned, and how long each hero stunned others (Source 2 only).
 *
 * <p>Uses {@link OnModifierAdded} and {@link OnModifierRemoved}: a modifier named in {@link #STUN_MODIFIERS} is a
 * stun, and it lasts from the game time of its ADDED event to the game time of its REMOVED event. Renewals need no
 * handling because the modifier stays active until it is removed. The game time is read from the game rules entity
 * ({@code m_pGameRules.m_fGameTime}), which stands still while the game is paused, as the modifiers do.
 * <ul>
 * <li><b>stunned</b>: the union of the stun intervals on the hero, so overlapping stuns count once.</li>
 * <li><b>dealt</b>: the sum over the stun modifiers the hero cast on heroes, overlapping or not. The caster is
 * followed along {@code m_hOwnerEntity} up to a hero, so summons count for their owner.</li>
 * </ul>
 * Stun modifiers have no common marker, so {@link #STUN_MODIFIERS} is a list of names and can only be as complete as
 * the abilities it knows; it also holds roots, hexes and other disables that the game counts as stun time. A modifier
 * whose lifetime is longer than its stun (such as {@code modifier_invoker_cold_snap}) does not belong in it. Stuns
 * still active when the replay ends stop at the last tick.
 *
 * <p>To judge the numbers it prints two references beside them. The combat log columns sum {@code stun_duration} of the
 * {@code DOTA_COMBATLOG_MODIFIER_ADD} entries, which is the planned duration before any dispel or reduction. The
 * last column is the game's own per-player {@code m_fStuns} from the team data entities; it is missing in replays
 * that predate those entities. Rows are the heroes that exist in the replay, without illusions.
 *
 * <p>Run:
 * <pre>
 * ./gradlew :examples:stunsRun --args "path/to/replay.dem"
 * </pre>
 */
@UsesEntities
@UsesModifiers
@Example(name = "stuns", description = "Measure stun time per hero from stun modifiers", category = Category.DOCS)
public class Main {

    private static final Set<String> STUN_MODIFIERS = Set.of(
            "modifier_stunned",
            "modifier_bashed",
            "modifier_roshan_bash",
            "modifier_earthshaker_fissure_stun",
            "modifier_sandking_impale",
            "modifier_lion_impale",
            "modifier_windrunner_shackle_shot",
            "modifier_invoker_cold_snap_freeze",
            "modifier_invoker_tornado",
            "modifier_eul_cyclone",
            "modifier_sheepstick_debuff",
            "modifier_lion_voodoo",
            "modifier_ember_spirit_searing_chains",
            "modifier_meepo_earthbind",
            "modifier_ancientapparition_coldfeet_freeze",
            "modifier_medusa_stone_gaze_stone",
            "modifier_knockback"
    );

    private static final String NONE = "";
    private static final int NO_HANDLE = 0xFFFFFF;

    private record Interval(float start, float end) {}

    private record Stun(float start, int parent, int caster) {}

    private record Closed(int parent, int caster, float start, float end) {}

    private static class Totals {
        float stunned;
        int count;
        float dealt;
        float logStunned;
        float logDealt;
        Float stat;
    }

    private final Logger log = LoggerFactory.getLogger(Main.class);

    @Insert
    private Entities entities;

    private Entity rules;
    private FieldPath gameTimePath;
    private float gameTime;

    private final Map<Integer, Stun> active = new HashMap<>();
    private final List<Closed> closed = new ArrayList<>();

    private final Map<Integer, String> heroKeyByHandle = new HashMap<>();
    private final Map<Integer, Integer> selectedHeroByPlayer = new HashMap<>();
    private final Map<Integer, Integer> teamByPlayer = new HashMap<>();
    private final Map<String, Float> statByTeamPos = new HashMap<>();
    private final Map<String, Float> logStunned = new HashMap<>();
    private final Map<String, Float> logDealt = new HashMap<>();

    @OnEntityCreated(classPattern = ".*GamerulesProxy")
    public void onRulesCreated(Entity e) {
        rules = e;
        gameTimePath = e.getFieldPathForName("m_pGameRules.m_fGameTime");
        if (gameTimePath == null) {
            gameTimePath = e.getFieldPathForName("dota_gamerules_data.m_fGameTime");
        }
    }

    @OnEntityCreated(classPattern = ".*Unit_Hero_.*")
    public void onHeroCreated(Entity e) {
        if (e.hasProperty("m_hReplicatingOtherHeroModel") && e.<Integer>getProperty("m_hReplicatingOtherHeroModel") == NO_HANDLE) {
            heroKeyByHandle.put(e.getHandle(), heroKey(e.getDtClass().getDtName()));
        }
    }

    @OnTickEnd
    public void onTickEnd(boolean synthetic) {
        if (rules != null && gameTimePath != null) {
            gameTime = rules.getPropertyForFieldPath(gameTimePath);
        }
    }

    @OnModifierAdded
    public void onAdded(Modifier m) {
        if (STUN_MODIFIERS.contains(m.getName())) {
            active.put(m.getSerial(), new Stun(now(), m.getParent(), owner(m.getCaster())));
        }
    }

    @OnModifierRemoved
    public void onRemoved(Modifier m) {
        Stun stun = active.remove(m.getSerial());
        if (stun != null) {
            close(stun, now());
        }
    }

    private int owner(int caster) {
        int handle = caster;
        for (int hop = 0; hop < 3 && handle != NO_HANDLE; hop++) {
            if (heroKeyByHandle.containsKey(handle)) return handle;
            Entity e = entities.getByHandle(handle);
            if (e == null || !e.hasProperty("m_hOwnerEntity")) break;
            handle = e.getProperty("m_hOwnerEntity");
        }
        return caster;
    }

    private float now() {
        return rules != null && gameTimePath != null ? rules.getPropertyForFieldPath(gameTimePath) : gameTime;
    }

    private void close(Stun stun, float end) {
        closed.add(new Closed(stun.parent(), stun.caster(), stun.start(), end));
    }

    // The planned duration: the combat log has no entry for what a dispel cut short.
    @OnCombatLogEntry
    public void onCombatLogEntry(CombatLogEntry cle) {
        if (cle.getType() != DOTACombatLog.DOTA_COMBATLOG_TYPES.DOTA_COMBATLOG_MODIFIER_ADD || cle.getStunDuration() <= 0) {
            return;
        }
        if (cle.isTargetHero() && !cle.isTargetIllusion()) {
            logStunned.merge(heroKey(cle.getTargetName()), cle.getStunDuration(), Float::sum);
        }
        if (cle.isAttackerHero() && !cle.isAttackerIllusion()) {
            logDealt.merge(heroKey(cle.getAttackerName()), cle.getStunDuration(), Float::sum);
        }
    }

    @OnEntityPropertyChanged(classPattern = "CDOTA_PlayerResource", propertyPattern = "m_vecPlayerTeamData\\.\\d+\\.m_hSelectedHero")
    public void onSelectedHero(Entity e, FieldPath fp) {
        selectedHeroByPlayer.put(slot(e.getNameForFieldPath(fp)), e.getPropertyForFieldPath(fp));
    }

    @OnEntityPropertyChanged(classPattern = "CDOTA_PlayerResource", propertyPattern = "m_vecPlayerData\\.\\d+\\.m_iPlayerTeam")
    public void onPlayerTeam(Entity e, FieldPath fp) {
        teamByPlayer.put(slot(e.getNameForFieldPath(fp)), e.getPropertyForFieldPath(fp));
    }

    @OnEntityPropertyChanged(classPattern = "CDOTA_Data(Radiant|Dire)", propertyPattern = "m_vecDataTeam\\.\\d+\\.m_fStuns")
    public void onStuns(Entity e, FieldPath fp) {
        statByTeamPos.put(e.getDtClass().getDtName() + slot(e.getNameForFieldPath(fp)), e.getPropertyForFieldPath(fp));
    }

    private static int slot(String propertyName) {
        return Integer.parseInt(propertyName.split("\\.")[1]);
    }

    /** "CDOTA_Unit_Hero_Life_Stealer" and "npc_dota_hero_life_stealer" both become "lifestealer". */
    private static String heroKey(String name) {
        if (name == null) return NONE;
        return name.replaceFirst("^(?i)(npc_dota_hero_|[A-Za-z_]*Unit_Hero_)", "").replace("_", "").toLowerCase();
    }

    private static float union(List<Interval> intervals) {
        intervals.sort((a, b) -> Float.compare(a.start(), b.start()));
        float total = 0;
        float end = Float.NEGATIVE_INFINITY;
        for (Interval i : intervals) {
            float start = Math.max(i.start(), end);
            if (i.end() > start) {
                total += i.end() - start;
            }
            end = Math.max(end, i.end());
        }
        return total;
    }

    private void printTable() {
        active.values().forEach(stun -> close(stun, gameTime));
        active.clear();

        Map<String, Totals> rows = new TreeMap<>();
        heroKeyByHandle.values().forEach(key -> rows.computeIfAbsent(key, k -> new Totals()));

        Map<Integer, Integer> nextPos = new HashMap<>();
        for (int player : new TreeSet<>(selectedHeroByPlayer.keySet())) {
            Integer team = teamByPlayer.get(player);
            String key = heroKeyByHandle.get(selectedHeroByPlayer.get(player));
            if (key == null || team == null || (team != 2 && team != 3)) continue;
            int pos = nextPos.merge(team, 1, Integer::sum) - 1;
            rows.get(key).stat = statByTeamPos.get((team == 2 ? "CDOTA_DataRadiant" : "CDOTA_DataDire") + pos);
        }

        Map<Integer, List<Interval>> intervalsByHero = new HashMap<>();
        for (Closed c : closed) {
            if (!heroKeyByHandle.containsKey(c.parent())) continue;
            intervalsByHero.computeIfAbsent(c.parent(), k -> new ArrayList<>()).add(new Interval(c.start(), c.end()));
            String casterKey = heroKeyByHandle.get(c.caster());
            if (casterKey != null) rows.get(casterKey).dealt += c.end() - c.start();
        }
        intervalsByHero.forEach((handle, intervals) -> {
            Totals t = rows.get(heroKeyByHandle.get(handle));
            t.stunned = union(intervals);
            t.count = intervals.size();
        });
        rows.forEach((key, t) -> {
            t.logStunned = logStunned.getOrDefault(key, 0f);
            t.logDealt = logDealt.getOrDefault(key, 0f);
        });

        TextTable table = new TextTable.Builder()
                .addColumn("Hero", TextTable.Alignment.LEFT)
                .addColumn("stunned (s)", TextTable.Alignment.RIGHT)
                .addColumn("count", TextTable.Alignment.RIGHT)
                .addColumn("dealt (s)", TextTable.Alignment.RIGHT)
                .addColumn("log stunned (s)", TextTable.Alignment.RIGHT)
                .addColumn("log dealt (s)", TextTable.Alignment.RIGHT)
                .addColumn("game stat (s)", TextTable.Alignment.RIGHT)
                .build();
        int r = 0;
        for (Map.Entry<String, Totals> row : rows.entrySet()) {
            Totals t = row.getValue();
            table.setData(r, 0, row.getKey());
            table.setData(r, 1, String.format("%.1f", t.stunned));
            table.setData(r, 2, t.count);
            table.setData(r, 3, String.format("%.1f", t.dealt));
            table.setData(r, 4, String.format("%.1f", t.logStunned));
            table.setData(r, 5, String.format("%.1f", t.logDealt));
            table.setData(r, 6, t.stat != null ? String.format("%.1f", t.stat) : "-");
            r++;
        }
        System.out.println(table);
    }

    public void run(String[] args) throws Exception {
        long tStart = System.currentTimeMillis();
        String replay = ReplayChooser.choose(args);
        if (replay == null) return;
        try (MappedFileSource source = new MappedFileSource(replay)) {
            new SimpleRunner(source).runWith(this);
        }
        printTable();
        log.info("total time taken: {}s", (System.currentTimeMillis() - tStart) / 1000.0);
    }

    public static void main(String[] args) throws Exception {
        new Main().run(args);
    }

}
