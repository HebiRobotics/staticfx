package us.hebi.graalvm.jfx.example;

import java.util.ArrayList;
import java.util.List;

import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;

/**
 * A square below a cached group changes its fill between two snapshots, once in a scene and once in a group
 * that is in none. The second snapshot has to show the new fill, which jfx 27.0.1 misses because the first
 * snapshot refills the cache without clearing the dirty flags (fixed by the feature's SnapshotDirtyCaches).
 * The left half of the image is the scene, the right half the group without a scene.
 *
 * @author Florian Enner
 * @since 10 Dec 2026
 */
class CachedSnapshot implements Scenario {

    private static final int SIZE = 100;
    private static final int SQUARE_X = 10, SQUARE_Y = 10, SQUARE_SIZE = 80;
    private static final Color OLD_FILL = Color.RED;
    private static final Color NEW_FILL = Color.BLUE;

    @Override
    public String name() {
        return "snapshotcache";
    }

    @Override
    public String skipReason() {
        return null;
    }

    @Override
    public WritableImage render() {
        Rectangle inScene = new Rectangle(SQUARE_X, SQUARE_Y, SQUARE_SIZE, SQUARE_SIZE);
        Scene scene = new Scene(cachedTree(inScene), SIZE, SIZE, Color.WHITE);
        Stage window = new Stage();
        window.setScene(scene);
        window.show();
        scene.snapshot(null);
        inScene.setFill(NEW_FILL);
        WritableImage sceneImage = scene.snapshot(null);
        window.close();

        Rectangle noScene = new Rectangle(SQUARE_X, SQUARE_Y, SQUARE_SIZE, SQUARE_SIZE);
        Group root = cachedTree(noScene);
        root.snapshot(null, null);
        noScene.setFill(NEW_FILL);
        WritableImage nodeImage = root.snapshot(null, null);

        WritableImage image = new WritableImage(2 * SIZE, SIZE);
        image.getPixelWriter().setPixels(0, 0, SIZE, SIZE, sceneImage.getPixelReader(), 0, 0);
        image.getPixelWriter().setPixels(SIZE, 0, (int) nodeImage.getWidth(), (int) nodeImage.getHeight(),
                nodeImage.getPixelReader(), 0, 0);
        return image;
    }

    // The cache sits two groups above the square, so the square's change stops below it
    private static Group cachedTree(Rectangle square) {
        square.setFill(OLD_FILL);
        Group cached = new Group(new Group(square));
        cached.setCache(true);
        return new Group(new Rectangle(SIZE, SIZE, Color.WHITE), cached);
    }

    @Override
    public void check(WritableImage image, List<String> problems) {
        if (!Pixels.checkSize(problems, image, 2 * SIZE, SIZE)) {
            return;
        }
        List<String> stale = new ArrayList<>();
        Pixels.checkPixel(stale, image, SIZE / 2, SIZE / 2, NEW_FILL, "the square changed in a scene");
        Pixels.checkPixel(stale, image, SIZE + SIZE / 2, SIZE / 2, NEW_FILL, "the square changed without a scene");
        Scenario.checkBugfix(problems, stale);
    }

}
