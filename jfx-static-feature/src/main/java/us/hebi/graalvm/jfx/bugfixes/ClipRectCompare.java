/*
 * Copyright (c) 2009, 2025, Oracle and/or its affiliates. All rights reserved.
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
 *
 * Modified by HEBI Robotics, 2026: checkState() and setRenderTarget() copied into substitutions that compare the clip
 * rect by value.
 */
package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Inject;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.sun.javafx.geom.Rectangle;
import com.sun.javafx.geom.transform.BaseTransform;
import com.sun.javafx.sg.prism.NGCamera;
import com.sun.prism.CompositeMode;
import com.sun.prism.RenderTarget;
import com.sun.prism.Texture;
import com.sun.prism.impl.ps.BaseShaderContext;
import com.sun.prism.impl.ps.BaseShaderGraphics;
import com.sun.prism.ps.Shader;
import us.hebi.graalvm.jfx.stubs.ClassPresent;

import java.util.Objects;

/**
 * Every Canvas draw under a rect clip flushes the vertex buffer. NGCanvas sets a new clip rect for each op and clears
 * it after (javafx.graphics com/sun/javafx/sg/prism/NGCanvas.java:1101, :1107 in jfx 27), BaseGraphics.setClipRect()
 * copies it (com/sun/prism/impl/BaseGraphics.java:349), and BaseShaderContext.checkState()
 * (com/sun/prism/impl/ps/BaseShaderContext.java:705-711) compares it by identity, so the same rect counts as a change
 * and flushes. On tile-based GLES GPUs each flush that uploaded shape masks also stalls on the next mask upload, ~1 ms
 * per draw on the Pi 5, and every pipeline loses the batching (m1 ES2 0.059 vs 0.006 ms per clipped draw).
 * <p>
 * The fix compares the clip by value and keeps a copy. The scissor depends on the render target, and ES2 returns the
 * same state for every target without resetting the clip (D3D and MTL call resetLastClip()), so the clip is also
 * marked invalid wherever setRenderTarget() (:777-826) invalidates the transform. This only fixes native images, JVM
 * runs keep the bug.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 08 Dec 2026
 */
final class ClipRectCompare {

    private static final int CHECK_SHADER = 0x01;
    private static final int CHECK_TRANSFORM = 0x01 << 1;
    private static final int CHECK_CLIP = 0x01 << 2;
    private static final int CHECK_COMPOSITE = 0x01 << 3;

    @TargetClass(className = "com.sun.prism.impl.BaseContext", onlyWith = ClassPresent.class)
    static final class Target_BaseContext {

        @Alias
        protected native boolean checkDisposed();

        @Alias
        protected native void setDeviceParametersFor2D();

        @Alias
        protected native void setDeviceParametersFor3D();

    }

    @TargetClass(className = "com.sun.prism.impl.ps.BaseShaderContext", innerClass = "State",
            onlyWith = ClassPresent.class)
    static final class Target_BaseShaderContext_State {

        @Alias
        private Shader lastShader;

        @Alias
        private RenderTarget lastRenderTarget;

        @Alias
        private NGCamera lastCamera;

        @Alias
        private boolean lastDepthTest;

        @Alias
        private BaseTransform lastTransform;

        @Alias
        private Rectangle lastClip;

        @Inject
        private boolean isClipValid;

        @Alias
        private CompositeMode lastComp;

        @Alias
        private Texture[] lastTextures;

        @Alias
        private boolean isXformValid;

        @Alias
        private float lastConst1;

        @Alias
        private float lastConst2;

        @Alias
        private float lastConst3;

        @Alias
        private float lastConst4;

        @Alias
        private float lastConst5;

        @Alias
        private float lastConst6;

        @Alias
        private boolean lastState3D;

    }

    @TargetClass(className = "com.sun.prism.impl.ps.BaseShaderContext", onlyWith = ClassPresent.class)
    static final class Target_BaseShaderContext {

        @Alias
        private BaseShaderContext.State state;

        @Alias
        protected native BaseShaderContext.State updateRenderTarget(RenderTarget target, NGCamera camera,
                                                                    boolean depthTest);

        @Alias
        protected native void updateShaderTransform(Shader shader, BaseTransform xform);

        @Alias
        protected native void updateClipRect(Rectangle clipRect);

        @Alias
        protected native void updateCompositeMode(CompositeMode mode);

        @Substitute
        private void checkState(BaseShaderGraphics g,
                                int checkFlags,
                                BaseTransform xform,
                                Shader shader)
        {
            BaseShaderContext context = (BaseShaderContext) (Object) this;
            if (((Target_BaseContext) (Object) this).checkDisposed()) return;

            context.setRenderTarget(g);
            Target_BaseShaderContext_State state = (Target_BaseShaderContext_State) (Object) this.state;

            if ((checkFlags & CHECK_SHADER) != 0) {
                if (shader != state.lastShader) {
                    context.flushVertexBuffer();
                    shader.enable();
                    state.lastShader = shader;
                    // the transform matrix is part of the state of each shader
                    // (in ES2 at least), so we need to make sure the transform
                    // is updated for the current shader by setting isXformValid=false
                    state.isXformValid = false;
                    checkFlags |= CHECK_TRANSFORM;
                }
            }

            if ((checkFlags & CHECK_TRANSFORM) != 0) {
                if (!state.isXformValid || !xform.equals(state.lastTransform)) {
                    context.flushVertexBuffer();
                    updateShaderTransform(shader, xform);
                    state.lastTransform.setTransform(xform);
                    state.isXformValid = true;
                }
            }

            if ((checkFlags & CHECK_CLIP) != 0) {
                Rectangle clip = g.getClipRectNoClone();
                if (!state.isClipValid || !Objects.equals(clip, state.lastClip)) {
                    context.flushVertexBuffer();
                    updateClipRect(clip);
                    state.lastClip = clip == null ? null : new Rectangle(clip);
                    state.isClipValid = true;
                }
            }

            if ((checkFlags & CHECK_COMPOSITE) != 0) {
                CompositeMode mode = g.getCompositeMode();
                if (mode != state.lastComp) {
                    context.flushVertexBuffer();
                    updateCompositeMode(mode);
                    state.lastComp = mode;
                }
            }
        }

        @Substitute
        protected void setRenderTarget(RenderTarget target, NGCamera camera,
                                       boolean depthTest, boolean state3D)
        {
            Target_BaseContext base = (Target_BaseContext) (Object) this;
            if (base.checkDisposed()) return;

            if (target instanceof Texture) {
                ((Texture) target).assertLocked();
            }
            Target_BaseShaderContext_State state = (Target_BaseShaderContext_State) (Object) this.state;
            if (state == null ||
                state3D != state.lastState3D ||
                target != state.lastRenderTarget ||
                camera != state.lastCamera ||
                depthTest != state.lastDepthTest)
            {
                ((BaseShaderContext) (Object) this).flushVertexBuffer();
                this.state = updateRenderTarget(target, camera, depthTest);
                state = (Target_BaseShaderContext_State) (Object) this.state;
                state.lastRenderTarget = target;
                state.lastCamera = camera;
                state.lastDepthTest = depthTest;

                // the projection matrix is set in updateShaderTransform()
                // because it depends on the dimensions of the destination surface,
                // so if the RenderTarget is changing we force a call to the
                // updateShaderTransform() method by setting isXformValid=false
                state.isXformValid = false;
                state.isClipValid = false;

                // True if we switch between 2D and 3D primitives
                if (state3D != state.lastState3D) {
                    state.lastState3D = state3D;
                    state.lastShader = null;
                    state.lastConst1 = Float.NaN;
                    state.lastConst2 = Float.NaN;
                    state.lastConst3 = Float.NaN;
                    state.lastConst4 = Float.NaN;
                    state.lastConst5 = Float.NaN;
                    state.lastConst6 = Float.NaN;
                    state.lastComp = null;
                    state.lastClip = null;
                    for (int i = 0; i != state.lastTextures.length; i++) {
                        state.lastTextures[i] = null;
                    }
                    if (state3D) {
                        // switch to 3D state
                        base.setDeviceParametersFor3D();
                    } else {
                        // switch to 2D state
                        base.setDeviceParametersFor2D();
                    }
                }
            }
        }

    }

    private ClipRectCompare() {
    }

}
