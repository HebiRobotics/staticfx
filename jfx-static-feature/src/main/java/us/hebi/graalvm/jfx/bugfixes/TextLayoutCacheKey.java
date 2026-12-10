/*
 * Copyright (c) 2012, 2026, Oracle and/or its affiliates. All rights reserved.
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
 * Modified by HEBI Robotics, 2026: setContent(String, Object) copied into a substitution that clears the previous
 * text's cache key.
 */
package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.sun.javafx.font.FontStrike;
import com.sun.javafx.font.PGFont;
import com.sun.javafx.geom.transform.BaseTransform;
import com.sun.javafx.scene.text.TextSpan;

/**
 * A reused text layout measures an empty text with the runs of an earlier layout. PrismTextLayout.setContent(String,
 * Object) (javafx.graphics com/sun/javafx/text/PrismTextLayout.java:140-153 in jfx 27.0.1) sets the cache key only for
 * a text of 1 to 256 chars and never clears it, while setContent(TextSpan[]) does (:135). An empty or longer text
 * then keeps the previous text's key, gets stored in the shared layout cache under it and is found there again. In
 * the layout that the control skins share, an empty line measured with centered bounds is then reused by a logical
 * measure (:859-866), so Utils.getLineHeight(font, LOGICAL) depends on what was measured before, e.g., 26.0 rather
 * than 22.6 at 17 px on Windows, and a TextArea's row height varies between runs.
 * <p>
 * The fix clears the key before it sets a new one. This only fixes native images, JVM runs keep the bug.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 10 Dec 2026
 */
final class TextLayoutCacheKey {

    @TargetClass(className = "com.sun.javafx.text.PrismTextLayout")
    static final class Target_PrismTextLayout {

        @Alias
        private static BaseTransform IDENTITY;

        @Alias
        private static int MAX_STRING_SIZE;

        @Alias
        private int maxCacheSize;

        @Alias
        private char[] text;

        @Alias
        private TextSpan[] spans;

        @Alias
        private PGFont font;

        @Alias
        private FontStrike strike;

        @Alias
        private Integer cacheKey;

        @Alias
        private native void reset();

        @Substitute
        public boolean setContent(String text, Object font) {
            reset();
            this.spans = null;
            this.font = (PGFont)font;
            this.strike = ((PGFont)font).getStrike(IDENTITY);
            this.text = text.toCharArray();
            this.cacheKey = null;
            if (maxCacheSize > 0) {
                int length = text.length();
                if (0 < length && length <= MAX_STRING_SIZE) {
                    cacheKey = text.hashCode() * strike.hashCode();
                }
            }
            return true;
        }

    }

    private TextLayoutCacheKey() {
    }

}
