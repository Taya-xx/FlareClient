package mindustry.graphics;

import arc.Core;
import arc.graphics.Color;
import arc.scene.ui.CheckBox;
import arc.scene.ui.Slider;
import arc.math.Mathf;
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
    private static final Toggle improvedComputation = new Toggle("improved-computation");
    private static final Toggle squads = new Toggle("squads");
    private static final Toggle squadCounts = new Toggle("squad-counts");
    private static final Toggle campaign = new Toggle("campaign", false);
    private static final Toggle folders = new Toggle("folders");
    private static final Toggle schematicFolders = new Toggle("folders-schematics");
    private static final Toggle mapFolders = new Toggle("folders-maps");
    private static final Toggle campaignMining = new Toggle("campaign-mining");
    private static final Toggle campaignInvasions = new Toggle("campaign-invasions");
    private static final Toggle originalMenu = new Toggle("original-menu", false);
    private static final Toggle visibility = new Toggle("visibility");
    private static final Toggle enemyTurretRange = new Toggle("visibility-enemy-turret-range");
    private static final Toggle timeControl = new Toggle("time-control", false);
    private static final Toggle lowLatency = new Toggle("low-latency", false);
    private static final Toggle dlss = new Toggle("graphics-dlss-frame-generation", false);
    private static final Toggle graphics = new Toggle("graphics", false);
    private static final Toggle cpuPerformance = new Toggle("graphics-cpu-performance", false);
    private static final Toggle fastCores = new Toggle("graphics-fast-cores", false);
    private static final Toggle backgroundLimit = new Toggle("graphics-heat-background", false);
    private static final Toggle skipBloom = new Toggle("graphics-heat-bloom", false);
    private static final String heatLimitKey = "launcher-mod-graphics-heat-fps";
    private static final int[] heatLimits = {0, 60, 45, 30};
    private static int heatLimit;
    private static final String nisModeKey = "launcher-mod-graphics-nis-mode";
    private static final String nisSharpnessKey = "launcher-mod-graphics-nis-sharpness";
    private static final NisMode[] nisModes = NisMode.values();
    private static NisMode selectedNisMode = NisMode.off;
    private static int nisSharpness = 50;
    private static boolean distant, lowLatencyAvailable, sharpenAvailable, upscalingAvailable;
    private static boolean cpuPerformanceAvailable, fastCoresAvailable, dlssAvailable;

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
        improvedComputation.load();
        squads.load();
        squadCounts.load();
        campaign.load();
        folders.load();
        schematicFolders.load();
        mapFolders.load();
        campaignMining.load();
        campaignInvasions.load();
        originalMenu.load();
        visibility.load();
        enemyTurretRange.load();
        timeControl.load();
        lowLatency.load();
        if(!mobile && !Core.settings.has(graphics.key)) Core.settings.put(graphics.key, lowLatency.enabled);
        graphics.load();
        cpuPerformance.load();
        fastCores.load();
        dlss.load();
        backgroundLimit.load();
        skipBloom.load();
        heatLimit = switch(Core.settings.getInt(heatLimitKey, 0)){
            case 30 -> 30;
            case 45 -> 45;
            case 60 -> 60;
            default -> 0;
        };
        selectedNisMode = nisModes[Mathf.clamp(Core.settings.getInt(nisModeKey, 0), 0, nisModes.length - 1)];
        nisSharpness = Mathf.clamp(Core.settings.getInt(nisSharpnessKey, 50), 0, 100);
        for(var detail : Detail.values()) detail.toggle.load();
    }

    public static void updateZoomDetail(){
        distant = !Lod.l2;
    }

    public static boolean improvedComputationEnabled(){
        return improvedComputation.enabled;
    }

    /** The isolated defense receives setting changes from the foreground. */
    public static void setWorkerComputation(boolean enabled){
        improvedComputation.enabled = enabled;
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

    public static boolean schematicFoldersEnabled(){
        return !mobile && folders.enabled && schematicFolders.enabled;
    }

    public static boolean mapFoldersEnabled(){
        return !mobile && folders.enabled && mapFolders.enabled;
    }

    public static boolean originalMenuEnabled(){
        return !mobile && originalMenu.enabled;
    }

    public static boolean visibilityEnabled(){
        return visibility.enabled;
    }

    public static boolean enemyTurretRangeEnabled(){
        return visibilityEnabled() && enemyTurretRange.enabled;
    }

    public static boolean timeControlEnabled(){
        return timeControl.enabled;
    }

    public static void setLowLatencyAvailable(boolean available){
        lowLatencyAvailable = available;
    }

    public static boolean lowLatencyEnabled(){
        return graphics.enabled && lowLatencyAvailable && lowLatency.enabled;
    }

    public enum NisMode{
        off(1f), sharpen(1f), quality(.85f), performance(.67f);

        public final float renderScale;

        NisMode(float renderScale){
            this.renderScale = renderScale;
        }

        boolean available(){
            return switch(this){
                case off -> true;
                case sharpen -> sharpenAvailable;
                case quality, performance -> upscalingAvailable;
            };
        }
    }

    public static void setNisAvailable(boolean sharpen, boolean upscale){
        sharpenAvailable = sharpen;
        upscalingAvailable = upscale;
    }

    public static NisMode nisMode(){
        return graphics.enabled && selectedNisMode.available() ? selectedNisMode : NisMode.off;
    }

    public static float nisSharpness(){
        return nisSharpness / 100f;
    }

    public static void setCpuAvailable(boolean performance, boolean fast){
        cpuPerformanceAvailable = performance;
        fastCoresAvailable = fast;
    }

    public static void setDlssAvailable(boolean available){
        dlssAvailable = available;
    }

    public static boolean dlssEnabled(){
        return graphics.enabled && dlssAvailable && dlss.enabled;
    }

    public static boolean cpuPerformanceEnabled(){
        return graphics.enabled && cpuPerformanceAvailable && cpuPerformance.enabled;
    }

    public static boolean fastCoresEnabled(){
        return graphics.enabled && fastCoresAvailable && fastCores.enabled;
    }

    public static int heatFrameLimit(int configured, boolean idleInBackground){
        if(!graphics.enabled) return configured;
        int limit = backgroundLimit.enabled && idleInBackground ? 15 : heatLimit;
        if(limit == 0) return configured;
        return configured > 0 && configured <= 240 ? Math.min(configured, limit) : limit;
    }

    public static boolean skipBloom(){
        return graphics.enabled && skipBloom.enabled;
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
            entries.insert(1, new ModCard("computation", improvedComputation, null));
            entries.add(new ModCard("original-menu", originalMenu, null));
            entries.add(new ModCard("visibility", visibility, LauncherMods::showVisibilitySettings));
            entries.add(new ModCard("time", timeControl, null));
            entries.add(new ModCard("graphics", graphics, LauncherMods::showGraphicsSettings));
            entries.add(new ModCard("folders", folders, LauncherMods::showFolderSettings));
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
        dialog.cont.add(text("campaign.scope")).color(Color.lightGray).wrap().width(width).left().row();
        dialog.addCloseButton();
        dialog.show();
    }

    private static void showGraphicsSettings(){
        var dialog = new BaseDialog(text("graphics.settings"));
        Runnable layout = () -> {
            dialog.cont.clear();
            float width = Math.min(490f, availableWidth());
            dialog.cont.pane(options -> {
                options.left().top().margin(12f);
                float contentWidth = width - 34f;
                heatOptions(options, contentWidth);
                if(lowLatencyAvailable || sharpenAvailable || upscalingAvailable || dlssAvailable){
                    heading(options, text("graphics.gpu"));
                    if(lowLatencyAvailable) addOption(options, text("low-latency.name"), lowLatency, contentWidth);
                    if(dlssAvailable) addOption(options, text("graphics.dlss"), dlss, contentWidth);
                    if(sharpenAvailable || upscalingAvailable) imageScalingOptions(options, contentWidth);
                }
                if(cpuPerformanceAvailable || fastCoresAvailable){
                    heading(options, text("graphics.cpu"));
                    if(cpuPerformanceAvailable) addOption(options, text("graphics.cpu-performance"), cpuPerformance, contentWidth);
                    if(fastCoresAvailable) addOption(options, text("graphics.fast-cores"), fastCores, contentWidth);
                }
            }).width(width).growY().get().setScrollingDisabled(true, false);
        };
        dialog.resized(layout);
        layout.run();
        dialog.addCloseButton();
        dialog.show();
    }

    private static void heatOptions(Table options, float width){
        heading(options, text("graphics.heat"));
        options.add(text("graphics.heat.fps")).wrap().width(width).left().padBottom(4f).row();
        options.table(limits -> {
            for(int i = 0; i < heatLimits.length; i++){
                int limit = heatLimits[i];
                String label = limit == 0 ? text("graphics.heat.default") : limit + " FPS";
                limits.button(label, Styles.flatTogglet, () -> {
                    if(heatLimit == limit) return;
                    heatLimit = limit;
                    Core.settings.put(heatLimitKey, limit);
                    Core.settings.manualSave();
                }).checked(button -> heatLimit == limit).width((width - 8f) / 2f).minHeight(42f).pad(2f);
                if(i % 2 == 1) limits.row();
            }
        }).left().padBottom(6f).row();
        addOption(options, text("graphics.heat.background"), backgroundLimit, width);
        addOption(options, text("graphics.heat.bloom"), skipBloom, width);
        options.add().height(8f).row();
    }

    private static void imageScalingOptions(Table options, float width){
        options.add(text("graphics.nis"), Pal.accent).left().padTop(8f).padBottom(4f).row();
        options.add(text("graphics.nis.description")).color(Color.lightGray).wrap().width(width)
            .left().padBottom(8f).row();
        options.table(modes -> {
            int added = 0;
            for(var mode : nisModes){
                if(!mode.available()) continue;
                modes.button(text("graphics.nis." + mode.name()), Styles.flatTogglet, () -> {
                    if(!mode.available()) return;
                    selectedNisMode = mode;
                    Core.settings.put(nisModeKey, mode.ordinal());
                    Core.settings.manualSave();
                }).checked(button -> (selectedNisMode.available() ? selectedNisMode : NisMode.off) == mode)
                    .width((width - 8f) / 2f).minHeight(42f).pad(2f);
                if(++added % 2 == 0) modes.row();
            }
        }).left().row();
        options.table(strength -> {
            strength.label(() -> text("graphics.sharpness") + " " + nisSharpness + "%").left().row();
            var slider = new Slider(0f, 100f, 5f, false);
            slider.setValue(nisSharpness);
            slider.changed(() -> {
                nisSharpness = Math.round(slider.getValue());
                Core.settings.put(nisSharpnessKey, nisSharpness);
            });
            strength.add(slider).growX().height(40f);
        }).width(width).left().padTop(6f).padBottom(12f).row();
    }

    private static void showFolderSettings(){
        var dialog = new BaseDialog(text("folders.settings"));
        float width = Math.min(350f, availableWidth());
        addOption(dialog.cont, Core.bundle.get("schematics"), schematicFolders, width);
        addOption(dialog.cont, Core.bundle.get("maps"), mapFolders, width);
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
        volatile boolean enabled;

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
