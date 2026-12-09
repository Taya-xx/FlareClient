package mindustry.core;

import arc.Core;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.ui.Slider;
import arc.scene.ui.layout.Cell;
import arc.scene.ui.layout.Scl;
import arc.util.OS;
import arc.util.Log;
import arc.util.viewport.ScreenViewport;
import mindustry.ui.FlareFonts;

import static mindustry.Vars.ui;

/** Reprojects the existing scene so its layout, drawing, clipping and input share one scale. */
public final class FlareUiScale{
    private static boolean pending;

    public static boolean enabled(){
        return OS.isWindows;
    }

    public static void request(){
        var viewport = (ScreenViewport)Core.scene.getViewport();
        if(pending || viewport.getUnitsPerPixel() == unitsPerPixel()) return;

        pending = true;
        Core.app.post(() -> {
            pending = false;
            float units = unitsPerPixel();
            if(viewport.getUnitsPerPixel() == units) return;
            try{
                FlareFonts.reload(Mathf.clamp(Core.settings.getInt("uiscale", 100), 25, 300), units);
            }catch(RuntimeException error){
                Log.err("Could not apply the selected UI scale.", error);
                Core.settings.put("uiscale", Math.round(Scl.scl() * 100f / viewport.getUnitsPerPixel()));
                if(ui.settings != null) ui.settings.graphics.rebuild();
                return;
            }
            viewport.setUnitsPerPixel(units);
            ui.resize(Core.graphics.getWidth(), Core.graphics.getHeight());
        });
    }

    private static float unitsPerPixel(){
        int percent = Mathf.clamp(Core.settings.getInt("uiscale", 100), 25, 300);
        // Existing UI actors keep their startup layout units.
        return Scl.scl() / (percent / 100f);
    }

    public static float pixelsToStage(float pixels){
        return enabled() ? pixels * ((ScreenViewport)Core.scene.getViewport()).getUnitsPerPixel() : pixels;
    }

    public static Vec2 mouseStage(int pointer, Vec2 out){
        return Core.scene.screenToStageCoordinates(out.set(Core.input.mouseX(pointer), Core.input.mouseY(pointer)));
    }

    /** Keeps settings sliders within the scroll pane when the stage becomes narrower. */
    public static <T extends Element> T fitSettingRow(Cell<T> cell, boolean minimum){
        if(!enabled()) return setSettingWidth(cell, minimum, Core.graphics.getWidth()).get();

        float[] lastWidth = {-1f};
        T element = cell.get();
        Runnable fit = () -> {
            float width = Core.scene.root.getWidth();
            if(lastWidth[0] == width) return;
            lastWidth[0] = width;
            setSettingWidth(cell, minimum, width);
            element.invalidateHierarchy();
        };
        fit.run();
        element.update(fit);
        return element;
    }

    private static <T extends Element> Cell<T> setSettingWidth(Cell<T> cell, boolean minimum, float stageWidth){
        float width = Math.min(500f, stageWidth / 1.2f / Scl.scl());
        return minimum ? cell.minWidth(width) : cell.width(width);
    }

    public static Slider slider(int min, int max, int step){
        return new ScaleSlider(min, max, step);
    }

    private static class ScaleSlider extends Slider{
        private int activePointer = -1;

        ScaleSlider(int min, int max, int step){
            super(min, max, step, false);
            name = "flare-ui-scale";
            addCaptureListener(new InputListener(){
                final Vec2 point = new Vec2();
                float left, right;

                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    event.stop();
                    if(button != KeyCode.mouseLeft || activePointer != -1 || isDisabled()) return false;
                    var style = getStyle();
                    var knob = getKnobDrawable();
                    float halfKnob = knob == null ? 0f : knob.getMinWidth() / 2f;
                    left = trackX(style.background.getLeftWidth() + halfKnob);
                    right = trackX(getWidth() - style.background.getRightWidth() - halfKnob);
                    activePointer = pointer;
                    touchDragged(event, x, y, pointer);
                    return true;
                }

                @Override
                public void touchDragged(InputEvent event, float x, float y, int pointer){
                    if(right <= left || pointer != activePointer) return;
                    float screenX = Core.scene.getViewport().project(point.set(event.stageX, event.stageY)).x;
                    setValue(Mathf.lerp(getMinValue(), getMaxValue(), Mathf.clamp((screenX - left) / (right - left))));
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(pointer != activePointer) return;
                    boolean cancelled = event.isTouchFocusCancel();
                    if(!cancelled) touchDragged(event, x, y, pointer);
                    else setValue(Core.settings.getInt("uiscale", 100));
                    activePointer = -1;
                    if(!cancelled) change();
                }

                private float trackX(float x){
                    return Core.scene.getViewport().project(localToStageCoordinates(point.set(x, 0f))).x;
                }
            });
        }

        @Override
        public boolean isDragging(){
            return activePointer != -1;
        }
    }
}
