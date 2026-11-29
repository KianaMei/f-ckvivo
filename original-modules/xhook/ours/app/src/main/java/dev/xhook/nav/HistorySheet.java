package dev.xhook.nav;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * X 原生深浅色风格的永久浏览历史面板（支持实时搜索、全部/帖子/主页筛选、无限滚动分页、
 * 点击直达原帖/主页、长按复制或删除、二次确认清空）。
 */
public final class HistorySheet {
    public interface Navigator {
        void openUrl(Activity activity, String url);
    }

    private static final int PAGE_SIZE = 80;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static WeakReference<Dialog> activeDialog = new WeakReference<>(null);

    private HistorySheet() {
    }

    public static void show(Activity activity, HistoryStore store, Navigator navigator) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || store == null) {
            return;
        }
        MAIN.post(() -> showOnMain(activity, store, navigator));
    }

    private static void showOnMain(Activity activity, HistoryStore store, Navigator navigator) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        Dialog prev = activeDialog.get();
        if (prev != null && prev.isShowing()) {
            try {
                prev.dismiss();
            } catch (Throwable ignored) {
            }
        }

        boolean dark = isNightMode(activity);
        Palette p = new Palette(dark);

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(p.surface);
        cardBg.setCornerRadius(dp(activity, 20));
        cardBg.setStroke(dp(activity, 1), p.border);
        card.setBackground(cardBg);

        // 1. 顶栏（标题 + 计数 + 清空 + 关闭）
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(activity, 18), dp(activity, 14), dp(activity, 12), dp(activity, 10));

        LinearLayout titleBox = new LinearLayout(activity);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams titleBoxLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

        TextView titleView = new TextView(activity);
        titleView.setText("浏览历史");
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(p.textPrimary);
        titleBox.addView(titleView);

        TextView countView = new TextView(activity);
        countView.setText("加载中…");
        countView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        countView.setTextColor(p.textSecondary);
        titleBox.addView(countView);

        header.addView(titleBox, titleBoxLp);

        TextView clearBtn = makeHeaderAction(activity, "清空", p.danger, p.pillBg);
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearLp.rightMargin = dp(activity, 8);
        header.addView(clearBtn, clearLp);

        TextView closeBtn = makeHeaderAction(activity, "✕", p.textPrimary, p.pillBg);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        header.addView(closeBtn);
        card.addView(header);

        // 2. 搜索框
        EditText searchInput = new EditText(activity);
        searchInput.setHint("搜索作者、@用户名、正文或链接…");
        searchInput.setHintTextColor(p.textSecondary);
        searchInput.setTextColor(p.textPrimary);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        searchInput.setSingleLine(true);
        searchInput.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 10));
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setColor(p.inputBg);
        searchBg.setCornerRadius(dp(activity, 12));
        searchInput.setBackground(searchBg);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.leftMargin = dp(activity, 16);
        searchLp.rightMargin = dp(activity, 16);
        searchLp.bottomMargin = dp(activity, 10);
        card.addView(searchInput, searchLp);

        // 3. 筛选标签（全部 / 帖子 / 主页）
        LinearLayout filterRow = new LinearLayout(activity);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setPadding(dp(activity, 16), 0, dp(activity, 16), dp(activity, 10));

        TextView chipAll = makeFilterChip(activity, "全部");
        TextView chipPost = makeFilterChip(activity, "帖子");
        TextView chipProfile = makeFilterChip(activity, "主页");
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.rightMargin = dp(activity, 8);
        filterRow.addView(chipAll, chipLp);
        filterRow.addView(chipPost, chipLp);
        filterRow.addView(chipProfile);
        card.addView(filterRow);

        View divider = new View(activity);
        divider.setBackgroundColor(p.border);
        card.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(activity, 0.5f))));

        // 4. 列表与空状态
        TextView emptyView = new TextView(activity);
        emptyView.setText("暂无浏览记录\n打开任意帖子或用户主页后会自动永久记录");
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setTextColor(p.textSecondary);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        emptyView.setPadding(dp(activity, 24), dp(activity, 48), dp(activity, 24), dp(activity, 48));
        emptyView.setVisibility(View.GONE);
        card.addView(emptyView);

        ListView listView = new ListView(activity);
        listView.setDivider(new ColorDrawable(p.border));
        listView.setDividerHeight(Math.max(1, dp(activity, 0.5f)));
        listView.setFooterDividersEnabled(false);
        listView.setHeaderDividersEnabled(false);
        listView.setFastScrollEnabled(true);

        List<HistoryRecord> items = new ArrayList<>();
        HistoryAdapter adapter = new HistoryAdapter(activity, items, p);
        listView.setAdapter(adapter);
        card.addView(listView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 5. 状态控制器（分页 + 防抖检索）
        final String[] currentKind = {""};
        final String[] currentKeyword = {""};
        final boolean[] loadingMore = {false};
        final boolean[] hasMore = {true};
        final AtomicInteger gen = new AtomicInteger(0);

        Runnable styleChips = () -> {
            applyChipStyle(activity, chipAll, currentKind[0].isEmpty(), p);
            applyChipStyle(activity, chipPost, HistoryRecord.KIND_POST.equals(currentKind[0]), p);
            applyChipStyle(activity, chipProfile, HistoryRecord.KIND_PROFILE.equals(currentKind[0]), p);
        };
        styleChips.run();

        final Runnable[] loadNextPageRef = new Runnable[1];
        Runnable reload = () -> {
            int myGen = gen.incrementAndGet();
            loadingMore[0] = true;
            hasMore[0] = true;
            String kind = currentKind[0];
            String kw = currentKeyword[0];
            store.executor().execute(() -> {
                int total = store.count(kind, kw);
                List<HistoryRecord> page = store.query(kind, kw, PAGE_SIZE, 0);
                MAIN.post(() -> {
                    if (myGen != gen.get() || !dialog.isShowing()) {
                        return;
                    }
                    items.clear();
                    items.addAll(page);
                    adapter.notifyDataSetChanged();
                    loadingMore[0] = false;
                    hasMore[0] = page.size() >= PAGE_SIZE && items.size() < total;
                    countView.setText(kw.isEmpty()
                            ? "永久保留 · 共 " + total + " 条"
                            : "匹配 " + total + " 条");
                    emptyView.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                    listView.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
                    if (!items.isEmpty()) {
                        listView.setSelection(0);
                    }
                });
            });
        };

        loadNextPageRef[0] = () -> {
            if (loadingMore[0] || !hasMore[0]) {
                return;
            }
            loadingMore[0] = true;
            int myGen = gen.get();
            int offset = items.size();
            String kind = currentKind[0];
            String kw = currentKeyword[0];
            store.executor().execute(() -> {
                List<HistoryRecord> page = store.query(kind, kw, PAGE_SIZE, offset);
                MAIN.post(() -> {
                    if (myGen != gen.get() || !dialog.isShowing()) {
                        return;
                    }
                    if (!page.isEmpty()) {
                        items.addAll(page);
                        adapter.notifyDataSetChanged();
                    }
                    hasMore[0] = page.size() >= PAGE_SIZE;
                    loadingMore[0] = false;
                });
            });
        };

        chipAll.setOnClickListener(v -> {
            currentKind[0] = "";
            styleChips.run();
            reload.run();
        });
        chipPost.setOnClickListener(v -> {
            currentKind[0] = HistoryRecord.KIND_POST;
            styleChips.run();
            reload.run();
        });
        chipProfile.setOnClickListener(v -> {
            currentKind[0] = HistoryRecord.KIND_PROFILE;
            styleChips.run();
            reload.run();
        });

        Runnable debouncedReload = reload;
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                currentKeyword[0] = s == null ? "" : s.toString().trim();
                MAIN.removeCallbacks(debouncedReload);
                MAIN.postDelayed(debouncedReload, 180L);
            }
        });

        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int firstVisible, int visibleCount, int totalCount) {
                if (totalCount > 0 && firstVisible + visibleCount >= totalCount - 15) {
                    loadNextPageRef[0].run();
                }
            }
        });

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= items.size()) {
                return;
            }
            HistoryRecord rec = items.get(position);
            dialog.dismiss();
            if (navigator != null && !rec.url.isEmpty()) {
                navigator.openUrl(activity, rec.url);
            }
        });

        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= items.size()) {
                return true;
            }
            HistoryRecord rec = items.get(position);
            new AlertDialog.Builder(activity)
                    .setTitle(rec.displayTitle())
                    .setItems(new String[]{"复制链接", "删除此条记录"}, (d, which) -> {
                        if (which == 0) {
                            copyUrl(activity, rec.url);
                        } else if (which == 1) {
                            store.executor().execute(() -> {
                                store.deleteById(rec.id);
                                MAIN.post(reload);
                            });
                        }
                    })
                    .show();
            return true;
        });

        clearBtn.setOnClickListener(v -> new AlertDialog.Builder(activity)
                .setTitle("清空全部浏览历史？")
                .setMessage("此操作会永久删除本地全部历史记录，无法恢复。")
                .setPositiveButton("清空", (d, w) -> store.executor().execute(() -> {
                    store.clearAll();
                    MAIN.post(reload);
                }))
                .setNegativeButton("取消", null)
                .show());

        dialog.setContentView(card);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            boolean wide = dm.widthPixels >= dp(activity, 600);
            int width = wide
                    ? Math.min(dp(activity, 560), (int) (dm.widthPixels * 0.80f))
                    : (int) (dm.widthPixels * 0.94f);
            int height = (int) (dm.heightPixels * (wide ? 0.82f : 0.84f));
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.width = width;
            lp.height = height;
            lp.gravity = wide ? Gravity.CENTER : Gravity.BOTTOM;
            lp.y = wide ? 0 : dp(activity, 12);
            lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
            window.setAttributes(lp);
        }

        activeDialog = new WeakReference<>(dialog);
        dialog.show();
        reload.run();
    }

    private static void copyUrl(Context context, String url) {
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("X URL", url));
                Toast.makeText(context, "链接已复制", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {
        }
    }

    private static TextView makeHeaderAction(Context ctx, String label, int textColor, int bgColor) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setTextColor(textColor);
        tv.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(ctx, 14));
        tv.setBackground(bg);
        return tv;
    }

    private static TextView makeFilterChip(Context ctx, String label) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.setPadding(dp(ctx, 14), dp(ctx, 6), dp(ctx, 14), dp(ctx, 6));
        return tv;
    }

    private static void applyChipStyle(Context ctx, TextView chip, boolean active, Palette p) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(ctx, 16));
        if (active) {
            bg.setColor(p.accent);
            chip.setTextColor(Color.WHITE);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            bg.setColor(p.pillBg);
            chip.setTextColor(p.textSecondary);
            chip.setTypeface(Typeface.DEFAULT);
        }
        chip.setBackground(bg);
    }

    private static boolean isNightMode(Activity activity) {
        int mask = activity.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mask == Configuration.UI_MODE_NIGHT_YES;
    }

    private static int dp(Context ctx, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }

    private static final class Palette {
        final int surface;
        final int inputBg;
        final int pillBg;
        final int border;
        final int textPrimary;
        final int textSecondary;
        final int accent;
        final int danger;
        final int badgePostBg;
        final int badgeProfileBg;

        Palette(boolean dark) {
            surface = dark ? 0xFF0F1216 : 0xFFFFFFFF;
            inputBg = dark ? 0xFF1C2127 : 0xFFEFF3F4;
            pillBg = dark ? 0xFF1F242A : 0xFFEFF3F4;
            border = dark ? 0xFF2F3336 : 0xFFE6ECF0;
            textPrimary = dark ? 0xFFE7E9EA : 0xFF0F1419;
            textSecondary = dark ? 0xFF8B98A5 : 0xFF536471;
            accent = 0xFF1D9BF0;
            danger = 0xFFF4212E;
            badgePostBg = dark ? 0xFF172C3D : 0xFFE8F5FD;
            badgeProfileBg = dark ? 0xFF23203A : 0xFFEDE7F6;
        }
    }

    private static final class HistoryAdapter extends BaseAdapter {
        private final Context ctx;
        private final List<HistoryRecord> data;
        private final Palette p;

        HistoryAdapter(Context ctx, List<HistoryRecord> data, Palette p) {
            this.ctx = ctx;
            this.data = data;
            this.p = p;
        }

        @Override
        public int getCount() {
            return data.size();
        }

        @Override
        public Object getItem(int position) {
            return data.get(position);
        }

        @Override
        public long getItemId(int position) {
            return data.get(position).id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Holder h;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));

                LinearLayout top = new LinearLayout(ctx);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);

                TextView badge = new TextView(ctx);
                badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                badge.setTypeface(Typeface.DEFAULT_BOLD);
                badge.setPadding(dp(ctx, 6), dp(ctx, 2), dp(ctx, 6), dp(ctx, 2));
                LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                badgeLp.rightMargin = dp(ctx, 8);
                top.addView(badge, badgeLp);

                TextView title = new TextView(ctx);
                title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setTextColor(p.textPrimary);
                title.setSingleLine(true);
                title.setEllipsize(TextUtils.TruncateAt.END);
                top.addView(title, new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView time = new TextView(ctx);
                time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                time.setTextColor(p.textSecondary);
                LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                timeLp.leftMargin = dp(ctx, 8);
                top.addView(time, timeLp);

                row.addView(top);

                TextView sub = new TextView(ctx);
                sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                sub.setTextColor(p.textSecondary);
                sub.setMaxLines(2);
                sub.setEllipsize(TextUtils.TruncateAt.END);
                sub.setPadding(0, dp(ctx, 4), 0, 0);
                row.addView(sub);

                h = new Holder(badge, title, time, sub);
                row.setTag(h);
                convertView = row;
            } else {
                h = (Holder) convertView.getTag();
            }

            HistoryRecord rec = data.get(position);
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setCornerRadius(dp(ctx, 6));
            if (rec.isPost()) {
                h.badge.setText("帖");
                h.badge.setTextColor(p.accent);
                badgeBg.setColor(p.badgePostBg);
            } else {
                h.badge.setText("人");
                h.badge.setTextColor(0xFF9C7CF4);
                badgeBg.setColor(p.badgeProfileBg);
            }
            h.badge.setBackground(badgeBg);

            String titleText = rec.displayTitle();
            if (!rec.authorHandle.isEmpty() && !rec.authorHandle.equals(titleText)) {
                titleText = titleText + "  " + rec.authorHandle;
            }
            h.title.setText(titleText);

            String timeText = HistoryRecord.formatTime(rec.visitedAt, System.currentTimeMillis());
            if (rec.visitCount > 1) {
                timeText = timeText + " · ×" + rec.visitCount;
            }
            h.time.setText(timeText);

            String body = !rec.snippet.isEmpty() ? rec.snippet : rec.url;
            h.sub.setText(body);
            h.sub.setVisibility(body.isEmpty() ? View.GONE : View.VISIBLE);
            return convertView;
        }

        private static final class Holder {
            final TextView badge;
            final TextView title;
            final TextView time;
            final TextView sub;

            Holder(TextView badge, TextView title, TextView time, TextView sub) {
                this.badge = badge;
                this.title = title;
                this.time = time;
                this.sub = sub;
            }
        }
    }
}
