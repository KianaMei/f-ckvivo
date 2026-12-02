package io.github.offlineglass.hook.adapters.originos;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public final class OriginOsGlassShadeTest {
    public static final class Geometry {
        public int mMaskColor_1;
        public float mMaskOpacity_1 = .48f;
        public int mMaskFusion_1;
        public int mMaskColor_3 = 0xff123456;
        public float mMaskOpacity_3;
        public int mMaskFusion_3 = 6;
        public int mMaskColor_7 = 0xffabcdef;
        public float mMaskOpacity_7;
        public int mMaskFusion_7 = 4;
    }

    private static final OriginOsGlassShade.Mask BASE = OriginOsGlassShade.Mask.find(Geometry.class, 1);
    private static final OriginOsGlassShade.Mask PRIMARY = OriginOsGlassShade.Mask.find(Geometry.class, 3);
    private static final OriginOsGlassShade.Mask ALTERNATE = OriginOsGlassShade.Mask.find(Geometry.class, 7);

    @Test
    public void restoresNativeValuesAfterSuccess() throws Throwable {
        Geometry geometry = new Geometry();
        Object result = OriginOsGlassShade.submitWithBlackMask(geometry, PRIMARY, ALTERNATE, .25f, () -> {
            assertEquals(0xff000000, geometry.mMaskColor_3);
            assertEquals(.25f, geometry.mMaskOpacity_3, 0f);
            assertEquals(0, geometry.mMaskFusion_3);
            return geometry;
        });
        assertSame(geometry, result);
        assertEquals(0xff123456, geometry.mMaskColor_3);
        assertEquals(0f, geometry.mMaskOpacity_3, 0f);
        assertEquals(6, geometry.mMaskFusion_3);
    }

    @Test
    public void usesSpareSlotAndRestoresItAfterNativeFailure() {
        Geometry geometry = new Geometry();
        geometry.mMaskOpacity_3 = .7f;
        IllegalStateException expected = new IllegalStateException("test renderer error");
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> OriginOsGlassShade.submitWithBlackMask(geometry, PRIMARY, ALTERNATE, .4f, () -> {
                    assertEquals(.7f, geometry.mMaskOpacity_3, 0f);
                    assertEquals(0xff000000, geometry.mMaskColor_7);
                    assertEquals(.4f, geometry.mMaskOpacity_7, 0f);
                    assertEquals(0, geometry.mMaskFusion_7);
                    throw expected;
                }));
        assertSame(expected, failure);
        assertEquals(.7f, geometry.mMaskOpacity_3, 0f);
        assertEquals(0xffabcdef, geometry.mMaskColor_7);
        assertEquals(0f, geometry.mMaskOpacity_7, 0f);
        assertEquals(4, geometry.mMaskFusion_7);
    }

    @Test
    public void leavesOccupiedNativeLayersAlone() throws Throwable {
        Geometry geometry = new Geometry();
        geometry.mMaskOpacity_3 = .25f;
        geometry.mMaskOpacity_7 = .3f;
        OriginOsGlassShade.submitWithBlackMask(geometry, PRIMARY, ALTERNATE, .7f, () -> {
            assertEquals(0xff123456, geometry.mMaskColor_3);
            assertEquals(.25f, geometry.mMaskOpacity_3, 0f);
            assertEquals(0xffabcdef, geometry.mMaskColor_7);
            assertEquals(.3f, geometry.mMaskOpacity_7, 0f);
            return null;
        });
    }

    @Test
    public void reportsOnlySourceOverBlackForExistingShade() throws IllegalAccessException {
        Geometry geometry = new Geometry();
        assertEquals(.48f, BASE.blackOpacity(geometry), 0f);
        geometry.mMaskFusion_1 = 2;
        assertEquals(0f, BASE.blackOpacity(geometry), 0f);
        geometry.mMaskFusion_1 = 0;
        geometry.mMaskColor_1 = 0xffe6e6e6;
        assertEquals(0f, BASE.blackOpacity(geometry), 0f);
    }
}
