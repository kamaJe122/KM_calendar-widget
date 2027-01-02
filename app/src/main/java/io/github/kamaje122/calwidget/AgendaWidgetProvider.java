package io.github.kamaje122.calwidget;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;

/**
 * Standalone Agenda-Only Desktop & Lock-Screen Widget ("純行程清單"):
 * - Displays ONLY the right-side agenda list + top-right '+' button (no left mini month grid),
 *   retaining travel times, Notion status icons, tentative bars, and WidgetExtras.
 * - Shares {@link CalendarWidgetProvider}'s storage & rendering pipeline, defaulting to
 *   agenda-only mode and 14-day lookahead.
 */
public class AgendaWidgetProvider extends CalendarWidgetProvider {

    public static final int PROFILE_AGENDA_DEFAULT = -3;

    public static int[] getActiveWidgetIds(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr == null) return new int[0];
        ComponentName cn = new ComponentName(context, AgendaWidgetProvider.class);
        int[] ids = mgr.getAppWidgetIds(cn);
        return ids != null ? ids : new int[0];
    }

    public static boolean isAgendaProviderWidget(Context context, int profileId) {
        if (profileId == PROFILE_AGENDA_DEFAULT) return true;
        if (profileId <= 0) return false;
        for (int id : getActiveWidgetIds(context)) {
            if (id == profileId) return true;
        }
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr != null && mgr.getAppWidgetInfo(profileId) != null
                && mgr.getAppWidgetInfo(profileId).provider != null) {
            return AgendaWidgetProvider.class.getName()
                    .equals(mgr.getAppWidgetInfo(profileId).provider.getClassName());
        }
        return isMarkedAsAgendaProvider(context, profileId);
    }
}
