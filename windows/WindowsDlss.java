package mindustry.desktop;

import arc.Core;
import arc.Events;
import arc.graphics.g2d.Draw;
import arc.util.Log;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import mindustry.game.EventType.Trigger;
import mindustry.graphics.LauncherMods;

import java.nio.file.Files;
import java.nio.file.Path;

import static mindustry.Vars.*;

final class WindowsDlss{
    private final Bridge bridge;
    private Pointer session;
    private boolean prepared, active, presenting, sampling;

    private WindowsDlss(Bridge bridge, Pointer session){
        this.bridge = bridge;
        this.session = session;
    }

    static WindowsDlss create(){
        String runtime = System.getProperty("flare.dlss.runtime");
        String module = System.getProperty("flare.dlss.bridge");
        if(runtime == null || module == null || !Core.graphics.getGLVersion().atLeast(3, 3)) return null;
        try{
            Path directory = Path.of(runtime).toAbsolutePath().normalize();
            Path library = Path.of(module).toAbsolutePath().normalize();
            if(!Files.isRegularFile(library)) return null;
            Bridge bridge = Native.load(library.toString(), Bridge.class);
            Pointer session = bridge.flare_dlss_open(new WString(directory.toString()));
            if(session != null) return new WindowsDlss(bridge, session);
            String reason = bridge.flare_dlss_error();
            if(reason != null && !reason.isBlank()) Log.warn("DLSS Frame Generation is unavailable: @", reason);
        }catch(RuntimeException | LinkageError error){
            Log.warn("DLSS Frame Generation is unavailable: @", error.getMessage());
        }
        return null;
    }

    void install(){
        LauncherMods.setDlssAvailable(true);
        Events.run(Trigger.preDraw, () -> {
            if(prepared && !sampling){
                sampling = check(bridge.flare_dlss_simulation_end(session));
            }
        });
        Events.run(Trigger.uiDrawBegin, () -> {
            if(!prepared || !sampling) return;
            if(!wanted()){
                stop();
                return;
            }
            Draw.flush();
            check(bridge.flare_dlss_world(session, Core.camera.position.x, Core.camera.position.y,
                Core.camera.width, Core.camera.height));
        });
    }

    void begin(boolean focused){
        if(session == null) return;
        if(!focused || !wanted()){
            stop();
            return;
        }
        sampling = false;
        prepared = check(bridge.flare_dlss_begin(session, Core.graphics.getBackBufferWidth(), Core.graphics.getBackBufferHeight()));
        if(prepared){
            if(!active) Core.graphics.setVSync(false);
            active = true;
        }else{
            stop();
        }
    }

    void end(){
        if(!prepared) return;
        if(!wanted()){
            stop();
            return;
        }
        prepared = false;
        Draw.flush();
        presenting = check(bridge.flare_dlss_present(session));
        if(!presenting) stop();
    }

    boolean presenting(){
        return presenting;
    }

    private static boolean wanted(){
        return LauncherMods.dlssEnabled() && state != null && state.isPlaying() && renderer != null
            && !renderer.isCutscene() && Core.scene != null && !Core.scene.hasDialog();
    }

    private boolean check(int value){
        if(value >= 0) return value == 1;
        Log.warn("DLSS Frame Generation returned to OpenGL: @", bridge.flare_dlss_error());
        stop();
        dispose();
        LauncherMods.setDlssAvailable(false);
        return false;
    }

    void stop(){
        if(active){
            bridge.flare_dlss_stop(session);
            Core.graphics.setVSync(Core.settings.getBool("vsync"));
        }
        prepared = active = presenting = sampling = false;
    }

    void dispose(){
        stop();
        if(session != null) bridge.flare_dlss_close(session);
        session = null;
    }

    public interface Bridge extends Library{
        Pointer flare_dlss_open(WString runtime);
        int flare_dlss_begin(Pointer session, int width, int height);
        int flare_dlss_simulation_end(Pointer session);
        int flare_dlss_world(Pointer session, float x, float y, float width, float height);
        int flare_dlss_present(Pointer session);
        void flare_dlss_stop(Pointer session);
        void flare_dlss_close(Pointer session);
        String flare_dlss_error();
    }
}
