/*
 * Copyright (c) 2008, 2025, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 *
 * Modified by HEBI Robotics, 2026: repaint() and setPainting() copied into substitutions that remember a repaint
 * skipped while a frame is being painted and ask for it again when that frame is done.
 */
package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Inject;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.sun.glass.ui.View;
import com.sun.javafx.tk.RenderJob;
import com.sun.javafx.tk.Toolkit;
import us.hebi.graalvm.jfx.stubs.ClassPresent;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A repaint request without a scene change is lost when it arrives while a frame is being painted, so a still scene
 * never draws it. A window expose, a resize or Monocle's repaintFromNative() only call entireSceneNeedsRepaint()
 * (javafx.graphics com/sun/javafx/tk/quantum/GlassScene.java:199-209 in jfx 27), which marks the scene and asks for a
 * pulse. ViewScene.repaint() (com/sun/javafx/tk/quantum/ViewScene.java:153-162) submits the render job only while no
 * job is painting, and painting is cleared at the end of the job, after the swap (PresentingPainter.java:123-124,
 * UploadingPainter.java:198). A request that arrives after the job read the scene's dirty flag (ViewPainter.java:186,
 * cleared at :464) meets a pulse whose repaint() returns without a job, and PaintCollector.renderAll() then forgets
 * the scene (PaintCollector.java:449). Nothing asks for another pulse. A scene change is not affected: the pulse syncs
 * its nodes under the render lock, which the painter holds until it has cleared painting (GlassScene.java:101-117).
 * <p>
 * The fix remembers that repaint() was skipped, and setPainting(false) (GlassScene.java:262-264) asks for the whole
 * scene again when the job that was in the way is done. repaint() sets the mark before it looks for a job, so a job
 * that ends in between costs one more frame and never loses one. Seen on Android, where the first frame after a
 * rotation has the old size and the host asks for another right after the swap. This only fixes native images, JVM
 * runs keep the bug.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 10 Dec 2026
 */
final class RepaintWhilePainting {

    @TargetClass(className = "com.sun.javafx.tk.quantum.GlassScene", onlyWith = ClassPresent.class)
    static final class Target_GlassScene {

        @Alias
        private AtomicBoolean painting;

        @Inject
        private volatile boolean repaintSkipped;

        @Alias
        public native void entireSceneNeedsRepaint();

        @Substitute
        boolean setPainting(boolean value) {
            boolean painted = painting.getAndSet(value);
            if (!value && repaintSkipped) {
                repaintSkipped = false;
                entireSceneNeedsRepaint();
            }
            return painted;
        }

    }

    @TargetClass(className = "com.sun.javafx.tk.quantum.PaintRenderJob", onlyWith = ClassPresent.class)
    static final class Target_PaintRenderJob {
    }

    @TargetClass(className = "com.sun.javafx.tk.quantum.ViewScene", onlyWith = ClassPresent.class)
    static final class Target_ViewScene {

        @Alias
        private View platformView;

        @Alias
        private Target_PaintRenderJob paintRenderJob;

        @Substitute
        void repaint() {
            if (platformView == null) {
                return;
            }

            Target_GlassScene scene = (Target_GlassScene) (Object) this;
            scene.repaintSkipped = true;
            if (!scene.setPainting(true)) {
                scene.repaintSkipped = false;
                Toolkit tk = Toolkit.getToolkit();
                tk.addRenderJob((RenderJob) (Object) paintRenderJob);
            }
        }

    }

    private RepaintWhilePainting() {
    }

}
