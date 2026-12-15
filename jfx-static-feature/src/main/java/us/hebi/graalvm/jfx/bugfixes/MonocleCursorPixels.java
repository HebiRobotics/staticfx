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
 * Modified by HEBI Robotics, 2026: _createCursor() copied into a substitution that copies the pixels out of the
 * buffer instead of taking its backing array.
 */
package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.sun.glass.ui.Pixels;
import us.hebi.graalvm.jfx.stubs.ClassPresent;

import java.nio.ByteBuffer;

/**
 * Creating an ImageCursor on Monocle always throws an UnsupportedOperationException. MonocleCursor._createCursor takes
 * pixels.asByteBuffer().array() (javafx.graphics com/sun/glass/ui/monocle/MonocleCursor.java:70-75 in jfx 27), but
 * asByteBuffer() always returns a direct buffer (com/sun/glass/ui/Pixels.java:217-224), which has no array. The fix
 * copies the buffer's bytes. This only fixes native images, JVM runs keep the bug.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 15 Dec 2026
 */
final class MonocleCursorPixels {

    @TargetClass(className = "com.sun.glass.ui.monocle.MonocleCursor", onlyWith = ClassPresent.class)
    static final class Target_MonocleCursor {

        @Alias
        private byte[] image;

        @Alias
        private int hotspotX;

        @Alias
        private int hotspotY;

        @Substitute
        protected long _createCursor(int x, int y, Pixels pixels) {
            hotspotX = x;
            hotspotY = y;
            ByteBuffer buffer = pixels.asByteBuffer().duplicate();
            buffer.clear();
            image = new byte[buffer.capacity()];
            buffer.get(image);
            return 1L;
        }

    }

    private MonocleCursorPixels() {
    }

}
