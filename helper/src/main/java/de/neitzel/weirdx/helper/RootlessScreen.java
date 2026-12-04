package de.neitzel.weirdx.helper;

import static de.neitzel.weirdx.helper.FxScreen.*;

import de.neitzel.weirdx.helper.VirtualDesktop.Surface;
import de.neitzel.weirdx.helper.VirtualDesktop.Window;

import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.scene.Scene;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.Pane;
import javafx.stage.Modality;
import javafx.stage.Popup;
import javafx.stage.Screen;
import javafx.stage.Stage;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/** Presents each managed X toplevel as a native JavaFX window on the local desktop. */
final class RootlessScreen {
    /** Virtual display shared by all native surfaces of this helper. */
    private final VirtualDesktop desktop;

    /** Native stages indexed by exact X window lifetime, confined to the FX thread. */
    private Map<Window, NativeWindow> visible = new IdentityHashMap<>();

    /** Undecorated popup surfaces belonging to the currently presented native stages. */
    private Map<Window, NativePopup> popups = new IdentityHashMap<>();

    /** Starts a single compositor for every stage served by the helper. */
    RootlessScreen(VirtualDesktop desktop) {
        this.desktop = desktop;
        Thread.ofPlatform().daemon().name("X rootless compositor").start(this::present);
    }

    /** Takes bounded snapshots off the FX thread and keeps at most one upload pending. */
    private void present() {
        List<Surface> previous = List.of();
        try {
            while (!stopping()) {
                Thread.sleep(16);
                var surfaces = desktop.snapshotRootless();
                if (surfaces.equals(previous)) continue;
                var finished = new CountDownLatch(1);
                Platform.runLater(
                        () -> {
                            try {
                                apply(surfaces);
                            } finally {
                                finished.countDown();
                            }
                        });
                finished.await();
                previous = surfaces.stream().map(Surface::withoutFrame).toList();
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /** Reconciles mapped surfaces and removes stages whose X window is no longer viewable. */
    private void apply(List<Surface> surfaces) {
        var index = new IdentityHashMap<Window, Surface>();
        for (var surface : surfaces)
            if (!surface.popup()) index.put(surface.window(), surface);
        var next = new IdentityHashMap<Window, NativeWindow>();
        for (var surface : surfaces)
            if (!surface.popup()) presentWindow(surface, index, next);
        presentPopups(surfaces, next);
        for (var entry : visible.entrySet()) {
            if (!next.containsKey(entry.getKey())) entry.getValue().stage.hide();
        }
        visible = next;
    }

    /** Applies client-owned popups in X stacking order after creating their native owners. */
    private void presentPopups(List<Surface> surfaces, Map<Window, NativeWindow> stages) {
        var next = new IdentityHashMap<Window, NativePopup>();
        for (var surface : surfaces) {
            if (!surface.popup()) continue;
            var owner = stages.get(surface.owner());
            if (owner == null) continue;
            var popup = popups.get(surface.window());
            if (popup == null || popup.owner != owner) {
                if (popup != null) popup.hide();
                popup = new NativePopup(owner, surface.window(), popup == null ? null : popup.image);
            }
            popup.update(surface);
            next.put(surface.window(), popup);
        }
        for (var entry : popups.entrySet())
            if (!next.containsKey(entry.getKey())) entry.getValue().hide();
        popups = next;
    }

    /** Opens the transient owner first so initOwner establishes the native relationship. */
    private NativeWindow presentWindow(
            Surface surface, Map<Window, Surface> index, Map<Window, NativeWindow> next) {
        Window key = surface.window();
        var window = next.get(key);
        if (window != null) return window;
        var owning = index.get(surface.owner());
        var owner = owning == null ? null : presentWindow(owning, index, next);
        var previous = visible.get(key);
        if (previous != null && previous.owner == owner && previous.modal == surface.modal()) {
            window = previous;
        } else {
            if (previous != null) previous.stage.hide();
            window = new NativeWindow(surface, owner, previous == null ? null : previous.image);
        }
        next.put(key, window);
        window.update(surface);
        return window;
    }

    /** FX-thread state for a single stage and its virtual drawable. */
    private final class NativeWindow {
        /** Exact resource identity to which native input belongs. */
        final Window key;

        /** Native owner, if declared by the X client and admitted by the display. */
        final NativeWindow owner;

        /** Whether the native owner is blocked by this window's explicit modal hint. */
        final boolean modal;

        /** Independent stage, scene and rendered drawable. */
        final Stage stage = new Stage();

        final ImageView view = new ImageView();
        final Scene scene;

        /** Last retained version of the drawable, also used if the native owner changes. */
        WritableImage image;

        /** Native cursor currently applied to this scene. */
        VirtualCursor.Image cursor;

        /** Last synchronized virtual geometry. Native placement remains local. */
        int x, y, width, height;

        /** Coalesces JavaFX notifications for changes to width and height. */
        boolean resizePending;

        /** Initializes one stage and its stage-local input handlers. */
        NativeWindow(Surface surface, NativeWindow owner, WritableImage previous) {
            key = surface.window();
            this.owner = owner;
            modal = surface.modal();
            if (owner != null) stage.initOwner(owner.stage);
            if (modal) stage.initModality(Modality.WINDOW_MODAL);
            width = surface.width();
            height = surface.height();
            x = surface.x();
            y = surface.y();
            image = previous;
            view.setImage(image);
            view.setSmooth(false);
            scene = new Scene(new Pane(view), width, height);
            stage.setScene(scene);
            position();
            scene.widthProperty().addListener((o, old, size) -> scheduleResize());
            scene.heightProperty().addListener((o, old, size) -> scheduleResize());
            stage.focusedProperty()
                    .addListener((o, old, focused) -> desktop.rootlessFocus(key, focused));
            stage.setOnCloseRequest(
                    event -> {
                        event.consume();
                        desktop.closeRootless(key);
                    });
            bindPointer(scene, key);
            scene.addEventHandler(
                    KeyEvent.KEY_PRESSED,
                    event -> desktop.rootlessKey(key, keycode(event.getCode()), true));
            scene.addEventHandler(
                    KeyEvent.KEY_RELEASED,
                    event -> desktop.rootlessKey(key, keycode(event.getCode()), false));
        }

        /**
         * Applies remote title, geometry and pixels without publishing host desktop coordinates.
         */
        void update(Surface surface) {
            var title = surface.title();
            if (title.isBlank()) title = "X11 window";
            if (title.codePointCount(0, title.length()) > 120)
                title = title.substring(0, title.offsetByCodePoints(0, 120));
            stage.setTitle("WeirdX: " + title);
            if (x != surface.x() || y != surface.y()) {
                x = surface.x();
                y = surface.y();
                position();
            }
            if (width != surface.width() || height != surface.height()) {
                width = surface.width();
                height = surface.height();
                fitScene();
            }
            if (cursor != surface.cursor()) {
                cursor = surface.cursor();
                scene.setCursor(fxCursor(cursor));
            }
            if (surface.frame() != null) {
                if (image == null || image.getWidth() != width || image.getHeight() != height) {
                    image = new WritableImage(width, height);
                    view.setImage(image);
                }
                copyPixels(image, surface.frame());
            }
            if (!stage.isShowing()) stage.show();
        }

        /** Uses bounded host placement, relative to the owning stage for transient windows. */
        private void position() {
            var screen =
                    (owner == null
                                    ? Screen.getPrimary()
                                    : Screen.getScreensForRectangle(
                                                    owner.stage.getX(), owner.stage.getY(), 1, 1)
                                            .stream()
                                            .findFirst()
                                            .orElse(Screen.getPrimary()))
                            .getVisualBounds();
            double left = owner == null ? screen.getMinX() + x : owner.stage.getX() + x - owner.x;
            double top = owner == null ? screen.getMinY() + y : owner.stage.getY() + y - owner.y;
            if (owner != null && x == 0 && y == 0) {
                left = owner.stage.getX() + (owner.scene.getWidth() - width) / 2;
                top = owner.stage.getY() + (owner.scene.getHeight() - height) / 2;
            }
            stage.setX(
                    Math.clamp(
                            left,
                            screen.getMinX(),
                            Math.max(screen.getMinX(), screen.getMaxX() - width)));
            stage.setY(
                    Math.clamp(
                            top,
                            screen.getMinY(),
                            Math.max(screen.getMinY(), screen.getMaxY() - height)));
        }

        /** Applies the drawable dimensions using current native decoration insets. */
        private void fitScene() {
            if (!stage.isShowing()) return;
            if ((int) Math.round(scene.getWidth()) != width)
                stage.setWidth(width + stage.getWidth() - scene.getWidth());
            if ((int) Math.round(scene.getHeight()) != height)
                stage.setHeight(height + stage.getHeight() - scene.getHeight());
        }

        /** Sends one logical resize after JavaFX has applied both native dimensions. */
        private void scheduleResize() {
            if (!stage.isShowing() || resizePending) return;
            resizePending = true;
            Platform.runLater(
                    () -> {
                        resizePending = false;
                        if (!stage.isShowing()) return;
                        int newWidth = (int) Math.round(scene.getWidth());
                        int newHeight = (int) Math.round(scene.getHeight());
                        if (newWidth == width && newHeight == height) return;
                        if (desktop.resizeRootless(key, newWidth, newHeight)) {
                            width = newWidth;
                            height = newHeight;
                        } else {
                            fitScene();
                        }
                    });
        }
    }

    /** Wires physical pointer events from one native surface to its matching X drawable. */
    private void bindPointer(Scene scene, Window key) {
        scene.addEventHandler(
                MouseEvent.ANY,
                event ->
                        mouse(
                                event,
                                (x, y, type, button) ->
                                        desktop.rootlessPointer(key, x, y, type, button)));
        scene.addEventHandler(MouseEvent.MOUSE_EXITED, event -> desktop.rootlessPointerExited(key));
        scene.addEventHandler(
                ScrollEvent.SCROLL,
                event -> {
                    if (event.getDeltaY() == 0) return;
                    int button = event.getDeltaY() > 0 ? 4 : 5;
                    int x = (int) event.getSceneX(), y = (int) event.getSceneY();
                    desktop.rootlessPointer(key, x, y, 4, button);
                    desktop.rootlessPointer(key, x, y, 5, button);
                });
    }

    /** An unadorned native window whose visibility and size are controlled by the X client. */
    private final class NativePopup {
        /** Owner stage that supplies native placement and keyboard focus. */
        final NativeWindow owner;

        /** Local popup and its retained pixel surface. */
        final Popup popup = new Popup();
        final ImageView view = new ImageView();
        WritableImage image;

        /** Logical offset from the native owner's drawable. */
        int x, y;

        /** Repositions only the native popup when the host owner moves. */
        final InvalidationListener moved = observable -> position();

        /** Creates a decoration-free popup that lets the X toolkit handle dismissal. */
        NativePopup(NativeWindow owner, Window key, WritableImage previous) {
            this.owner = owner;
            image = previous;
            view.setImage(image);
            view.setSmooth(false);
            popup.getContent().add(view);
            popup.setHideOnEscape(false);
            popup.setAutoHide(false);
            bindPointer(popup.getScene(), key);
            owner.stage.xProperty().addListener(moved);
            owner.stage.yProperty().addListener(moved);
        }

        /** Applies the latest position, drawable and cursor of this mapped X popup. */
        void update(Surface surface) {
            x = surface.x();
            y = surface.y();
            if (surface.frame() != null) {
                if (image == null
                        || image.getWidth() != surface.width()
                        || image.getHeight() != surface.height()) {
                    image = new WritableImage(surface.width(), surface.height());
                    view.setImage(image);
                }
                copyPixels(image, surface.frame());
            }
            popup.getScene().setCursor(fxCursor(surface.cursor()));
            position();
        }

        /** Places the popup relative to the drawable in native desktop coordinates. */
        private void position() {
            var origin = owner.view.localToScreen(0, 0);
            if (origin == null) return;
            double left = origin.getX() + x, top = origin.getY() + y;
            if (!popup.isShowing()) popup.show(owner.stage, left, top);
            else {
                popup.setAnchorX(left);
                popup.setAnchorY(top);
            }
        }

        /** Hides this popup and discards its native movement listeners. */
        void hide() {
            owner.stage.xProperty().removeListener(moved);
            owner.stage.yProperty().removeListener(moved);
            popup.hide();
        }
    }
}
