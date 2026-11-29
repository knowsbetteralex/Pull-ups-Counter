package com.alexzab.pullupcounter;

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import java.util.List;

public final class PullupDetector {
    public enum State { WAITING, DOWN, GOING_UP, UP, GOING_DOWN }

    public static final class Result {
        public final int count;
        public final State state;
        public final double leftAngle;
        public final double rightAngle;
        public final double barY;
        public final double mouthY;
        public final boolean countedNow;
        public final boolean poseReliable;
        public final boolean calibrated;
        public final boolean gripAttached;

        Result(int count, State state, double leftAngle, double rightAngle,
               double barY, double mouthY, boolean countedNow,
               boolean poseReliable, boolean calibrated, boolean gripAttached) {
            this.count = count;
            this.state = state;
            this.leftAngle = leftAngle;
            this.rightAngle = rightAngle;
            this.barY = barY;
            this.mouthY = mouthY;
            this.countedNow = countedNow;
            this.poseReliable = poseReliable;
            this.calibrated = calibrated;
            this.gripAttached = gripAttached;
        }
    }

    private static final int MOUTH_LEFT = 9;
    private static final int MOUTH_RIGHT = 10;
    private static final int LEFT_SHOULDER = 11;
    private static final int RIGHT_SHOULDER = 12;
    private static final int LEFT_ELBOW = 13;
    private static final int RIGHT_ELBOW = 14;
    private static final int LEFT_WRIST = 15;
    private static final int RIGHT_WRIST = 16;
    private static final int LEFT_HIP = 23;
    private static final int RIGHT_HIP = 24;
    private static final int LEFT_KNEE = 25;
    private static final int RIGHT_KNEE = 26;

    private double downAngle = AppSettings.DEFAULT_DOWN_ANGLE;
    private double leaveDownAngle = AppSettings.DEFAULT_DOWN_ANGLE - 8.0;
    private double upAngle = AppSettings.DEFAULT_UP_ANGLE;
    private double leaveUpAngle = AppSettings.DEFAULT_UP_ANGLE + 20.0;
    private long topHoldMs = AppSettings.DEFAULT_TOP_HOLD_MS;
    private static final double MOUTH_BAR_MARGIN = 0.015;
    private static final double MIN_VISIBILITY = 0.45;
    private static final double FACE_VISIBILITY = 0.25;
    private static final double WIDE_GRIP_RATIO = 1.55;
    private static final double MAX_WIDE_UP_RELAX_DEG = 18.0;
    private static final double WIDE_DOWN_RELAX_DEG = 5.0;
    private static final double MIN_SHOULDER_RISE = 0.060;
    private static final double MIN_SHOULDER_RISE_WIDE = 0.045;
    private static final double MAX_TOP_SHOULDER_BAR_GAP = 0.28;
    private static final double LOWER_BODY_VISIBILITY = 0.35;
    private static final double MIN_SHOULDER_TO_HIP_DROP = 0.08;
    private static final double MIN_HIP_TO_KNEE_DROP = 0.04;
    private static final int STABLE_FRAMES = 3;
    private static final double EMA_ALPHA = 0.35;
    // Normalized image coordinates; looser exit band tolerates landmark jitter.
    private static final double GRIP_ENTER_MARGIN = 0.045;
    private static final double GRIP_EXIT_MARGIN = 0.065;
    private static final double MAX_WRIST_DRIFT = 0.055;
    private static final double MIN_HIP_RISE = 0.035;
    private static final double MIN_HIP_RISE_WIDE = 0.025;
    private static final long INITIAL_HANG_MS = 350L;
    private static final long MAX_FRAME_GAP_MS = 500L;

    private int count = 0;
    private State state = State.WAITING;
    private int downStable = 0;
    private long topCandidateSinceMs = -1L;
    private long downCandidateSinceMs = -1L;
    private long lastFrameMs = -1L;
    private boolean gripAttached = false;
    private double gripLeftX, gripLeftY, gripRightX, gripRightY;
    private boolean hasEma = false;
    private double emaLeftAngle;
    private double emaRightAngle;
    private double downShoulderY = Double.NaN;
    private double downHipY = Double.NaN;
    private Double calibratedBarY = null;

    public void applySettings(AppSettings settings) {
        downAngle = settings.getDownAngle();
        leaveDownAngle = downAngle - 8.0;
        upAngle = settings.getUpAngle();
        leaveUpAngle = upAngle + 20.0;
        topHoldMs = settings.getTopHoldMs();
        resetMotionState();
    }

    public void setCalibratedBarY(double normalizedY) {
        calibratedBarY = Math.max(0.0, Math.min(1.0, normalizedY));
        resetMotionState();
    }

    public void clearCalibration() {
        calibratedBarY = null;
        resetMotionState();
    }

    public boolean isCalibrated() {
        return calibratedBarY != null;
    }

    public double getCalibratedBarY() {
        return calibratedBarY == null ? Double.NaN : calibratedBarY;
    }

    public void reset() {
        count = 0;
        resetMotionState();
    }

    public void setCount(int correctedCount) {
        count = Math.max(0, correctedCount);
    }

    public void resetMotionTracking() {
        resetMotionState();
    }

    private void resetMotionState() {
        state = State.WAITING;
        downStable = 0;
        topCandidateSinceMs = -1L;
        downCandidateSinceMs = -1L;
        lastFrameMs = -1L;
        gripAttached = false;
        downShoulderY = Double.NaN;
        downHipY = Double.NaN;
        hasEma = false;
    }

    public Result process(List<NormalizedLandmark> p) {
        return process(p, android.os.SystemClock.uptimeMillis());
    }

    // Explicit monotonic timestamp also makes motion regression tests deterministic.
    Result process(List<NormalizedLandmark> p, long now) {
        final boolean calibrated = calibratedBarY != null;
        final double barY = calibrated ? calibratedBarY : Double.NaN;

        if (!isPoseReliable(p)) {
            resetMotionState();
            return new Result(count, State.WAITING, Double.NaN, Double.NaN,
                    barY, Double.NaN, false, false, calibrated, false);
        }

        if (lastFrameMs >= 0 && (now < lastFrameMs || now - lastFrameMs > MAX_FRAME_GAP_MS)) {
            resetMotionState();
        }
        lastFrameMs = now;

        if (calibrated && !checkGrip(p, barY)) {
            resetMotionState();
            return new Result(count, State.WAITING, Double.NaN, Double.NaN,
                    barY, Double.NaN, false, true, true, false);
        }

        double left = angle(p.get(LEFT_SHOULDER), p.get(LEFT_ELBOW), p.get(LEFT_WRIST));
        double right = angle(p.get(RIGHT_SHOULDER), p.get(RIGHT_ELBOW), p.get(RIGHT_WRIST));

        if (!hasEma) {
            emaLeftAngle = left;
            emaRightAngle = right;
            hasEma = true;
        } else {
            emaLeftAngle = EMA_ALPHA * left + (1.0 - EMA_ALPHA) * emaLeftAngle;
            emaRightAngle = EMA_ALPHA * right + (1.0 - EMA_ALPHA) * emaRightAngle;
        }

        float mouthLeftVisibility = p.get(MOUTH_LEFT).visibility().orElse(0.0f);
        float mouthRightVisibility = p.get(MOUTH_RIGHT).visibility().orElse(0.0f);
        boolean faceReliable = mouthLeftVisibility >= FACE_VISIBILITY
                && mouthRightVisibility >= FACE_VISIBILITY;
        double mouthY = faceReliable
                ? (p.get(MOUTH_LEFT).y() + p.get(MOUTH_RIGHT).y()) * 0.5
                : Double.NaN;

        if (!calibrated) {
            return new Result(count, State.WAITING, emaLeftAngle, emaRightAngle,
                    Double.NaN, mouthY, false, true, false, false);
        }

        double avgAngle = (emaLeftAngle + emaRightAngle) * 0.5;
        double shoulderY = (p.get(LEFT_SHOULDER).y() + p.get(RIGHT_SHOULDER).y()) * 0.5;
        double hipY = (p.get(LEFT_HIP).y() + p.get(RIGHT_HIP).y()) * 0.5;

        // Use the anchored grip width for the whole hang, not moving wrist estimates.
        double shoulderWidth = Math.abs(p.get(LEFT_SHOULDER).x() - p.get(RIGHT_SHOULDER).x());
        double wristWidth = Math.abs(gripLeftX - gripRightX);
        double gripRatio = wristWidth / Math.max(0.04, shoulderWidth);
        boolean wideGrip = gripRatio >= WIDE_GRIP_RATIO;

        double wideRelax = Math.max(0.0,
                Math.min(MAX_WIDE_UP_RELAX_DEG, (gripRatio - 1.45) * 30.0));
        double effectiveUpAngle = upAngle + wideRelax;
        double effectiveLeaveUpAngle = leaveUpAngle + wideRelax;
        double effectiveDownAngle = downAngle - (wideGrip ? WIDE_DOWN_RELAX_DEG : 0.0);

        boolean armsExtended = avgAngle > effectiveDownAngle
                && Math.max(emaLeftAngle, emaRightAngle) > effectiveDownAngle + 2.0
                && shoulderY > barY + 0.10;

        boolean faceAboveBar = faceReliable && mouthY < barY + MOUTH_BAR_MARGIN;
        double shoulderRise = Double.isNaN(downShoulderY) ? 0.0 : downShoulderY - shoulderY;
        double requiredShoulderRise = wideGrip ? MIN_SHOULDER_RISE_WIDE : MIN_SHOULDER_RISE;
        double hipRise = Double.isNaN(downHipY) ? 0.0 : downHipY - hipY;
        double requiredHipRise = wideGrip ? MIN_HIP_RISE_WIDE : MIN_HIP_RISE;
        boolean bodyRaised = shoulderRise >= requiredShoulderRise && hipRise >= requiredHipRise;
        boolean shoulderTop = shoulderY < barY + MAX_TOP_SHOULDER_BAR_GAP;

        // Shoulder fallback is only for an unreliable face, not a visible face below the bar.
        boolean topPositionSignal = faceReliable ? faceAboveBar : shoulderTop;
        boolean topReached = avgAngle < effectiveUpAngle && topPositionSignal && bodyRaised;
        boolean countedNow = false;

        switch (state) {
            case WAITING:
                if (armsExtended) {
                    if (downStable++ == 0) downCandidateSinceMs = now;
                    if (downStable >= STABLE_FRAMES && now - downCandidateSinceMs >= INITIAL_HANG_MS) {
                        enterDown(shoulderY, hipY);
                    }
                } else {
                    clearDownCandidate();
                }
                break;
            case DOWN:
                // Refresh the baseline only during a genuine extended-arm hang.
                if (armsExtended) {
                    downShoulderY = shoulderY;
                    downHipY = hipY;
                }
                if (avgAngle < leaveDownAngle - (wideGrip ? WIDE_DOWN_RELAX_DEG : 0.0)) {
                    state = State.GOING_UP;
                    topCandidateSinceMs = -1L;
                }
                break;
            case GOING_UP:
                if (topReached) {
                    if (topCandidateSinceMs < 0) topCandidateSinceMs = now;
                    if (now - topCandidateSinceMs >= topHoldMs) {
                        state = State.UP;
                        count++;
                        countedNow = true;
                        topCandidateSinceMs = -1L;
                    }
                } else {
                    topCandidateSinceMs = -1L;
                    if (armsExtended) enterDown(shoulderY, hipY);
                }
                break;
            case UP:
                if (avgAngle > effectiveLeaveUpAngle || !topPositionSignal || !bodyRaised) {
                    state = State.GOING_DOWN;
                    clearDownCandidate();
                }
                break;
            case GOING_DOWN:
                if (armsExtended) {
                    if (++downStable >= STABLE_FRAMES) enterDown(shoulderY, hipY);
                } else {
                    clearDownCandidate();
                    if (topReached) state = State.UP;
                }
                break;
        }

        return new Result(count, state, emaLeftAngle, emaRightAngle,
                barY, mouthY, countedNow, true, true, true);
    }

    private void clearDownCandidate() {
        downStable = 0;
        downCandidateSinceMs = -1L;
    }

    private void enterDown(double shoulderY, double hipY) {
        state = State.DOWN;
        downShoulderY = shoulderY;
        downHipY = hipY;
        topCandidateSinceMs = -1L;
        clearDownCandidate();
    }

    private boolean checkGrip(List<NormalizedLandmark> p, double barY) {
        NormalizedLandmark left = p.get(LEFT_WRIST);
        NormalizedLandmark right = p.get(RIGHT_WRIST);
        double margin = gripAttached ? GRIP_EXIT_MARGIN : GRIP_ENTER_MARGIN;
        if (Math.abs(left.y() - barY) > margin || Math.abs(right.y() - barY) > margin) {
            return false;
        }
        if (gripAttached) {
            return Math.hypot(left.x() - gripLeftX, left.y() - gripLeftY) <= MAX_WRIST_DRIFT
                    && Math.hypot(right.x() - gripRightX, right.y() - gripRightY) <= MAX_WRIST_DRIFT;
        }
        gripLeftX = left.x();
        gripLeftY = left.y();
        gripRightX = right.x();
        gripRightY = right.y();
        gripAttached = true;
        return true;
    }

    public static boolean isPoseReliable(List<NormalizedLandmark> p) {
        if (p == null || p.size() < 27) return false;

        // Face landmarks are deliberately optional: in rear-view pull-ups the
        // mouth/chin landmarks are often invisible, while shoulders/elbows/wrists
        // remain reliable enough to count the movement.
        int[] upperIds = {LEFT_SHOULDER, RIGHT_SHOULDER,
                LEFT_ELBOW, RIGHT_ELBOW, LEFT_WRIST, RIGHT_WRIST};
        for (int id : upperIds) {
            NormalizedLandmark point = p.get(id);
            if (!Float.isFinite(point.x()) || !Float.isFinite(point.y())
                    || point.visibility().orElse(1.0f) < MIN_VISIBILITY) return false;
        }

        float leftHipVisibility = p.get(LEFT_HIP).visibility().orElse(1.0f);
        float rightHipVisibility = p.get(RIGHT_HIP).visibility().orElse(1.0f);
        if (leftHipVisibility < LOWER_BODY_VISIBILITY
                || rightHipVisibility < LOWER_BODY_VISIBILITY) {
            return false;
        }

        double shoulderY = (p.get(LEFT_SHOULDER).y() + p.get(RIGHT_SHOULDER).y()) * 0.5;
        double hipY = (p.get(LEFT_HIP).y() + p.get(RIGHT_HIP).y()) * 0.5;
        if (!Double.isFinite(hipY)) return false;
        if (hipY < shoulderY + MIN_SHOULDER_TO_HIP_DROP) return false;

        boolean leftKneeValid = p.get(LEFT_KNEE).visibility().orElse(1.0f) >= LOWER_BODY_VISIBILITY
                && p.get(LEFT_KNEE).y() > hipY + MIN_HIP_TO_KNEE_DROP;
        boolean rightKneeValid = p.get(RIGHT_KNEE).visibility().orElse(1.0f) >= LOWER_BODY_VISIBILITY
                && p.get(RIGHT_KNEE).y() > hipY + MIN_HIP_TO_KNEE_DROP;

        return leftKneeValid || rightKneeValid;
    }

    private static double angle(NormalizedLandmark a, NormalizedLandmark b, NormalizedLandmark c) {
        double abx = a.x() - b.x();
        double aby = a.y() - b.y();
        double cbx = c.x() - b.x();
        double cby = c.y() - b.y();
        double dot = abx * cbx + aby * cby;
        double mag = Math.hypot(abx, aby) * Math.hypot(cbx, cby);
        if (mag < 1e-8) return 180.0;
        double cos = Math.max(-1.0, Math.min(1.0, dot / mag));
        return Math.toDegrees(Math.acos(cos));
    }
}
