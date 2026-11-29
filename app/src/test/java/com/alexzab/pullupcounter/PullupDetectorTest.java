package com.alexzab.pullupcounter;

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import org.junit.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import static org.junit.Assert.*;

public class PullupDetectorTest {
    private final PullupDetector detector = new PullupDetector();
    private long now = 1000;

    private static NormalizedLandmark point(double x, double y, boolean visible) {
        return NormalizedLandmark.create((float) x, (float) y, 0f,
                Optional.of(visible ? 1f : 0f), Optional.of(1f));
    }

    private static List<NormalizedLandmark> pose(boolean top, boolean wide,
            boolean faceVisible, boolean faceAbove, boolean hipRaised, boolean grip) {
        List<NormalizedLandmark> p = new ArrayList<>(Collections.nCopies(33, point(.5, .5, true)));
        double sy = top ? .34 : .52;
        double hy = top && hipRaised ? .54 : .72;
        double wx = wide ? .23 : .35;
        double wy = grip ? .25 : .82;
        double ex = top ? (wide ? .22 : .29) : (wx + .40) / 2;
        double ey = top ? .40 : (wy + sy) / 2;
        p.set(11, point(.40, sy, true)); p.set(12, point(.60, sy, true));
        p.set(13, point(ex, ey, true)); p.set(14, point(1-ex, ey, true));
        p.set(15, point(wx, wy, true)); p.set(16, point(1-wx, wy, true));
        p.set(23, point(.43, hy, true)); p.set(24, point(.57, hy, true));
        p.set(25, point(.43, hy+.12, true)); p.set(26, point(.57, hy+.12, true));
        p.set(9, point(.48, faceAbove ? .22 : .42, faceVisible));
        p.set(10, point(.52, faceAbove ? .22 : .42, faceVisible));
        return p;
    }

    private List<NormalizedLandmark> down(boolean wide, boolean face) {
        return pose(false, wide, face, false, false, true);
    }
    private List<NormalizedLandmark> top(boolean wide, boolean face) {
        return pose(true, wide, face, true, true, true);
    }
    private PullupDetector.Result frames(List<NormalizedLandmark> p, int n) {
        PullupDetector.Result r = null;
        for (int i=0; i<n; i++) {
            r = detector.process(p, now);
            now += 50;
        }
        return r;
    }
    private void calibrate() { detector.setCalibratedBarY(.25); }

    @Test public void normalRepsAndNoDoubleCountAtTop() {
        calibrate();
        assertEquals(PullupDetector.State.DOWN, frames(down(false,true),12).state);
        assertEquals(1, frames(top(false,true),35).count);
        assertEquals(1, frames(top(false,true),35).count);
        assertEquals(1, frames(down(false,true),20).count);
        assertEquals(2, frames(top(false,true),35).count);
    }
    @Test public void wideRearViewStillCounts() {
        calibrate();
        frames(down(true,false),12);
        assertEquals(1, frames(top(true,false),35).count);
    }
    @Test public void handsDownAndRepeatedArmRaisesDoNotCount() {
        calibrate();
        List<NormalizedLandmark> standing = pose(false,false,true,false,false,false);
        for (int i=0; i<3; i++) {
            assertEquals(PullupDetector.State.WAITING, frames(standing,15).state);
            assertEquals(0, frames(down(false,true),4).count);
            assertEquals(0, frames(top(false,true),15).count);
        }
    }
    @Test public void lostPoseCancelsPendingRepButPreservesCountAndCalibration() {
        calibrate();
        frames(down(false,true),12);
        frames(top(false,true),35);
        frames(down(false,true),20);
        frames(top(false,true),4);
        assertEquals(1, frames(null,1).count);
        assertEquals(1, frames(top(false,true),35).count);
        assertTrue(detector.isCalibrated());
        frames(down(false,true),20);
        assertEquals(2, frames(top(false,true),35).count);
    }
    @Test public void releaseCancelsPendingRep() {
        calibrate();
        frames(down(false,true),12);
        frames(top(false,true),4);
        assertFalse(frames(pose(false,false,true,false,false,false),1).gripAttached);
        assertEquals(0, frames(top(false,true),35).count);
    }
    @Test public void visibleFaceBelowBarCannotUseShoulderFallback() {
        calibrate();
        frames(down(false,true),12);
        assertEquals(0, frames(pose(true,false,true,false,true,true),35).count);
    }
    @Test public void shouldersAloneCannotCount() {
        calibrate();
        frames(down(false,true),12);
        assertEquals(0, frames(pose(true,false,true,true,false,true),35).count);
    }
    @Test public void movingWristsCancelHang() {
        calibrate();
        frames(down(false,true),12);
        List<NormalizedLandmark> moved = top(false,true);
        moved.set(15, point(.45,.25,true));
        assertEquals(PullupDetector.State.WAITING, frames(moved,1).state);
        assertEquals(0, frames(top(false,true),35).count);
    }
    @Test public void missingFramesCannotSatisfyTopHold() {
        calibrate();
        frames(down(false,true),12);
        frames(top(false,true),5);
        now += 1000;
        assertEquals(0, frames(top(false,true),35).count);
    }
}
