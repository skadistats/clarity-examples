# Clarity-examples

This project contains example code for the [clarity replay parser](https://github.com/skadistats/clarity).

## Project structure

The build is split into four Gradle subprojects:

- **`examples/`** — teaching/showcase code you read to learn the Clarity API.
- **`repro/`** — minimal reproducers for specific GitHub issues.
- **`dev/`** — maintainer-only diagnostic tools, dumpers, and send-table inspectors.
- **`shared/`** — reusable components consumed by the example subprojects (for example, `ReplayChooser`). Not a directory-per-example tree.

Each subproject has its own `src/main/java/` tree and auto-generates `<name>Run` / `<name>Package` Gradle tasks for every example directory it contains.

## Introduction

Clarity 2 uses an event based approach to replay analysis. To use it, you have to supply one or more
processors to clarity. A processor is a simple POJO, that you enrich with annotations, which tell
clarity what kind of data you want to receive.
 
This simple yet fully working example prints all messages from all chat (Source 2):

```java
public class AllChatProcessor {
    @OnMessage(S2UserMessages.CUserMessageSayText2.class)
    public void onMessage(Context ctx, S2UserMessages.CUserMessageSayText2 message) {
        System.out.format("%s: %s\n", message.getParam1(), message.getParam2());
    }
    public static void main(String[] args) throws Exception {
        // 1) create an input source from the replay (try-with-resources closes it)
        try (Source source = new MappedFileSource("replay.dem")) {
            // 2) create a simple runner that will read the replay once
            SimpleRunner runner = new SimpleRunner(source);
            // 3) create an instance of your processor
            AllChatProcessor processor = new AllChatProcessor();
            // 4) and hand it over to the runner
            runner.runWith(processor);
        }
    }
}
```

The main method does the following:

1. Creates a source from the replay file. In this case, a `MappedFileSource` is used, which needs a locally available file
   to work. This is the fastest implementation, but there is also an `InputStreamSource`, which lets you create a source
   from any `InputStream` you can come up with. `Source` is `AutoCloseable`, so we wrap it in try-with-resources to make
   sure the underlying file handle / mapping is released when the run finishes.
2. Create a runner with your source. The runner is what drives the replay analysis. The `SimpleRunner` we use in this case
   will simply run over the whole replay once. There is also a more sophisticated `ControllableRunner`, which uses a separate
   thread for doing the work, and which allows seeking back and forth in the replay.
3. Create an instance of your processor. Please note that you are not limited to only using one processor, and clarity itself
   contains a lot of processors that might take part in the run if what you requested requires it.
4. This starts the processing run. Your annotated method `onMessage()` will be called back whenever clarity finds an
   allchat-message in the replay.

### Filtering entities by class

If your processor only cares about a handful of entity classes (e.g. just
players and gamerules), you can tell the runner to drop the rest before they
are ever materialized. The runner accepts a `Predicate<DTClass>` via
`withEntityFilter(...)` — entities whose class returns `false` are consumed
from the wire (so the bitstream cursor stays aligned), but no Java-side
`Entity` is allocated, no listeners fire, and `entities.getByIndex(id)`
returns `null` for them:

```java
try (Source source = new MappedFileSource("replay.dem")) {
    SimpleRunner runner = new SimpleRunner(source);
    runner.withEntityFilter(dt -> {
        var name = dt.getDtName();
        return name.equals("CDOTAPlayer") || name.equals("CDOTAGamerulesProxy");
    });
    runner.runWith(processor);
}
```

The filter must be set before `runWith(...)`; calling it after the parse has
started throws `IllegalStateException`. Exceptions thrown from inside the
predicate propagate and terminate the parse — the parser never swallows
them or defaults to include/exclude.

### Building / running the examples

All provided examples can be build with Gradle. The build process yields a fat jar, that is a jar 
containing all the dependencies, which can be called from the command line easily without having to 
set a correct classpath. Alternatively, you can use Gradle to run an example directly.

All following commands have to be issued in the root of the project. Task names are the leaf example
directory name — resolved unqualified when unique across subprojects, or as `:<subproject>:<name>Run`
when you want to be explicit.

#### Building

Windows:

    gradlew.bat <exampleName>Package

Linux / Mac:

    ./gradlew <exampleName>Package

Qualified form (always works):

    ./gradlew :examples:<exampleName>Package
    ./gradlew :dev:<exampleName>Package

#### Running the built jar

Jars are produced in the owning subproject's `build/libs/` (e.g. `examples/build/libs/allchat.jar`,
`dev/build/libs/dtinspector.jar`).

Windows:

    java -jar <subproject>\build\libs\<exampleName>.jar replay.dem

Linux / Mac:

    java -jar <subproject>/build/libs/<exampleName>.jar replay.dem

#### Running from Gradle

Windows:

    gradlew.bat <exampleName>Run --args "path\to\replay.dem"

Linux / Mac:

    ./gradlew <exampleName>Run --args "path/to/replay.dem"

Qualified form (always works):

    ./gradlew :examples:<exampleName>Run --args "path/to/replay.dem"

#### Launcher

`./gradlew :shared:launcher` opens a window listing all examples; pick one and a replay to run it.


### Logging

Clarity uses the logback-library for logging. You can enable logging for certain packages by changing
`<subproject>/src/main/resources/logback.xml` (one copy per content subproject).

## Examples

Every example has a class comment in its `Main.java` explaining what it demonstrates and how to run it.

| Example | What it shows | Games |
|---|---|---|
| `allchat` | `@OnMessage` on a user message; the minimal processor | Source 2 |
| `combatlog` | `@OnCombatLogEntry`, formatting combat log entries | Dota 2 (S1, S2) |
| `cooldowns` | custom events with `@Provides` / `@Initializer`, entity lookups | Dota 2 (S2) |
| `dumpmana` | `@OnEntityCreated` / `@OnEntityUpdated`, resolving a `FieldPath` by name | Dota 2 |
| `gameevent` | `@OnGameEvent` for all game events | all |
| `header` | `Clarity.headerForFile`, no runner | all except CS:GO (S1) |
| `info` | `Clarity.infoForFile`, reading the file info record | all |
| `lifestate` | custom spawn/dying/died events from `m_lifeState` changes | Dota 2 |
| `livesource` | `LiveSource` on a replay that is still being written | all |
| `matchend` | `ControllableRunner.seek` to the last tick, reading the scoreboard entities | Dota 2 (S1, S2) |
| `metadata` | `Clarity.metadataForFile` on a Dota match metadata file | Dota 2 (S2) |
| `modifiers` | `@OnModifierAdded` / `@OnModifierChanged` / `@OnModifierRemoved` | Dota 2, Deadlock |
| `particles` | particle manager messages, `@Insert`, `Entities.getByHandle` | Dota 2, CS2, Deadlock |
| `position` | hero positions from cell + vector properties, `@OnTickEnd` | Dota 2 (S2) |
| `propertychange` | `@OnEntityPropertyChanged` with class and property patterns | Dota 2 (S2) |
| `resources` | `Resources`: resolving model handles to resource paths | Source 2 |
| `s1tempentities` | `@OnTempEntity` | Source 1 |
| `s2dotatempentities` | Dota temp entity user messages | Dota 2 (S2) |
| `s2effectdispatch` | a custom event resolving names through a string table | Source 2 |
| `seek` | `ControllableRunner.seek` benchmark | all |
| `spawngroups` | spawn group messages and manifests | Source 2 |
| `stuns` | stun time per hero from `@OnModifierAdded` / `@OnModifierRemoved`, checked against combat log and game stat | Dota 2 (S2) |
| `tick` | `@OnTickStart` / `@OnTickEnd` and synthetic ticks | all |

### AllChat


You can find an executable example of the example above under [skadistats.clarity.examples.allchat.Main.java](./examples/src/main/java/skadistats/clarity/examples/allchat/Main.java).
Follow the instructions above to build and run it with

    <exampleName> = allchat

### Watching the data in real time

[Clarity Analyzer](https://github.com/spheenik/clarity-analyzer) is nifty little JavaFX Application 
that lets you see all the entity data in the replay in real time.
 
![Clarity Analyzer](images/clarity-analyzer.png)

### Showing the combat log

This example *almost* replicates what is shown on the combat log from the game.
It has problems with finding out if some modifier applied to a unit is a buff or a debuff, 
and it doesn't know how to convert the technical hero names to plain english... but otherwise it has it all :)

You can find it under [skadistats.clarity.examples.combatlog.Main.java](./examples/src/main/java/skadistats/clarity/examples/combatlog/Main.java).
Follow the instructions above to build and run it with

    <exampleName> = combatlog

### Show stats at the end of the game

This example shows how to use the `PlayerResource` entity as well as the `ControllableRunner`.
It outputs the score table at the end of the match. For getting to the result as fast as possible, it does not
run the complete replay, but instead uses the `ControllableRunner` in full packet mode to directly seek to the last tick
in the replay.

You can find it under [skadistats.clarity.examples.matchend.Main.java](./examples/src/main/java/skadistats/clarity/examples/matchend/Main.java).
Follow the instructions above to build and run it with

    <exampleName> = matchend

### Seeking in a replay

This example benchmarks random seeking with the `ControllableRunner`.

`ControllableRunner` has two seek modes, chosen before the run starts. `withFullPacketSeek()` (the default) jumps to the
last full packet before the target without playing the replay. That is fast, but not exact on every engine.
`withSnapshotSeek(interval)` takes snapshots of the processor state while playing forward and restores them on seeks.
That is exact, but a tick is first reached by playing the replay forward to it, and each snapshot needs roughly 0.6 to 3.7 MB.
Pass a snapshot interval in ticks as second argument for snapshot mode, otherwise full packet mode is used.

You can find it under [skadistats.clarity.examples.seek.Main.java](./examples/src/main/java/skadistats/clarity/examples/seek/Main.java).
Follow the instructions above to build and run it with

    <exampleName> = seek

### Tracking spawns / deaths

This example shows how to write a processor that provides events related to the lifestate of an entity.
The processor provides 3 new events (`@OnEntitySpawned`, `@OnEntityDying` and `@OnEntityDied`) and an associated
main class that uses them.

You can find the processor under [skadistats.clarity.examples.lifestate.SpawnsAndDeaths.java](./examples/src/main/java/skadistats/clarity/examples/lifestate/SpawnsAndDeaths.java),
and the class that uses it under [skadistats.clarity.examples.lifestate.Main.java](./examples/src/main/java/skadistats/clarity/examples/lifestate/Main.java). 

Follow the instructions above to build and run it with

    <exampleName> = lifestate

### Tracking ability / item cooldowns

This example builds on the same pattern as `lifestate` and shows how to write a processor that
provides events for ability and item cooldown transitions. It watches the `m_fCooldown` property
on every entity that has it (i.e. all `CDOTABaseAbility` and `CDOTA_Item` subclasses) and resolves
the owning hero via `m_hOwnerEntity`, so the events tell you both *what* went on cooldown and *who*
it belongs to.

The processor provides three new events:

- `@OnAbilityCooldownStart(Entity ability, Entity owner, Float endTime)` — fires when an ability
  or item is used and its cooldown begins. `endTime` is the absolute game time at which the
  cooldown will expire.
- `@OnAbilityCooldownEnd(Entity ability, Entity owner)` — fires when a cooldown reaches its
  natural expiration. Since this is not a property change, it is implemented by polling the
  current game time (read from `CDOTAGamerulesProxy`) at the end of each tick and firing for
  every pending cooldown whose end time has passed.
- `@OnAbilityCooldownReset(Entity ability, Entity owner)` — fires when the cooldown is cleared
  before its natural expiration, e.g. after a Refresher Orb.

You can find the processor under [skadistats.clarity.examples.cooldowns.Cooldowns.java](./examples/src/main/java/skadistats/clarity/examples/cooldowns/Cooldowns.java),
and the class that uses it under [skadistats.clarity.examples.cooldowns.Main.java](./examples/src/main/java/skadistats/clarity/examples/cooldowns/Main.java).

Follow the instructions above to build and run it with

    <exampleName> = cooldowns

### Retrieving basic game info

For retrieving the basic game information (players, picks, bans, who won), 
you do not need to iterate the replay. You can retrieve that info with the following code

```Java
public class Main {
    public static void main(String[] args) throws Exception {
        CDemoFileInfo info = Clarity.infoForFile(args[0]);
        System.out.println(info);
    }
}
```

You can find this example under [skadistats.clarity.examples.info.Main.java](./examples/src/main/java/skadistats/clarity/examples/info/Main.java).
Follow the instructions above to build and run it with

    <exampleName> = info


### Send table inspection

Dota 2 is a game made with the Source engine from Valve. Source manages a set of networked entities
which exist on the server and are propagated to the client. A lot of stuff you see in a dota match is a networked entity,
for example the heros, creeps and buildings, but also statistical information about the game, like
the current game time, scoreboard, etc. You can find some information about networked entities in the 
[Valve Developer Community Wiki](https://developer.valvesoftware.com/wiki/Networking_Entities).

Since the Dota client is constantly changing and improving, there is no fixed format for what data (properties) these
entities contain. To be able to replay a replay recorded on an old client on a newer version, the replay 
contains definitions of exactly what entities with what properties it contains. These definitions are
called send tables.

This example shows the format of the entity data in a certain replay.

You can find it under [skadistats.clarity.examples.dev.dtinspector.Main.java](./dev/src/main/java/skadistats/clarity/examples/dev/dtinspector/Main.java).
Follow the instructions above to build and run it with

    <exampleName> = dtinspector
	
and it will open a window which lets you explore the send tables in an interactive manner.


## Under the hood

### Events / Providers

Clarity is driven by a small annotation driven event system. Clarity provides basic events, like `@OnMessage`,
which is used to get a callback whenever a message of a certain type is found in the replay.

If you want, you can subscribe to those events directly, for example to create a dump of the replay.

But those events can also be used to listen for certain data in the replay and refine the raw data into more
sophisticated events. One example from Clarity is the `GameEvents` processor, which listens for raw messages of type
`CSVCMsg_GameEventList` and `CSVCMsg_GameEvent` and transforms their content into an easier to use form:

```java
@Provides(OnGameEvent.class) // 1. register as a provider for @OnGameEvent
public class GameEvents {
    @OnMessage(NetMessages.CSVCMsg_GameEventList.class)
    public void onGameEventList(Context ctx, NetMessages.CSVCMsg_GameEventList message) {
        // 2. process the incoming message, and create GameEventDescriptors from it  
    }
    @OnMessage(NetworkBaseTypes.CSVCMsg_GameEvent.class)
    public void onGameEvent(Context ctx, NetworkBaseTypes.CSVCMsg_GameEvent message) {
        // 3. use the GameEventDescriptors from 2, to create a single GameEvent
        GameEvent e = new GameEvent(descriptor);
        // 4. raise @OnGameEvent
        OnGameEvent.Event ev = ctx.createEvent(OnGameEvent.class);
        ev.raise(e);
    }
```

1. the `@Provides`-annotation tells clarity that this processor is able to supply `@OnGameEvent` events.
   So whenever some processor gets added to the run that listens for this event, Clarity will make sure an instance
   of `GameEvents` is also part of the run to supply those events.
2. The exact structure of game events in this replay is encoded in a `CSVCMsg_GameEventList` message.
3. Create a single `GameEvent`, by using the descriptors created in 2.
4. fire the `@OnGameEvent` event, passing the created `GameEvent` as parameter.

Another example for creating your own event provider is [a provider for spawn / death events](./examples/src/main/java/skadistats/clarity/examples/lifestate/SpawnsAndDeaths.java).

### Context

The first parameter on any event listener called by Clarity is a `Context` object.
You can use it to do useful stuff:

```java
public class Context {
    // 1. get a reference to another processor also taking part in the run
    public <T> T getProcessor(Class<T> processorClass) {}
    // 2. query the current tick
    public int getTick() {}
    // 3. query the engine type the replay was recorded with
    public EngineType getEngineType() {}
    // 4. query the build number the replay was recorded with (Source 2 only)
    public int getBuildNumber() {}
    // 5. query the game version the replay was recorded with (Source 2 only)
    public int getGameVersion() {}
    // 6. query the tick interval in milliseconds
    public float getMillisPerTick() {}
    // 7. inspect the entity filter set on the runner (null if none)
    public Predicate<DTClass> getEntityFilter() {}
    // 8. raise an event yourself
    public <A extends Annotation, E extends Event<A>> E createEvent(Class<A> eventType) {}
}
```

1. Often times you need a reference to another processor. You could get a reference to the mentioned `GameEvents` processor
   by calling `ctx.getProcessor(GameEvents.class)`.
2. returns the current tick
3. returns the type of engine (Source 1 or 2) the replay was recorded with.
4. if the replay was recorded with Source 2, this will give you the build number of the server that recorded the replay
5. if the replay was recorded with Source 2, this will give you the game version
6. returns the tick interval in milliseconds (useful for converting ticks to wall-clock time)
7. returns the per-class entity filter the runner was configured with via `withEntityFilter(...)`, or `null` if no filter is set (the default).
8. this function can be used to create events yourself.

