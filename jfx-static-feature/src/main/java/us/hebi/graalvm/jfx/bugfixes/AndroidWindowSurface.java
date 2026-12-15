/*
 * Copyright (c) 2014, 2020, Oracle and/or its affiliates. All rights reserved.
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
 * Modified by HEBI Robotics, 2026: enableRendering() and swapBuffers() copied into substitutions that move the
 * EGL surface to a new native window before the frame instead of after a failed swap.
 */
package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.function.CFunction;
import us.hebi.graalvm.jfx.stubs.ClassPresent;

/**
 * Android hands out a new native window when an app returns from the background, but Monocle keeps rendering into
 * the EGL surface of the old one. AcceleratedScreen only creates a new surface after eglSwapBuffers fails
 * (javafx.graphics com/sun/glass/ui/monocle/AcceleratedScreen.java:131-135 and 189-201 in jfx 27), so that frame
 * is lost, the old surface leaks and libEGL logs eglQuerySurfaceImpl errors. The fix compares the window when
 * rendering is enabled at the start of each frame and replaces the surface right there. After a failed swap the next
 * frame replaces it as well. This only fixes native images, JVM runs keep the bug.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 15 Dec 2026
 */
final class AndroidWindowSurface {

    @Platforms(Platform.ANDROID.class)
    @TargetClass(className = "com.sun.glass.ui.monocle.AcceleratedScreen", onlyWith = ClassPresent.class)
    static final class Target_AcceleratedScreen {

        @Alias
        long eglSurface;

        @Alias
        long eglContext;

        @Alias
        long eglDisplay;

        @Alias
        long nativeWindow;

        @Alias
        private Target_EGL egl;

        @Alias
        long[] eglConfigs;

        @Alias
        protected native long platformGetNativeWindow();

        @Substitute
        public void enableRendering(boolean flag) {
            if (flag) {
                long window = platformGetNativeWindow();
                if (window != nativeWindow) {
                    egl.eglMakeCurrent(eglDisplay, 0, 0, eglContext);
                    if (eglSurface != 0) {
                        Egl.destroySurface(eglDisplay, eglSurface);
                    }
                    nativeWindow = window;
                    eglSurface = window != 0 ? egl._eglCreateWindowSurface(eglDisplay, eglConfigs[0], window, null) : 0;
                }
                egl.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext);
            } else {
                egl.eglMakeCurrent(eglDisplay, 0, 0, eglContext);
            }
        }

        @Substitute
        public boolean swapBuffers() {
            synchronized (Target_NativeScreen.framebufferSwapLock) {
                if (eglSurface != 0 && egl.eglSwapBuffers(eglDisplay, eglSurface)) {
                    return true;
                }
                nativeWindow = 0; // the next frame creates a new surface, also on the same window
                return false;
            }
        }

    }

    @Platforms(Platform.ANDROID.class)
    @TargetClass(className = "com.sun.glass.ui.monocle.EGL", onlyWith = ClassPresent.class)
    static final class Target_EGL {

        @Alias
        native long _eglCreateWindowSurface(long eglDisplay, long eglConfig, long nativeWindow, int[] attribs);

        @Alias
        native boolean eglMakeCurrent(long eglDisplay, long eglDrawSurface, long eglReadSurface, long eglContext);

        @Alias
        native boolean eglSwapBuffers(long eglDisplay, long eglSurface);

    }

    @Platforms(Platform.ANDROID.class)
    @TargetClass(className = "com.sun.glass.ui.monocle.NativeScreen", onlyWith = ClassPresent.class)
    static final class Target_NativeScreen {

        @Alias
        static Object framebufferSwapLock;

    }

    // EGL.java has no eglDestroySurface, libEGL is linked into Android images anyway
    @Platforms(Platform.ANDROID.class)
    static final class Egl {

        @CFunction("eglDestroySurface")
        static native int destroySurface(long display, long surface);

        private Egl() {
        }

    }

    private AndroidWindowSurface() {
    }

}
