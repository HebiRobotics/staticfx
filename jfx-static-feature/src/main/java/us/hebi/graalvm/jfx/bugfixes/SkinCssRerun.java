package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import javafx.beans.property.ObjectProperty;
import javafx.scene.Node;
import us.hebi.graalvm.jfx.stubs.ClassPresent;

/**
 * A control whose skin comes from -fx-skin draws its first frame with the skin not yet styled. Control.doProcessCSS()
 * (javafx.controls javafx/scene/control/Control.java:897-928 in jfx 27) runs the CSS pass a second time only for a
 * skin from createDefaultSkin() (:910-913). A skin from CSS is set inside the first pass (:677-691, :717), after
 * Node.doProcessCSS() marked the control clean (javafx.graphics javafx/scene/Node.java:10187-10191). The skin's
 * reapplyCSS() (Control.java:324) then marks the control for the next pulse, so the skin's own styleable properties
 * and the pseudo-classes it sets on its control apply one frame late, e.g., a text field that is first drawn at the
 * wrong height and opacity.
 * <p>
 * The fix runs the pass again whenever the first pass changed the skin. A control that is clean returns at once
 * (javafx/scene/Parent.java:1435), so the skin from createDefaultSkin() is not styled a third time. It wraps the
 * accessor that ControlHelper calls (Control.java:85-89) and copies no code. This only fixes native images, JVM runs
 * keep the bug.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 10 Dec 2026
 */
final class SkinCssRerun {

    @TargetClass(className = "com.sun.javafx.scene.control.ControlHelper", onlyWith = ClassPresent.class)
    static final class Target_ControlHelper {

        @Alias
        public static native void superProcessCSS(Node node);

    }

    @TargetClass(className = "javafx.scene.control.Control", onlyWith = ClassPresent.class)
    static final class Target_Control {

        @Alias
        public native ObjectProperty<?> skinProperty();

        @Alias
        private native void doProcessCSS();

    }

    @TargetClass(className = "javafx.scene.control.Control$1", onlyWith = ClassPresent.class)
    static final class Target_ControlAccessor {

        @Substitute
        public void doProcessCSS(Node node) {
            Target_Control control = (Target_Control) (Object) node;
            Object skin = control.skinProperty().getValue();
            control.doProcessCSS();
            if (control.skinProperty().getValue() != skin) {
                Target_ControlHelper.superProcessCSS(node);
            }
        }

    }

    private SkinCssRerun() {
    }

}
