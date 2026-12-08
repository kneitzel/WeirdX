package de.neitzel.weirdx.helper;

import javafx.application.Platform;
import javafx.scene.Cursor;
import javafx.scene.ImageCursor;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Presents one private display. Only events received by this scene enter the X event queues. */
final class FxScreen {
    /** Indicates that JavaFX accepted startup for this helper. */
    private static volatile boolean running;

    /** Parent EOF also stops startup or presentation in progress. */
    private static volatile boolean stopping;

    /** Virtual display whose pixels and events belong to this stage. */
    private final VirtualDesktop desktop;

    /** Native stage owned by the FX Application Thread. */
    private final Stage stage = createStage();

    /** Presents pixels in logical X-screen coordinates. */
    private final ImageView view = new ImageView();

    /** FX-thread pixel destination, replaced when screen dimensions change. */
    private WritableImage image;

    /** Latest native scene size in logical units, sampled by the compositor. */
    private volatile int width = 640, height = 480;

    /**
     * Creates a WeirdX window with taskbar and title bar icons before it is shown.
     * @return JavaFX stage for a virtual screen or a rootless window
     */
    static Stage createStage() {
        var stage = new Stage();
        stage.getIcons().setAll(StageIcons.IMAGES);
        return stage;
    }

    /** Shares icon images between stages and loads them after JavaFX has started. */
    private static final class StageIcons {
        /** Sizes for small taskbar buttons and larger window switcher previews. */
        private static final List<Image> IMAGES = load();

        /** @return available icons in the sizes used by the desktop */
        private static List<Image> load() {
            var resource = FxScreen.class.getResource("weirdx-icon.png");
            if (resource == null) return List.of();
            return List.of(16, 32, 48, 128, 256).stream()
                    .map(size -> new Image(resource.toExternalForm(), size, size, true, true))
                    .filter(image -> !image.isError())
                    .toList();
        }
    }

    /** Starts the toolkit outside the IPC dispatcher on the first mapped window. */
    static void show(VirtualDesktop desktop, boolean rootless) {
        Runnable open =
                () -> {
                    try {
                        Platform.setImplicitExit(false);
                        if (!stopping) {
                            if (rootless) new RootlessScreen(desktop);
                            else new FxScreen(desktop);
                        }
                        running = true;
                        if (stopping) Platform.exit();
                    } catch (RuntimeException | LinkageError failure) {
                        startupFailed();
                    }
                };
        CompletableFuture.delayedExecutor(10, TimeUnit.SECONDS)
                .execute(
                        () -> {
                            if (!running) startupFailed();
                        });
        Thread.ofPlatform()
                .daemon()
                .name("X screen startup")
                .uncaughtExceptionHandler((thread, error) -> startupFailed())
                .start(() -> Platform.startup(open));
    }

    /** Retires this helper if the toolkit cannot create its local GUI. */
    private static void startupFailed() {
        System.err.println("Unable to start private JavaFX display");
        System.exit(1);
    }

    /** Ends presentation when the private parent pipe closes. */
    static void shutdown() {
        stopping = true;
        if (running) Platform.exit();
    }

    /** Reports shutdown to the compositor in either presentation mode. */
    static boolean stopping() {
        return stopping;
    }

    /** Installs stage-local mouse, key, focus and close handlers. */
    private FxScreen(VirtualDesktop desktop) {
        this.desktop = desktop;
        view.setSmooth(false);
        var scene = new Scene(new Pane(view), width, height);
        stage.setTitle("WeirdX private display");
        stage.setScene(scene);
        scene.widthProperty().addListener((o, old, v) -> width = v.intValue());
        scene.heightProperty().addListener((o, old, v) -> height = v.intValue());
        scene.addEventHandler(MouseEvent.ANY, event -> mouse(event, desktop::nativePointer));
        scene.addEventHandler(
                ScrollEvent.SCROLL,
                event -> {
                    if (event.getDeltaY() != 0)
                        desktop.scroll(
                                (int) event.getSceneX(),
                                (int) event.getSceneY(),
                                event.getDeltaY() > 0);
                });
        stage.focusedProperty()
                .addListener(
                        (o, old, focused) -> {
                            if (!focused) desktop.releaseInput();
                        });
        FxKeyboard.bind(scene, stage, desktop, desktop::key);
        stage.setOnCloseRequest(
                e -> {
                    e.consume();
                    desktop.closeScreen();
                });
        Thread.ofPlatform().daemon().name("X screen compositor").start(this::present);
    }

    /** Accepts a physical pointer event in the scene's logical units. */
    @FunctionalInterface
    interface Pointer {
        /** Delivers the translated X core motion or button transition. */
        void deliver(int x, int y, int type, int button);
    }

    /** Translates a scene-local mouse event into X core motion and button transitions. */
    static void mouse(MouseEvent event, Pointer pointer) {
        int x = (int) event.getSceneX(), y = (int) event.getSceneY();
        var type = event.getEventType();
        if (type == MouseEvent.MOUSE_MOVED || type == MouseEvent.MOUSE_DRAGGED) {
            pointer.deliver(x, y, 6, 0);
            return;
        }
        int button =
                switch (event.getButton()) {
                    case PRIMARY -> 1;
                    case MIDDLE -> 2;
                    case SECONDARY -> 3;
                    default -> 0;
                };
        if (button != 0 && (type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.MOUSE_RELEASED))
            pointer.deliver(x, y, type == MouseEvent.MOUSE_PRESSED ? 4 : 5, button);
    }

    /**
     * Composites damage off the FX thread and waits for each upload before taking another frame.
     */
    private void present() {
        try {
            VirtualCursor.Image renderedCursor = null;
            while (!stopping) {
                Thread.sleep(16);
                desktop.resizeScreen(width, height);
                VirtualDesktop.Frame frame = desktop.snapshot();
                VirtualCursor.Image cursor = desktop.cursorImage();
                boolean cursorChanged = cursor != renderedCursor;
                if (frame == null && !cursorChanged) continue;
                renderedCursor = cursor;
                var displayed = new CountDownLatch(1);
                Platform.runLater(
                        () -> {
                            try {
                                if (cursorChanged) stage.getScene().setCursor(fxCursor(cursor));
                                if (frame != null) upload(frame);
                            } finally {
                                displayed.countDown();
                            }
                        });
                displayed.await();
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /** Presents a virtual bitmap cursor only inside this JavaFX scene. */
    static Cursor fxCursor(VirtualCursor.Image cursor) {
        if (cursor == null) return Cursor.DEFAULT;
        if (java.util.Arrays.stream(cursor.pixels()).allMatch(pixel -> pixel == 0))
            return Cursor.NONE;
        var image = new WritableImage(cursor.width(), cursor.height());
        image.getPixelWriter()
                .setPixels(
                        0,
                        0,
                        cursor.width(),
                        cursor.height(),
                        PixelFormat.getIntArgbInstance(),
                        cursor.pixels(),
                        0,
                        cursor.width());
        return new ImageCursor(image, cursor.hotX(), cursor.hotY());
    }

    /** Copies only the dirty rectangle into the current JavaFX image. */
    private void upload(VirtualDesktop.Frame frame) {
        if (frame.mapped() && !stage.isShowing()) stage.show();
        else if (!frame.mapped() && stage.isShowing()) stage.hide();
        if (image == null
                || image.getWidth() != frame.width()
                || image.getHeight() != frame.height()) {
            image = new WritableImage(frame.width(), frame.height());
            view.setImage(image);
        }
        copyPixels(image, frame);
    }

    /** Uploads a packed virtual drawable region to a JavaFX image. */
    static void copyPixels(WritableImage image, VirtualDesktop.Frame frame) {
        var r = frame.region();
        image.getPixelWriter()
                .setPixels(
                        r.x,
                        r.y,
                        r.width,
                        r.height,
                        PixelFormat.getIntArgbInstance(),
                        frame.pixels(),
                        0,
                        r.width);
    }

    /** Returns the pilot US core keycode for a native key, or zero for an unmapped key. */
    static int keycode(KeyCode key) {
        int symbol =
                switch (key) {
                    case ENTER -> 0xff0d;
                    case BACK_SPACE -> 0xff08;
                    case TAB -> 0xff09;
                    case ESCAPE -> 0xff1b;
                    case SHIFT -> 0xffe1;
                    case CONTROL -> 0xffe3;
                    case ALT -> 0xffe9;
                    case LEFT -> 0xff51;
                    case UP -> 0xff52;
                    case RIGHT -> 0xff53;
                    case DOWN -> 0xff54;
                    case DELETE -> 0xffff;
                    case HOME -> 0xff50;
                    case END -> 0xff57;
                    case QUOTE -> 39;
                    case BACK_QUOTE -> 96;
                    default ->
                            key.isFunctionKey() && key.getCode() >= 112 && key.getCode() <= 123
                                    ? 0xffbe + key.getCode() - 112
                                    : key.getCode() >= 32 && key.getCode() <= 126
                                            ? Character.toLowerCase(key.getCode())
                                            : -1;
                };
        for (int i = 0; i < CoreTables.US_KEYSYMS.length; i += 2)
            if (CoreTables.US_KEYSYMS[i] == symbol) return 9 + i / 2;
        return 0;
    }
}
