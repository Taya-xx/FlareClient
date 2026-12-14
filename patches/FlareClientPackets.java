package mindustry.net;

import arc.*;
import arc.struct.*;
import mindustry.*;
import mindustry.graphics.LauncherMods;

/** Transfers one connection's packets to the application thread in receive order. */
public final class FlareClientPackets{
    private static final int maxBatchSize = 512;
    private Batch pending;
    private boolean finished;
    private volatile boolean cancelled;

    public synchronized void post(Packet packet){
        if(finished || cancelled) return;

        if(!LauncherMods.improvedComputationEnabled()){
            pending = null;
            Core.app.post(() -> handle(packet));
            return;
        }

        if(pending == null || pending.packets.size >= maxBatchSize){
            pending = new Batch();
            pending.packets.add(packet);
            Core.app.post(pending);
        }else{
            pending.packets.add(packet);
        }
    }

    public synchronized void postAfterPackets(Runnable action){
        if(finished || cancelled) return;

        pending = null;
        Core.app.post(action);
    }

    /** Schedule a lifecycle event after any packets already accepted. */
    public synchronized void finish(Runnable action){
        if(finished) return;

        finished = true;
        pending = null;
        Core.app.post(action);
    }

    /** Explicit disconnects invalidate work for the old world immediately. */
    public synchronized void cancel(){
        cancelled = true;
        pending = null;
    }

    private void handle(Packet packet){
        if(cancelled) return;

        try{
            Vars.net.handleClientReceived(packet);
        }catch(Throwable error){
            Vars.net.handleException(error);
        }
    }

    private final class Batch implements Runnable{
        private final Seq<Packet> packets = new Seq<>(16);

        @Override
        public void run(){
            synchronized(FlareClientPackets.this){
                if(pending == this) pending = null;
            }

            for(int i = 0; i < packets.size && !cancelled; i++){
                handle(packets.get(i));
            }
        }
    }
}
