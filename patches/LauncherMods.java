package mindustry.graphics;

import arc.Core;
import arc.graphics.Color;
import arc.scene.ui.CheckBox;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.Align;
import mindustry.content.Fx;
import mindustry.entities.Effect;
import mindustry.entities.effect.SoundEffect;
import mindustry.game.FlareInvasions;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

import static mindustry.Vars.mobile;

public final class LauncherMods{
    private static final Toggle optimization = new Toggle("optimization");
    private static final Toggle squads = new Toggle("squads");
    private static final Toggle squadCounts = new Toggle("squad-counts");
    private static final Toggle campaign = new Toggle("campaign", false);
    private static final Toggle campaignMining = new Toggle("campaign-mining");
    private static final Toggle campaignInvasions = new Toggle("campaign-invasions");
    private static final Toggle originalMenu = new Toggle("original-menu", false);
    private static final Toggle visibility = new Toggle("visibility");
    private static final Toggle enemyTurretRange = new Toggle("visibility-enemy-turret-range");
    private static final Toggle timeControl = new Toggle("time-control", false);
    private static boolean distant;

    private LauncherMods(){}

    public enum Detail{
        viewport("viewport-cache"),
        battery("battery-totals"),
        saves("save-metadata"),
        conveyors("conveyor-items"),
        stackConveyors("stack-conveyor-items"),
        projectiles("projectiles"),
        blocks("block-effects"),
        shields("shield-animation");

        final Toggle toggle;
        private final String key;

        Detail(String key){
            this.toggle = new Toggle(key);
            this.key = key;
        }

        String text(){
            return LauncherMods.text("optimization." + key);
        }

        public boolean active(){
            return optimization.enabled && toggle.enabled;
        }

        public boolean hiddenAtDistance(){
            return distant && active();
        }
    }

    public static void loadSettings(){
        optimization.load();
        squads.load();
        squadCounts.load();
        campaign.load();
        campaignMining.load();
        campaignInvasions.load();
        originalMenu.load();
        visibility.load();
        enemyTurretRange.load();
        timeControl.load();
        for(var detail : Detail.values()) detail.toggle.load();
    }

    public static void updateZoomDetail(){
        distant = !Lod.l2;
    }

    public static boolean squadsEnabled(){
        return squads.enabled;
    }

    public static boolean squadCountsEnabled(){
        return squadCounts.enabled;
    }

    public static boolean campaignMiningEnabled(){
        return campaign.enabled && campaignMining.enabled;
    }

    public static boolean campaignInvasionsEnabled(){
        return campaign.enabled && campaignInvasions.enabled;
    }

    public static boolean originalMenuEnabled(){
        return !mobile && originalMenu.enabled;
    }

    public static boolean enemyTurretRangeEnabled(){
        return visibility.enabled && enemyTurretRange.enabled;
    }

    public static boolean timeControlEnabled(){
        return timeControl.enabled;
    }

    /** Substitutes a no-op effect without changing the caller's evaluation of its arguments. */
    public static Effect visibleEffect(Effect effect){
        return effectAtDistance(effect, Detail.blocks);
    }

    public static Effect visibleProjectileEffect(Effect effect){
        return effectAtDistance(effect, Detail.projectiles);
    }

    private static Effect effectAtDistance(Effect effect, Detail detail){
        return detail.hiddenAtDistance() && !(effect instanceof SoundEffect) ? Fx.none : effect;
    }

    public static void show(){
        var dialog = new BaseDialog(title());
        var entries = Seq.with(
            new ModCard("optimization", optimization, LauncherMods::showOptimization),
            new ModCard("squads", squads, LauncherMods::showSquadSettings),
            new ModCard("campaign", campaign, LauncherMods::showCampaignSettings)
        );
        if(!mobile){
            entries.add(new ModCard("original-menu", originalMenu, null));
            entries.add(new ModCard("visibility", visibility, LauncherMods::showVisibilitySettings));
            entries.add(new ModCard("time", timeControl, null));
        }
        Runnable layout = () -> {
            dialog.cont.clear();
            float width = availableWidth();
            float gap = Math.min(26f, Math.max(12f, width * .018f));
            int columns = Math.min(entries.size, Math.max(1, (int)((width + gap) / (245f + gap))));
            dialog.cont.pane(cards -> {
                cards.top().left().name = "flare-mod-cards";
                // Balance the rows so a single card does not become disproportionately wide.
                int rows = (entries.size + columns - 1) / columns;
                int index = 0;
                for(int r = 0; r < rows; r++){
                    int count = (entries.size + rows - 1 - r) / rows;
                    float cardWidth = (width - gap * (count - 1)) / count;
                    int start = index;
                    cards.table(row -> {
                        for(int i = 0; i < count; i++){
                            var entry = entries.get(start + i);
                            row.add(card(text(entry.key + ".name"), text(entry.key + ".description"),
                                entry.toggle, entry.settings, cardWidth)).width(cardWidth).fillY()
                                .padRight(i + 1 == count ? 0f : gap);
                        }
                    }).width(width).padBottom(r + 1 == rows ? 0f : gap).row();
                    index += count;
                }
            }).width(width).growY().get().setScrollingDisabled(true, false);
        };
        dialog.resized(layout);
        layout.run();
        dialog.addCloseButton();
        dialog.show();
    }

    private record ModCard(String key, Toggle toggle, Runnable settings){}

    private static Table card(String name, String description, Toggle toggle, Runnable settings, float width){
        var card = new Table(Tex.pane2);
        card.top().left().margin(12f);
        card.add(name, Pal.accent).growX().wrap().left().row();
        card.add(description).color(Color.lightGray).width(width - 28f).minHeight(54f).growY().top()
            .wrap().labelAlign(Align.left).padTop(8f).padBottom(8f).row();
        card.image(Tex.whiteui, Pal.gray).height(1f).growX().row();
        card.table(actions -> {
            actions.button(text("off"), Styles.flatTogglet, () -> toggle.set(false)).checked(button -> !toggle.enabled).size(43f, 38f);
            actions.button(text("on"), Styles.flatTogglet, () -> toggle.set(true)).checked(button -> toggle.enabled).size(43f, 38f);
            actions.add().growX();
            if(settings != null){
                actions.button(Icon.settings, Styles.clearNonei, settings).size(43f, 38f).tooltip(Core.bundle.get("settings"));
            }
        }).growX().padTop(7f);
        return card;
    }

    private static void showOptimization(){
        var dialog = new BaseDialog(text("optimization.settings"));
        Runnable layout = () -> {
            dialog.cont.clear();
            float width = Math.min(670f, availableWidth());
            float column = (width - 50f) / 2f;
            dialog.cont.pane(options -> {
                options.setBackground(Styles.black9);
                options.top().left().margin(12f);
                options.table(side -> {
                    heading(side, text("optimization.calculation"));
                    addOption(side, Detail.viewport.text(), Detail.viewport.toggle, column);
                    side.add(text("optimization.singleplayer")).color(Color.lightGray).fontScale(.8f).wrap()
                        .width(column - 8f).left().padLeft(6f).padBottom(10f).row();
                    addOption(side, Detail.battery.text(), Detail.battery.toggle, column);
                    addOption(side, Detail.saves.text(), Detail.saves.toggle, column);
                }).width(column).left().top();
                options.image(Tex.whiteui, Pal.gray).width(1f).growY().pad(0f, 12f, 0f, 12f);
                options.table(side -> {
                    heading(side, text("optimization.visual"));
                    addOption(side, Detail.conveyors.text(), Detail.conveyors.toggle, column);
                    addOption(side, Detail.stackConveyors.text(), Detail.stackConveyors.toggle, column);
                    addOption(side, Detail.projectiles.text(), Detail.projectiles.toggle, column);
                    addOption(side, Detail.blocks.text(), Detail.blocks.toggle, column);
                    addOption(side, Detail.shields.text(), Detail.shields.toggle, column);
                }).width(column).left().top();
            }).width(width).growY().get().setScrollingDisabled(true, false);
        };
        dialog.resized(layout);
        layout.run();
        dialog.addCloseButton();
        dialog.show();
    }

    private static void showSquadSettings(){
        var dialog = new BaseDialog(text("squads.settings"));
        addOption(dialog.cont, text("squads.counts"), squadCounts, Math.min(350f, availableWidth()));
        dialog.addCloseButton();
        dialog.show();
    }

    private static void showCampaignSettings(){
        var dialog = new BaseDialog(text("campaign.settings"));
        float width = Math.min(350f, availableWidth());
        addOption(dialog.cont, text("campaign.mining"), campaignMining, width);
        if(FlareInvasions.available()) addOption(dialog.cont, text("campaign.invasions"), campaignInvasions, width);
        dialog.cont.add(text("optimization.singleplayer")).color(Color.lightGray).left().row();
        dialog.addCloseButton();
        dialog.show();
    }

    private static void showVisibilitySettings(){
        var dialog = new BaseDialog(text("visibility.settings"));
        addOption(dialog.cont, text("visibility.enemy-turret-range"), enemyTurretRange, Math.min(350f, availableWidth()));
        dialog.addCloseButton();
        dialog.show();
    }

    private static void heading(Table side, String title){
        side.top().left();
        side.add(title, Pal.accent).left().padBottom(8f).row();
    }

    private static void addOption(Table table, String label, Toggle toggle, float width){
        var box = new CheckBox(label);
        box.getLabel().setWrap(true);
        box.getLabel().setAlignment(Align.left);
        box.left();
        box.setChecked(toggle.enabled);
        box.changed(() -> toggle.set(box.isChecked()));
        table.add(box).width(width).minHeight(43f).left().padBottom(4f).row();
    }

    private static float availableWidth(){
        return Math.max(1f, (Core.scene.getWidth() - Core.scene.marginLeft - Core.scene.marginRight) / Scl.scl(1f) - 36f);
    }

    private static final class Toggle{
        final String key;
        final boolean defaultValue;
        boolean enabled;

        Toggle(String key){
            this(key, true);
        }

        Toggle(String key, boolean defaultValue){
            this.key = "launcher-mod-" + key;
            this.defaultValue = defaultValue;
            enabled = defaultValue;
        }

        void load(){
            enabled = Core.settings.getBool(key, defaultValue);
        }

        void set(boolean value){
            if(enabled == value) return;
            enabled = value;
            Core.settings.put(key, value);
            Core.settings.manualSave();
        }
    }

    public static String title(){
        return text("title");
    }

    public static String gameModsTitle(){
        return text("game");
    }

    public static String text(String key){
        return Core.bundle.get("launcher.mods." + key);
    }
}
