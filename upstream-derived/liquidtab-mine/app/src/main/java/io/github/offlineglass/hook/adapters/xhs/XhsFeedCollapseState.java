package io.github.offlineglass.hook.adapters.xhs;

/**
 * Pure JVM state machine for Xiaohongshu's feed-scroll bottom-bar collapse.
 * Decouples page eligibility, task-collapse restoration, tap-to-expand touch
 * ownership, and motion recovery from Android View/MotionEvent/ValueAnimator.
 */
public final class XhsFeedCollapseState {
    public enum MotionAction {
        NONE,
        ANIMATE_COLLAPSE,
        ANIMATE_EXPAND,
        SNAP_EXPAND
    }

    public static final class UpdateResult {
        public final boolean observeScroll;
        public final boolean clearTaskCollapse;
        public final MotionAction motion;

        public UpdateResult(boolean observeScroll, boolean clearTaskCollapse, MotionAction motion) {
            this.observeScroll = observeScroll;
            this.clearTaskCollapse = clearTaskCollapse;
            this.motion = motion;
        }
    }

    private int page = -1;
    private boolean target;
    private float progress;
    private boolean scrollObserving;
    private boolean compactTouchActive;
    private float compactDownX;
    private float compactDownY;

    public XhsFeedCollapseState(boolean initialCollapsed) {
        this.target = initialCollapsed;
        this.progress = initialCollapsed ? 1f : 0f;
    }

    public static boolean isCollapsiblePage(int page) {
        return page == 0 || page == 1;
    }

    public int page() {
        return page;
    }

    public boolean isTargetCollapsed() {
        return target;
    }

    public float progress() {
        return progress;
    }

    public boolean isScrollObserving() {
        return scrollObserving;
    }

    public boolean isCompactTouchActive() {
        return compactTouchActive;
    }

    public UpdateResult onPreDraw(
            boolean featureEnabled,
            boolean hostEnabled,
            int selectedPage,
            boolean windowFocused,
            boolean shown,
            boolean sidebarClosed,
            boolean imeHidden,
            boolean hasWidth,
            boolean animationRunning) {
        if (!featureEnabled) {
            boolean changed = detach(true);
            return new UpdateResult(false, true, changed ? MotionAction.SNAP_EXPAND : MotionAction.NONE);
        }
        if (!hostEnabled) {
            scrollObserving = false;
            compactTouchActive = false;
            return new UpdateResult(false, false, MotionAction.NONE);
        }

        int previousPage = this.page;
        this.page = selectedPage;
        boolean collapsible = isCollapsiblePage(selectedPage);
        boolean pageChanged = previousPage != -1 && previousPage != selectedPage;
        boolean canAnimate = shown && windowFocused && hasWidth;

        MotionAction motion = MotionAction.NONE;
        boolean clearTaskCollapse = !collapsible;

        if (!collapsible || pageChanged) {
            // Only suspend feed scroll observation; never clear compactTouchActive
            // during onPreDraw so an in-flight tap on the compact pill still completes on UP.
            scrollObserving = false;
            if (target || progress > 0f) {
                boolean targetChanged = target;
                target = false;
                clearTaskCollapse = true;
                if (previousPage == -1 || !canAnimate) {
                    if (progress != 0f) {
                        progress = 0f;
                        motion = MotionAction.SNAP_EXPAND;
                    }
                } else if (targetChanged || !animationRunning) {
                    motion = MotionAction.ANIMATE_EXPAND;
                }
            }
        } else {
            float desired = target ? 1f : 0f;
            if (progress != desired && !animationRunning) {
                if (canAnimate) {
                    motion = target ? MotionAction.ANIMATE_COLLAPSE : MotionAction.ANIMATE_EXPAND;
                } else if (!target) {
                    progress = 0f;
                    motion = MotionAction.SNAP_EXPAND;
                }
            }
        }

        scrollObserving = collapsible && windowFocused && shown && sidebarClosed && imeHidden;
        return new UpdateResult(scrollObserving, clearTaskCollapse, motion);
    }

    public MotionAction onTabSwitched(int nextPage, boolean canAnimate) {
        scrollObserving = false;
        int previousPage = this.page;
        this.page = nextPage;
        if (!isCollapsiblePage(nextPage) || (previousPage != -1 && previousPage != nextPage)) {
            return requestExpand(canAnimate);
        }
        return MotionAction.NONE;
    }

    public void onWindowFocusLost() {
        scrollObserving = false;
        compactTouchActive = false;
    }

    public MotionAction onFeedScroll(boolean scrollDown, boolean canScrollFurtherDown) {
        if (!scrollObserving || !isCollapsiblePage(page)) return MotionAction.NONE;
        if (!scrollDown) {
            return requestExpand(true);
        }
        if (!target && canScrollFurtherDown) {
            target = true;
            return MotionAction.ANIMATE_COLLAPSE;
        }
        return MotionAction.NONE;
    }

    public boolean onCompactTouchDown(float x, float y, boolean insideCompactMain) {
        compactTouchActive = progress > 0f && insideCompactMain;
        compactDownX = x;
        compactDownY = y;
        return compactTouchActive;
    }

    public MotionAction onCompactTouchUp(
            float x, float y, float touchSlop, boolean insideCompactMain, boolean canAnimate) {
        if (!compactTouchActive) return MotionAction.NONE;
        compactTouchActive = false;
        boolean withinSlop = Math.abs(x - compactDownX) <= touchSlop && Math.abs(y - compactDownY) <= touchSlop;
        if (withinSlop || insideCompactMain) {
            return requestExpand(canAnimate);
        }
        return MotionAction.NONE;
    }

    public void onCompactTouchCancel() {
        compactTouchActive = false;
    }

    public MotionAction requestExpand(boolean canAnimate) {
        boolean wasCollapsed = target || progress > 0f;
        target = false;
        if (!wasCollapsed || progress <= 0f) return MotionAction.NONE;
        if (!canAnimate) {
            progress = 0f;
            return MotionAction.SNAP_EXPAND;
        }
        return MotionAction.ANIMATE_EXPAND;
    }

    public boolean setProgress(float next) {
        float clamped = Math.max(0f, Math.min(1f, next));
        if (progress == clamped) return false;
        progress = clamped;
        return true;
    }

    public boolean detach(boolean reset) {
        scrollObserving = false;
        compactTouchActive = false;
        page = -1;
        if (reset) {
            target = false;
        }
        float settled = target ? 1f : 0f;
        if (progress != settled) {
            progress = settled;
            return true;
        }
        return false;
    }
}
