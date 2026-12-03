package io.github.offlineglass.hook.adapters.xhs;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class XhsSceneGraphTest {

    private static final class FakeView {
        final String name;
        final boolean recycler;
        boolean visible = true;
        boolean blocked = false;
        final List<FakeView> children = new ArrayList<>();

        FakeView(String name, boolean recycler) {
            this.name = name;
            this.recycler = recycler;
        }

        FakeView add(FakeView child) {
            children.add(child);
            return this;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    @Test
    public void opaqueRecyclerLeafMatchesFullTraversalOutputAndAvoidsCardWatches() {
        FakeView content = new FakeView("content", false);
        FakeView pager = new FakeView("pager", false);
        FakeView feed = new FakeView("FeedRecyclerView", true);
        for (int i = 0; i < 40; i++) {
            FakeView card = new FakeView("card-" + i, false);
            card.add(new FakeView("img-" + i, false));
            card.add(new FakeView("title-" + i, false));
            feed.add(card);
        }
        FakeView header = new FakeView("HomeTabLayout", false);
        header.blocked = true;
        FakeView overlay = new FakeView("GlassHostLayout", false);
        overlay.blocked = true;
        pager.add(feed).add(header);
        content.add(pager).add(overlay);

        Set<FakeView> fullWatched = new HashSet<>();
        XhsSceneGraph<FakeView> fullGraph = new XhsSceneGraph<>(new XhsSceneGraph.Access<FakeView>() {
            @Override public int count(FakeView v) { return v.children.size(); }
            @Override public FakeView child(FakeView v, int index) { return v.children.get(index); }
            @Override public boolean blocked(FakeView v) { return v.blocked; }
            @Override public boolean visible(FakeView v) { return v.visible; }
            @Override public void watch(FakeView v) { if (!v.children.isEmpty()) fullWatched.add(v); }
        });
        fullGraph.reset(content);

        Set<FakeView> leafWatched = new HashSet<>();
        XhsSceneGraph<FakeView> leafGraph = new XhsSceneGraph<>(new XhsSceneGraph.Access<FakeView>() {
            @Override public int count(FakeView v) { return v.recycler ? 0 : v.children.size(); }
            @Override public FakeView child(FakeView v, int index) { return v.children.get(index); }
            @Override public boolean blocked(FakeView v) { return v.blocked; }
            @Override public boolean visible(FakeView v) { return v.visible; }
            @Override public void watch(FakeView v) { if (!v.recycler && !v.children.isEmpty()) leafWatched.add(v); }
        });
        leafGraph.reset(content);

        List<FakeView> fullScene = fullGraph.scene();
        List<FakeView> leafScene = leafGraph.scene();
        assertEquals("Opaque RecyclerView leaf must produce identical scene list", fullScene, leafScene);
        assertEquals(List.of(feed), leafScene);
        assertTrue("Full traversal watched dozens of card groups", fullWatched.size() > 40);
        assertFalse("Opaque leaf must not watch FeedRecyclerView", leafWatched.contains(feed));
        assertEquals("Only structural containers outside RecyclerView are watched", 2, leafWatched.size());

        // Adding a CategoryViewView overlay on content still splits and excludes properly.
        FakeView categorySheet = new FakeView("CategoryViewView", false);
        categorySheet.blocked = true;
        content.add(categorySheet);
        leafGraph.changed(content);
        assertEquals(List.of(feed), leafGraph.scene());
    }

    @Test
    public void badgeCountMatcherMatchesRegexParityWithoutAllocations() {
        assertTrue(XhsNavigationLogic.isBadgeCountText("1"));
        assertTrue(XhsNavigationLogic.isBadgeCountText("42"));
        assertTrue(XhsNavigationLogic.isBadgeCountText("99+"));
        assertTrue(XhsNavigationLogic.isBadgeCountText("999"));
        assertTrue(XhsNavigationLogic.isBadgeCountText("999+"));
        assertTrue(XhsNavigationLogic.isBadgeCountText(" 12 "));
        assertTrue(XhsNavigationLogic.isBadgeCountText("0"));

        assertFalse(XhsNavigationLogic.isBadgeCountText(null));
        assertFalse(XhsNavigationLogic.isBadgeCountText(""));
        assertFalse(XhsNavigationLogic.isBadgeCountText("   "));
        assertFalse(XhsNavigationLogic.isBadgeCountText("+"));
        assertFalse(XhsNavigationLogic.isBadgeCountText("1234"));
        assertFalse(XhsNavigationLogic.isBadgeCountText("1234+"));
        assertFalse(XhsNavigationLogic.isBadgeCountText("99++"));
        assertFalse(XhsNavigationLogic.isBadgeCountText("+99"));
        assertFalse(XhsNavigationLogic.isBadgeCountText("消息"));
        assertFalse(XhsNavigationLogic.isBadgeCountText("12a"));
    }
}
