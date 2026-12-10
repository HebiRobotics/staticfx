/*
 * Copyright (c) 2010, 2026, Oracle and/or its affiliates. All rights reserved.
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
 * Modified by HEBI Robotics, 2026: the snapshot job's draw() copied into a substitution that invalidates the caches
 * of the nodes that are still dirty after the render.
 */
package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.sun.javafx.sg.prism.NGGroup;
import com.sun.javafx.sg.prism.NGNode;
import com.sun.javafx.tk.Toolkit;
import com.sun.prism.Graphics;

import java.util.List;

/**
 * A cached node keeps showing old content after a snapshot. QuantumToolkit.renderToImage() (javafx.graphics
 * com/sun/javafx/tk/quantum/QuantumToolkit.java:1517-1746 in jfx 27.0.1) renders the node tree in a render job that
 * refills the node caches (CacheFilter) but leaves the dirty flags set, since only a real paint clears them.
 * NGNode.markTreeDirty() (com/sun/javafx/sg/prism/NGNode.java:863-890) invalidates caches only up to the first
 * ancestor that is already marked, so a later change below never reaches a cache the snapshot refilled further up,
 * neither in the next snapshot nor in the next paint of its scene. Seen as a region in a ScrollPane that
 * keeps its old background after a stylesheet swap (JDK-8375363 only stopped hiding it).
 * <p>
 * The fix invalidates the caches of all nodes that are not clean once the snapshot is drawn, which also covers a node
 * in no scene, whose flags are never cleared. The job is the anonymous QuantumToolkit$5, so its draw()
 * (QuantumToolkit.java:1537-1563) is copied with the walk added at the end, and it runs once per tile. A jfx that
 * numbers the class differently has no such draw() or fields there and fails the image build. This only fixes native
 * images, JVM runs keep the bug.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 10 Dec 2026
 */
final class SnapshotDirtyCaches {

    @TargetClass(className = "com.sun.javafx.sg.prism.NGNode")
    static final class Target_NGNode {

        @Alias
        protected native void invalidateCache();

    }

    @TargetClass(className = "com.sun.javafx.tk.quantum.QuantumToolkit$5")
    static final class Target_QuantumToolkit_RenderToImage {

        @Alias
        com.sun.prism.paint.Paint val$currentPaint;

        @Alias
        Toolkit.ImageRenderingContext val$params;

        @Alias
        private native com.sun.prism.paint.Color getClearColor();

        @Substitute
        private void draw(Graphics g, int x, int y, int w, int h) {
            final Toolkit.ImageRenderingContext params = val$params;
            final com.sun.prism.paint.Paint currentPaint = val$currentPaint;
            g.setLights(params.lights);
            g.setDepthBuffer(params.depthBuffer);

            g.clear(getClearColor());
            if (currentPaint != null &&
                    currentPaint.getType() != com.sun.prism.paint.Paint.Type.COLOR) {
                g.getRenderTarget().setOpaque(currentPaint.isOpaque());
                g.setPaint(currentPaint);
                g.fillQuad(0, 0, w, h);
            }

            // Set up transform
            if (x != 0 || y != 0) {
                g.translate(-x, -y);
            }
            if (params.transform != null) {
                g.transform(params.transform);
            }

            if (params.root != null) {
                if (params.camera != null) {
                    g.setCamera(params.camera);
                }
                NGNode ngNode = params.root;
                ngNode.render(g);
                invalidateDirtyCaches(ngNode);
            }

        }

    }

    private static void invalidateDirtyCaches(NGNode node) {
        if (!node.isClean()) {
            ((Target_NGNode) (Object) node).invalidateCache();
            if (node instanceof NGGroup group) {
                List<NGNode> children = group.getChildren();
                for (int i = 0; i < children.size(); i++) {
                    invalidateDirtyCaches(children.get(i));
                }
            }
        }
    }

    private SnapshotDirtyCaches() {
    }

}
