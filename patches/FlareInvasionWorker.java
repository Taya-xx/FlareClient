package mindustry.game;

import arc.*;
import arc.files.*;
import arc.mock.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.io.*;
import mindustry.net.*;
import mindustry.type.*;
import mindustry.ui.*;

import java.io.*;
import java.util.function.BooleanSupplier;

import static mindustry.Vars.*;

/** Runs vanilla Logic in a headless process with its own static engine state. */
public final class FlareInvasionWorker{
    private static SaveMeta original;
    private static boolean running;

    private FlareInvasionWorker(){}

    public static boolean running(){
        return running;
    }

    /** Keep the player's view, playtime and control groups when replacing a headless map save. */
    public static String playerTag(String name, String fallback){
        return original == null ? fallback : original.tags.get(name, fallback);
    }

    public static void run(Fi directory, arc.Files files, BooleanSupplier ownerAlive){
        try{
            runDefense(directory, files, ownerAlive);
        }catch(Throwable error){
            try(var log = new PrintWriter(directory.child("worker.log").writer(true))){
                error.printStackTrace(log);
            }
            directory.child("failed").writeString("");
        }
    }

    private static void runDefense(Fi directory, arc.Files files, BooleanSupplier ownerAlive) throws IOException{
        running = true;
        headless = true;
        loadLocales = false;
        var tasks = new TaskQueue();
        Core.app = new MockApplication(){
            @Override public void post(Runnable action){
                tasks.post(action);
            }
        };
        Core.files = files;
        Core.settings = new Settings();
        Core.settings.setDataDirectory(directory);
        Core.audio = new MockAudio();
        Core.input = new MockInput();
        var graphics = new MockGraphics(){
            @Override public float getDeltaTime(){
                return 1f / 60f;
            }
        };
        Core.graphics = graphics;

        ArcNativesLoader.load();
        platform = new Platform(){};
        net = new Net(platform.getNet());
        Vars.loadSettings();
        Vars.init();
        UI.loadColors();
        Fonts.loadContentIconsHeadless();
        content.createBaseContent();
        content.init();
        bases.load();
        logic = new Logic();
        netServer = new NetServer();
        Time.setDeltaProvider(() -> 1f);

        String[] key = directory.child("sector.txt").readString().split("\n");
        Sector sector = content.planet(key[0]).sectors.get(Integer.parseInt(key[1]));
        sector.info = JsonIO.read(SectorInfo.class, directory.child("sector.json").readString());
        Fi input = directory.child("input.msav");
        original = SaveIO.getMeta(input);
        SaveIO.load(input, world.makeSectorContext(sector));
        if(state.getSector() != sector || !sector.info.hasCore || !(state.rules.waves || state.rules.attackMode)){
            throw new IOException("The input save does not contain an active defense");
        }
        state.set(mindustry.core.GameState.State.playing);

        long completedTicks = 0;
        long autosavedAt = 0;
        long reportedTicks = 0;
        int applied = 0;
        var request = new Request();
        try(var commands = new RandomAccessFile(directory.child("control").file(), "r");
            var progress = new DataOutputStream(directory.child("progress").write(false, Long.BYTES))){
            while(ownerAlive.getAsBoolean()){
                request.readPending(commands);
                boolean resolved = state.gameOver || !(state.rules.waves || state.rules.attackMode);

                if(resolved || (request.stop && completedTicks >= request.ticks)){
                    applyDeliveries(request.deliveries, applied, Long.MAX_VALUE);
                    if(state.gameOver){
                        state.rules.waves = false;
                        state.rules.attackMode = false;
                    }
                    save(sector, directory.child("result"), request.deliveries.size);
                    return;
                }

                Fi checkpoint = directory.child("checkpoint");
                if(request.autosaveSeconds > 0 && completedTicks - autosavedAt >= request.autosaveSeconds * 60L &&
                    !checkpoint.exists()){
                    save(sector, checkpoint, applied);
                    autosavedAt = completedTicks;
                }
                if(completedTicks >= request.ticks){
                    Threads.sleep(25);
                    continue;
                }

                // Check for a handoff frequently even when the foreground has supplied a large tick budget.
                long target = Math.min(request.ticks, completedTicks + 12);
                while(completedTicks < target){
                    applied = applyDeliveries(request.deliveries, applied, completedTicks);
                    tasks.run();
                    graphics.incrementFrameId();
                    Core.app.defaultUpdate();
                    asyncCore.begin();
                    try{
                        logic.update();
                    }finally{
                        asyncCore.end();
                    }
                    completedTicks++;
                    if(state.gameOver || !(state.rules.waves || state.rules.attackMode)) break;
                }
                // A completed defense is acknowledged by its saved result instead.
                if(!state.gameOver && (state.rules.waves || state.rules.attackMode) &&
                    (completedTicks >= request.ticks || completedTicks - reportedTicks >= 20)){
                    progress.writeLong(completedTicks);
                    progress.flush();
                    reportedTicks = completedTicks;
                }
            }
        }
    }

    private static void save(Sector sector, Fi output, int applied) throws IOException{
        output.mkdirs();
        SaveIO.save(output.child("output.msav"));
        output.child("output.json").writeString(JsonIO.write(sector.info));
        Fi ready = output.child("ready.next");
        ready.writeString(Integer.toString(applied));
        FlareInvasions.replace(ready, output.child("ready"));
    }

    private static int applyDeliveries(Seq<FlareInvasions.Delivery> deliveries, int applied, long tick){
        var core = state.rules.defaultTeam.core();
        while(applied < deliveries.size && deliveries.get(applied).tick() <= tick){
            var delivery = deliveries.get(applied++);
            if(core != null && !state.gameOver){
                Item item = content.item(delivery.item());
                int count = core.items.get(item);
                core.items.set(item, Math.max(0, Math.min(core.storageCapacity, count + delivery.amount())));
            }
        }
        return applied;
    }

    static final class Request{
        final Seq<FlareInvasions.Delivery> deliveries = new Seq<>();
        long ticks;
        boolean stop;
        int autosaveSeconds;

        void readPending(RandomAccessFile file) throws IOException{
            long available = file.length();
            while(available - file.getFilePointer() >= FlareInvasions.commandHeaderSize){
                long start = file.getFilePointer();
                long nextTicks = file.readLong();
                boolean nextStop = file.readBoolean();
                int nextAutosaveSeconds = file.readInt();
                int count = file.readInt();
                if(count < 0) throw new IOException("Invalid background defense delivery count");
                if(available - file.getFilePointer() < (long)count * FlareInvasions.deliverySize){
                    // The foreground is still appending this command. Retain the previous tick budget.
                    file.seek(start);
                    return;
                }
                for(int index = 0; index < count; index++){
                    deliveries.add(new FlareInvasions.Delivery(file.readLong(), file.readInt(), file.readInt()));
                }
                ticks = nextTicks;
                stop = nextStop;
                autosaveSeconds = nextAutosaveSeconds;
            }
        }
    }
}
