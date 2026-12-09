package mindustry.ui.fragments;

import arc.ApplicationListener;
import arc.Core;
import arc.files.Fi;
import arc.freetype.FreeTypeFontGenerator;
import arc.freetype.FreeTypeFontGenerator.FreeTypeFontParameter;
import arc.graphics.Color;
import arc.graphics.Pixmap;
import arc.graphics.Texture;
import arc.graphics.Texture.TextureFilter;
import arc.graphics.g2d.Font;
import arc.graphics.g2d.TextureRegion;
import arc.math.Mathf;
import arc.input.KeyCode;
import arc.scene.event.Touchable;
import arc.scene.style.Drawable;
import arc.scene.style.TextureRegionDrawable;
import arc.scene.ui.Button;
import arc.scene.ui.Image;
import arc.scene.ui.ImageButton;
import arc.scene.ui.Label;
import arc.scene.ui.Label.LabelStyle;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.WidgetGroup;
import arc.struct.Seq;
import arc.util.Align;
import arc.util.Log;
import arc.util.OS;
import arc.util.Scaling;
import mindustry.gen.Icon;
import mindustry.graphics.LauncherMods;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;
import mindustry.ui.fragments.MenuFragment.MenuButton;

import static mindustry.Vars.*;

/** The in-game main menu shipped with launcher-modified profiles. */
final class LauncherMenu extends WidgetGroup{
    private static final int buttonWidth = 230, buttonHeight = 70, columnGap = 72, rowGap = 38;
    private static final float gridWidth = 2f * buttonWidth + columnGap, gridHeight = 3f * buttonHeight + 2f * rowGap;
    private static final int backSlot = 4;
    private static final String creditPrefix = "Flare Client V";
    private static final Color gold = Color.valueOf("ffc421"), hoverGold = Color.valueOf("ffdb68");

    private final Seq<MenuButton> main, customButtons;
    private final MenuButton back;
    private final Tile[] tiles = new Tile[6];
    private final Label credit;
    private final ImageButton extras, console, workshop;
    private final boolean sceneScaled;
    private final float platformScale;
    private Seq<MenuButton> page;
    private int scalePercent = menuScalePercent();
    private float scale;

    LauncherMenu(Seq<MenuButton> desktop, Seq<MenuButton> customButtons){
        this(desktop, customButtons, false);
    }

    LauncherMenu(Seq<MenuButton> desktop, Seq<MenuButton> customButtons, boolean sceneScaled){
        this.sceneScaled = sceneScaled;
        this.main = desktop.select(button -> button != null && !button.text.equals("@workshop"));
        this.main.add(new MenuButton("@quit", Icon.exit, Core.app::exit));
        this.customButtons = customButtons;
        back = new MenuButton("@back", Icon.left, () -> show(main));
        platformScale = Scl.scl() * 100f / scalePercent;

        setFillParent(true);
        touchable = Touchable.childrenOnly;
        name = "launcher menu";

        StringBuilder characters = new StringBuilder(FreeTypeFontGenerator.DEFAULT_CHARS);
        for(MenuButton entry : main){
            characters.append(text(entry));
            if(entry.submenu != null) for(MenuButton item : entry.submenu) characters.append(text(item));
        }
        characters.append(text(back)).append('…');
        Font regularFont = systemFont(characters.toString(), false);
        Font creditFont = systemFont(creditPrefix + "0123456789", true);
        credit = new Label(launcherCaption(), new LabelStyle(creditFont, Color.white));
        credit.setAlignment(Align.left);
        credit.touchable = Touchable.disabled;
        addChild(credit);

        var style = new Button.ButtonStyle();
        style.up = frame(gold, Color.valueOf("17171b"));
        style.over = frame(hoverGold, Color.valueOf("28282e"));
        style.down = frame(gold, Color.valueOf("101014"));
        for(int i = 0; i < tiles.length; i++){
            tiles[i] = new Tile(style, regularFont);
            addChild(tiles[i]);
        }

        extras = new ImageButton(resizableIcon(Icon.list), Styles.clearNonei);
        extras.clicked(() -> showExtras(customButtons));
        extras.visible(() -> page == main && customButtons.any());
        ui.addDescTooltip(extras, "@mods");
        addChild(extras);

        console = new ImageButton(resizableIcon(Icon.terminal), Styles.clearNonei);
        console.clicked(() -> ui.consolefrag.toggleMobile());
        console.visible(() -> mobile && !ui.consolefrag.shown() && Core.settings.getBool("console"));
        addChild(console);

        workshop = new ImageButton(resizableIcon(Icon.steam), Styles.clearNonei);
        workshop.name = "launcher workshop";
        workshop.clicked(platform::openWorkshop);
        workshop.visible(() -> page == main && steam);
        ui.addDescTooltip(workshop, "@workshop");
        addChild(workshop);

        show(main);
        update(() -> {
            if(LauncherMods.originalMenuEnabled()){
                if(page != main) show(main);
                return;
            }
            int currentScale = menuScalePercent();
            if(!sceneScaled && currentScale != scalePercent){
                scalePercent = currentScale;
                invalidate();
            }
            if(page != main && !Core.scene.hasDialog() && !ui.consolefrag.shown()
                && (Core.input.keyTap(KeyCode.escape) || Core.input.keyTap(KeyCode.back))){
                show(main);
            }
        });
    }

    private static String launcherCaption(){
        String version = System.getProperty("mindustry.launcher.version", "1");
        return creditPrefix + (version.matches("[vV]?[1-9][0-9]{0,9}") ? version.replaceFirst("^[vV]", "") : "1");
    }

    private static int menuScalePercent(){
        return Mathf.clamp(Core.settings.getInt("uiscale", 100), 25, 300);
    }

    private void show(Seq<MenuButton> entries){
        page = entries;
        for(int i = 0; i < tiles.length; i++){
            MenuButton entry = entries != main && i == backSlot ? back : i < entries.size ? entries.get(i) : null;
            tiles[i].setEntry(entry);
        }
    }

    private void showExtras(Seq<MenuButton> entries){
        BaseDialog dialog = new BaseDialog("@mods");
        dialog.cont.pane(list -> {
            for(MenuButton item : entries){
                list.button(item.text, item.icon, () -> {
                    dialog.hide();
                    if(item.submenu != null && item.submenu.any() && (!mobile || item.runnable == null)){
                        showExtras(item.submenu);
                    }else if(item.runnable != null){
                        item.runnable.run();
                    }
                }).growX().minWidth(220f).height(56f).row();
            }
        }).grow();
        dialog.addCloseButton();
        dialog.show();
    }

    @Override
    public void layout(){
        float left = Core.scene.marginLeft, bottom = Core.scene.marginBottom;
        float width = getWidth() - left - Core.scene.marginRight;
        float height = getHeight() - bottom - Core.scene.marginTop;
        float top = MenuFragment.logoBottom() - Fonts.outline.getLineHeight() - Scl.scl(16f);
        float fit = Math.min(width / (gridWidth + 32f), (top - bottom) / (gridHeight + 48f));
        float baseScale = Math.min(platformScale, fit);
        scale = Math.max(0f, Math.min(fit, sceneScaled ? Scl.scl() : baseScale * scalePercent / 100f));

        float center = left + width / 2f;
        credit.setBounds(left + 10f * scale, bottom + 6f * scale, width - 64f * scale, Math.max(17f, 25f * scale));
        sizeText(credit, Math.max(14f, 22f * scale));
        extras.setBounds(left + width - 57f * scale, bottom + 8f * scale, 48f * scale, 48f * scale);
        console.setBounds(extras.x - 49f * scale, extras.y, extras.getWidth(), extras.getHeight());
        extras.getImageCell().size(28f * scale / Scl.scl());
        console.getImageCell().size(28f * scale / Scl.scl());
        workshop.setBounds(console.x, console.y, console.getWidth(), console.getHeight());
        workshop.getImageCell().size(28f * scale / Scl.scl());

        float tileWidth = Math.round(buttonWidth * scale), tileHeight = Math.round(buttonHeight * scale);
        float fittedHeight = 3f * tileHeight + 2f * rowGap * scale;
        float gridLeft = center - (2f * tileWidth + columnGap * scale) / 2f;
        float gridBottom = Mathf.clamp(bottom + height * 0.52f - fittedHeight / 2f,
            bottom + 48f * scale, top - fittedHeight);
        for(int i = 0; i < tiles.length; i++){
            float x = gridLeft + (i % 2) * (tileWidth + columnGap * scale);
            float y = gridBottom + (2 - i / 2) * (tileHeight + rowGap * scale);
            tiles[i].setBounds(Math.round(x), Math.round(y), tileWidth, tileHeight);
        }
    }

    private static void sizeText(Label label, float lineHeight){
        label.setFontScale(lineHeight / label.getStyle().font.getLineHeight());
    }

    private static String text(MenuButton entry){
        return entry.text.startsWith("@") ? Core.bundle.get(entry.text.substring(1)) : entry.text;
    }

    private static Drawable resizableIcon(Drawable icon){
        // Mindustry's glyph drawables render at their source size. A region drawable fits the Image bounds.
        return icon instanceof TextureRegionDrawable glyph ? new TextureRegionDrawable(glyph) : icon;
    }

    private static TextureRegionDrawable frame(Color border, Color fill){
        float radius = 12f, stroke = 2f;
        Pixmap pixels = new Pixmap(buttonWidth, buttonHeight);
        Texture texture;
        try{
            for(int y = 0; y < buttonHeight; y++){
                float edgeY = Math.min(y + 0.5f, buttonHeight - y - 0.5f);
                float dy = Math.max(radius - edgeY, 0f);
                for(int x = 0; x < buttonWidth; x++){
                    float edgeX = Math.min(x + 0.5f, buttonWidth - x - 0.5f);
                    float dx = Math.max(radius - edgeX, 0f);
                    // Distance from the edge, using the arc in the corners and a straight edge elsewhere.
                    float distance = dx > 0f && dy > 0f ? radius - Mathf.len(dx, dy) : Math.min(edgeX, edgeY);
                    float alpha = Mathf.clamp(distance + 0.5f);
                    float inside = Mathf.clamp(distance - stroke + 0.5f);
                    pixels.setRaw(x, y, Color.rgba8888(Mathf.lerp(border.r, fill.r, inside),
                        Mathf.lerp(border.g, fill.g, inside), Mathf.lerp(border.b, fill.b, inside), alpha));
                }
            }
            texture = new Texture(pixels);
            texture.setFilter(TextureFilter.linear);
        }finally{
            pixels.dispose();
        }
        Core.app.addListener(new ApplicationListener(){
            @Override public void dispose(){
                texture.dispose();
            }
        });
        return new TextureRegionDrawable(new TextureRegion(texture));
    }

    private static Font systemFont(String characters, boolean outline){
        String language = Core.bundle.getLocale().getLanguage();
        Fi file = null;
        int face = 0;
        if(OS.isWindows){
            Fi fonts = new Fi(System.getenv().getOrDefault("WINDIR", "C:/Windows")).child("Fonts");
            file = fonts.child(outline ? "segoeui.ttf" : switch(language){
                case "ko" -> "malgun.ttf";
                case "zh" -> "msyh.ttc";
                default -> "segoeui.ttf";
            });
        }else if(mobile){
            Fi fonts = new Fi("/system/fonts");
            if(!outline && (language.equals("ko") || language.equals("zh") || language.equals("ja"))){
                file = fonts.child("NotoSansCJK-Regular.ttc");
                face = language.equals("ko") ? 1 : language.equals("zh") ? 2 : 0;
            }
            if(file == null || !file.exists()){
                face = 0;
                for(String candidate : new String[]{"Roboto-Regular.ttf", "RobotoStatic-Regular.ttf", "RobotoFlex-Regular.ttf"}){
                    file = fonts.child(candidate);
                    if(file.exists()) break;
                }
            }
        }
        if(file != null && file.exists()){
            FreeTypeFontGenerator generator = null;
            try{
                generator = new FreeTypeFontGenerator(file, face);
                FreeTypeFontParameter params = new FreeTypeFontParameter();
                params.size = outline ? 32 : 40;
                params.characters = characters;
                params.borderWidth = outline ? 2.5f : 0f;
                params.borderColor = Color.black;
                params.minFilter = params.magFilter = TextureFilter.linear;
                Font font = generator.generateFont(params);
                font.setUseIntegerPositions(false);
                font.addFallback(outline ? Fonts.outline : Fonts.def);
                Core.app.addListener(new ApplicationListener(){
                    @Override public void dispose(){
                        font.dispose();
                    }
                });
                return font;
            }catch(RuntimeException error){
                Log.warn("Could not load the launcher menu font: @", error.getMessage());
            }finally{
                if(generator != null) generator.dispose();
            }
        }
        return outline ? Fonts.outline : Fonts.def;
    }

    private final class Tile extends Button{
        private final Image image = new Image();
        private final Label label;
        private MenuButton entry;

        Tile(ButtonStyle style, Font font){
            super(style);
            setProgrammaticChangeEvents(false);
            label = new Label("", new LabelStyle(font, Color.white));
            label.setAlignment(Align.center);
            label.setEllipsis(true);
            image.setScaling(Scaling.fit);
            label.touchable = image.touchable = Touchable.disabled;
            addChild(image);
            addChild(label);
            clicked(() -> {
                if(entry.submenu != null && entry.submenu.any()){
                    show(entry.submenu);
                }else{
                    entry.runnable.run();
                }
            });
        }

        void setEntry(MenuButton item){
            entry = item;
            visible = item != null;
            if(item == null) return;
            name = item.text;
            image.setDrawable(resizableIcon(item.icon));
            label.setText(text(item));
        }

        @Override
        public void layout(){
            float iconSize = 30f * scale;
            image.setBounds(11f * scale, (getHeight() - iconSize) / 2f, iconSize, iconSize);
            label.setBounds(47f * scale, 0f, getWidth() - 58f * scale, getHeight());
            sizeText(label, Math.max(17f, 27f * scale));
        }
    }
}
