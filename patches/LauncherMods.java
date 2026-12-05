package mindustry.graphics;

import arc.Core;
import mindustry.content.Fx;
import mindustry.entities.Effect;
import mindustry.entities.effect.SoundEffect;
import mindustry.ui.dialogs.BaseDialog;

/** Render mode and the in-game entry point for launcher mods. */
public final class LauncherMods{
    private static boolean distant;

    private LauncherMods(){}

    public static void updateZoomDetail(){
        distant = !Lod.l2;
    }

    public static boolean distant(){
        return distant;
    }

    /** Substitutes a no-op effect without changing the caller's evaluation of its arguments. */
    public static Effect visibleEffect(Effect effect){
        return distant && !(effect instanceof SoundEffect) ? Fx.none : effect;
    }

    public static void show(){
        var dialog = new BaseDialog(title());
        dialog.addCloseButton();
        dialog.show();
    }

    public static String title(){
        return localize("런처 모드", "Launcher Mods", "启动器模组");
    }

    public static String gameModsTitle(){
        return localize("게임 모드", "Game Mods", "游戏模组");
    }

    private static String localize(String korean, String english, String chinese){
        return switch(Core.bundle.getLocale().getLanguage()){
            case "ko" -> korean;
            case "zh" -> chinese;
            default -> english;
        };
    }
}
