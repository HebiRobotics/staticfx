package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import com.sun.javafx.iio.ImageLoader;
import com.sun.javafx.iio.ImageLoaderFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

/**
 * ImageStorage falls back to an ImageIO based loader for formats without a built-in one, and gets its factory
 * with Class.forName("com.sun.javafx.iio.java2d.J2DImageLoaderFactory") (javafx.graphics
 * com/sun/javafx/iio/ImageStorage.java:641 in jfx 27). native-image folds the constant, so every image keeps the
 * whole ImageIO and AWT chain. Without metadata for AWT the fallback does not work, and unsupported or corrupt data
 * throws an Error out of the Image constructor.
 * <p>
 * The substitution looks up a name that does not fold, so the factory is only there if the application registers its
 * getInstance() for reflection, which the tracing agent does when such a picture gets loaded. Otherwise the data ends
 * in ImageStorage's "No loader for image data". JVM runs are unchanged, substitutions only apply to native images.
 * TODO: delete if jfx ever gates the Class.forName behind a flag
 *
 * @author Florian Enner
 * @since 26 Oct 2026
 */
final class ImageIoFallback {

    // not final, native-image would fold the lookup otherwise
    private static String factoryName = "com.sun.javafx.iio.java2d.J2DImageLoaderFactory";

    private static ImageLoaderFactory findFactory() {
        try {
            return (ImageLoaderFactory) Class.forName(factoryName).getMethod("getInstance").invoke(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            return null; // not registered, a LinkageError with --exact-reachability-metadata
        }
    }

    @TargetClass(className = "com.sun.javafx.iio.ImageStorage")
    static final class Target_ImageStorage {

        @Alias
        private Optional<ImageLoaderFactory> j2dImageLoaderFactory;

        @Substitute
        private synchronized ImageLoader tryCreateJ2DImageLoader(InputStream stream) throws IOException {
            if (j2dImageLoaderFactory == null) {
                j2dImageLoaderFactory = Optional.ofNullable(findFactory());
            }
            if (j2dImageLoaderFactory.isEmpty()) {
                return null;
            }
            return j2dImageLoaderFactory.get().createImageLoader(stream);
        }

    }

    private ImageIoFallback() {
    }

}
