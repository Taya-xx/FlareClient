package mindustry.desktop;

import arc.util.Log;
import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import mindustry.graphics.LauncherMods;

import java.util.ArrayList;

/** Applies gameplay scheduling preferences to the main thread, with Windows retaining control of the system. */
final class WindowsCpuScheduling{
    private static final int threadPowerThrottling = 3, structureVersion = 1, executionSpeed = 1;
    private final Pointer thread;
    private Function setPower, setCpuSets;
    private int previousControl, previousState;
    private int[] fastCpuSets;
    private boolean powerActive, fastCoresActive;

    private WindowsCpuScheduling(Pointer thread){
        this.thread = thread;
    }

    static WindowsCpuScheduling create(){
        try{
            var kernel = NativeLibrary.getInstance("kernel32");
            var scheduler = new WindowsCpuScheduling(function(kernel, "GetCurrentThread").invokePointer(new Object[0]));
            scheduler.findPowerPolicy(kernel);
            scheduler.findFastCores(kernel);
            LauncherMods.setCpuAvailable(scheduler.setPower != null, scheduler.setCpuSets != null);
            return scheduler;
        }catch(RuntimeException | LinkageError error){
            Log.warn("Windows CPU scheduling is unavailable: @", error.getMessage());
            return null;
        }
    }

    private void findPowerPolicy(NativeLibrary kernel){
        try(var state = new Memory(12)){
            state.clear();
            state.setInt(0, structureVersion);
            var get = function(kernel, "GetThreadInformation");
            if(get.invokeInt(new Object[]{thread, threadPowerThrottling, state, 12}) == 0) return;
            previousControl = state.getInt(4);
            previousState = state.getInt(8);
            setPower = function(kernel, "SetThreadInformation");
        }catch(RuntimeException | LinkageError error){
            Log.info("Windows thread performance policy is unavailable: @", error.getMessage());
        }
    }

    private void findFastCores(NativeLibrary kernel){
        try{
            Pointer process = function(kernel, "GetCurrentProcess").invokePointer(new Object[0]);
            var size = new IntByReference();
            if(function(kernel, "GetThreadSelectedCpuSets").invokeInt(new Object[]{thread, null, 0, size}) == 0 || size.getValue() != 0) return;
            if(function(kernel, "GetProcessDefaultCpuSets").invokeInt(new Object[]{process, null, 0, size}) == 0 || size.getValue() != 0) return;
            var query = function(kernel, "GetSystemCpuSetInformation");
            query.invokeInt(new Object[]{null, 0, size, process, 0});
            int bytes = size.getValue();
            if(bytes <= 0) return;
            try(var data = new Memory(bytes)){
                if(query.invokeInt(new Object[]{data, bytes, size, process, 0}) == 0) return;
                fastCpuSets = fastCpuSets(data, size.getValue());
            }
            if(fastCpuSets.length >= 2) setCpuSets = function(kernel, "SetThreadSelectedCpuSets");
        }catch(RuntimeException | LinkageError error){
            Log.info("Windows CPU sets are unavailable: @", error.getMessage());
        }
    }

    private static int[] fastCpuSets(Memory data, int bytes){
        var cores = new ArrayList<CpuSet>();
        for(long at = 0; at + 8 <= bytes;){
            int size = data.getInt(at);
            if(size < 8 || at + size > bytes) return new int[0];
            if(data.getInt(at + 4) == 0 && size >= 20){
                int flags = data.getByte(at + 19);
                // Skip CPUs reserved for a different process. Parked CPUs can be scheduled again.
                if((flags & 2) == 0 || (flags & 4) != 0)
                    cores.add(new CpuSet(data.getInt(at + 8), Byte.toUnsignedInt(data.getByte(at + 18))));
            }
            at += size;
        }
        int max = cores.stream().mapToInt(CpuSet::performanceClass).max().orElse(0);
        if(cores.stream().noneMatch(core -> core.performanceClass < max)) return new int[0];
        return cores.stream().filter(core -> core.performanceClass == max).mapToInt(CpuSet::id).toArray();
    }

    void update(boolean gameplay){
        boolean power = gameplay && LauncherMods.cpuPerformanceEnabled();
        if(setPower != null && powerActive != power){
            try(var state = new Memory(12)){
                state.setInt(0, structureVersion);
                state.setInt(4, power ? previousControl | executionSpeed : previousControl);
                state.setInt(8, power ? previousState & ~executionSpeed : previousState);
                if(setPower.invokeInt(new Object[]{thread, threadPowerThrottling, state, 12}) == 0)
                    throw new IllegalStateException("SetThreadInformation failed.");
                powerActive = power;
            }catch(RuntimeException | LinkageError error){
                Log.warn("Could not change the thread performance policy: @", error.getMessage());
                if(!powerActive) setPower = null;
            }
        }

        boolean fastCores = gameplay && LauncherMods.fastCoresEnabled();
        if(setCpuSets != null && fastCoresActive != fastCores){
            try{
                if(setCpuSets.invokeInt(new Object[]{thread, fastCores ? fastCpuSets : null, fastCores ? fastCpuSets.length : 0}) == 0)
                    throw new IllegalStateException("SetThreadSelectedCpuSets failed.");
                fastCoresActive = fastCores;
            }catch(RuntimeException | LinkageError error){
                Log.warn("Could not change the main thread CPU sets: @", error.getMessage());
                if(!fastCoresActive) setCpuSets = null;
            }
        }
        LauncherMods.setCpuAvailable(setPower != null, setCpuSets != null);
    }

    private static Function function(NativeLibrary library, String name){
        return library.getFunction(name, Function.ALT_CONVENTION);
    }

    private record CpuSet(int id, int performanceClass){}
}
