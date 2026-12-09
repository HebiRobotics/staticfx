package us.hebi.graalvm.jfx.bugfixes;

import com.oracle.svm.core.annotate.Alias;
import com.oracle.svm.core.annotate.Substitute;
import com.oracle.svm.core.annotate.TargetClass;
import org.graalvm.word.Pointer;
import org.graalvm.word.WordFactory;
import us.hebi.graalvm.jfx.stubs.ClassPresent;

import java.lang.foreign.MemorySegment;

/**
 * Marlin spends a large part of every shape fill in its off-heap accessors. Since JDK-8334137 they go through FFM
 * (javafx.graphics com/sun/marlin/OffHeapArray.java:164-178 in jfx 27), and native-image compiles each
 * MemorySegment.get()/set() into a call that checks bounds, liveness and the owner thread. The mask fill reads the
 * alpha map once per pixel (com/sun/marlin/MaskMarlinAlphaConsumer.java:178, :195), so on the S20 a Lottie page
 * spent 26% of the render thread in OffHeapArray.getInt(), putInt() and getByte() alone.
 * <p>
 * The fix reads and writes the segment's native address directly, like Marlin did with Unsafe before. Allocation,
 * resize() and free() stay as they are, so memory lifetime is unchanged; what goes away are the checks, which Marlin
 * never relied on. This only fixes native images, JVM runs keep the FFM accessors.
 * TODO: delete once native-image inlines FFM accesses
 *
 * @author Florian Enner
 * @since 08 Dec 2026
 */
final class MarlinOffHeapAccess {

    @TargetClass(className = "com.sun.marlin.OffHeapArray", onlyWith = ClassPresent.class)
    static final class Target_OffHeapArray {

        @Alias
        private MemorySegment segment;

        @Substitute
        void putByte(long offset, byte val) {
            WordFactory.<Pointer>pointer(segment.address()).writeByte(WordFactory.signed(offset), val);
        }

        @Substitute
        void putInt(long offset, int val) {
            WordFactory.<Pointer>pointer(segment.address()).writeInt(WordFactory.signed(offset), val);
        }

        @Substitute
        byte getByte(long offset) {
            return WordFactory.<Pointer>pointer(segment.address()).readByte(WordFactory.signed(offset));
        }

        @Substitute
        int getInt(long offset) {
            return WordFactory.<Pointer>pointer(segment.address()).readInt(WordFactory.signed(offset));
        }

    }

    private MarlinOffHeapAccess() {
    }

}
