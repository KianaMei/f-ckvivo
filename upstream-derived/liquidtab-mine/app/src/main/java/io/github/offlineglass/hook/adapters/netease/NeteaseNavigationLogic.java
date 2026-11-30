package io.github.offlineglass.hook.adapters.netease;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Pure navigation slot-count, label-selection, and text-fit rules for NetEase Cloud Music. */
public final class NeteaseNavigationLogic {
    public static final int MIN_SLOTS = 2;
    public static final int MAX_SLOTS = 7;
    private static final float MIN_LABEL_FIT_SCALE = 0.62f;
    private static final String[] DEFAULT_LABELS_4 = {"首页", "搜索", "笔记", "我的"};

    public record LabelCandidate(String text, boolean badgeHint, float textSizePx) {}

    private NeteaseNavigationLogic() {}

    public static int resolveSlotCount(
            int directChildCount,
            int firstChildGroupCount,
            int tabCountApi) {
        if (directChildCount >= MIN_SLOTS && directChildCount <= MAX_SLOTS) {
            return directChildCount;
        }
        if (directChildCount == 1
                && firstChildGroupCount >= MIN_SLOTS
                && firstChildGroupCount <= MAX_SLOTS) {
            return firstChildGroupCount;
        }
        if (tabCountApi >= MIN_SLOTS && tabCountApi <= MAX_SLOTS) {
            return tabCountApi;
        }
        return -1;
    }

    public static boolean shouldDrawNavigation(int slotCount, int width, int height) {
        return slotCount >= MIN_SLOTS && slotCount <= MAX_SLOTS && width > 0 && height > 0;
    }

    /** Return true for numeric badges, PUA icon-font glyphs, and blank/symbol placeholders. */
    public static boolean isNonLabelText(CharSequence raw) {
        if (raw == null) return true;
        String trimmed = raw.toString().trim();
        if (trimmed.isEmpty()) return true;
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            if (Character.isLetter(cp)) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    public static String pickBestLabel(List<LabelCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return null;
        LabelCandidate best = null;
        for (LabelCandidate candidate : candidates) {
            if (candidate == null || isNonLabelText(candidate.text())) continue;
            if (best == null) {
                best = candidate;
                continue;
            }
            if (best.badgeHint() != candidate.badgeHint()) {
                if (!candidate.badgeHint()) best = candidate;
                continue;
            }
            if (candidate.textSizePx() > best.textSizePx() + 0.01f) {
                best = candidate;
            }
        }
        return best == null ? null : best.text().trim();
    }

    public static List<String> resolveSlotLabels(int slotCount, List<String> extracted) {
        if (slotCount <= 0) return Collections.emptyList();
        List<String> resolved = new ArrayList<>(slotCount);
        for (int i = 0; i < slotCount; i++) {
            String raw = extracted != null && i < extracted.size() ? extracted.get(i) : null;
            String label = isNonLabelText(raw) ? null : raw.trim();
            if (label == null && slotCount == DEFAULT_LABELS_4.length) {
                label = DEFAULT_LABELS_4[i];
            }
            resolved.add(label == null ? "" : label);
        }
        return resolved;
    }

    public static float labelFitScale(float measuredWidth, float maxSlotWidth) {
        if (measuredWidth <= 0f || maxSlotWidth <= 0f || measuredWidth <= maxSlotWidth) {
            return 1f;
        }
        return Math.max(MIN_LABEL_FIT_SCALE, maxSlotWidth / measuredWidth);
    }
}
