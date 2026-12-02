package io.github.offlineglass.hook.adapters.originos;

/** Host JVM checks for the Launcher widget dark-plate allowlist and opacity gates. */
public final class verify_originos_launcher_widget_contrast {
    private static final String WORKSPACE = "com.bbk.launcher2.ui.Workspace";
    private static final String QUICK_CARD = "com.bbk.launcher2.widget.quickcard.LauncherCardHostRootView";
    private static final String APP_WIDGET = "com.bbk.launcher2.widget.LauncherAppWidgetView";
    private static final String CLEAN_CARD = "com.vivo.cleanwidget.view.CleanWidgetRootLayout";
    private static final String CONTAINER = "android.widget.FrameLayout";
    private static final String TEMPLATE = "com.vivo.widget.calendar:id/template_background";

    private record Node(String type, String resourceName, Node parent) {}

    private static Node node(String type, Node parent) {
        return new Node(type, null, parent);
    }

    private static Node plate(String resourceName, Node parent) {
        return new Node(CONTAINER, resourceName, parent);
    }

    private static void check(Node node, boolean expected, String label) {
        boolean actual = OriginOsLauncherWidgetContrast.matches(
                node,
                Node::parent,
                view -> OriginOsLauncherWidgetContrast.classifyName(view.type()),
                view -> OriginOsLauncherWidgetContrast.isVendorTemplateId(view.resourceName()));
        if (actual != expected) throw new AssertionError(label + " expected=" + expected + " actual=" + actual);
    }

    private static void checkOpacity(boolean enabled, boolean widgetGlass, float requested, float expected) {
        float actual = OriginOsLauncherWidgetContrast.opacity(enabled, widgetGlass, requested);
        if (Float.compare(actual, expected) != 0) {
            throw new AssertionError("opacity for " + enabled + "/" + widgetGlass + "/" + requested
                    + " expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        Node workspace = node(WORKSPACE, null);
        Node page = node(CONTAINER, workspace);
        Node quickCard = node(QUICK_CARD, page);
        Node appWidget = node(APP_WIDGET, page);
        Node widgetContent = node(CONTAINER, appWidget);

        check(quickCard, true, "Quick Card host on a workspace page");
        check(appWidget, true, "AppWidget host on a workspace page");
        check(node(APP_WIDGET + "Main", page), true, "Native LauncherAppWidgetViewMain host");
        check(node(CLEAN_CARD, quickCard), true, "Native clean card plate under a Quick Card host");
        check(plate(TEMPLATE, widgetContent), true, "Vendor template plate inside the workspace widget");
        check(plate("com.bbk.launcher2:id/template_background", quickCard), true, "Launcher template plate");

        check(node(APP_WIDGET, null), false, "Detached host");
        check(node(APP_WIDGET, node(CONTAINER, null)), false, "Host in an off-workspace widget preview");
        check(node(APP_WIDGET + "Preview", page), false, "Similar class name outside the allowlist");
        check(node("android.appwidget.AppWidgetHostView", page), false, "Generic AppWidget host");
        check(node(CLEAN_CARD, page), false, "Clean plate without a widget ancestor");
        check(plate(TEMPLATE, page), false, "Vendor template name without a widget ancestor");
        check(plate(TEMPLATE, node("android.appwidget.AppWidgetHostView", page)), false,
                "Generic widget host does not confer vendor template ownership");
        check(plate("example.widget:id/template_background", appWidget), false, "Third-party template ID");
        check(plate("com.vivo.widget.calendar:drawable/template_background", appWidget), false, "Resource is not an ID");
        check(plate("com.vivo.widget.calendar:id/template_background_button", appWidget), false, "ID partial match");
        check(node("android.widget.TextView", appWidget), false, "Widget foreground");
        check(node("android.widget.FrameLayout", appWidget), false, "Unverified widget child");
        check(workspace, false, "Workspace itself");
        check(null, false, "Missing view");

        for (String protectedType : new String[]{
                "com.bbk.launcher2.ui.hotseat.NinePatchInsideBlurView",
                "com.bbk.launcher2.folder.OriginFolderMain",
                "com.bbk.launcher2.ui.originfolder.OriginFolderIconBlurView",
                "com.bbk.launcher2.ui.allapps.DrawerBlurView",
                "com.bbk.launcher2.launcherBasic.popup.PopupFusionLayout",
                "com.bbk.launcher2.launcherBasic.popup.PopupBgBlurView",
                "com.bbk.launcher2.ui.dragndrop.j"}) {
            check(new Node(protectedType, TEMPLATE, appWidget), false, "Protected plate " + protectedType);
            check(node(APP_WIDGET, node(protectedType, workspace)), false, "Protected ancestor " + protectedType);
        }

        checkOpacity(true, true, 0f, 0f);
        checkOpacity(true, true, 0.35f, 0.35f);
        checkOpacity(true, true, 1f, 0.6f);
        checkOpacity(true, true, -0.1f, 0f);
        checkOpacity(true, true, Float.NaN, 0f);
        checkOpacity(true, true, Float.POSITIVE_INFINITY, 0f);
        checkOpacity(false, true, 0.35f, 0f);
        checkOpacity(true, false, 0.35f, 0f);

        System.out.println("OriginOS Launcher widget contrast: PASS");
    }
}
