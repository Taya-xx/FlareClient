package mindustry.game;

import arc.*;
import arc.files.*;
import arc.mock.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.ctype.MappableContent;
import mindustry.game.EventType.ServerLoadEvent;
import mindustry.graphics.LauncherMods;
import mindustry.io.*;
import mindustry.mod.Mod;
import mindustry.mod.Mods.LoadedMod;
import mindustry.net.*;
import mindustry.type.*;
import mindustry.ui.*;

import java.io.*;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

import static mindustry.Vars.*;

/** Runs game logic in a headless process with its own static engine state and mods. */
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

    /** Use private copies so workers and the game never write to the same mod installation. */
    static void snapshotMods(Fi directory){
        Seq<LoadedMod> enabled = mods.list().select(LoadedMod::enabled);
        if(enabled.isEmpty()) return;

        Fi snapshot = directory.child("mods");
        snapshot.mkdirs();
        for(int index = 0; index < enabled.size; index++){
            LoadedMod mod = enabled.get(index);
            Fi source = mod.file;
            Fi target = snapshot.child(source.name());
            if(target.exists()) target = snapshot.child(index + "-" + source.name());
            if(source.isDirectory()){
                target.mkdirs();
                for(Fi child : source.list()) child.copyTo(target);
            }else{
                source.copyTo(target);
            }

            // This is the conventional Java mod config returned by Mods.getConfig.
            String configFolder = mod.meta.name;
            if(configFolder.equals(".") || configFolder.equals("..") ||
                configFolder.indexOf('/') >= 0 || configFolder.indexOf('\\') >= 0 ||
                configFolder.indexOf(':') >= 0) continue;
            Fi config = modDirectory.child(configFolder).child("config.json");
            Fi snapshotConfig = snapshot.child(configFolder).child("config.json");
            if(config.exists() && !snapshotConfig.exists()) config.copyTo(snapshotConfig);
        }

        directory.child("enabled-mods.json").writeString(JsonIO.write(modIdentities(enabled)));
        directory.child("mod-content.json").writeString(JsonIO.write(modContentNames()));
    }

    private static String[] modIdentities(Seq<LoadedMod> enabled){
        return enabled.map(mod -> mod.name + ":" + mod.meta.version).sort().toArray(String.class);
    }

    private static String[] modContentNames(){
        var required = new Seq<String>();
        for(var group : content.getContentMap()){
            for(var entry : group){
                if(entry instanceof MappableContent named && entry.isModded() && !entry.isPatchContent() && !entry.removed){
                    required.add(entry.getContentType().name() + ":" + named.name);
                }
            }
        }
        return required.sort().toArray(String.class);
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
        Fi manifest = directory.child("enabled-mods.json");
        if(manifest.exists() && !Arrays.equals(JsonIO.read(String[].class, manifest.readString()),
            modIdentities(mods.list().select(LoadedMod::enabled)))){
            throw new IOException("The background defense could not load the same mods as the game");
        }

        content.createBaseContent();
        mods.loadScripts();
        content.createModContent();
        content.init();
        mods.loadModPatches();
        if(mods.hasContentErrors()) throw new IOException("Mod content could not be loaded in the background defense");
        bases.load();
        logic = new Logic();
        netServer = new NetServer();
        mods.eachClass(Mod::init);
        Events.fire(new ServerLoadEvent());
        tasks.run();

        // A client-only mod can load successfully but skip registering its saved content headlessly.
        Fi modContent = directory.child("mod-content.json");
        if(modContent.exists() && !Arrays.equals(JsonIO.read(String[].class, modContent.readString()), modContentNames())){
            throw new IOException("The background defense has different mod content from the game");
        }
        Time.setDeltaProvider(() -> 1f);

        String[] key = directory.child("sector.txt").readString().split("\n");
        Sector sector = content.planet(key[0]).sectors.get(Integer.parseInt(key[1]));
        sector.info = JsonIO.read(SectorInfo.class, directory.child("sector.json").readString());
        Fi input = directory.child("input.msav");
        original = SaveIO.getMeta(input);
        if(original.mods != null){
            for(String required : original.mods){
                int version = required.indexOf(':');
                String name = version == -1 ? required : required.substring(0, version);
                if(mods.locateMod(name) == null) throw new IOException("The defense save needs game mod " + name);
            }
        }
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
                request.applyImports(sector, completedTicks);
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
                    request.applyImports(sector, completedTicks);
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

    private record ImportRates(long tick, float[] rates){}

    static final class Request{
        final Seq<FlareInvasions.Delivery> deliveries = new Seq<>();
        private final Seq<Item> importItems = FlareInvasions.importItems();
        private final ArrayDeque<ImportRates> importUpdates = new ArrayDeque<>();
        long ticks;
        boolean stop;
        int autosaveSeconds;

        void applyImports(Sector sector, long tick){
            while(!importUpdates.isEmpty() && importUpdates.getFirst().tick <= tick){
                float[] rates = importUpdates.removeFirst().rates;
                LauncherMods.setWorkerComputation(rates != null);
                sector.info.importRateCache = rates;
            }
        }

        void readPending(RandomAccessFile file) throws IOException{
            long available = file.length();
            while(available - file.getFilePointer() >= FlareInvasions.commandHeaderSize){
                long start = file.getFilePointer();
                long nextTicks = file.readLong();
                boolean nextStop = file.readBoolean();
                int nextAutosaveSeconds = file.readInt();
                int count = file.readInt();
                int importCount = file.readInt();
                if(count < 0) throw new IOException("Invalid background defense delivery count");
                if(importCount != FlareInvasions.unchangedImports &&
                    importCount != FlareInvasions.disableLiveImports && importCount != importItems.size){
                    throw new IOException("Invalid background defense import rate count");
                }
                long payloadSize = (long)count * FlareInvasions.deliverySize + (long)Math.max(0, importCount) * Float.BYTES;
                if(available - file.getFilePointer() < payloadSize){
                    // The foreground is still appending this command. Retain the previous tick budget.
                    file.seek(start);
                    return;
                }
                for(int index = 0; index < count; index++){
                    deliveries.add(new FlareInvasions.Delivery(file.readLong(), file.readInt(), file.readInt()));
                }
                if(importCount == FlareInvasions.disableLiveImports){
                    importUpdates.addLast(new ImportRates(nextTicks, null));
                }else if(importCount >= 0){
                    float[] rates = new float[importItems.size];
                    for(Item item : importItems) rates[item.id] = file.readFloat();
                    importUpdates.addLast(new ImportRates(nextTicks, rates));
                }
                ticks = nextTicks;
                stop = nextStop;
                autosaveSeconds = nextAutosaveSeconds;
            }
        }
    }
}
