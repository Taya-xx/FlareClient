package mindustry.ui;

import arc.ApplicationListener;
import arc.Core;
import arc.assets.AssetManager;
import arc.freetype.FreeTypeFontGenerator.FreeTypeFontData;
import arc.graphics.Color;
import arc.graphics.Texture.TextureFilter;
import arc.graphics.g2d.Font;
import arc.graphics.g2d.Font.FontData;
import arc.graphics.g2d.Font.Glyph;
import arc.graphics.g2d.FontCache;
import arc.graphics.g2d.GlyphLayout;
import arc.graphics.g2d.PixmapPacker;
import arc.graphics.g2d.TextureRegion;
import arc.scene.Element;
import arc.scene.Group;
import arc.scene.ui.Label;
import arc.scene.ui.TextField;
import arc.struct.IntMap;
import arc.struct.Seq;
import arc.util.Disposable;
import mindustry.core.UI;

import java.util.Arrays;
import java.util.WeakHashMap;

/** Reloads the game's normal FreeType fonts while existing widgets keep their font references. */
public final class FlareFonts{
    private static final IntMap<TextureRegion> icons = new IntMap<>();
    private static final WeakHashMap<TextField, Integer> fields = new WeakHashMap<>();
    private static LiveFont def, outline, mono, tech;
    private static Batch active;
    private static int generation;

    public static void install(){
        def = new LiveFont(new LiveData(Fonts.def, true));
        outline = new LiveFont(new LiveData(Fonts.outline, true));
        mono = new LiveFont(new LiveData(Fonts.monospace, false));
        tech = new LiveFont(new LiveData(Fonts.tech, false));

        Fonts.def = def;
        Fonts.outline = outline;
        Fonts.monospace = mono;
        Fonts.tech = tech;

        Core.app.addListener(new ApplicationListener(){
            @Override public void dispose(){
                if(active != null) active.dispose();
                active = null;
                icons.clear();
                fields.clear();
            }
        });
    }

    public static Font spriteFont(Font font){
        return font instanceof LiveFont live ? live.liveData.original : font;
    }

    static boolean registerIcon(int ch, TextureRegion region){
        if(def == null) return false;
        FontData source = def.liveData.original.getData();
        Glyph glyph = Fonts.contentGlyph(ch, region, (int)(source.lineHeight / source.scaleY));
        source.setGlyph(ch, glyph);
        outline.liveData.original.getData().setGlyph(ch, glyph);
        icons.put(ch, region);
        def.liveData.setGlyph(ch, null);
        outline.liveData.setGlyph(ch, null);
        return true;
    }

    public static void reload(int percent, float unitsPerPixel){
        Batch next = new Batch();
        try{
            float density = percent / 100f;
            // These are the same FreeType loader, parameters, fallbacks and locale overrides used at startup.
            Fonts.queueDefaultFonts(next.assets, next.packer, () -> density, next);
            next.assets.finishLoading();
            Fonts.queueFonts(next.assets, next);
            next.assets.finishLoading();
            Fonts.queueExtraFonts(next.assets, next);
            next.assets.finishLoading();
            next.assets.getAll(Font.class, new Seq<>()).each(font -> font.setUseIntegerPositions(true));
            next.def.getData().markupEnabled = next.outline.getData().markupEnabled = true;
            def.liveData.warm(next.def);
            outline.liveData.warm(next.outline);
            mono.liveData.warm(next.mono);
            tech.liveData.warm(next.tech);
            next.packer.updatePageTextures(TextureFilter.linear, TextureFilter.linear, false);
        }catch(RuntimeException error){
            next.dispose();
            throw error;
        }

        Batch previous = active;
        active = next;
        generation++;
        def.liveData.use(next.def, next.packer, unitsPerPixel);
        outline.liveData.use(next.outline, next.packer, unitsPerPixel);
        mono.liveData.use(next.mono, next.packer, unitsPerPixel);
        tech.liveData.use(next.tech, next.packer, unitsPerPixel);
        if(previous != null) previous.dispose();
    }

    /** Refreshes stock labels and fields whose glyph positions were cached before the scale change. */
    public static void prepareDraw(Group root){
        if(generation != 0) refresh(root);
        flush();
    }

    public static void finishDraw(){
        flush();
    }

    private static void flush(){
        UI.packer.updatePageTextures(TextureFilter.linear, TextureFilter.linear, false);
        if(active != null) active.packer.updatePageTextures(TextureFilter.linear, TextureFilter.linear, false);
    }

    private static void refresh(Element element){
        if(!element.visible) return;
        if(element instanceof Label label && label.getFontCache() instanceof LiveCache cache
            && cache.generation != generation){
            label.invalidateHierarchy();
        }else if(generation != 0 && element instanceof TextField field && field.getStyle().font instanceof LiveFont
            && fields.getOrDefault(field, -1) != generation){
            int cursor = field.getCursorPosition();
            int start = field.getSelectionStart();
            String selection = field.getSelection();
            field.setStyle(field.getStyle());
            field.clearSelection();
            field.paste("", false);
            if(selection.isEmpty()) field.setCursorPosition(cursor);
            else field.setSelection(start, cursor);
            fields.put(field, generation);
        }
        if(element instanceof Group group){
            var children = group.getChildren();
            for(int i = 0; i < children.size; i++) refresh(children.get(i));
        }
    }

    static final class Batch implements Disposable{
        final AssetManager assets = new AssetManager(Core.files::internal, false);
        final PixmapPacker packer = Fonts.newFontPacker();
        Font def, outline, mono, tech;

        @Override public void dispose(){
            // A shared packer means Arc leaves the texture ownership to the caller.
            for(Font font : assets.getAll(Font.class, new Seq<>())){
                if(font.getData() instanceof FreeTypeFontData data) data.dispose();
            }
            assets.dispose();
            for(var page : packer.getPages()){
                if(page.getTexture() != null) page.getTexture().dispose();
            }
            packer.dispose();
        }
    }

    static final class FontPacker extends PixmapPacker{
        private boolean closed;

        FontPacker(int width, int height, int padding, boolean duplicateBorder){
            super(width, height, padding, duplicateBorder);
        }

        @Override public synchronized void dispose(){
            if(closed) return;
            closed = true;
            super.dispose();
        }
    }

    private static final class LiveFont extends Font{
        final LiveData liveData;

        LiveFont(LiveData data){
            super(data, data.regions, data.original.usesIntegerPositions());
            liveData = data;
        }

        @Override public FontCache newFontCache(){
            return new LiveCache(this);
        }

        @Override public float getScaleX(){
            return liveData.logicalX;
        }

        @Override public float getScaleY(){
            return liveData.logicalY;
        }

        @Override public GlyphLayout draw(CharSequence text, float x, float y, Color color, float scale, boolean integer, int align){
            float previousX = getScaleX(), previousY = getScaleY();
            boolean previousInteger = usesIntegerPositions();
            setColor(color);
            liveData.setScale(scale);
            setUseIntegerPositions(integer);
            try{
                return draw(text, x, y, align);
            }finally{
                liveData.setScale(previousX, previousY);
                setUseIntegerPositions(previousInteger);
                setColor(Color.white);
            }
        }
    }

    private static final class LiveData extends FontData{
        final Font original;
        final boolean contentIcons;
        final Seq<TextureRegion> regions = new Seq<>();
        final IntMap<Glyph> glyphCache = new IntMap<>();
        Font nativeFont;
        PixmapPacker packer;
        float units = 1f, logicalX = 1f, logicalY = 1f;

        LiveData(Font original, boolean contentIcons){
            this.original = original;
            this.contentIcons = contentIcons;
            regions.add(new TextureRegion(Core.atlas.find("logo").texture));
            use(original, UI.packer, 1f);
        }

        void use(Font font, PixmapPacker packer, float units){
            nativeFont = font;
            this.packer = packer;
            this.units = units;
            glyphCache.clear();

            FontData data = font.getData();
            flipped = data.flipped;
            padTop = data.padTop;
            padBottom = data.padBottom;
            padLeft = data.padLeft;
            padRight = data.padRight;
            lineHeight = data.lineHeight;
            capHeight = data.capHeight;
            ascent = data.ascent;
            descent = data.descent;
            down = data.down;
            blankLineScale = data.blankLineScale;
            scaleX = data.scaleX;
            scaleY = data.scaleY;
            markupEnabled = data.markupEnabled;
            cursorX = data.cursorX;
            spaceXadvance = data.spaceXadvance;
            xHeight = data.xHeight;
            breakChars = data.breakChars;
            setScale(logicalX, logicalY);
            missingGlyph = data.missingGlyph == null ? null : forDrawing(data.missingGlyph);
            for(int i = 0; i < font.getRegions().size; i++) fontPage(i);
        }

        @Override public void setScale(float x, float y){
            logicalX = x;
            logicalY = y;
            // Only the scene coordinates are converted. The source glyph and its UVs stay native.
            super.setScale(x * units, y * units);
        }

        @Override public void setOverride(FontData override){
            original.getData().setOverride(override);
            if(nativeFont == original) glyphCache.clear();
        }

        @Override public void addFallback(FontData fallback){
            nativeFont.getData().addFallback(fallback instanceof LiveData live ? live.nativeFont.getData() : fallback);
            glyphCache.clear();
        }

        @Override public void setGlyph(int ch, Glyph glyph){
            if(glyph != null) nativeFont.getData().setGlyph(ch, glyph);
            glyphCache.remove(ch);
        }

        @Override public Glyph getGlyph(char ch){
            Glyph cached = glyphCache.get(ch);
            if(cached != null) return cached;
            TextureRegion icon = contentIcons ? icons.get(ch) : null;
            Glyph result;
            if(icon != null){
                FontData normal = def.liveData.nativeFont.getData();
                result = Fonts.contentGlyph(ch, icon, (int)(normal.lineHeight / normal.scaleY));
            }else{
                Glyph glyph = nativeFont.getData().getGlyph(ch);
                if(glyph == null) return null;
                result = forDrawing(glyph);
            }
            glyphCache.put(ch, result);
            return result;
        }

        void warm(Font next){
            var keys = glyphCache.keys();
            while(keys.hasNext){
                int ch = keys.next();
                if(!contentIcons || !icons.containsKey(ch)) next.getData().getGlyph((char)ch);
            }
        }

        private Glyph forDrawing(Glyph nativeGlyph){
            Glyph glyph = new Glyph(){
                @Override public int getKerning(char ch){
                    return nativeGlyph.getKerning(ch);
                }
            };
            glyph.id = nativeGlyph.id;
            glyph.srcX = nativeGlyph.srcX;
            glyph.srcY = nativeGlyph.srcY;
            glyph.width = nativeGlyph.width;
            glyph.height = nativeGlyph.height;
            glyph.xoffset = nativeGlyph.xoffset;
            glyph.yoffset = nativeGlyph.yoffset;
            glyph.xadvance = nativeGlyph.xadvance;
            glyph.fixedWidth = nativeGlyph.fixedWidth;
            glyph.u = nativeGlyph.u;
            glyph.v = nativeGlyph.v;
            glyph.u2 = nativeGlyph.u2;
            glyph.v2 = nativeGlyph.v2;
            glyph.page = fontPage(nativeGlyph.page);
            return glyph;
        }

        private int fontPage(int nativePage){
            var texture = packer.getPages().get(nativePage).getTexture();
            int page = nativePage + 1;
            while(regions.size <= page) regions.add(new TextureRegion(texture));
            if(regions.get(page).texture != texture) regions.set(page, new TextureRegion(texture));
            return page;
        }
    }

    private static final class LiveCache extends FontCache{
        final LiveFont font;
        int generation = -1, pagesInitialized;
        int[] starts = {};
        boolean integer;

        LiveCache(LiveFont font){
            super(font, font.usesIntegerPositions());
            this.font = font;
            this.integer = font.usesIntegerPositions();
        }

        @Override public void setUseIntegerPositions(boolean integer){
            this.integer = integer;
            super.setUseIntegerPositions(integer && font.liveData.units == 1f);
        }

        @Override public void addText(GlyphLayout layout, float x, float y){
            if(generation != FlareFonts.generation) clear();
            generation = FlareFonts.generation;
            float units = font.liveData.units;
            super.setUseIntegerPositions(integer && units == 1f);

            int pages = font.getRegions().size;
            if(integer && units != 1f){
                if(starts.length < pages) starts = Arrays.copyOf(starts, pages);
                for(int i = 0; i < pages; i++) starts[i] = i < pagesInitialized ? getVertexCount(i) : 0;
            }
            super.addText(layout, x, y);
            pagesInitialized = pages;
            if(integer && units != 1f){
                // Arc normally rounds glyph quads in screen pixels. Do the same with a scaled scene.
                for(int page = 0; page < pages; page++){
                    float[] vertices = getVertices(page);
                    for(int i = starts[page], end = getVertexCount(page); i < end; i += 24){
                        float left = snap(vertices[i], units), bottom = snap(vertices[i + 1], units);
                        float right = left + snap(vertices[i + 12] - vertices[i], units);
                        float top = bottom + snap(vertices[i + 7] - vertices[i + 1], units);
                        vertices[i] = vertices[i + 6] = left;
                        vertices[i + 12] = vertices[i + 18] = right;
                        vertices[i + 1] = vertices[i + 19] = bottom;
                        vertices[i + 7] = vertices[i + 13] = top;
                    }
                }
            }
        }

        @Override public void translate(float x, float y){
            float units = font.liveData.units;
            if(integer && units != 1f){
                x = snap(x, units);
                y = snap(y, units);
            }
            super.translate(x, y);
        }

        @Override public void draw(){
            if(generation == FlareFonts.generation) super.draw();
        }

        @Override public void draw(int start, int end){
            if(generation == FlareFonts.generation) super.draw(start, end);
        }

        private static float snap(float logical, float units){
            return Math.round(logical / units) * units;
        }
    }
}
