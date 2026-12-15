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
 * Modified by HEBI Robotics, 2026: setLightConstants() copied into a substitution that takes the uniform names from
 * a table instead of concatenating them per call.
 */
package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import us.hebi.graalvm.jfx.stubs.ClassPresent;

import java.util.Arrays;

/**
 * Every lit 3D mesh builds its light uniform names as new strings in every frame. ES2PhongShader.setLightConstants
 * concatenates eight or nine names such as "lights[" + i + "].pos" per light (javafx.graphics
 * com/sun/prism/es2/ES2PhongShader.java:218-244 in jfx 27), only to look them up in the shader's HashMap
 * (ES2Shader.java:231-240). A scene of many lit meshes allocates tens of MB per second on the render thread, measured
 * on an S20 with skinned figures and board tiles. The fix takes the names from a table that grows with the light
 * index, so the values and the calls stay the same. This only fixes native images, JVM runs keep the allocations.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 15 Dec 2026
 */
final class Es2LightNames {

    private static final String[] FIELDS = {"pos", "color", "attn", "range", "dir", "cosOuter", "denom", "falloff"};
    private static final int POS = 0, COLOR = 1, ATTN = 2, RANGE = 3, DIR = 4, COS_OUTER = 5, DENOM = 6, FALLOFF = 7;

    // render thread only
    private static String[][] names = new String[0][];

    static String[] names(int light) {
        if (light >= names.length) {
            var grown = Arrays.copyOf(names, light + 1);
            for (int i = names.length; i < grown.length; i++) {
                grown[i] = new String[FIELDS.length];
                for (int k = 0; k < FIELDS.length; k++) {
                    grown[i][k] = "lights[" + i + "]." + FIELDS[k];
                }
            }
            names = grown;
        }
        return names[light];
    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.ES2Light", onlyWith = ClassPresent.class)
    static final class Target_ES2Light {

        @Alias float x, y, z;
        @Alias float r, g, b, w;
        @Alias float ca, la, qa, isAttenuated;
        @Alias float maxRange;
        @Alias float dirX, dirY, dirZ;
        @Alias float innerAngle, outerAngle, falloff;

        @Alias
        native boolean isPointLight();

        @Alias
        native boolean isDirectionalLight();

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.ES2Shader", onlyWith = ClassPresent.class)
    static final class Target_ES2Shader {

        @Alias
        public native void setConstant(String name, float f0);

        @Alias
        public native void setConstant(String name, float f0, float f1, float f2);

        @Alias
        public native void setConstant(String name, float f0, float f1, float f2, float f3);

    }

    @Platforms({Platform.LINUX.class, Platform.ANDROID.class, Platform.IOS.class})
    @TargetClass(className = "com.sun.prism.es2.ES2PhongShader", onlyWith = ClassPresent.class)
    static final class Target_ES2PhongShader {

        @Substitute
        private static void setLightConstants(int i, Target_ES2Shader shader, Target_ES2Light light) {
            String[] name = names(i);
            shader.setConstant(name[POS], light.x, light.y, light.z, light.w);
            shader.setConstant(name[COLOR], light.r, light.g, light.b);
            shader.setConstant(name[ATTN], light.ca, light.la, light.qa, light.isAttenuated);
            shader.setConstant(name[RANGE], light.maxRange);
            if (light.isPointLight()) {
                shader.setConstant(name[DIR], 0f, 0f, 1f);
            } else {
                float dirX = light.dirX;
                float dirY = light.dirY;
                float dirZ = light.dirZ;
                float length = (float) Math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ);
                shader.setConstant(name[DIR], dirX / length, dirY / length, dirZ / length);
            }
            if (light.isPointLight() || light.isDirectionalLight()) {
                shader.setConstant(name[COS_OUTER], -1f); // cos(180)
                shader.setConstant(name[DENOM], 2f);     // cos(0) - cos(180)
                shader.setConstant(name[FALLOFF], 0f);
            } else {
                // preparing for: I = pow((cosAngle - cosOuter) / (cosInner - cosOuter), falloff);
                float cosOuter = (float) Math.cos(Math.toRadians(light.outerAngle));
                float cosInner = (float) Math.cos(Math.toRadians(light.innerAngle));
                shader.setConstant(name[COS_OUTER], cosOuter);
                shader.setConstant(name[DENOM], cosInner - cosOuter);
                shader.setConstant(name[FALLOFF], light.falloff);
            }
        }

    }

    private Es2LightNames() {
    }

}
