package mindustry.ui.fragments;

import arc.Core;
import arc.Events;
import arc.input.KeyCode;
import arc.scene.event.Touchable;
import arc.scene.ui.Button;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Cell;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.struct.IntSeq;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.game.EventType.Trigger;
import mindustry.game.Team;
import mindustry.gen.Groups;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.gen.Unit;
import mindustry.graphics.LauncherMods;
import mindustry.graphics.Pal;
import mindustry.input.Binding;
import mindustry.ui.Styles;
import mindustry.world.meta.StatValues;

import java.util.Arrays;

import static arc.Core.scene;
import static mindustry.Vars.*;

/** Local shortcuts for recalling a selection in the current match. */
final class LauncherSquads{
    private static final KeyCode[] digits = {
        KeyCode.num1, KeyCode.num2, KeyCode.num3, KeyCode.num4, KeyCode.num5,
        KeyCode.num6, KeyCode.num7, KeyCode.num8, KeyCode.num9, KeyCode.num0
    };
    private static final KeyCode[] keypad = {
        KeyCode.numpad1, KeyCode.numpad2, KeyCode.numpad3, KeyCode.numpad4, KeyCode.numpad5,
        KeyCode.numpad6, KeyCode.numpad7, KeyCode.numpad8, KeyCode.numpad9, KeyCode.numpad0
    };

    private final Seq<Squad> squads = new Seq<>();
    private final Seq<Unit> recalled = new Seq<>();
    private Table rows;
    private ScrollPane pane;
    private Cell<ScrollPane> paneCell;
    private Button.ButtonStyle selectionStyle;
    private float paneHeight = -1f;
    private Team team;
    private long lastRefresh;
    private boolean showCounts;

    void attach(Table commands){
        rows = new Table();
        rows.top();
        selectionStyle = new Button.ButtonStyle();
        selectionStyle.over = Styles.flatOver;
        selectionStyle.down = Styles.flatDown;
        pane = new ScrollPane(rows, Styles.smallPane);
        pane.setScrollingDisabled(true, false);
        pane.setOverscroll(false, false);
        var panel = new Table();
        paneCell = panel.add(pane).growX();
        paneHeight = -1f;
        panel.update(this::refresh);
        commands.collapser(panel, false, () -> commandPanelVisible() && squads.any()).growX().row();
        rebuild();
    }

    void addButton(Table tools){
        tools.button(Icon.add, Styles.clearNonei, this::addSelection)
            .size(50f).name("launcher-squad-add").tooltip(LauncherMods.text("squads.add"));
    }

    void clear(){
        squads.clear();
        recalled.clear();
        team = null;
        lastRefresh = 0;
        rebuild();
    }

    private boolean commandPanelVisible(){
        return LauncherMods.squadsEnabled() && player != null && state.isGame() && control.input.commandMode;
    }

    private boolean canSelect(Unit unit){
        return unit != null && unit.isValid() && unit.team == team && unit.allowCommand();
    }

    private void checkTeam(){
        if(team != player.team()){
            clear();
            team = player.team();
        }
    }

    private void addSelection(){
        if(!commandPanelVisible()) return;
        checkTeam();
        var ids = control.input.selectedUnits.mapInt(unit -> unit.id, this::canSelect);
        if(ids.isEmpty()) return;
        var squad = new Squad(ids, content.units().size);
        updateCounts(squad);
        squads.insert(0, squad);
        rebuild();
        pane.setScrollYForce(0);
    }

    boolean recallShortcut(){
        if(!LauncherMods.squadsEnabled() || player == null || !state.isGame() ||
            !Core.input.keyDown(Binding.commandMode) || Core.input.keyDown(Binding.createControlGroup)) return false;
        var commandKey = Binding.commandMode.value.key;
        for(int i = 0; i < Math.min(squads.size, digits.length); i++){
            if((digits[i] != commandKey && Core.input.keyTap(digits[i])) ||
                (keypad[i] != commandKey && Core.input.keyTap(keypad[i]))){
                return select(squads.get(squads.size - i - 1));
            }
        }
        return false;
    }

    private boolean select(Squad squad){
        checkTeam();
        if(!squads.contains(squad, true)) return false;
        recalled.clear();
        for(int i = 0; i < squad.ids.size; i++){
            Unit unit = Groups.unit.getByID(squad.ids.get(i));
            if(canSelect(unit)) recalled.add(unit);
        }
        if(recalled.isEmpty()) return false;
        control.input.selectedUnits.set(recalled);
        recalled.clear();
        control.input.commandBuildings.clear();
        Events.fire(Trigger.unitCommandChange);
        return true;
    }

    private void remove(Squad squad){
        if(squads.remove(squad, true)) rebuild();
    }

    private void refresh(){
        if(!commandPanelVisible()) return;
        checkTeam();
        if(squads.isEmpty() || Time.timeSinceMillis(lastRefresh) < 250) return;
        lastRefresh = Time.millis();
        boolean changed = showCounts != LauncherMods.squadCountsEnabled();
        for(var squad : squads) changed |= updateCounts(squad);
        if(changed) rebuild();
        else resizePane();
    }

    private boolean updateCounts(Squad squad){
        Arrays.fill(squad.next, 0);
        for(int i = 0; i < squad.ids.size; i++){
            Unit unit = Groups.unit.getByID(squad.ids.get(i));
            if(canSelect(unit)) squad.next[unit.type.id]++;
        }
        if(Arrays.equals(squad.counts, squad.next)) return false;
        System.arraycopy(squad.next, 0, squad.counts, 0, squad.counts.length);
        return true;
    }

    private void rebuild(){
        if(rows == null) return;
        rows.clearChildren();
        showCounts = LauncherMods.squadCountsEnabled();
        for(int index = 0; index < squads.size; index++){
            var squad = squads.get(index);
            if(index > 0) rows.image(Tex.whiteui, Pal.gray).height(1f).growX().row();
            rows.table(row -> {
                var select = new Button(selectionStyle);
                select.name = "launcher-squad-select";
                select.left().margin(4f);
                select.clicked(() -> {
                    if(commandPanelVisible()) select(squad);
                });
                var icons = new Table();
                icons.left();
                int occupied = 0;
                for(int id = 0; id < squad.counts.length; id++){
                    if(squad.counts[id] == 0) continue;
                    if(occupied > 0 && occupied % 6 == 0) icons.row();
                    occupied++;
                    var type = content.unit(id);
                    var badge = StatValues.stack(type, showCounts ? squad.counts[id] : 0, false);
                    // StatValues installs a content click listener even with tooltips off.
                    badge.clearListeners();
                    badge.touchable = Touchable.disabled;
                    icons.add(badge).size(32f).pad(2f);
                }
                select.setDisabled(occupied == 0);
                if(occupied == 0) icons.add("@commandmode.nounits").color(arc.graphics.Color.lightGray).padLeft(6f);
                select.add(icons).left();
                select.add().growX().minWidth(24f);
                row.add(select).growX().minHeight(42f);
                row.button(Icon.trash, Styles.clearNonei, () -> remove(squad)).size(43f, 42f)
                    .name("launcher-squad-delete").tooltip(LauncherMods.text("squads.remove"));
            }).growX().row();
        }
        resizePane();
    }

    private void resizePane(){
        float height = Math.min(rows.getPrefHeight() / Scl.scl(1f), scene.getHeight() * .30f / Scl.scl(1f));
        if(paneHeight == height) return;
        paneHeight = height;
        paneCell.height(height);
        pane.invalidateHierarchy();
    }

    private static final class Squad{
        final IntSeq ids;
        final int[] counts, next;

        Squad(IntSeq ids, int types){
            this.ids = ids;
            counts = new int[types];
            next = new int[types];
        }
    }
}
