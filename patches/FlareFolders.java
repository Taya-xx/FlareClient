package mindustry.ui.dialogs;

import arc.ApplicationListener;
import arc.Core;
import arc.files.Fi;
import arc.func.Boolp;
import arc.func.Cons;
import arc.freetype.FreeTypeFontGenerator;
import arc.graphics.Color;
import arc.graphics.Texture;
import arc.graphics.Texture.TextureFilter;
import arc.graphics.g2d.TextureRegion;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.scene.style.TextureRegionDrawable;
import arc.scene.ui.Button;
import arc.scene.ui.Image;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Stack;
import arc.scene.ui.layout.Table;
import arc.struct.IntMap;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Scaling;
import arc.util.Strings;
import arc.util.serialization.Json;
import arc.util.serialization.JsonWriter;
import mindustry.game.Schematic;
import mindustry.gen.Icon;
import mindustry.gen.Iconc;
import mindustry.graphics.Pal;
import mindustry.maps.Map;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.UUID;

import static mindustry.Vars.*;

public final class FlareFolders{
    static final String root = "";
    private static FlareFolders mapFolders, schematicFolders;
    private static final IntMap<TextureRegionDrawable> glyphs = new IntMap<>();
    private static final Color badgeTint = Color.valueOf("27231b");
    private static final float folderSize = 112f;
    private static final float folderTabHeight = 18f;

    private final Path file;
    private final Json json = new Json(JsonWriter.OutputType.json);
    private Layout layout = new Layout();
    private RuntimeException readError;

    FlareFolders(Fi library){
        file = library.child("flare-folders.json").file().toPath();
        json.setIgnoreUnknownFields(true);
        json.setElementType(Layout.class, "folders", Folder.class);
        json.setElementType(Layout.class, "items", String.class);
        if(Files.exists(file)){
            try{
                Layout saved = json.fromJson(Layout.class, new Fi(file.toFile()));
                if(saved == null) throw new IllegalArgumentException("Missing folder layout");
                for(Folder folder : saved.folders){
                    if(folder == null || folder.id == null || folder.id.isEmpty() || folder.name == null ||
                    !hasFolder(folder.parent) || hasFolder(folder.id)) throw new IllegalArgumentException("Invalid folder layout");
                    layout.folders.add(folder);
                }
                saved.items.each((item, folder) -> {
                    if(hasFolder(folder) && !root.equals(folder)) layout.items.put(item, folder);
                });
            }catch(RuntimeException error){
                layout = new Layout();
                readError = error;
                Log.err(error);
            }
        }
    }

    static FlareFolders maps(){
        if(mapFolders == null) mapFolders = new FlareFolders(customMapDirectory);
        return mapFolders;
    }

    static FlareFolders schematics(){
        if(schematicFolders == null) schematicFolders = new FlareFolders(schematicDirectory);
        return schematicFolders;
    }

    static String key(Map map){
        if(map.mod != null) return "mod:" + map.mod.name + "/" + relative(map.file, map.mod.root);
        if(map.workshop) return "workshop:" + map.file.parent().name() + "/" + map.file.name();
        return map.custom ? "local:" + relative(map.file, customMapDirectory) : "builtin:" + map.file.path();
    }

    static String key(Schematic schematic){
        Fi file = schematic.file;
        if(file == null) return null;
        if(schematic.mod != null) return "mod:" + schematic.mod.name + "/" + relative(file, schematic.mod.root);
        if(schematic.hasSteamID() && !file.path().startsWith(schematicDirectory.path() + "/"))
            return "workshop:" + file.parent().name() + "/" + file.name();
        return "local:" + relative(file, schematicDirectory);
    }

    private static String relative(Fi file, Fi directory){
        String prefix = directory.path() + "/";
        String path = file.path();
        return path.startsWith(prefix) ? path.substring(prefix.length()) : file.name();
    }

    private Folder get(String id){
        return layout.folders.find(folder -> folder.id.equals(id));
    }

    private boolean hasFolder(String id){
        return root.equals(id) || get(id) != null;
    }

    private String parent(String id){
        Folder folder = get(id);
        return folder == null ? root : folder.parent;
    }

    String folderOf(String item){
        return item == null ? root : layout.items.get(item, root);
    }

    Folder group(String from, String onto, String current) throws IOException{
        if(from == null || onto == null || from.equals(onto) || !hasFolder(current) ||
        !current.equals(folderOf(from)) || !current.equals(folderOf(onto))) return null;
        String title = Core.bundle.get("launcher.folder.new", "새 폴더");
        String name = title;
        for(int i = 2; nameTaken(current, name); i++){
            name = title + " " + i;
        }

        Layout next = copy();
        Folder folder = new Folder(UUID.randomUUID().toString(), current, name, 0);
        next.folders.add(folder);
        next.items.put(from, folder.id);
        next.items.put(onto, folder.id);
        write(next);
        return folder;
    }

    private boolean nameTaken(String parent, String name){
        return layout.folders.contains(folder -> folder.parent.equals(parent) && folder.name.equalsIgnoreCase(name));
    }

    boolean move(String item, String from, String to) throws IOException{
        if(item == null || from.equals(to) || !from.equals(folderOf(item)) || !hasFolder(to)) return false;
        Layout next = copy();
        if(root.equals(to)){
            next.items.remove(item);
        }else{
            next.items.put(item, to);
        }
        write(next);
        return true;
    }

    private void edit(Folder folder, String title, int icon) throws IOException{
        Folder current = get(folder.id);
        String name = title.strip();
        if(current == null || name.isEmpty() || name.equals("...") ||
        (current.name.equals(name) && current.icon == icon)) return;
        Layout next = copy();
        next.folders.set(next.folders.indexOf(current, true), new Folder(current.id, current.parent, name, icon));
        write(next);
    }

    private void dissolve(Folder folder) throws IOException{
        Folder current = get(folder.id);
        if(current == null) return;
        Layout next = copy();
        next.folders.remove(current, true);
        for(int i = 0; i < next.folders.size; i++){
            Folder child = next.folders.get(i);
            if(child.parent.equals(current.id)) next.folders.set(i, new Folder(child.id, current.parent, child.name, child.icon));
        }
        layout.items.each((item, id) -> {
            if(id.equals(current.id)){
                if(root.equals(current.parent)){
                    next.items.remove(item);
                }else{
                    next.items.put(item, current.parent);
                }
            }
        });
        write(next);
    }

    static void removed(Map map){
        maps().forget(key(map));
    }

    static void removed(Schematic schematic){
        schematics().forget(key(schematic));
    }

    private void forget(String key){
        if(root.equals(folderOf(key))) return;
        Layout next = copy();
        next.items.remove(key);
        try{
            write(next);
        }catch(IOException error){
            Log.err(error);
        }
    }

    private Layout copy(){
        Layout copy = new Layout();
        copy.folders.addAll(layout.folders);
        copy.items.putAll(layout.items);
        return copy;
    }

    private void write(Layout next) throws IOException{
        if(readError != null) throw new IOException("Cannot update the folder layout", readError);
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "flare-folders-", ".tmp");
        try{
            Files.writeString(temp, json.toJson(next, Layout.class));
            try{
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }catch(AtomicMoveNotSupportedException error){
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            layout = next;
        }finally{
            Files.deleteIfExists(temp);
        }
    }

    public static class Layout{
        public Seq<Folder> folders = new Seq<>();
        public ObjectMap<String, String> items = new ObjectMap<>();
    }

    public static class Folder{
        public String id, parent, name;
        public int icon;

        public Folder(){}
        Folder(String id, String parent, String name, int icon){
            this.id = id;
            this.parent = parent;
            this.name = name;
            this.icon = icon;
        }
    }

    private static Stack folderArt(int icon){
        var base = new Image(glyphs.get(Iconc.folder, () -> renderGlyph(Iconc.folder))).setScaling(Scaling.fit);
        base.setColor(Pal.accent);
        var art = new Stack(base);
        if(icon == 0) return art;

        boolean systemGlyph = Iconc.codeToName.containsKey(icon);
        TextureRegionDrawable badge;
        if(systemGlyph){
            badge = glyphs.get(icon, () -> renderGlyph(icon));
        }else{
            String iconName = Fonts.unicodeToName(icon);
            if(iconName == null) return art;
            TextureRegion region = Core.atlas.find(iconName);
            if(!Core.atlas.isFound(region)) return art;
            badge = new TextureRegionDrawable(region);
        }

        art.add(new Table(t -> {
            Image image = t.image(badge).size(folderSize / 2f).padTop(folderTabHeight).get();
            image.setScaling(Scaling.fit);
            if(systemGlyph) image.setColor(badgeTint);
        }));
        return art;
    }

    private static TextureRegionDrawable renderGlyph(int icon){
        // Rasterize the original font glyph at a resolution suited to large folder cards.
        var generator = new FreeTypeFontGenerator(Core.files.internal("fonts/icon.ttf"));
        try{
            var glyph = generator.generateGlyphAndBitmap(icon, icon == Iconc.folder ? 384 : 160, false);
            var pixels = glyph.bitmap.getPixmap(Color.white, 1f);
            Texture texture;
            try{
                texture = new Texture(pixels, true);
            }finally{
                pixels.dispose();
            }
            texture.setFilter(TextureFilter.mipMapLinearLinear, TextureFilter.linear);
            if(glyphs.size == 0){
                Core.app.addListener(new ApplicationListener(){
                    @Override
                    public void dispose(){
                        for(var glyph : glyphs.values()) glyph.getRegion().texture.dispose();
                        glyphs.clear();
                    }
                });
            }
            return new TextureRegionDrawable(new TextureRegion(texture));
        }finally{
            generator.dispose();
        }
    }

    static final class Browser{
        private final FlareFolders folders;
        private final Boolp enabled;
        private final Runnable navigate, rebuild;
        private final ObjectMap<Element, Target> targets = new ObjectMap<>();
        private String location = root;

        private FloatingCard floating;
        private Element highlighted;
        private final Color original = new Color();

        Browser(FlareFolders folders, Boolp enabled, Runnable navigate, Runnable rebuild){
            this.folders = folders;
            this.enabled = enabled;
            this.navigate = navigate;
            this.rebuild = rebuild;
        }

        boolean enabled(){
            return enabled.get();
        }

        String location(){
            if(!enabled()) return root;
            if(!folders.hasFolder(location)) location = root;
            return location;
        }

        boolean contains(String key){
            return !enabled() || location().equals(folders.folderOf(key));
        }

        boolean empty(int count){
            return count == (root.equals(location()) ? 0 : 1);
        }

        void clear(){
            stopDrag();
            targets.clear();
        }

        private int addParent(Table table, float width, float height, float pad){
            if(root.equals(location())) return 0;
            table.row();
            String parent = folders.parent(location);
            var button = tile(table, "...", width, height, pad, () -> open(parent), null);
            button.name = "flare-folder-parent";
            targets.put(button, new Target(parent, true));
            return 1;
        }

        int addNavigation(Table table, int columns, float width, float height, float pad, String search){
            if(!enabled()) return 0;
            int index = addParent(table, width, height, pad);
            for(Folder folder : folders.layout.folders){
                if(!folder.parent.equals(location()) || search != null && !Strings.stripColors(folder.name).toLowerCase(Locale.ROOT).contains(search)) continue;
                if(index++ % columns == 0) table.row();
                var button = tile(table, folder.name, width, height, pad, () -> open(folder.id), folder);
                button.name = "flare-folder-" + folder.id;
                targets.put(button, new Target(folder.id, true));
            }
            return index;
        }

        private Button tile(Table table, String name, float width, float height, float pad, Runnable opened, Folder folder){
            Button[] card = {null};
            card[0] = table.button(b -> {
                b.top();
                b.margin(8f);
                if(folder != null){
                    b.table(tools -> {
                        tools.add().growX();
                        tools.button(Icon.pencilSmall, Styles.emptyi, () -> showEdit(folder))
                            .size(34f).tooltip(Core.bundle.get("launcher.folder.edit", "폴더 수정"));
                        tools.button(Icon.trash, Styles.emptyi, () -> ui.showConfirm("@confirm",
                            Core.bundle.get("launcher.folder.dissolve", "폴더를 해제하고 내용물을 상위로 이동할까요?"),
                            () -> change(() -> folders.dissolve(folder))))
                            .size(34f).tooltip("@save.delete");
                    }).growX().row();
                }else{
                    b.add().height(34f).row();
                }
                b.add(folderArt(folder == null ? 0 : folder.icon)).size(folderSize).expand().center();
                b.row();
                b.add(name).width(width - 20f).padBottom(8f).get().setEllipsis(true);
            }, Styles.grayt, () -> {
                if(!card[0].childrenPressed()) opened.run();
            }).size(width, height).bottom().pad(pad).get();
            return card[0];
        }

        private void showEdit(Folder folder){
            var dialog = new BaseDialog(Core.bundle.get("launcher.folder.edit", "폴더 수정"));
            dialog.setFillParent(false);
            dialog.cont.margin(16f);
            int[] icon = {folder.icon};
            var preview = new Table();
            Runnable refresh = () -> {
                preview.clearChildren();
                preview.add(folderArt(icon[0])).size(folderSize);
            };
            refresh.run();
            dialog.cont.add(preview).size(folderSize).padBottom(12f).row();
            TextField name = dialog.cont.field(folder.name, null).maxTextLength(32).width(270f).get();
            dialog.cont.row();
            dialog.cont.table(tools -> {
                tools.button(Core.bundle.get("launcher.folder.choose-icon", "아이콘 선택"), Icon.add, () ->
                    SchematicsDialog.showIconTagPicker(out -> true, out -> {
                        icon[0] = out.codePointAt(0);
                        refresh.run();
                    })).height(52f);
                tools.button(Icon.cancel, () -> {
                    icon[0] = 0;
                    refresh.run();
                }).size(52f).disabled(b -> icon[0] == 0)
                    .tooltip(Core.bundle.get("launcher.folder.clear-icon", "아이콘 지우기"));
            }).padTop(8f);
            dialog.buttons.defaults().size(180f, 58f).pad(4f);
            dialog.buttons.button("@cancel", Icon.cancel, dialog::hide);
            dialog.buttons.button("@ok", Icon.ok, () -> change(() -> {
                folders.edit(folder, name.getText(), icon[0]);
                dialog.hide();
            })).disabled(b -> name.getText().isBlank() || name.getText().strip().equals("..."));
            dialog.addCloseListener();
            dialog.show();
        }

        void file(Button tile, String key, Cons<Button> buildCard){
            if(!enabled() || key == null) return;
            targets.put(tile, new Target(key, false));
            tile.addCaptureListener(new InputListener(){
                private boolean pressed;
                private float startX, startY;
                private final Vec2 grab = new Vec2();

                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(pointer != 0 || button != KeyCode.mouseLeft) return false;
                    pressed = true;
                    startX = event.stageX;
                    startY = event.stageY;
                    tile.localToStageCoordinates(grab.setZero());
                    grab.set(startX - grab.x, startY - grab.y);
                    return true;
                }

                @Override
                public void touchDragged(InputEvent event, float x, float y, int pointer){
                    if(!pressed || pointer != 0 || !targets.containsKey(tile)) return;
                    if(floating == null){
                        float threshold = Scl.scl(8f);
                        if(Mathf.dst2(startX, startY, event.stageX, event.stageY) < threshold * threshold) return;
                        Core.scene.cancelTouchFocusExcept(this, tile);
                        floating = new FloatingCard(tile, buildCard);
                    }
                    if(floating.card != tile) return;
                    event.stop();
                    floating.move(event.stageX - grab.x, event.stageY - grab.y);
                    highlight(targetAt(event, tile));
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(!pressed || pointer != 0) return;
                    pressed = false;
                    if(floating == null || floating.card != tile) return;
                    event.stop();
                    Element hit = event.isTouchFocusCancel() ? null : targetAt(event, tile);
                    Target target = hit == null ? null : targets.get(hit);
                    stopDrag();
                    if(target == null) return;
                    String from = location();
                    Core.app.post(() -> {
                        if(!enabled() || !from.equals(location())) return;
                        change(() -> {
                            if(target.folder){
                                folders.move(key, from, target.key);
                            }else{
                                folders.group(key, target.key, from);
                            }
                        });
                    });
                }
            });
        }

        private Element targetAt(InputEvent event, Element source){
            for(Element hit = Core.scene.hit(event.stageX, event.stageY, true); hit != null; hit = hit.parent){
                if(hit == source) return null;
                if(targets.containsKey(hit)) return hit;
            }
            return null;
        }

        private void highlight(Element target){
            if(highlighted == target) return;
            if(highlighted != null) highlighted.setColor(original);
            highlighted = target;
            if(target != null){
                original.set(target.color);
                target.setColor(Pal.accent);
            }
        }

        private void stopDrag(){
            highlight(null);
            if(floating != null){
                FloatingCard card = floating;
                floating = null;
                card.preview.remove();
            }
        }

        private void open(String id){
            if(!folders.hasFolder(id)) return;
            location = id;
            clear();
            navigate.run();
        }

        private void change(WriteAction action){
            try{
                action.run();
                rebuild.run();
            }catch(IOException error){
                ui.showException(error);
            }
        }

        private static final class FloatingCard{
            final Button card, preview;
            private final Vec2 position = new Vec2();

            FloatingCard(Button card, Cons<Button> buildCard){
                this.card = card;
                preview = new Button(card.getStyle());
                buildCard.get(preview);
                preview.setSize(card.getWidth(), card.getHeight());
                preview.touchable = Touchable.disabled;
                preview.color.a = .5f;
                Core.scene.add(preview);
            }

            void move(float x, float y){
                Core.scene.root.stageToLocalCoordinates(position.set(x, y));
                preview.setPosition(position.x, position.y);
            }
        }

        private record Target(String key, boolean folder){}
        private interface WriteAction{
            void run() throws IOException;
        }
    }
}
