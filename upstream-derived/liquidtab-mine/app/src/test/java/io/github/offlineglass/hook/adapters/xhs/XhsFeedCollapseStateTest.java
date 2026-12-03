package io.github.offlineglass.hook.adapters.xhs;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class XhsFeedCollapseStateTest {

    @Test
    public void notificationJumpToMessagesExpandsCollapsedHomeBar() {
        // 1. User scrolls down on Home (tab 0) so the bottom bar collapses.
        XhsFeedCollapseState state = new XhsFeedCollapseState(false);
        XhsFeedCollapseState.UpdateResult homeFrame = state.onPreDraw(
                true, true, 0, true, true, true, true, true, false);
        assertTrue(homeFrame.observeScroll);
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_COLLAPSE, state.onFeedScroll(true, true));
        state.setProgress(1f);
        assertTrue(state.isTargetCollapsed());

        // 2. Notification routes IndexActivityV2 directly to Messages (tab 3).
        XhsFeedCollapseState.UpdateResult msgFrame = state.onPreDraw(
                true, true, 3, true, true, true, true, true, false);
        assertFalse("Messages page must not observe feed scroll", msgFrame.observeScroll);
        assertTrue("Switching to Messages must clear persisted task collapse", msgFrame.clearTaskCollapse);
        assertFalse("Messages page must expand the bottom bar", state.isTargetCollapsed());
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND, msgFrame.motion);
    }

    @Test
    public void recreatedHostWithPersistedTaskCollapseSnapsExpandedOnMessages() {
        // Task was previously collapsed on Home; notification recreates host directly on Messages (tab 3).
        XhsFeedCollapseState state = new XhsFeedCollapseState(true);
        assertTrue(state.isTargetCollapsed());
        assertEquals(1f, state.progress(), 0.0001f);

        XhsFeedCollapseState.UpdateResult firstFrame = state.onPreDraw(
                true, true, 3, true, true, true, true, true, false);
        assertFalse(firstFrame.observeScroll);
        assertTrue(firstFrame.clearTaskCollapse);
        assertFalse(state.isTargetCollapsed());
        assertEquals(0f, state.progress(), 0.0001f);
        assertEquals(XhsFeedCollapseState.MotionAction.SNAP_EXPAND, firstFrame.motion);
    }

    @Test
    public void preDrawBetweenTouchDownAndUpNeverKillsCompactTapExpand() {
        // Even if the bar is currently collapsed on a non-feed tab or during IME/sidebar/focus churn,
        // an in-flight tap on the compact pill must survive intervening onPreDraw frames and expand on UP.
        XhsFeedCollapseState state = new XhsFeedCollapseState(true);
        assertTrue(state.onCompactTouchDown(48f, 32f, true));
        assertTrue(state.isCompactTouchActive());

        // Intervening frame on Messages (tab 3) with window unfocused/IME visible.
        state.onPreDraw(true, true, 3, false, true, true, false, true, false);
        assertTrue("onPreDraw must not wipe an in-flight compact pill tap", state.isCompactTouchActive());

        // Also test intervening frame on Home while IME is visible (pausing scroll observation).
        XhsFeedCollapseState homeIme = new XhsFeedCollapseState(true);
        homeIme.onPreDraw(true, true, 0, true, true, true, true, true, false);
        assertTrue(homeIme.onCompactTouchDown(48f, 32f, true));
        homeIme.onPreDraw(true, true, 0, true, true, true, false, true, false);
        assertTrue("IME frame must not wipe an in-flight compact pill tap", homeIme.isCompactTouchActive());

        XhsFeedCollapseState.MotionAction upAction = homeIme.onCompactTouchUp(50f, 34f, 24f, true, true);
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND, upAction);
        assertFalse(homeIme.isTargetCollapsed());
    }

    @Test
    public void stalledExpandResumesOnPreDrawAndTap() {
        // Simulate an expand whose animator stopped early while progress > 0f.
        XhsFeedCollapseState state = new XhsFeedCollapseState(true);
        state.onPreDraw(true, true, 0, true, true, true, true, true, false);
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND, state.requestExpand(true));
        state.setProgress(0.65f);

        // Next frame sees target=false, progress=0.65f, animationRunning=false -> must resume expand.
        XhsFeedCollapseState.UpdateResult recover = state.onPreDraw(
                true, true, 0, true, true, true, true, true, false);
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND, recover.motion);

        // Direct tap while target=false and progress > 0f must also still expand.
        assertTrue(state.onCompactTouchDown(40f, 30f, true));
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND,
                state.onCompactTouchUp(40f, 30f, 24f, true, true));
    }

    @Test
    public void runningExpandAnimationIsNotRestartedEveryFrame() {
        XhsFeedCollapseState state = new XhsFeedCollapseState(false);
        state.onPreDraw(true, true, 0, true, true, true, true, true, false);
        state.onFeedScroll(true, true);
        state.setProgress(1f);

        // Frame 1 on Messages triggers ANIMATE_EXPAND.
        XhsFeedCollapseState.UpdateResult frame1 = state.onPreDraw(
                true, true, 3, true, true, true, true, true, false);
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND, frame1.motion);

        // Frame 2 while expand animation is already running at 0.8f must return NONE (no Zeno restart).
        state.setProgress(0.8f);
        XhsFeedCollapseState.UpdateResult frame2 = state.onPreDraw(
                true, true, 3, true, true, true, true, true, true);
        assertEquals(XhsFeedCollapseState.MotionAction.NONE, frame2.motion);
    }

    @Test
    public void recreatedHostOnHomePreservesPersistedTaskCollapse() {
        XhsFeedCollapseState state = new XhsFeedCollapseState(true);
        XhsFeedCollapseState.UpdateResult firstFrame = state.onPreDraw(
                true, true, 0, true, true, true, true, true, false);
        assertTrue(firstFrame.observeScroll);
        assertFalse(firstFrame.clearTaskCollapse);
        assertTrue(state.isTargetCollapsed());
        assertEquals(1f, state.progress(), 0.0001f);
        assertEquals(XhsFeedCollapseState.MotionAction.NONE, firstFrame.motion);
    }

    @Test
    public void programmaticSwitchBetweenHomeAndMarketExpandsBar() {
        XhsFeedCollapseState state = new XhsFeedCollapseState(false);
        state.onPreDraw(true, true, 0, true, true, true, true, true, false);
        state.onFeedScroll(true, true);
        state.setProgress(1f);

        XhsFeedCollapseState.UpdateResult marketFrame = state.onPreDraw(
                true, true, 1, true, true, true, true, true, false);
        assertTrue(marketFrame.clearTaskCollapse);
        assertFalse(state.isTargetCollapsed());
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND, marketFrame.motion);
        assertTrue(marketFrame.observeScroll);
    }

    @Test
    public void tapReleaseStillInsideCompactCapsuleExpandsEvenPastTouchSlop() {
        XhsFeedCollapseState state = new XhsFeedCollapseState(true);
        state.onPreDraw(true, true, 0, true, true, true, true, true, false);
        assertTrue(state.onCompactTouchDown(20f, 30f, true));
        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND,
                state.onCompactTouchUp(60f, 30f, 24f, true, true));

        // Dragging completely outside the compact capsule cancels without expanding.
        XhsFeedCollapseState draggedOut = new XhsFeedCollapseState(true);
        draggedOut.onPreDraw(true, true, 0, true, true, true, true, true, false);
        assertTrue(draggedOut.onCompactTouchDown(20f, 30f, true));
        assertEquals(XhsFeedCollapseState.MotionAction.NONE,
                draggedOut.onCompactTouchUp(200f, 30f, 24f, false, true));
        assertTrue(draggedOut.isTargetCollapsed());
    }

    @Test
    public void disablingFeatureSnapsExpandedAndClearsTaskCollapse() {
        XhsFeedCollapseState state = new XhsFeedCollapseState(true);
        state.onPreDraw(true, true, 0, true, true, true, true, true, false);

        XhsFeedCollapseState.UpdateResult disabled = state.onPreDraw(
                false, true, 0, true, true, true, true, true, false);
        assertFalse(disabled.observeScroll);
        assertTrue(disabled.clearTaskCollapse);
        assertFalse(state.isTargetCollapsed());
        assertEquals(0f, state.progress(), 0.0001f);
        assertEquals(XhsFeedCollapseState.MotionAction.SNAP_EXPAND, disabled.motion);
    }

    @Test
    public void backgroundNotificationToMessagesSnapsExpandedWithoutFlash() {
        XhsFeedCollapseState state = new XhsFeedCollapseState(false);
        state.onPreDraw(true, true, 0, true, true, true, true, true, false);
        state.onFeedScroll(true, true);
        state.setProgress(1f);

        // App goes to background, then notification switches tab to Messages (3) before focus returns.
        state.onWindowFocusLost();
        XhsFeedCollapseState.UpdateResult bgMsg = state.onPreDraw(
                true, true, 3, false, false, true, true, true, false);
        assertFalse(bgMsg.observeScroll);
        assertTrue(bgMsg.clearTaskCollapse);
        assertFalse(state.isTargetCollapsed());
        assertEquals(0f, state.progress(), 0.0001f);
        assertEquals(XhsFeedCollapseState.MotionAction.SNAP_EXPAND, bgMsg.motion);
    }

    @Test
    public void meTabNeverCollapsesAndOnTabSwitchedExpands() {
        XhsFeedCollapseState state = new XhsFeedCollapseState(false);
        state.onPreDraw(true, true, 0, true, true, true, true, true, false);
        state.onFeedScroll(true, true);
        state.setProgress(1f);

        assertEquals(XhsFeedCollapseState.MotionAction.ANIMATE_EXPAND, state.onTabSwitched(4, true));
        assertFalse(state.isTargetCollapsed());
        assertEquals(XhsFeedCollapseState.MotionAction.NONE, state.onFeedScroll(true, true));
    }
}
