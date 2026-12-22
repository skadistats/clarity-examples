package skadistats.clarity.examples.particles;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import skadistats.clarity.event.Insert;
import skadistats.clarity.model.Entity;
import skadistats.clarity.model.s1.ParticleAttachmentType;
import skadistats.clarity.processor.entities.Entities;
import skadistats.clarity.processor.entities.UsesEntities;
import skadistats.clarity.processor.reader.OnMessage;
import skadistats.clarity.processor.runner.Context;
import skadistats.clarity.processor.runner.SimpleRunner;
import skadistats.clarity.processor.stringtables.StringTables;
import skadistats.clarity.processor.stringtables.UsesStringTable;
import skadistats.clarity.source.MappedFileSource;
import skadistats.clarity.wire.dota.s1.proto.DOTAS1UserMessages;
import skadistats.clarity.wire.shared.common.proto.CommonNetworkBaseTypes.CMsgVector;
import skadistats.clarity.wire.shared.demo.proto.DemoUserMessages;
import skadistats.clarity.examples.shared.ReplayChooser;
import skadistats.clarity.examples.shared.Category;
import skadistats.clarity.examples.shared.Example;

/**
 * Logs the particle effects that the game creates, updates and destroys, as reported by particle manager user messages.
 *
 * <p>Demonstrates {@link OnMessage} with a message class, a user message that Clarity unpacks and delivers like any
 * other message, reading a string table by name ({@link UsesStringTable}, {@link StringTables}), and {@link Insert} to receive the {@link Entities} and {@link Context} objects
 * as fields. Create and update-entity messages carry an entity handle, which is resolved with
 * {@link Entities#getByHandle(int)}; the log shows the entity's class name, or {@code NOT_FOUND} if no matching
 * entity exists. Event types without a dedicated formatter are logged with the message's {@code toString()}.
 *
 * <p>Dota 2 on Source 1 sends its own message, {@code CDOTAUserMsg_ParticleManager}; Dota 2 on Source 2,
 * Counter-Strike 2 and Deadlock send {@code CUserMsg_ParticleManager}. The example has a handler for each, so it can run
 * on all of those replays. On Source 1 the effect of a create message is an index into the string table
 * {@code ParticleEffectNames} and is logged as the name, if the table has it by then; elsewhere the raw value is logged. The attach type is a plain integer on the wire. For Source 1 engines (Dota 2 S1, CS:GO) it is
 * decoded with {@code ParticleAttachmentType}; Clarity has no attachment enum for Source 2, so there the raw value is
 * logged. Logs the total run time.
 *
 * <p>Run:
 * <pre>
 * ./gradlew :examples:particlesRun --args "path/to/replay.dem"
 * </pre>
 */
@UsesEntities
@UsesStringTable("ParticleEffectNames")
@Example(name = "particles", description = "Parse and log particle manager events", category = Category.DOCS)
public class Main {

    private final Logger log = LoggerFactory.getLogger(Main.class);

    // @Insert fields are filled by the runtime when the processor is registered.
    @Insert
    private Entities entities;
    @Insert
    private Context context;
    @Insert
    private StringTables stringTables;

    private String attachTypeName(int attachType) {
        return switch (context.getEngineType().getId()) {
            case DOTA_S1, CSGO -> String.valueOf(ParticleAttachmentType.forId(attachType));
            default -> String.valueOf(attachType);
        };
    }

    private int getTick() {
        return context.getTick();
    }

    // Matches the exact message class; the handler is only called for particle manager messages.
    @OnMessage(DemoUserMessages.CUserMsg_ParticleManager.class)
    public void onMessage(DemoUserMessages.CUserMsg_ParticleManager message) {
        int index = message.getIndex();
        switch (message.getType()) {
            case GAME_PARTICLE_MANAGER_EVENT_CREATE -> {
                var create = message.getCreateParticle();
                logCreate(index, create.getEntityHandle(), create.getParticleNameIndex(), create.getAttachType());
            }
            case GAME_PARTICLE_MANAGER_EVENT_UPDATE -> {
                var update = message.getUpdateParticle();
                logUpdate(index, update.getControlPoint(), update.getPosition());
            }
            case GAME_PARTICLE_MANAGER_EVENT_UPDATE_ORIENTATION -> {
                var orient = message.getUpdateParticleOrient();
                logUpdateOrientation(index, orient.getControlPoint(), orient.getForward(), orient.getDeprecatedRight(), orient.getUp());
            }
            case GAME_PARTICLE_MANAGER_EVENT_UPDATE_ENT -> {
                var update = message.getUpdateParticleEnt();
                logUpdateEnt(index, update.getEntityHandle(), update.getControlPoint(), update.getAttachType(), update.getAttachment(), update.getIncludeWearables());
            }
            case GAME_PARTICLE_MANAGER_EVENT_DESTROY -> logDestroy(index, message.getDestroyParticle().getDestroyImmediately());
            case GAME_PARTICLE_MANAGER_EVENT_RELEASE -> logRelease(index);
            default -> log.info(message.toString());
        }
    }

    // The Source 1 message has the same layout for these events, but is a class of its own.
    @OnMessage(DOTAS1UserMessages.CDOTAUserMsg_ParticleManager.class)
    public void onMessage(DOTAS1UserMessages.CDOTAUserMsg_ParticleManager message) {
        int index = message.getIndex();
        switch (message.getType()) {
            case GAME_PARTICLE_MANAGER_EVENT_CREATE -> {
                var create = message.getCreateParticle();
                var effectNames = stringTables.forName("ParticleEffectNames");
                int nameIndex = create.getParticleNameIndex();
                // The message can arrive before the table has the entry; the index is logged in that case.
                Object effect = effectNames.hasIndex(nameIndex) ? effectNames.getNameByIndex(nameIndex) : nameIndex;
                // The Source 1 handle has no default value, so an absent one has to be checked for.
                int entityHandle = create.hasEntityHandle() ? create.getEntityHandle() : context.getEngineType().emptyHandle();
                logCreate(index, entityHandle, effect, create.getAttachType());
            }
            case GAME_PARTICLE_MANAGER_EVENT_UPDATE -> {
                var update = message.getUpdateParticle();
                logUpdate(index, update.getControlPoint(), update.getPosition());
            }
            case GAME_PARTICLE_MANAGER_EVENT_UPDATE_ORIENTATION -> {
                var orient = message.getUpdateParticleOrient();
                logUpdateOrientation(index, orient.getControlPoint(), orient.getForward(), orient.getRight(), orient.getUp());
            }
            case GAME_PARTICLE_MANAGER_EVENT_UPDATE_ENT -> {
                var update = message.getUpdateParticleEnt();
                int entityHandle = update.hasEntityHandle() ? update.getEntityHandle() : context.getEngineType().emptyHandle();
                logUpdateEnt(index, entityHandle, update.getControlPoint(), update.getAttachType(), update.getAttachment(), update.getIncludeWearables());
            }
            case GAME_PARTICLE_MANAGER_EVENT_DESTROY -> logDestroy(index, message.getDestroyParticle().getDestroyImmediately());
            case GAME_PARTICLE_MANAGER_EVENT_RELEASE -> logRelease(index);
            default -> log.info(message.toString());
        }
    }

    // A handle is entity index plus serial; getByHandle returns null if the slot is empty or holds a different entity.
    private String entityName(int entityHandle) {
        Entity entity = entities.getByHandle(entityHandle);
        return entity == null ? "NOT_FOUND" : entity.getDtClass().getDtName();
    }

    private String format(CMsgVector vector) {
        return "[" + vector.getX() + ", " + vector.getY() + ", " + vector.getZ() + "]";
    }

    private void logCreate(int index, int entityHandle, Object effect, int attachType) {
        log.info("{} {} [index={}, entity={}({}), effect={}, attach={}]",
            getTick(),
            "PARTICLE_CREATE",
            index,
            entityHandle,
            entityName(entityHandle),
            effect,
            attachTypeName(attachType)
        );
    }

    private void logUpdate(int index, int controlPoint, CMsgVector position) {
        log.info("{} {} [index={}, controlPoint={}, position={}]",
            getTick(),
            "PARTICLE_UPDATE",
            index,
            controlPoint,
            format(position)
        );
    }

    private void logUpdateOrientation(int index, int controlPoint, CMsgVector forward, CMsgVector right, CMsgVector up) {
        log.info("{} {} [index={}, controlPoint={}, forward={}, right={}, up={}]",
            getTick(),
            "PARTICLE_UPDATE_ORIENT",
            index,
            controlPoint,
            format(forward),
            format(right),
            format(up)
        );
    }

    private void logUpdateEnt(int index, int entityHandle, int controlPoint, int attachType, int attachment, boolean includeWearables) {
        log.info("{} {} [index={}, entity={}({}), controlPoint={}, attachmentType={}, attachment={}, includeWearables={}]",
            getTick(),
            "PARTICLE_UPDATE_ENT",
            index,
            entityHandle,
            entityName(entityHandle),
            controlPoint,
            attachTypeName(attachType),
            attachment,
            includeWearables
        );
    }

    private void logDestroy(int index, boolean immediately) {
        log.info("{} {} [index={}, immediately={}]",
            getTick(),
            "PARTICLE_DESTROY",
            index,
            immediately
        );
    }

    private void logRelease(int index) {
        log.info("{} {} [index={}]",
            getTick(),
            "PARTICLE_RELEASE",
            index
        );
    }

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
