package com.alexzab.pullupcounter;

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import org.junit.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import static org.junit.Assert.*;

// Reference detector v0.8.3. These tests deliberately avoid the Android
// SystemClock branch at the top; full timed repetitions need device testing.
public class PullupDetectorTest {
    private final PullupDetector detector = new PullupDetector();

    private static NormalizedLandmark point(float x, float y, boolean visible) {
        return NormalizedLandmark.create(x, y, 0f,
                Optional.of(visible ? 1f : 0f), Optional.of(1f));
    }

    private static List<NormalizedLandmark> pose(boolean bent, boolean faceVisible) {
        List<NormalizedLandmark> p = new ArrayList<>(
                Collections.nCopies(33, point(.5f,.5f,true)));
        float sy = bent ? .34f : .52f;
        p.set(11, point(.4f,sy,true)); p.set(12,point(.6f,sy,true));
        p.set(13,point(bent?.29f:.4f,bent?.4f:.385f,true));
        p.set(14,point(bent?.71f:.6f,bent?.4f:.385f,true));
        p.set(15,point(bent?.35f:.4f,.25f,true));
        p.set(16,point(bent?.65f:.6f,.25f,true));
        // Face deliberately remains below the bar.
        p.set(9,point(.48f,.42f,faceVisible));
        p.set(10,point(.52f,.42f,faceVisible));
        p.set(23,point(.43f,.72f,true)); p.set(24,point(.57f,.72f,true));
        p.set(25,point(.43f,.84f,true)); p.set(26,point(.57f,.84f,true));
        return p;
    }

    private PullupDetector.Result frames(List<NormalizedLandmark> p,int n) {
        PullupDetector.Result result = null;
        for(int i=0;i<n;i++) result = detector.process(p);
        return result;
    }

    @Test public void lowerPositionNeedsThreeFramesNotTimeDelay() {
        detector.setCalibratedBarY(.25);
        assertEquals(PullupDetector.State.WAITING,frames(pose(false,true),2).state);
        assertEquals(PullupDetector.State.DOWN,frames(pose(false,true),1).state);
    }

    @Test public void unreliableFaceIsRejected() {
        detector.setCalibratedBarY(.25);
        assertFalse(frames(pose(false,false),5).poseReliable);
    }

    @Test public void bentArmsBelowBarDoNotCount() {
        detector.setCalibratedBarY(.25);
        frames(pose(false,true),3);
        PullupDetector.Result r=frames(pose(true,true),30);
        assertEquals(PullupDetector.State.GOING_UP,r.state);
        assertEquals(0,r.count);
        assertFalse(r.countedNow);
    }

    @Test public void noCalibrationMeansNoCounting() {
        PullupDetector.Result r=frames(pose(false,true),10);
        assertFalse(r.calibrated);
        assertEquals(PullupDetector.State.WAITING,r.state);
        assertEquals(0,r.count);
    }

    @Test public void motionResetPreservesCountAndCalibration() {
        detector.setCalibratedBarY(.25);
        detector.setCount(7);
        frames(pose(false,true),3);
        detector.resetMotionTracking();
        PullupDetector.Result r=frames(pose(false,true),1);
        assertEquals(7,r.count);
        assertTrue(r.calibrated);
        assertEquals(PullupDetector.State.WAITING,r.state);
    }
}
