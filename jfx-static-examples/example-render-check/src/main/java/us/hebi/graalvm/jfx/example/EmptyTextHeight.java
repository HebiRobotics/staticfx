package us.hebi.graalvm.jfx.example;

import java.util.ArrayList;
import java.util.List;

import com.sun.javafx.scene.control.skin.Utils;
import javafx.scene.Group;
import javafx.scene.Scene;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.Text;
import javafx.scene.text.TextBoundsType;
import javafx.stage.Stage;

/**
 * The line height of an empty text in the text layout that the control skins share, measured once fresh and
 * once after the layout measured a text and a centered empty line. jfx 27.0.1 keeps the previous text's cache
 * key for an empty text, so the second measure reuses the centered line (fixed by the feature's
 * TextLayoutCacheKey). The check reads the measured numbers, the image only shows them.
 *
 * @author Florian Enner
 * @since 10 Dec 2026
 */
class EmptyTextHeight implements Scenario {

    private static final int WIDTH = 300, HEIGHT = 40;

    // A size no other stage measures, so the fresh value has no cache entry to reuse
    private static final Font FONT = Font.font(17);

    private double fresh, reused;

    @Override
    public String name() {
        return "textcache";
    }

    @Override
    public String skipReason() {
        return null;
    }

    @Override
    public WritableImage render() {
        fresh = Utils.getLineHeight(FONT, TextBoundsType.LOGICAL);
        Utils.computeTextWidth(FONT, "Hello", 0);
        Utils.getLineHeight(FONT, TextBoundsType.LOGICAL_VERTICAL_CENTER);
        reused = Utils.getLineHeight(FONT, TextBoundsType.LOGICAL);

        Text text = new Text(10, 25, "line height " + fresh + " fresh, " + reused + " reused");
        Scene scene = new Scene(new Group(text), WIDTH, HEIGHT, Color.WHITE);
        return Scenario.snapshot(new Stage(), scene);
    }

    @Override
    public void check(WritableImage image, List<String> problems) {
        List<String> stale = new ArrayList<>();
        if (reused != fresh) {
            stale.add("the line height of an empty text is " + reused + " after a centered measure rather than "
                    + fresh);
        }
        Scenario.checkBugfix(problems, stale);
    }

}
