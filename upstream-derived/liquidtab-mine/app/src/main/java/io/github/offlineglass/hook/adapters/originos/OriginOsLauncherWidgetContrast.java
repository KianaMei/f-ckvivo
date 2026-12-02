package io.github.offlineglass.hook.adapters.originos;

import java.util.function.Function;
import java.util.function.Predicate;

/** Identifies the owner of a native widget plate inside a BBKLauncher2 workspace. */
final class OriginOsLauncherWidgetContrast {
    private static final int MAX_ANCESTORS = 24;
    private static final String LAUNCHER = "com.bbk.launcher2.";

    enum Kind { OTHER, WIDGET_HOST, CLEAN_WIDGET_PLATE, WORKSPACE, EXCLUDED }

    private OriginOsLauncherWidgetContrast() {}

    // LiquidVivo 7a2f934: Os7HomeGlass.kt:69-72, 125-168 (hosts and plate ownership),
    // Os7PanelGlass.kt:527-544 (app-widget host/template ID), Os7NativeGlassRim.kt:603-618 (clean card).
    // https://github.com/Sleep-jay/LiquidVivo/tree/7a2f934c28c4bf0cf9e9a8b2febff3fff707a0fe/open-source/originos-effects/src/main/java/com/LiquidVivo/xposed/hooks
    static Kind classifyName(String name) {
        return switch (name) {
            case LAUNCHER + "widget.quickcard.LauncherCardHostRootView",
                    LAUNCHER + "widget.LauncherAppWidgetView",
                    LAUNCHER + "widget.LauncherAppWidgetViewMain" -> Kind.WIDGET_HOST;
            case "com.vivo.cleanwidget.view.CleanWidgetRootLayout" -> Kind.CLEAN_WIDGET_PLATE;
            // Verified workspace anchor in vivo-workbench LauncherHomeReturnHooks.
            case LAUNCHER + "ui.Workspace" -> Kind.WORKSPACE;
            default -> isExcluded(name) ? Kind.EXCLUDED : Kind.OTHER;
        };
    }

    static Kind classifyClass(Class<?> type) {
        for (Class<?> cls = type; cls != null; cls = cls.getSuperclass()) {
            Kind kind = classifyName(cls.getName());
            if (kind != Kind.OTHER) return kind;
        }
        return Kind.OTHER;
    }

    private static boolean isExcluded(String name) {
        return name.startsWith(LAUNCHER + "ui.hotseat.")
                || name.startsWith(LAUNCHER + "folder.")
                || name.startsWith(LAUNCHER + "ui.folder.")
                || name.startsWith(LAUNCHER + "ui.originfolder.")
                || name.startsWith(LAUNCHER + "ui.allapps.")
                || name.startsWith(LAUNCHER + "launcherBasic.popup.")
                || name.startsWith(LAUNCHER + "ui.dragndrop.");
    }

    static boolean isVendorTemplateId(String resourceName) {
        return resourceName != null && resourceName.endsWith(":id/template_background")
                && (resourceName.startsWith("com.vivo.") || resourceName.startsWith("com.bbk."));
    }

    static <V> boolean matches(V view, Function<V, V> parent, Function<V, Kind> classify,
            Predicate<V> isTemplatePlate) {
        if (view == null) return false;
        Kind kind = classify.apply(view);
        if (kind == Kind.EXCLUDED || kind == Kind.WORKSPACE) return false;
        boolean hasWidgetHost = kind == Kind.WIDGET_HOST;
        if (!hasWidgetHost && kind != Kind.CLEAN_WIDGET_PLATE && !isTemplatePlate.test(view)) return false;

        V ancestor = parent.apply(view);
        for (int depth = 0; ancestor != null && depth < MAX_ANCESTORS; depth++) {
            Kind role = classify.apply(ancestor);
            if (role == Kind.EXCLUDED) return false;
            if (role == Kind.WORKSPACE) return hasWidgetHost;
            if (role == Kind.WIDGET_HOST) hasWidgetHost = true;
            ancestor = parent.apply(ancestor);
        }
        return false;
    }

    static float opacity(boolean enabled, boolean widgetGlassEnabled, float requested) {
        return enabled && widgetGlassEnabled
                ? OriginOsGlassMath.clamp(requested, 0f, 0.6f, 0f) : 0f;
    }
}
