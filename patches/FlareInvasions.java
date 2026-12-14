package mindustry.game;

import arc.Core;
import arc.files.*;
import arc.struct.*;
import arc.util.*;
import mindustry.graphics.*;
import mindustry.io.*;
import mindustry.type.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static mindustry.Vars.*;
import static java.nio.file.StandardCopyOption.*;

/** Keeps the campaign save owned by the foreground game while another process runs a defense. */
public final class FlareInvasions{
    static final int commandHeaderSize = Long.BYTES + 1 + 3 * Integer.BYTES;
    static final int deliverySize = Long.BYTES + 2 * Integer.BYTES;
    static final int unchangedImports = -1, disableLiveImports = -2;

    private static final ObjectMap<Sector, Defense> defenses = new ObjectMap<>();
    private static final ObjectSet<Sector> failed = new ObjectSet<>();
    private static final long shutdownTimeout = TimeUnit.SECONDS.toNanos(5);
    private static final long workerStallTimeout = TimeUnit.SECONDS.toNanos(30);
    private static final int maxUnsimulatedTicks = 120;
    private static final int commandInterval = 20;
    private static Transport transport;
    private static Planet scanPlanet;
    private static float ticksUntilScan;
    private static boolean stopping;
    private static boolean previouslyEnabled;

    private FlareInvasions(){}

    public interface Transport{
        /** Returns null when all available workers are occupied. */
        Worker start(Fi directory) throws IOException;
    }

    public interface Worker{
        boolean alive();
        void close();
    }

    public static void install(Transport backend){
        transport = backend;
    }

    public static boolean available(){
        return transport != null;
    }

    private static boolean enabled(){
        return available() && !net.client() && LauncherMods.campaignInvasionsEnabled();
    }

    public static boolean allowInvasions(Planet planet){
        return enabled() && planet.allowSectorInvasion;
    }

    /** Called once per foreground update, including updates where the game is paused. */
    public static void update(){
        update(Time.delta);
    }

    public static void update(float elapsedTicks){
        if(transport == null || stopping) return;
        boolean enabled = enabled();
        if(previouslyEnabled && !enabled) finishAll();
        if(!previouslyEnabled && enabled){
            failed.clear();
            scanPlanet = null;
        }
        previouslyEnabled = enabled;
        if(!enabled) return;

        advance(elapsedTicks);
        boolean improved = LauncherMods.improvedComputationEnabled();
        long now = Time.nanos();
        var iterator = defenses.entries();
        while(iterator.hasNext()){
            Defense defense = iterator.next().value;
            Fi directory = defense.directory;
            // If the worker just exited, its final marker may have appeared in this update.
            boolean stopped = !defense.worker.alive() || directory.child("failed").exists();
            Fi result = directory.child("result");
            if(result.child("ready").exists()){
                if(collect(defense, result, true)) iterator.remove();
                continue;
            }
            Fi checkpoint = directory.child("checkpoint");
            if(checkpoint.child("ready").exists()) collect(defense, checkpoint, false);
            defense.readProgress(now);
            if(stopped || (defense.sentTicks > defense.completedTicks && now - defense.lastProgress > workerStallTimeout)){
                iterator.remove();
                abandon(defense, null);
            }else if(defense.sentComputation != improved || (!improved && defense.flush) ||
                (long)defense.clock - defense.sentTicks >= commandInterval){
                try{
                    send(defense, false);
                }catch(IOException error){
                    iterator.remove();
                    abandon(defense, error);
                }
            }
        }
    }

    /** Advances the isolated defenses by completed foreground simulation time. */
    public static void advance(float elapsedTicks){
        if(elapsedTicks <= 0 || !previouslyEnabled || !running()) return;
        Planet planet = state.getPlanet();
        for(Defense defense : defenses.values()){
            if(sameCampaign(planet, defense.sector.planet)) defense.clock += elapsedTicks;
        }

        ticksUntilScan -= elapsedTicks;
        if(planet == scanPlanet && ticksUntilScan > 0) return;
        scanPlanet = planet;
        ticksUntilScan = 60;
        for(Planet other : content.planets()){
            if(!sameCampaign(planet, other)) continue;
            for(Sector sector : other.sectors){
                if(sector != state.getSector() && sector.info.wasCaptured && sector.isAttacked() &&
                    !defenses.containsKey(sector) && !failed.contains(sector)){
                    if(!start(sector)) return;
                }
            }
        }
    }

    /** A campaign turn must see the results of defenses through the preceding tick. */
    public static boolean canAdvance(boolean beforeTurn){
        if(defenses.isEmpty() || !previouslyEnabled || !running()) return true;
        boolean ready = true;
        Planet planet = state.getPlanet();
        for(Defense defense : defenses.values()){
            if(!sameCampaign(planet, defense.sector.planet)) continue;
            long lag = (long)defense.clock - defense.completedTicks;
            if(lag >= maxUnsimulatedTicks || (beforeTurn && lag > 0)){
                defense.flush = defense.sentTicks < (long)defense.clock;
                ready = false;
            }
        }
        return ready;
    }

    private static boolean running(){
        return !stopping && !net.client() && state.isCampaign() && state.isPlaying() && !state.gameOver;
    }

    private static boolean sameCampaign(Planet active, Planet candidate){
        return active != null && (active == candidate || active.updateGroup.contains(candidate) ||
            candidate.updateGroup.contains(active));
    }

    private static boolean start(Sector sector){
        Fi directory = tmpDirectory.child("flare-invasion-" + UUID.randomUUID());
        Defense defense = null;
        try{
            if(mods.requiresReload()) return false;
            if(sector.save == null || !sector.save.file.exists()){
                failed.add(sector);
                return true;
            }
            directory.mkdirs();
            sector.save.file.copyTo(directory.child("input.msav"));
            directory.child("sector.json").writeString(JsonIO.write(sector.info));
            directory.child("sector.txt").writeString(sector.planet.name + "\n" + sector.id);
            Core.settings.manualSave();
            Fi settings = Core.settings.getSettingsFile();
            if(settings.exists()) settings.copyTo(directory.child("settings.bin"));
            FlareInvasionWorker.snapshotMods(directory);
            defense = new Defense(sector, directory);
            send(defense, false);
            defense.worker = transport.start(directory);
            if(defense.worker == null){
                defense.closeStreams();
                directory.deleteDirectory();
                return false;
            }
            defenses.put(sector, defense);
            return true;
        }catch(Exception error){
            if(defense != null) defense.closeStreams();
            directory.deleteDirectory();
            failed.add(sector);
            Log.err("Could not open background defense for " + sector, error);
            return true;
        }
    }

    /** Exports still go through Sector.addItems while the map itself belongs to the worker. */
    public static void addItems(Sector sector, ItemSeq items){
        Defense defense = defenses.get(sector);
        if(defense == null) return;
        items.each((item, amount) -> {
            if(amount != 0) defense.deliveries.add(new Delivery((long)defense.clock, item.id, amount));
        });
    }

    /** Wait for the latest completed tick before the normal campaign load reads the map. */
    public static void beforeEnter(Sector sector){
        Defense defense = defenses.remove(sector);
        if(defense != null){
            if(requestStop(defense)) finish(defense, Time.nanos() + shutdownTimeout);
        }
        failed.remove(sector);
    }

    public static void shutdown(){
        stopping = true;
        finishAll();
    }

    private static void finishAll(){
        var waiting = new Seq<Defense>();
        for(Defense defense : defenses.values()){
            if(requestStop(defense)) waiting.add(defense);
        }
        defenses.clear();
        long deadline = Time.nanos() + shutdownTimeout;
        for(Defense defense : waiting) finish(defense, deadline);
    }

    private static boolean requestStop(Defense defense){
        try{
            if(!defense.directory.child("result/ready").exists()) send(defense, true);
            return true;
        }catch(IOException error){
            abandon(defense, error);
            return false;
        }
    }

    private static void finish(Defense defense, long deadline){
        Fi result = defense.directory.child("result");
        while(defense.worker.alive() && !defense.directory.child("failed").exists() && Time.nanos() < deadline){
            if(result.child("ready").exists() && collect(defense, result, true)) return;
            Threads.sleep(15);
        }
        if(result.child("ready").exists() && collect(defense, result, true)) return;
        Fi checkpoint = defense.directory.child("checkpoint");
        if(checkpoint.child("ready").exists()) collect(defense, checkpoint, false);
        abandon(defense, null);
    }

    private static boolean collect(Defense defense, Fi result, boolean finished){
        Sector sector = defense.sector;
        try{
            String marker;
            try{
                marker = Files.readString(result.child("ready").file().toPath());
            }catch(FileSystemException retry){
                // Windows can expose the renamed marker before the publishing handle closes.
                return false;
            }
            int applied = Integer.parseInt(marker);
            if(applied < 0 || applied > defense.deliveries.size) throw new IOException("Invalid delivery count");
            Fi output = result.child("output.msav");
            SectorInfo info = JsonIO.read(SectorInfo.class, result.child("output.json").readString());
            var meta = SaveIO.getMeta(output);
            if(meta.rules.sector != sector || sector.save == null) throw new IOException("Unexpected defense save");
            if(info.hasCore){
                for(int index = applied; index < defense.deliveries.size; index++){
                    Delivery delivery = defense.deliveries.get(index);
                    Item item = content.item(delivery.item);
                    int stored = info.items.get(item);
                    info.items.set(item, Math.max(0, Math.min(info.storageCapacity, stored + delivery.amount)));
                }
            }
            info.minutesCaptured = 0f;
            Fi current = sector.save.file;
            Fi backup = SaveIO.backupFileFor(current);
            copyAtomically(current, backup);
            copyAtomically(output, current);
            sector.info = info;
            sector.save.meta = meta;
            sector.saveInfo();
            Core.settings.manualSave();
            if(!sector.isAttacked()){
                sector.planet.updateBaseCoverage();
                if(control != null) control.checkAutoUnlocks();
            }
            if(finished){
                defense.worker.close();
                defense.closeStreams();
                defense.directory.deleteDirectory();
            }else{
                result.deleteDirectory();
            }
        }catch(Exception error){
            if(finished){
                abandon(defense, error);
            }else{
                result.deleteDirectory();
                Log.err("Could not apply background defense autosave for " + sector, error);
            }
        }
        return true;
    }

    private static void abandon(Defense defense, Exception error){
        defense.worker.close();
        defense.closeStreams();
        failed.add(defense.sector);
        Fi log = defense.directory.child("worker.log");
        if(error != null){
            Log.err("Background defense failed for " + defense.sector, error);
        }else{
            Log.err("Background defense stopped for @. @", defense.sector, log.absolutePath());
        }
    }

    private static void send(Defense defense, boolean stop) throws IOException{
        long ticks = (long)defense.clock;
        // Append to an open file so the worker never races a replacement on Windows.
        DataOutputStream file = defense.commands;
        int deliveryCount = defense.deliveries.size;
        boolean improved = LauncherMods.improvedComputationEnabled();
        float[] rates = null;
        if(improved){
            defense.sector.info.refreshImportRates(defense.sector.planet);
            rates = defense.sector.info.getImportRates(defense.sector.planet);
        }
        boolean changedRates = improved && !Arrays.equals(rates, defense.sentImportRates);
        int importCount = unchangedImports;
        if(changedRates){
            importCount = defense.importItems.size;
        }else if(!improved && defense.sentComputation){
            importCount = disableLiveImports;
        }
        file.writeLong(ticks);
        file.writeBoolean(stop);
        file.writeInt(defense.sector.save.isAutosave() && !disableSave
            ? Math.max(1, Core.settings.getInt("saveinterval", 60)) : 0);
        file.writeInt(deliveryCount - defense.sentDeliveries);
        file.writeInt(importCount);
        for(int index = defense.sentDeliveries; index < deliveryCount; index++){
            Delivery delivery = defense.deliveries.get(index);
            file.writeLong(delivery.tick);
            file.writeInt(delivery.item);
            file.writeInt(delivery.amount);
        }
        if(changedRates){
            for(Item item : defense.importItems) file.writeFloat(rates[item.id]);
        }
        file.flush();
        if(changedRates) defense.sentImportRates = rates.clone();
        if(!improved) defense.sentImportRates = null;
        defense.sentComputation = improved;
        if(ticks > defense.sentTicks && defense.sentTicks == defense.completedTicks){
            defense.lastProgress = Time.nanos();
        }
        defense.sentDeliveries = deliveryCount;
        defense.sentTicks = ticks;
        defense.flush = false;
    }

    private static void copyAtomically(Fi from, Fi to) throws IOException{
        Fi staging = Fi.get(Files.createTempFile(to.file().getAbsoluteFile().toPath().getParent(),
            "flare-invasion-", ".tmp").toString());
        try{
            Files.copy(from.file().toPath(), staging.file().toPath(), REPLACE_EXISTING);
            replace(staging, to);
        }finally{
            staging.delete();
        }
    }

    static void replace(Fi from, Fi to) throws IOException{
        try{
            Files.move(from.file().toPath(), to.file().toPath(), ATOMIC_MOVE, REPLACE_EXISTING);
        }catch(AtomicMoveNotSupportedException ignored){
            Files.move(from.file().toPath(), to.file().toPath(), REPLACE_EXISTING);
        }
    }

    static Seq<Item> importItems(){
        return content.items().copy().sortComparing(item -> item.name);
    }

    record Delivery(long tick, int item, int amount){}

    private static final class Defense{
        final Sector sector;
        final Fi directory;
        final Seq<Delivery> deliveries = new Seq<>();
        final Seq<Item> importItems = importItems();
        float[] sentImportRates;
        final DataOutputStream commands;
        Worker worker;
        RandomAccessFile progress;
        double clock;
        boolean sentComputation, flush;
        long sentTicks, completedTicks, lastProgress, progressPosition = -1;
        int sentDeliveries;

        Defense(Sector sector, Fi directory) throws IOException{
            this.sector = sector;
            this.directory = directory;
            commands = new DataOutputStream(new BufferedOutputStream(
                Files.newOutputStream(directory.child("control").file().toPath(), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE), 4096));
        }

        void readProgress(long now){
            try{
                if(progress == null){
                    Fi file = directory.child("progress");
                    if(!file.exists()) return;
                    progress = new RandomAccessFile(file.file(), "r");
                }
                long position = progress.length() / Long.BYTES * Long.BYTES - Long.BYTES;
                if(position <= progressPosition) return;
                progress.seek(position);
                long ticks = progress.readLong();
                if(ticks < completedTicks || ticks > sentTicks) return;
                progressPosition = position;
                if(ticks > completedTicks){
                    completedTicks = ticks;
                    lastProgress = now;
                }
            }catch(IOException ignored){
                // A partial or temporarily unavailable record is retried next frame.
            }
        }

        void closeStreams(){
            try{
                commands.close();
            }catch(IOException error){
                Log.err("Could not close background defense commands for " + sector, error);
            }
            if(progress != null) arc.util.io.Streams.close(progress);
        }
    }
}
