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
 * Modified by HEBI Robotics, 2026: flushMask(), validateMaskTexture(), updateMaskTexture() and dispose() of BaseContext,
 * present() of ES2SwapChain and readPixels() of ES2RTTexture copied into substitutions that put the masks after a flush
 * into another texture.
 */
package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Inject;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.sun.javafx.geom.RectBounds;
import com.sun.javafx.image.ByteToBytePixelConverter;
import com.sun.javafx.image.impl.ByteGray;
import com.sun.prism.GraphicsPipeline;
import com.sun.prism.ResourceFactory;
import com.sun.prism.Texture;
import com.sun.prism.Texture.WrapMode;
import com.sun.prism.impl.BaseContext;
import com.sun.prism.impl.GlyphCache;
import com.sun.prism.impl.ps.BaseShaderContext;
import com.sun.prism.impl.shape.MaskData;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import us.hebi.graalvm.jfx.stubs.ClassPresent;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * On tile-based GLES GPUs (iPhone, S20, the Pi 5's V3D) every shape mask drawn right after a flush stalls ~1 ms.
 * Prism rasterizes all shape masks into one atlas, which every vertex-buffer flush uploads and resets
 * (javafx.graphics com/sun/prism/impl/BaseContext.java:110-131 in jfx 27). The next mask is written to the same
 * texture, and its upload waits for the draws of the previous batch that still read it. Under a Canvas or a
 * Lottie scene with gradients every draw flushes (com/sun/prism/impl/ps/BaseShaderContext.java:449-457), so each
 * one pays: Pi 5 66.8 ms frames at 68 draws, 16.7 with the prototype of this fix.
 * <p>
 * The fix moves on to another mask texture once a flush uploaded masks: slot 0 is the atlas, the others are created
 * when first needed, square 256, 512 or 1024 by the batch's first mask. Each frame starts at the atlas again after a
 * present (ES2SwapChain.present(), ES2SwapChain.java:185) or a readback (ES2RTTexture.readPixels(),
 * ES2RTTexture.java:323), which ends the frame of uploading painters (JFXPanel, transparent windows on Linux) and of
 * snapshots and waits for the GPU. So there are as many slots as flushes with masks in the busiest frame; like any
 * texture they come from the resource pool, which prunes them under pressure. Drawing that ends in neither, such as
 * WebView's render queue while its window does not repaint, still takes a new slot per flush. Larger masks stay in the
 * atlas and its growth (:239-262). The next batch then starts over at slot 1, which this frame already used, so its
 * upload can wait once. validateMaskTexture() (:221-265) switches before the paint op binds the texture and also
 * flushes a full texture there instead of in updateMaskTexture() (:283); a flush that the paint op itself triggers
 * (BaseShaderGraphics.java:495, gradients, shader and clip changes) is followed by the switch in updateMaskTexture(),
 * which rebinds the texture unit. A slot created there can, when VRAM runs out, prune the paint texture the op already
 * bound. Texture coordinates already follow the texture's own size (:308-313). Only the ES2 pipeline on Linux, Android
 * and iOS: Windows has no ES2 classes, and on macOS m1 ES2 drew large masks slower with the prototype; elsewhere this
 * runs the stock code. This only fixes native images, JVM runs keep the bug.
 * TODO: delete once fixed upstream, or once Prism keeps the mask atlas out of reach of queued draws
 *
 * @author Florian Enner
 * @since 08 Dec 2026
 */
final class Es2MaskSlots {

    private static final int MIN_MASK_DIM = 1024;

    // Prism runs one pipeline per process, render thread only
    private static Boolean es2;

    static boolean isEs2() {
        Boolean enabled = es2;
        if (enabled == null) {
            GraphicsPipeline pipeline = GraphicsPipeline.getPipeline();
            if (pipeline == null) {
                return false;
            }
            es2 = enabled = pipeline.getClass().getName().equals("com.sun.prism.es2.ES2Pipeline");
        }
        return enabled;
    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.impl.ps.BaseShaderContext", onlyWith = ClassPresent.class)
    static final class Target_BaseShaderContext {

        @Alias
        private BaseShaderContext.State state;

        @Alias
        protected native void setTexture(int texUnit, Texture tex);

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.GLContext", onlyWith = ClassPresent.class)
    static final class Target_GLContext {

        @Alias
        native int getBoundFBO();

        @Alias
        native void bindFBO(int nativeFBOID);

        @Alias
        native boolean readPixels(Buffer buffer, int x, int y, int w, int h);

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.GLDrawable", onlyWith = ClassPresent.class)
    static final class Target_GLDrawable {

        @Alias
        native boolean swapBuffers(Target_GLContext glCtx);

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.ES2Context", onlyWith = ClassPresent.class)
    static final class Target_ES2Context {

        @Alias
        native Target_GLContext getGLContext();

        @Alias
        native void invalidateCurrentDrawable();

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.ES2SwapChain", onlyWith = ClassPresent.class)
    static final class Target_ES2SwapChain {

        @Alias
        private Target_ES2Context context;

        @Alias
        private Target_GLDrawable drawable;

        @Substitute
        public boolean present() {
            boolean presented = drawable.swapBuffers(context.getGLContext());
            context.invalidateCurrentDrawable();  // no OpenGL call, just invalidating the drawable
            ((Target_BaseContext) (Object) context).maskFrameStart = true;
            return presented;
        }

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.ES2Texture", onlyWith = ClassPresent.class)
    static final class Target_ES2Texture {

        @Alias
        Target_ES2Context context;

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.ES2RTTexture", onlyWith = ClassPresent.class)
    static final class Target_ES2RTTexture {

        @Alias
        public native int getFboID();

        @Substitute
        public boolean readPixels(Buffer pixels, int x, int y, int width, int height) {
            Target_ES2Context context = ((Target_ES2Texture) (Object) this).context;
            ((BaseContext) (Object) context).flushVertexBuffer();
            Target_GLContext glContext = context.getGLContext();
            int id = glContext.getBoundFBO();
            int fboID = getFboID();
            boolean changeBoundFBO = id != fboID;
            if (changeBoundFBO) {
                glContext.bindFBO(fboID);
            }
            boolean result = glContext.readPixels(pixels, x, y, width, height);
            if (changeBoundFBO) {
                glContext.bindFBO(id);
            }
            ((Target_BaseContext) (Object) context).maskFrameStart = true;
            return result;
        }

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.impl.BaseContext", onlyWith = ClassPresent.class)
    static final class Target_BaseContext {

        @Alias
        private boolean disposed;

        @Alias
        private Texture maskTex;

        @Alias
        private ByteBuffer maskBuffer;

        @Alias
        private ByteBuffer clearBuffer;

        @Alias
        private int curMaskRow;

        @Alias
        private int nextMaskRow;

        @Alias
        private int curMaskCol;

        @Alias
        private int highMaskCol;

        @Alias
        private Texture paintTex;

        @Alias
        private Texture rectTex;

        @Alias
        private Texture wrapRectTex;

        @Alias
        private Texture ovalTex;

        // [0] is the atlas, null until the first switch
        @Inject
        private Texture[] maskSlots;

        @Inject
        private int maskSlot;

        @Inject
        private boolean maskUploaded;

        @Inject
        private boolean maskFrameStart;

        @Substitute
        protected final void flushMask() {
            // TODO: This solution might be only temporary
            // maskTex gets occasionally disposed before we enter this area, entering update() throws NPE
            // We should hold the maskTex lock long enough to push the update through and unlock it after renderQuads completes.
            if (maskTex == null || maskTex.isSurfaceLost()) return;

            if (curMaskRow > 0 || curMaskCol > 0) {
                maskTex.lock();
                // assert !maskTex.isSurfaceLost();
                // since it was bound and unflushed...
                maskTex.update(maskBuffer, maskTex.getPixelFormat(),
                                           0, 0, 0, 0, highMaskCol, nextMaskRow,
                                           maskTex.getContentWidth(), true);
                maskTex.unlock();
                curMaskRow = curMaskCol = nextMaskRow = highMaskCol = 0;
                maskUploaded = true;
            }
        }

        @Substitute
        public Texture validateMaskTexture(MaskData maskData, boolean canScale) {
            BaseContext context = (BaseContext) (Object) this;
            if (((ClipRectCompare.Target_BaseContext) (Object) this).checkDisposed()) return null;

            int pad = canScale ? 1 : 0;
            int needW = maskData.getWidth() + pad + pad;
            int needH = maskData.getHeight() + pad + pad;
            int texW = 0, texH = 0;

            if (maskTex != null && isEs2()) {
                boolean fits;
                if (maskSlot != 0 && maskTex.isSurfaceLost()) {
                    maskSlots[maskSlot] = null;
                    curMaskRow = curMaskCol = nextMaskRow = highMaskCol = 0;
                    fits = false;
                } else {
                    texW = maskTex.getContentWidth();
                    texH = maskTex.getContentHeight();
                    int row = curMaskCol + needW > texW ? nextMaskRow : curMaskRow;
                    fits = needW <= texW && row + needH <= texH;
                    if (!fits) {
                        context.flushVertexBuffer();
                    }
                }
                if (curMaskRow == 0 && curMaskCol == 0 && (maskUploaded || maskFrameStart || !fits)) {
                    maskSlot = nextSlot(this, needW, needH);
                    maskTex = maskSlots[maskSlot];
                    maskUploaded = false;
                }
                texW = texH = 0;
            }

            if (maskTex != null) {
                maskTex.lock();
                if (maskTex.isSurfaceLost()) {
                    maskTex = null;
                } else {
                    texW = maskTex.getContentWidth();
                    texH = maskTex.getContentHeight();
                }
            }

            if (maskTex == null || texW < needW || texH < needH) {
                if (maskSlot != 0) {
                    // the new texture replaces the atlas, the current slot goes as well
                    maskSlots[maskSlot] = null;
                    maskSlot = 0;
                    if (maskTex != null) {
                        context.flushVertexBuffer();
                        maskTex.dispose();
                    }
                    maskTex = maskSlots[0];
                }
                if (maskTex != null) {
                    context.flushVertexBuffer();
                    maskTex.dispose();
                    maskTex = null;
                }
                maskBuffer = null;

                // grow the mask texture so that the new one is always
                // at least as large as the previous one; this avoids
                // lots of creation/disposal when the shapes alternate
                // between narrow/tall and wide/short
                int newTexW = Math.max(MIN_MASK_DIM, Math.max(needW, texW));
                int newTexH = Math.max(MIN_MASK_DIM, Math.max(needH, texH));

                maskTex = context.getResourceFactory().
                    createMaskTexture(newTexW, newTexH, WrapMode.CLAMP_NOT_NEEDED);
                maskBuffer = ByteBuffer.allocate(newTexW * newTexH);
                if (clearBuffer == null || clearBuffer.capacity() < newTexW) {
                    clearBuffer = null;
                    clearBuffer = ByteBuffer.allocate(newTexW);
                }
                curMaskRow = curMaskCol = nextMaskRow = highMaskCol = 0;
                if (maskSlots != null) {
                    maskSlots[0] = maskTex;
                }
            }

            return maskTex;
        }

        @Substitute
        public void updateMaskTexture(MaskData maskData, RectBounds maskBounds, boolean canScale) {
            BaseContext context = (BaseContext) (Object) this;
            if (((ClipRectCompare.Target_BaseContext) (Object) this).checkDisposed()) return;

            // assert maskTex bound as texture 1...
            maskTex.assertLocked();
            int maskW = maskData.getWidth();
            int maskH = maskData.getHeight();
            int pad = canScale ? 1 : 0;
            int needW = maskW + pad + pad;
            int needH = maskH + pad + pad;
            if ((maskUploaded || maskFrameStart) && curMaskRow == 0 && curMaskCol == 0 && isEs2()) {
                switchBound(this, needW, needH);
            }
            int texW = maskTex.getContentWidth();
            int texH = maskTex.getContentHeight();
            if (curMaskCol + needW > texW) {
                curMaskCol = 0;
                curMaskRow = nextMaskRow;
            }
            if (curMaskRow + needH > texH) {
                context.flushVertexBuffer();
            }

            int offset = curMaskRow * texW + curMaskCol;
            ByteToBytePixelConverter b2bpc = ByteGray.ToByteGrayConverter();
            if (canScale) {
                // [UL => UR)
                int off = offset;
                b2bpc.convert(clearBuffer, 0, 0, maskBuffer, off, texW, maskW + 1, 1);
                // [UR => LR)
                off = offset + maskW + 1;
                b2bpc.convert(clearBuffer, 0, 0, maskBuffer, off, texW, 1, maskH + 1);
                // (UL => LL]
                off = offset + texW;  // UL corner + 1 row
                b2bpc.convert(clearBuffer, 0, 0, maskBuffer, off, texW, 1, maskH + 1);
                // (LL => LR]
                off = offset + (maskH + 1) * texW + 1; // LL corner + 1 col
                b2bpc.convert(clearBuffer, 0, 0, maskBuffer, off, texW, maskW + 1, 1);
                offset += texW + 1;
            }
            b2bpc.convert(maskData.getMaskBuffer(), 0, maskW,
                          maskBuffer, offset, texW,
                          maskW, maskH);

            float physW = maskTex.getPhysicalWidth();
            float physH = maskTex.getPhysicalHeight();
            maskBounds.setMinX((curMaskCol + pad        ) / physW);
            maskBounds.setMinY((curMaskRow + pad        ) / physH);
            maskBounds.setMaxX((curMaskCol + pad + maskW) / physW);
            maskBounds.setMaxY((curMaskRow + pad + maskH) / physH);

            curMaskCol = curMaskCol + needW;
            if (highMaskCol < curMaskCol) highMaskCol = curMaskCol;
            if (nextMaskRow < curMaskRow + needH) nextMaskRow = curMaskRow + needH;
        }

        @Substitute
        public void dispose() {
            BaseContext context = (BaseContext) (Object) this;
            if (maskSlots != null) {
                for (int i = 1; i < maskSlots.length; i++) {
                    if (maskSlots[i] != null) {
                        maskSlots[i].dispose();
                    }
                }
                maskTex = maskSlots[0];
                maskSlots = null;
                maskSlot = 0;
            }

            context.clearGlyphCaches();
            GlyphCache.disposeForContext(context);

            if (maskTex != null) {
                maskTex.dispose();
                maskTex = null;
            }
            if (paintTex != null) {
                paintTex.dispose();
                paintTex = null;
            }
            if (rectTex != null) {
                rectTex.dispose();
                rectTex = null;
            }
            if (wrapRectTex != null) {
                wrapRectTex.dispose();
                wrapRectTex = null;
            }
            if (ovalTex != null) {
                ovalTex.dispose();
                ovalTex = null;
            }
            disposed = true;
        }

    }

    /** Index of the texture for a batch whose first mask needs w x h: the slot after the current one, or the atlas */
    static int nextSlot(Target_BaseContext ctx, int needW, int needH) {
        Texture[] slots = ctx.maskSlots;
        if (slots == null) {
            ctx.maskSlots = slots = new Texture[8];
            slots[0] = ctx.maskTex;
        }
        int dim = sizeClass(needW, needH);
        int next = ctx.maskSlot + 1;
        if (ctx.maskFrameStart || dim == 0) {
            ctx.maskFrameStart = false;
            return 0;
        }
        if (next == slots.length) {
            ctx.maskSlots = slots = Arrays.copyOf(slots, 2 * slots.length);
        }

        Texture tex = slots[next];
        if (tex != null && (tex.isSurfaceLost() || tex.getContentWidth() < dim || tex.getContentHeight() < dim)) {
            if (!tex.isSurfaceLost()) {
                tex.dispose();
            }
            slots[next] = tex = null;
        }
        if (tex == null) {
            ResourceFactory factory = ((BaseContext) (Object) ctx).getResourceFactory();
            tex = factory.createMaskTexture(dim, dim, WrapMode.CLAMP_NOT_NEEDED);
            if (tex != null) {
                // locked like the atlas by the caller
                tex.unlock();
                slots[next] = tex;
            }
        }
        return tex == null ? 0 : next;
    }

    /** Switches after a flush between validateMaskTexture() and updateMaskTexture(), with the old texture locked */
    static void switchBound(Target_BaseContext ctx, int needW, int needH) {
        ctx.maskUploaded = false;
        int slot = nextSlot(ctx, needW, needH);
        Texture tex = ctx.maskSlots[slot];
        if (slot == ctx.maskSlot || tex == null || tex.isSurfaceLost()
                || tex.getContentWidth() < needW || tex.getContentHeight() < needH) {
            return;
        }
        Texture old = ctx.maskTex;
        ctx.maskSlot = slot;
        ctx.maskTex = tex;

        Target_BaseShaderContext shaderContext = (Target_BaseShaderContext) (Object) ctx;
        Texture[] bound = shaderContext.state.getLastTextures();
        tex.lock();
        for (int i = 0; i < bound.length; i++) {
            if (bound[i] == old) {
                shaderContext.setTexture(i, tex);
            }
        }
        tex.unlock();
    }

    /** Square size class of a mask, 0 if it only fits the atlas */
    static int sizeClass(int needW, int needH) {
        int size = Math.max(needW, needH);
        for (int dim = 256; dim <= MIN_MASK_DIM; dim *= 2) {
            if (size <= dim) {
                return dim;
            }
        }
        return 0;
    }

    private Es2MaskSlots() {
    }

}
