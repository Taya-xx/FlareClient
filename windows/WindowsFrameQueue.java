package mindustry.desktop;

import arc.Core;
import arc.util.Log;
import com.sun.jna.Function;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.OpenGL32;

/** Bounds how long the game can submit new work ahead of unfinished OpenGL frames. */
final class WindowsFrameQueue{
    private static final int gpuCommandsComplete = 0x9117;
    private static final int flushCommands = 1;
    private static final int waitFailed = 0x911D;
    private static final long waitLimitNanos = 16_000_000L;

    private final Function fence, wait, delete;
    private final Object[] fenceArgs = {gpuCommandsComplete, 0};
    private final Object[] waitArgs = {null, flushCommands, waitLimitNanos};
    private final Object[] deleteArgs = {null};
    private Pointer pending;

    private WindowsFrameQueue(Function fence, Function wait, Function delete){
        this.fence = fence;
        this.wait = wait;
        this.delete = delete;
    }

    static WindowsFrameQueue create(){
        if(!Core.graphics.getGLVersion().atLeast(3, 2) && !Core.graphics.supportsExtension("GL_ARB_sync")) return null;
        try{
            Function fence = resolve("glFenceSync"), wait = resolve("glClientWaitSync"), delete = resolve("glDeleteSync");
            return fence != null && wait != null && delete != null ? new WindowsFrameQueue(fence, wait, delete) : null;
        }catch(RuntimeException | LinkageError error){
            Log.warn("Could not initialize low-latency rendering: @", error.getMessage());
            return null;
        }
    }

    static Function resolve(String name){
        Pointer address = OpenGL32.INSTANCE.wglGetProcAddress(name);
        long value = Pointer.nativeValue(address);
        return value == 0 || value == 1 || value == 2 || value == 3 || value == -1
            ? null : Function.getFunction(address, Function.ALT_CONVENTION);
    }

    boolean finishFrame(boolean enabled){
        try{
            if(pending != null){
                if(enabled){
                    waitArgs[0] = pending;
                    if(wait.invokeInt(waitArgs) == waitFailed){
                        discard();
                        Log.warn("OpenGL could not wait for the previous frame. Low-latency rendering is unavailable.");
                        return false;
                    }
                }
                discard();
            }
            if(enabled){
                pending = fence.invokePointer(fenceArgs);
                if(pending == null){
                    Log.warn("OpenGL could not create a frame fence. Low-latency rendering is unavailable.");
                    return false;
                }
            }
            return true;
        }catch(RuntimeException | LinkageError error){
            discardOnFailure();
            Log.warn("Low-latency rendering is unavailable: @", error.getMessage());
            return false;
        }
    }

    private void discard(){
        deleteArgs[0] = pending;
        pending = null;
        delete.invokeVoid(deleteArgs);
    }

    private void discardOnFailure(){
        if(pending == null) return;
        try{
            discard();
        }catch(RuntimeException | LinkageError ignored){
            // The context releases the fence when it is destroyed.
        }
    }
}
