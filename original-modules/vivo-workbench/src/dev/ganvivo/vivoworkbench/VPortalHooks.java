package dev.ganvivo.vivoworkbench;

import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Toast;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

import io.github.libxposed.api.XposedModule;

/**
 * vivo 文件库动作栏扩展 VPortal Plus（com.vivo.vportal 17.0.1.180 / 170001180）。
 * 选中动作栏保留原生「分享」，追加「在图库中打开」「在文件管理器中打开」「删除…」。
 * 由原 vivoportal 0.1.1 迁移至 libxposed API 102，运行期开关：
 *   settings put global ganvivo_vportal_enabled 1 / 0
 */
final class VPortalHooks {

    private static final String MODULE_PACKAGE = "dev.ganvivo.vivoworkbench";
    private static final String TARGET_PACKAGE = "com.vivo.vportal";
    private static final long TARGET_VERSION = 170001180L;

    private static final String GALLERY_PACKAGE = "com.vivo.gallery";
    private static final String FILE_MANAGER_PACKAGE = "com.android.filemanager";
    private static final String FILE_MANAGER_ACTIVITY = "com.android.filemanager.FileManagerListActivity";
    private static final String FILE_POSITION_ACTIVITY = "com.android.filemanager.ViewNonCompressedFilePositionActivity";
    private static final String RECYCLE_ACTIVITY = "com.android.filemanager.recycle.view.RecycleMoveInOutSideActivity";
    private static final String INTENT_RECYCLE = "com.vivo.filemanager.intent.action.OPEN_RECYCLE_FILE_CONFIRM_DELETE";
    private static final String RECYCLE_PERMISSION = "com.vivo.filemanager.permission.OPEN_FILE_LIST";

    private static final String MENU_CLASS = "O2.o";
    private static final String MEDIA_ITEM = "N3.g";
    private static final String FILE_ITEM = "N3.c";

    private static final int ACTION_GALLERY = 0x56500001;
    private static final int ACTION_FILE_MANAGER = 0x56500002;
    private static final int ACTION_RECYCLE = 0x56500003;

    private static volatile Boolean sSupportedVersion;

    private VPortalHooks() {
    }

    static int install(XposedModule module, ClassLoader cl) {
        int installed = 0;
        installed += installClickHook(module, cl);
        installed += installLayoutHooks(module, cl);
        Logx.i("VPortalPlus: hooks=" + installed);
        return installed;
    }

    private static int installLayoutHooks(XposedModule module, ClassLoader cl) {
        int count = 0;
        String[] layouts = {
            "com.vivo.vportal.ui.pc.PCRootLayout",
            "com.vivo.vportal.ui.page.RootLayout"
        };
        for (String name : layouts) {
            try {
                Class<?> layoutClass = Hooks.findClassOrNull(name, cl);
                if (layoutClass == null) {
                    continue;
                }
                Method m = Hooks.findMethod(layoutClass, "x", int.class, int.class);
                Hooks.hook(module, m, chain -> {
                    Object res = chain.proceed();
                    try {
                        Object layout = chain.getThisObject();
                        Integer selected = (Integer) chain.getArgs().get(0);
                        if (layout != null && selected != null) {
                            updateActionState(layout, selected.intValue());
                        }
                    } catch (Throwable t) {
                        Logx.w("VPortalPlus: update action state failed", t);
                    }
                    return res;
                });
                count++;
                Logx.d("VPortalPlus: hooked " + name);
            } catch (Throwable t) {
                Logx.w("VPortalPlus: layout hook unavailable " + name, t);
            }
        }
        return count;
    }

    private static int installClickHook(XposedModule module, ClassLoader cl) {
        try {
            Class<?> listenerClass = Hooks.findClassOrNull("V3.H", cl);
            Class<?> menuClass = Hooks.findClassOrNull(MENU_CLASS, cl);
            if (listenerClass == null || menuClass == null) {
                return 0;
            }
            Method m = Hooks.findMethod(listenerClass, "a", menuClass);
            Hooks.hook(module, m, chain -> {
                Object menuObj = chain.getArgs().get(0);
                int action = actionId(menuObj);
                if (action == 0) {
                    return chain.proceed();
                }
                Object layout = Hooks.getFieldOrNull(chain.getThisObject(), "a");
                if (layout == null) {
                    return null;
                }
                Context ctx = (Context) Hooks.callNoArg(layout, "getContext");
                if (!FeatureSwitches.isEnabled(ctx, FeatureSwitches.KEY_VPORTAL)) {
                    return chain.proceed();
                }
                try {
                    handleAction(layout, action);
                } catch (Throwable t) {
                    Logx.w("VPortalPlus: action " + action + " failed", t);
                    toast(ctx, "无法完成此操作");
                }
                return null;
            });
            Logx.d("VPortalPlus: hooked action click");
            return 1;
        } catch (Throwable t) {
            Logx.w("VPortalPlus: click hook unavailable", t);
            return 0;
        }
    }

    private static Object createMenu(Object layout, Context context, String title, int id) throws Exception {
        ClassLoader cl = layout.getClass().getClassLoader();
        Class<?> menuClass = Class.forName(MENU_CLASS, false, cl);
        Drawable icon = actionIcon(context, id);
        Constructor<?> ctor = findMenuCtor(menuClass);
        Object menu = ctor.newInstance(icon, title, Integer.valueOf(id));
        Hooks.setField(menu, "i", title);
        return menu;
    }

    private static Constructor<?> findMenuCtor(Class<?> menuClass) {
        for (Constructor<?> c : menuClass.getDeclaredConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 3
                    && p[0].isAssignableFrom(Drawable.class)
                    && p[1].isAssignableFrom(String.class)
                    && (p[2] == int.class || p[2] == Integer.class)) {
                c.setAccessible(true);
                return c;
            }
        }
        return Hooks.findCtorByParamCount(menuClass, 3);
    }

    private static Drawable actionIcon(Context context, int action) {
        String name;
        int fallback;
        switch (action) {
            case ACTION_GALLERY:
                name = "ic_action_gallery";
                fallback = android.R.drawable.ic_menu_gallery;
                break;
            case ACTION_FILE_MANAGER:
                name = "ic_action_file_manager";
                fallback = android.R.drawable.ic_menu_agenda;
                break;
            default:
                name = "ic_action_delete";
                fallback = android.R.drawable.ic_menu_delete;
                break;
        }
        try {
            Context module = context.createPackageContext(MODULE_PACKAGE, 0)
                    .createConfigurationContext(context.getResources().getConfiguration());
            Resources resources = module.getResources();
            int resourceId = resources.getIdentifier(name, "drawable", MODULE_PACKAGE);
            if (resourceId != 0) {
                Drawable d = resources.getDrawable(resourceId, null);
                if (d != null) {
                    return d.mutate();
                }
            }
        } catch (PackageManager.NameNotFoundException | Resources.NotFoundException e) {
            Logx.w("VPortalPlus: action icon unavailable", e);
        }
        return context.getDrawable(fallback);
    }

    private static boolean supportsHost(Context context) throws Exception {
        if (sSupportedVersion == null) {
            long version = context.getPackageManager().getPackageInfo(TARGET_PACKAGE, 0).getLongVersionCode();
            sSupportedVersion = Boolean.valueOf(version == TARGET_VERSION);
            if (!sSupportedVersion.booleanValue()) {
                Logx.i("VPortalPlus: unsupported host version " + version);
            }
        }
        return sSupportedVersion.booleanValue();
    }

    private static void updateActionState(Object layout, int selectedCount) throws Exception {
        Context context = (Context) Hooks.callNoArg(layout, "getContext");
        if (!FeatureSwitches.isEnabled(context, FeatureSwitches.KEY_VPORTAL)) {
            return;
        }
        if (!supportsHost(context)) {
            return;
        }
        Object panel = Hooks.callNoArg(layout, "getSharePanel");
        boolean gallery = isGalleryTab(layout);
        Object delegate = Hooks.callNoArg(panel, "getFloatDelegate");
        Object source = Hooks.getFieldOrNull(panel, delegate == null ? "f" : "Y0");
        if (!(source instanceof List) || ((List<?>) source).isEmpty()) {
            return;
        }
        List<?> menus = (List<?>) source;
        Object galleryMenu = findAction(menus, ACTION_GALLERY);
        boolean changed = false;
        if (galleryMenu != null && !gallery) {
            changed = menus.remove(galleryMenu);
            galleryMenu = null;
        }
        changed |= setMenu(panel, layout, context, galleryMenu, ACTION_GALLERY,
                "在图库中打开", gallery && selectedCount > 0);
        changed |= setMenu(panel, layout, context, findAction(menus, ACTION_FILE_MANAGER),
                ACTION_FILE_MANAGER, "在文件管理器中打开", selectedCount == 1);
        changed |= setMenu(panel, layout, context, findAction(menus, ACTION_RECYCLE),
                ACTION_RECYCLE, "删除…",
                selectedCount > 0 && context.checkSelfPermission(RECYCLE_PERMISSION) == 0);
        if (changed) {
            Hooks.callNoArg(panel, "t");
        }
    }

    private static Object findAction(List<?> menus, int action) {
        for (Object menu : menus) {
            if (actionId(menu) == action) {
                return menu;
            }
        }
        return null;
    }

    private static boolean setMenu(Object panel, Object layout, Context context, Object menu,
            int action, String title, boolean enabled) throws Exception {
        if (menu == null) {
            if (!enabled) {
                return false;
            }
            Object created = createMenu(layout, context, title, action);
            Hooks.call(panel, "m", new Class<?>[]{created.getClass()}, created);
            return true;
        }
        if (Boolean.TRUE.equals(Hooks.getFieldOrNull(menu, "e")) == enabled) {
            return false;
        }
        Hooks.call(menu, "c", new Class<?>[]{boolean.class}, Boolean.valueOf(enabled));
        return true;
    }

    private static int actionId(Object menu) {
        Object value = Hooks.getFieldOrNull(menu, "d");
        if (!(value instanceof Integer)) {
            return 0;
        }
        int action = ((Integer) value).intValue();
        return action >= ACTION_GALLERY && action <= ACTION_RECYCLE ? action : 0;
    }

    private static void handleAction(Object layout, int action) {
        Context context = (Context) Hooks.callNoArg(layout, "getContext");
        boolean gallery = isGalleryTab(layout);
        List<?> current = currentItems(layout, gallery);
        List<Object> selected = selectedItems(current, gallery);
        if (selected.isEmpty()) {
            toast(context, "请先选择文件");
            return;
        }
        Intent intent;
        if (action == ACTION_GALLERY) {
            intent = gallery ? galleryIntent(context, selected.get(0), current) : null;
        } else if (action == ACTION_FILE_MANAGER) {
            if (selected.size() != 1) {
                toast(context, "请只选择一个文件");
                return;
            }
            intent = fileManagerIntent(context, selected.get(0), gallery);
        } else {
            intent = recycleIntent(context, selected, gallery);
        }
        if (intent == null) {
            toast(context, "当前选项不支持此操作");
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
        Logx.i("VPortalPlus: opened action=" + action + " selected=" + selected.size());
        try {
            Class<?> helper = Class.forName("b4.q", false, layout.getClass().getClassLoader());
            helper.getMethod("l", Context.class).invoke(null, context);
        } catch (Throwable t) {
            Logx.w("VPortalPlus: close panel failed", t);
        }
    }

    private static Intent galleryIntent(Context context, Object first, List<?> current) {
        int id = mediaId(first);
        if (id == 0) {
            return null;
        }
        String mime = (String) Hooks.getFieldOrNull(first, "f");
        boolean video = Boolean.TRUE.equals(Hooks.getFieldOrNull(first, "h"));
        Uri collection = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        Uri uri = ContentUris.withAppendedId(collection, id);
        Intent intent = new Intent("com.vivo.gallery.ACTION_VIEW");
        intent.setPackage(GALLERY_PACKAGE);
        if (mime == null || mime.isEmpty() || "image/avif".equals(mime)) {
            mime = video ? "video/*" : "image/*";
        }
        intent.setDataAndType(uri, mime);
        intent.putExtra("view_src", "VPortal");
        intent.putExtra("local_file_custom_flag", true);
        ArrayList<Integer> ids = new ArrayList<Integer>();
        int index = -1;
        for (Object item : current) {
            int itemId = mediaId(item);
            if (itemId != 0) {
                if (item == first) {
                    index = ids.size();
                }
                ids.add(Integer.valueOf(itemId));
            }
        }
        if (index < 0 || intent.resolveActivity(context.getPackageManager()) == null) {
            return null;
        }
        intent.putIntegerArrayListExtra("local_file_custom_id_list", ids);
        intent.putExtra("local_file_custom_index", index);
        return intent;
    }

    private static Intent fileManagerIntent(Context context, Object item, boolean gallery) {
        if (!gallery) {
            return fileLocationIntent((String) Hooks.getFieldOrNull(item, "b"));
        }
        Uri uri = mediaUri(item);
        if (uri == null) {
            return null;
        }
        Intent location = fileLocationIntent(selectedMediaPath(context, uri));
        if (location != null) {
            return location;
        }
        String mime = (String) Hooks.getFieldOrNull(item, "f");
        return new Intent(Intent.ACTION_VIEW)
                .setClassName(FILE_MANAGER_PACKAGE, FILE_POSITION_ACTIVITY)
                .setDataAndType(uri, mime == null ? "*/*" : mime);
    }

    private static Intent fileLocationIntent(String path) {
        if (path == null || !path.startsWith("/") || path.endsWith("/")) {
            return null;
        }
        String parent = path.substring(0, Math.max(1, path.lastIndexOf('/')));
        Intent intent = new Intent()
                .setClassName(FILE_MANAGER_PACKAGE, FILE_MANAGER_ACTIVITY)
                .setAction("com.android.filemanager.FILE_OPEN");
        intent.putExtra("FilePathToBeOpenAfterScan", parent);
        intent.putExtra("AfterCreateFileToLocationDestFile", path);
        intent.putExtra("is_need_show_highlight", true);
        intent.putExtra("OutsideOpenDir", false);
        return intent;
    }

    private static String selectedMediaPath(Context context, Uri uri) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(uri, new String[]{"_data"}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                return cursor.getString(cursor.getColumnIndexOrThrow("_data"));
            }
        } catch (RuntimeException e) {
            Logx.w("VPortalPlus: media path unavailable", e);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static Intent recycleIntent(Context context, List<Object> items, boolean gallery) {
        if (context.checkSelfPermission(RECYCLE_PERMISSION) != 0) {
            return null;
        }
        Intent intent = new Intent(INTENT_RECYCLE);
        intent.setClassName(FILE_MANAGER_PACKAGE, RECYCLE_ACTIVITY);
        intent.putExtra("from", TARGET_PACKAGE);
        if (gallery) {
            LinkedHashSet<Integer> ids = new LinkedHashSet<Integer>();
            for (Object item : items) {
                int id = mediaId(item);
                if (id == 0 || mediaUri(item) == null) {
                    return null;
                }
                ids.add(Integer.valueOf(id));
            }
            intent.putExtra("del_is_path", false);
            intent.putIntegerArrayListExtra("del_media_ids", new ArrayList<Integer>(ids));
        } else {
            String sharedStorage = Environment.getExternalStorageDirectory().getAbsolutePath() + "/";
            LinkedHashSet<String> paths = new LinkedHashSet<String>();
            for (Object item : items) {
                String path = (String) Hooks.getFieldOrNull(item, "b");
                if (path == null || !path.startsWith(sharedStorage) || path.contains("/../")
                        || path.endsWith("/..") || path.startsWith(sharedStorage + "Android/")
                        || path.length() == sharedStorage.length()) {
                    return null;
                }
                paths.add(path);
            }
            intent.putExtra("del_is_path", true);
            intent.putStringArrayListExtra("del_paths", new ArrayList<String>(paths));
        }
        return intent;
    }

    private static List<?> currentItems(Object layout, boolean gallery) {
        Object page = gallery ? Hooks.callNoArg(layout, "getGalleryPage") : currentFileTab(layout);
        if (page == null) {
            return Collections.emptyList();
        }
        Object list = Hooks.call(page, gallery ? "l" : "h",
                new Class<?>[]{boolean.class}, Boolean.FALSE);
        return list instanceof List ? (List<?>) list : Collections.emptyList();
    }

    private static List<Object> selectedItems(List<?> current, boolean gallery) {
        String itemClass = gallery ? MEDIA_ITEM : FILE_ITEM;
        String selectedField = gallery ? "k" : "h";
        List<Object> result = new ArrayList<Object>();
        for (Object item : current) {
            if (item != null && itemClass.equals(item.getClass().getName())
                    && Boolean.TRUE.equals(Hooks.getFieldOrNull(item, selectedField))) {
                result.add(item);
            }
        }
        return result;
    }

    private static Object currentFileTab(Object layout) {
        Object filePage = Hooks.callNoArg(layout, "getFilePage");
        if (filePage == null) {
            return null;
        }
        Object tabs = Hooks.callNoArg(filePage, "getTabs");
        Object pager = Hooks.callNoArg(filePage, "getViewPager2");
        if (!(tabs instanceof List) || pager == null) {
            return null;
        }
        int index = ((Integer) Hooks.callNoArg(pager, "getCurrentItem")).intValue();
        List<?> list = (List<?>) tabs;
        if (index < 0 || index >= list.size()) {
            return null;
        }
        return list.get(index);
    }

    private static boolean isGalleryTab(Object layout) {
        return Boolean.TRUE.equals(Hooks.callNoArg(layout, "r"));
    }

    private static void toast(Context context, String text) {
        if (context != null) {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
        }
    }

    private static int mediaId(Object item) {
        if (item == null || !MEDIA_ITEM.equals(item.getClass().getName())) {
            return 0;
        }
        Object value = Hooks.getFieldOrNull(item, "b");
        long id = value instanceof Long ? ((Long) value).longValue() : 0L;
        return id > 0L && id <= Integer.MAX_VALUE ? (int) id : 0;
    }

    private static Uri mediaUri(Object item) {
        Object value = Hooks.getFieldOrNull(item, "e");
        if (!(value instanceof Uri)) {
            return null;
        }
        Uri uri = (Uri) value;
        return "content".equals(uri.getScheme()) && "media".equals(uri.getAuthority()) ? uri : null;
    }
}
