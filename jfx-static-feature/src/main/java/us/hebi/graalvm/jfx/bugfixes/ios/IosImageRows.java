package us.hebi.graalvm.jfx.bugfixes.ios;

import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import org.graalvm.nativeimage.Platform;
import org.graalvm.nativeimage.Platforms;
import org.graalvm.nativeimage.c.function.CFunction;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CTypeConversion;
import org.graalvm.word.PointerBase;
import org.graalvm.word.WordFactory;

/**
 * Images decoded on iOS can write past their pixel array, which corrupts the heap. An image loaded larger than its
 * source, such as a 512 x 512 JPEG loaded at 1024 x 1024, writes (newW x newH - w x h) x nComponents bytes past the
 * array. ImageLoader's getDecompressedBuffer:imageIndex: (javafx.graphics native-iio/ios/ImageLoader.m:349-387 in
 * jfx 27) sizes the array by the width and height from before resize (ImageLoader.m:300) and copies the whole data of
 * the resized CGImage into it. The same copy also overruns where the CGImage pads its rows (CGImageGetBytesPerRow
 * above width * nComponents) or holds more than nComponents bytes per pixel, such as 16-bit channels, because resize
 * only redraws when the size changes or a pixel has fewer than 24 bits. These two are read from the code, not observed.
 * <p>
 * This sizes the array by the CGImage and copies it row by row, nComponents bytes per pixel in the order of the
 * reported color space with skipped bytes as opaque alpha. Pixels that are not plain bytes are first drawn into packed
 * RGBA. Releasing the image and preparing the next frame stay as in jfx. Not reported upstream yet. The JVM never runs
 * the iOS loader. An image the fallback cannot draw (a color space that is neither gray nor RGB, a failed allocation)
 * comes out transparent, or black for a color space without alpha.
 * TODO: delete once fixed upstream
 *
 * @author Florian Enner
 * @since 10 Dec 2026
 */
@Platforms(Platform.IOS.class)
final class IosImageRows {

    @Platforms(Platform.IOS.class)
    @TargetClass(className = "com.sun.javafx.iio.ios.IosImageLoader")
    static final class Target_IosImageLoader {

        @Substitute
        private byte[] getImageBuffer(long structPointer, int imageIndex) {
            return IosImageRows.getImageBuffer(WordFactory.pointer(structPointer), imageIndex);
        }

    }

    // IosImageLoader's color space codes
    private static final int GRAY = 0;
    private static final int GRAY_ALPHA = 1;
    private static final int GRAY_ALPHA_PRE = 2;
    private static final int RGB = 7;
    private static final int RGBA = 8;
    private static final int RGBA_PRE = 9;

    // CoreGraphics' CGImage.h
    private static final int kCGImageAlphaNone = 0;
    private static final int kCGImageAlphaPremultipliedLast = 1;
    private static final int kCGImageAlphaPremultipliedFirst = 2;
    private static final int kCGImageAlphaFirst = 4;
    private static final int kCGImageAlphaNoneSkipLast = 5;
    private static final int kCGImageAlphaNoneSkipFirst = 6;
    private static final int kCGImageAlphaOnly = 7;
    private static final int kCGBitmapAlphaInfoMask = 0x1F;
    private static final int kCGBitmapFloatComponents = 1 << 8;
    private static final int kCGBitmapByteOrderMask = 0x7000;
    private static final int kCGBitmapByteOrderDefault = 0;
    private static final int kCGBitmapByteOrder16Little = 1 << 12;
    private static final int kCGBitmapByteOrder32Little = 2 << 12;
    private static final int kCGBitmapByteOrder16Big = 3 << 12;
    private static final int kCGBitmapByteOrder32Big = 4 << 12;
    private static final int kCGImagePixelFormatMask = 0xF0000;
    private static final int kCGImagePixelFormatPacked = 0;

    // Releases the image and prepares the next of an animated image like getDecompressedBuffer:imageIndex:, including
    // its index
    static byte[] getImageBuffer(PointerBase loader, int imageIndex) {
        PointerBase image = sendForPointer(loader, selector("cgImage"));
        int components = sendForInt(loader, selector("nComponents"));
        long size = imageWidth(image) * imageHeight(image) * components;
        byte[] pixels = new byte[(int) size];
        if (size == pixels.length && size > 0 && !copyRows(image, components, pixels)) {
            drawRows(image, components, sendForInt(loader, selector("colorSpace")), pixels);
        }
        releaseImage(image);
        if (imageIndex + 1 < sendForInt(loader, selector("nImages"))) {
            PointerBase next = sendWithInt(loader, selector("createImageAtIndex:"), imageIndex);
            sendWithPointer(loader, selector("setCgImage:"), next);
        }
        return pixels;
    }

    // The image's own bytes, false where pixelMap cannot read them
    private static boolean copyRows(PointerBase image, int components, byte[] into) {
        int[] map = new int[4];
        int pixelBytes = pixelMap(image, components, map);
        if (pixelBytes == 0) {
            return false;
        }
        long width = imageWidth(image);
        long height = imageHeight(image);
        long rowBytes = bytesPerRow(image);
        PointerBase data = copyData(dataProvider(image));
        if (data.isNull()) {
            return false;
        }
        boolean fits = rowBytes >= width * pixelBytes
                && dataLength(data) >= (height - 1) * rowBytes + width * pixelBytes;
        if (fits) {
            copyPixels(dataBytes(data), rowBytes, pixelBytes, map, components, (int) width, (int) height, into);
        }
        release(data);
        return fits;
    }

    // Where each component JavaFX expects sits in a pixel of the image, as ImageLoader counts them: the color space's
    // colors, then alpha for any alpha info but none, -1 where that is a skipped byte. Returns the bytes per pixel, 0
    // for pixels that are not plain bytes (16-bit or float channels, packed formats) or that hold other components
    // than the loader reported
    private static int pixelMap(PointerBase image, int components, int[] map) {
        int info = bitmapInfo(image);
        int alpha = info & kCGBitmapAlphaInfoMask;
        int order = info & kCGBitmapByteOrderMask;
        PointerBase space = imageColorSpace(image);
        if (space.isNull() || alpha == kCGImageAlphaOnly || bitsPerComponent(image) != 8
                || (info & kCGBitmapFloatComponents) != 0
                || (info & kCGImagePixelFormatMask) != kCGImagePixelFormatPacked) {
            return 0;
        }
        int colors = (int) colorComponents(space);
        boolean hasAlpha = alpha != kCGImageAlphaNone;
        int stored = colors + (hasAlpha ? 1 : 0);
        if (components != stored || components > 4 || bitsPerPixel(image) != 8L * stored) {
            return 0;
        }
        boolean alphaFirst = alpha == kCGImageAlphaFirst || alpha == kCGImageAlphaPremultipliedFirst
                || alpha == kCGImageAlphaNoneSkipFirst;
        for (int i = 0; i < colors; i++) {
            map[i] = alphaFirst ? i + 1 : i;
        }
        if (hasAlpha) {
            boolean skipped = alpha == kCGImageAlphaNoneSkipFirst || alpha == kCGImageAlphaNoneSkipLast;
            map[colors] = skipped ? -1 : alphaFirst ? 0 : colors;
        }
        // A little-endian 16 or 32-bit pixel keeps its components in reverse
        if ((order == kCGBitmapByteOrder32Little && stored == 4)
                || (order == kCGBitmapByteOrder16Little && stored == 2)) {
            for (int i = 0; i < stored; i++) {
                map[i] = map[i] < 0 ? -1 : stored - 1 - map[i];
            }
        } else if (order != kCGBitmapByteOrderDefault && !(order == kCGBitmapByteOrder32Big && stored == 4)
                && !(order == kCGBitmapByteOrder16Big && stored == 2)) {
            return 0;
        }
        return stored;
    }

    // Draws the image into packed 8-bit RGBA, as ImageLoader's resize does, and takes the components of the loader's
    // color space from it. A gray image takes red. Other color spaces stay zero
    private static void drawRows(PointerBase image, int components, int colorSpace, byte[] into) {
        boolean gray = colorSpace == GRAY || colorSpace == GRAY_ALPHA || colorSpace == GRAY_ALPHA_PRE;
        boolean rgb = colorSpace == RGB || colorSpace == RGBA || colorSpace == RGBA_PRE;
        boolean withAlpha = colorSpace != GRAY && colorSpace != RGB;
        if ((!gray && !rgb) || components != (gray ? 1 : 3) + (withAlpha ? 1 : 0)) {
            return;
        }
        int alpha = alphaInfo(image);
        boolean opaque = alpha == kCGImageAlphaNone || alpha == kCGImageAlphaNoneSkipFirst
                || alpha == kCGImageAlphaNoneSkipLast;
        long width = imageWidth(image);
        long height = imageHeight(image);
        CCharPointer pixels = calloc(width * height, 4);
        if (pixels.isNull()) {
            return;
        }
        PointerBase deviceRgb = createDeviceRgb();
        PointerBase context = createBitmapContext(pixels, width, height, 8, 4 * width, deviceRgb,
                opaque ? kCGImageAlphaNoneSkipLast : kCGImageAlphaPremultipliedLast);
        releaseColorSpace(deviceRgb);
        if (context.isNonNull()) {
            drawImage(context, 0, 0, width, height, image);
            releaseContext(context);
            int[] map = {0, 1, 2, 3};
            if (gray) {
                map[1] = 3;
            }
            if (withAlpha && opaque) {
                map[components - 1] = -1;
            }
            copyPixels(pixels, 4 * width, 4, map, components, (int) width, (int) height, into);
            if (!opaque && (colorSpace == GRAY_ALPHA || colorSpace == RGBA)) {
                unpremultiply(into, components);
            }
        }
        free(pixels);
    }

    // Takes components bytes per pixel from pixels of pixelBytes, the byte at map[i] of each for component i, 255
    // for -1
    private static void copyPixels(CCharPointer source, long rowBytes, int pixelBytes, int[] map, int components,
                                   int width, int height, byte[] into) {
        boolean same = pixelBytes == components;
        for (int i = 0; i < components; i++) {
            same &= map[i] == i;
        }
        int rowLength = width * components;
        int index = 0;
        for (int y = 0; y < height; y++) {
            CCharPointer row = source.addressOf(WordFactory.signed(y * rowBytes));
            if (same) {
                CTypeConversion.asByteBuffer(row, rowLength).get(into, index, rowLength);
                index += rowLength;
                continue;
            }
            for (int x = 0; x < width; x++, row = row.addressOf(pixelBytes)) {
                for (int i = 0; i < components; i++) {
                    into[index++] = map[i] < 0 ? (byte) 255 : row.read(map[i]);
                }
            }
        }
    }

    // JavaFX's RGBA and GRAY_ALPHA are straight alpha
    private static void unpremultiply(byte[] pixels, int components) {
        for (int p = 0; p < pixels.length; p += components) {
            int a = pixels[p + components - 1] & 0xFF;
            if (a != 0 && a != 255) {
                for (int i = 0; i < components - 1; i++) {
                    int c = ((pixels[p + i] & 0xFF) * 255 + a / 2) / a;
                    pixels[p + i] = (byte) Math.min(c, 255);
                }
            }
        }
    }

    private static PointerBase selector(String name) {
        try (CTypeConversion.CCharPointerHolder holder = CTypeConversion.toCString(name)) {
            return registerName(holder.get());
        }
    }

    // ImageLoader's properties and createImageAtIndex: (native-iio/ios/ImageLoader.h)
    @CFunction("sel_registerName")
    private static native PointerBase registerName(CCharPointer name);

    @CFunction("objc_msgSend")
    private static native PointerBase sendForPointer(PointerBase receiver, PointerBase selector);

    @CFunction("objc_msgSend")
    private static native int sendForInt(PointerBase receiver, PointerBase selector);

    @CFunction("objc_msgSend")
    private static native PointerBase sendWithInt(PointerBase receiver, PointerBase selector, int argument);

    @CFunction("objc_msgSend")
    private static native void sendWithPointer(PointerBase receiver, PointerBase selector, PointerBase argument);

    @CFunction("CGImageGetWidth")
    private static native long imageWidth(PointerBase image);

    @CFunction("CGImageGetHeight")
    private static native long imageHeight(PointerBase image);

    @CFunction("CGImageGetBytesPerRow")
    private static native long bytesPerRow(PointerBase image);

    @CFunction("CGImageGetBitsPerPixel")
    private static native long bitsPerPixel(PointerBase image);

    @CFunction("CGImageGetBitsPerComponent")
    private static native long bitsPerComponent(PointerBase image);

    @CFunction("CGImageGetBitmapInfo")
    private static native int bitmapInfo(PointerBase image);

    @CFunction("CGImageGetAlphaInfo")
    private static native int alphaInfo(PointerBase image);

    @CFunction("CGImageGetColorSpace")
    private static native PointerBase imageColorSpace(PointerBase image);

    @CFunction("CGImageGetDataProvider")
    private static native PointerBase dataProvider(PointerBase image);

    @CFunction("CGImageRelease")
    private static native void releaseImage(PointerBase image);

    @CFunction("CGDataProviderCopyData")
    private static native PointerBase copyData(PointerBase provider);

    @CFunction("CFDataGetBytePtr")
    private static native CCharPointer dataBytes(PointerBase data);

    @CFunction("CFDataGetLength")
    private static native long dataLength(PointerBase data);

    @CFunction("CFRelease")
    private static native void release(PointerBase reference);

    @CFunction("CGColorSpaceGetNumberOfComponents")
    private static native long colorComponents(PointerBase space);

    @CFunction("CGColorSpaceCreateDeviceRGB")
    private static native PointerBase createDeviceRgb();

    @CFunction("CGColorSpaceRelease")
    private static native void releaseColorSpace(PointerBase space);

    @CFunction("CGBitmapContextCreate")
    private static native PointerBase createBitmapContext(PointerBase data, long width, long height,
                                                          long bitsPerComponent, long bytesPerRow,
                                                          PointerBase space, int bitmapInfo);

    // The CGRect goes by value, which arm64 passes as four doubles in d0-d3
    @CFunction("CGContextDrawImage")
    private static native void drawImage(PointerBase context, double x, double y, double width, double height,
                                         PointerBase image);

    @CFunction("CGContextRelease")
    private static native void releaseContext(PointerBase context);

    @CFunction("calloc")
    private static native CCharPointer calloc(long count, long size);

    @CFunction("free")
    private static native void free(PointerBase pointer);

    private IosImageRows() {
    }

}
