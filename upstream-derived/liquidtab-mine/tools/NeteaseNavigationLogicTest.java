package io.github.offlineglass.hook.adapters.netease;

import java.util.List;

/** Standalone JVM checks for NetEase Cloud Music bottom navigation slot detection and label resolution. */
public final class NeteaseNavigationLogicTest {
    public static void main(String[] args) {
        // 1. Variable slot counts across direct NavigationTabLayout children and TabLayout-style single strip.
        expect(NeteaseNavigationLogic.resolveSlotCount(5, 0, 0) == 5,
                "5 direct NavigationTabLayout children must resolve to 5 slots");
        expect(NeteaseNavigationLogic.resolveSlotCount(1, 5, 0) == 5,
                "Single wrapper strip holding 5 tabs must resolve to 5 slots");
        expect(NeteaseNavigationLogic.resolveSlotCount(1, 0, 4) == 4,
                "TabLayout getTabCount API fallback must resolve to 4 slots");
        expect(NeteaseNavigationLogic.resolveSlotCount(1, 1, 0) == -1,
                "Invalid single-slot hierarchy stays rejected");

        // 2. Variable slot counts must be drawable (never dropped solely for slotCount != 4).
        expect(NeteaseNavigationLogic.shouldDrawNavigation(3, 1080, 168), "3-tab layout must draw");
        expect(NeteaseNavigationLogic.shouldDrawNavigation(4, 1080, 168), "4-tab layout must draw");
        expect(NeteaseNavigationLogic.shouldDrawNavigation(5, 1080, 168), "5-tab layout must draw");
        expect(NeteaseNavigationLogic.shouldDrawNavigation(6, 2200, 168), "6-tab inner-screen layout must draw");
        expect(!NeteaseNavigationLogic.shouldDrawNavigation(1, 1080, 168), "1-slot layout must not draw");
        expect(!NeteaseNavigationLogic.shouldDrawNavigation(5, 0, 168), "Zero width must not draw");

        // 3. Reject badge counts and private-use icon-font glyphs when picking live tab labels.
        expect(NeteaseNavigationLogic.isNonLabelText("99+"), "99+ badge text rejected");
        expect(NeteaseNavigationLogic.isNonLabelText("12"), "Numeric count badge rejected");
        expect(NeteaseNavigationLogic.isNonLabelText("\ue601"), "IconFont PUA glyph rejected");
        expect(!NeteaseNavigationLogic.isNonLabelText("漫游"), "Chinese tab label accepted");
        expect(!NeteaseNavigationLogic.isNonLabelText("FM"), "Latin tab label accepted");

        String picked = NeteaseNavigationLogic.pickBestLabel(List.of(
                new NeteaseNavigationLogic.LabelCandidate("99+", false, 30f),
                new NeteaseNavigationLogic.LabelCandidate("12", true, 36f),
                new NeteaseNavigationLogic.LabelCandidate("\ue615", false, 48f),
                new NeteaseNavigationLogic.LabelCandidate("红点", true, 24f),
                new NeteaseNavigationLogic.LabelCandidate("推荐", false, 33f),
                new NeteaseNavigationLogic.LabelCandidate("推荐主页", false, -1f)
        ));
        expect("推荐".equals(picked), "Non-badge larger TextView label must win over badge/PUA/contentDescription");

        // 4. Resolve 5 live tabs without losing extra slots, and preserve 4-tab fallback when empty.
        List<String> fiveLive = NeteaseNavigationLogic.resolveSlotLabels(
                5, List.of("推荐", "播客", "漫游", "笔记", "我的"));
        expect(fiveLive.equals(List.of("推荐", "播客", "漫游", "笔记", "我的")),
                "5 extracted live labels preserved in order");

        List<String> fourFallback = NeteaseNavigationLogic.resolveSlotLabels(4, List.of("", " ", "笔记", ""));
        expect(fourFallback.equals(List.of("首页", "搜索", "笔记", "我的")),
                "4-tab layout fills empty slots with NetEase defaults while keeping non-empty extracted labels");

        // 5. Outer-screen narrow slot fit scale keeps labels from bleeding across 5/6 tabs.
        expect(NeteaseNavigationLogic.labelFitScale(120f, 180f) == 1f, "Fits naturally without downscaling");
        float scaled = NeteaseNavigationLogic.labelFitScale(200f, 160f);
        expect(Math.abs(scaled - 0.8f) < 1e-4f, "Overflowing label scales down proportionally");
        expect(Math.abs(NeteaseNavigationLogic.labelFitScale(500f, 100f) - 0.62f) < 1e-4f,
                "Minimum readable scale floor enforced");

        System.out.println("PASS: NeteaseNavigationLogic variable slots, live extraction, badge filtering, and fit scale");
    }

    private static void expect(boolean condition, String message) {
        if (!condition) throw new AssertionError("FAIL: " + message);
    }
}
