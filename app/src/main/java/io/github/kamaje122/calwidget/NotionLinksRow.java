package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The relation columns in the event editor: chips of linked pages, and a button to link more. */
final class NotionLinksRow {

    private static final int SHOWN = 8;

    /** What the rest of the editor offers for the event being edited. */
    interface Host {
        void onLinksChanged();
        /** Saved in Notion. */
        void onLinksSaved(NotionLinks.Field f, Set<String> added, Set<String> removed);
        MessageDialog.Details details();
        CalendarDialogs.Callbacks callbacks();
    }

    final LinearLayout view;
    private final Activity activity;
    private final AppTheme.Palette palette;
    private final boolean readOnly;
    private final Host host;
    private final TextView label;
    private final LinearLayout rows;
    private String sourceKey = "";
    private String pageId = "";
    private NotionLinks.Loaded loaded = new NotionLinks.Loaded();
    private boolean expanded;
    private String state = "";
    private int round;
    /** The page this event is a copy of, when it goes into the same database. */
    private String template = "";
    /** Columns that were changed here, for an event that is not in Notion yet. */
    private final Set<String> touched = new HashSet<>();
    /** Links of the event this one is a copy of. */
    private final List<NotionLinks.Field> wanted = new ArrayList<>();

    NotionLinksRow(Activity activity, AppTheme.Palette palette, boolean readOnly, Host host) {
        this.activity = activity;
        this.palette = palette;
        this.readOnly = readOnly;
        this.host = host;
        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        label = RepeatDialog.text(activity, palette, 12.5f, false);
        view.addView(label);
        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        view.addView(rows);
    }

    /** @param page empty for an event that is still being written */
    void show(String source, String page) {
        show(source, page, "");
    }

    /** @param copyOf a page of the same database whose links the new event begins with, or "" */
    void show(String source, String page, String copyOf) {
        if (source.equals(sourceKey) && page.equals(pageId) && copyOf.equals(template)) return;
        sourceKey = source;
        pageId = page;
        template = copyOf;
        touched.clear();
        loaded = new NotionLinks.Loaded();
        final int mine = ++round;
        draw();
        if (source.isEmpty()) return;
        NotionLinks.load(activity, source, page.isEmpty() ? copyOf : page, result -> {
            if (mine != round || activity.isDestroyed()) return;
            // Names that arrive late must not undo a choice made meanwhile.
            boolean first = loaded.fields.isEmpty();
            for (NotionLinks.Field f : result.fields) {
                NotionLinks.Field old = field(f.prop);
                if (old == null || first) continue;
                for (NotionLinks.Page fresh : f.linked) {
                    for (int i = 0; i < old.linked.size(); i++) {
                        if (same(old.linked.get(i).id, fresh.id)) old.linked.set(i, fresh);
                    }
                }
                f.linked.clear();
                f.linked.addAll(old.linked);
            }
            loaded = result;
            for (NotionLinks.Field w : pageId.isEmpty() && template.isEmpty() && first ? wanted : new ArrayList<NotionLinks.Field>()) {
                NotionLinks.Field f = field(w.prop);
                if (f != null && f.target.equals(w.target) && f.linked.isEmpty()) f.linked.addAll(w.linked);
            }
            draw();
            host.onLinksChanged();
        });
    }

    void prefill(List<NotionLinks.Field> fields) {
        wanted.addAll(fields);
    }

    List<NotionLinks.Field> fields() {
        return loaded.fields;
    }

    /** Something was picked for an event that is not in Notion yet. */
    boolean changed() {
        for (NotionLinks.Field f : loaded.fields) {
            if (!f.linked.isEmpty()) return true;
        }
        return false;
    }

    private NotionLinks.Field field(String prop) {
        for (NotionLinks.Field f : loaded.fields) {
            if (f.prop.equals(prop)) return f;
        }
        return null;
    }

    private static boolean same(String a, String b) {
        return NotionManager.normalizeUuid(a).equals(NotionManager.normalizeUuid(b));
    }

    /** Name of the event's travel time column, or "". */
    String travelProp() {
        return loaded.travelProp;
    }

    /** The linked customers, students and so on. */
    List<NotionLinks.Page> people() {
        List<NotionLinks.Page> out = new ArrayList<>();
        for (NotionLinks.Field f : loaded.fields) {
            if (f.people) out.addAll(f.linked);
        }
        return out;
    }

    /** The links to write together with a new page; null when nothing was picked. A copy has the others already. */
    JSONObject picked() {
        JSONObject out = new JSONObject();
        try {
            for (NotionLinks.Field f : loaded.fields) {
                if (template.isEmpty() ? !f.linked.isEmpty() : touched.contains(f.prop)) out.put(f.prop, NotionLinks.value(ids(f)));
            }
        } catch (JSONException e) {
            return null;
        }
        return out.length() == 0 ? null : out;
    }

    private static List<String> ids(NotionLinks.Field f) {
        List<String> ids = new ArrayList<>();
        for (NotionLinks.Page p : f.linked) ids.add(p.id);
        return ids;
    }

    private void draw() {
        rows.removeAllViews();
        int hidden = 0;
        for (NotionLinks.Field f : loaded.fields) {
            if (!f.people && f.linked.isEmpty() && !expanded) {
                hidden++;
                continue;
            }
            if (readOnly && f.linked.isEmpty()) continue;
            TextView name = RepeatDialog.text(activity, palette, 14f, true);
            name.setText(f.prop);
            rows.addView(name, RepeatDialog.margins(activity, 8));
            FlowRow chips = new FlowRow(activity);
            for (NotionLinks.Page p : f.linked.subList(0, Math.min(SHOWN, f.linked.size()))) {
                chips.addView(chip((birthdayMonth(p) ? "🎂 " : "") + p.shownTitle(), palette.textPrimary,
                        () -> ClientDialog.show(activity, palette, sourceKey, f, p, host)));
            }
            if (f.linked.size() > SHOWN) {
                chips.addView(chip("還有 " + (f.linked.size() - SHOWN) + " 筆", palette.textSecondary, () -> pick(f)));
            }
            if (!readOnly) chips.addView(chip("＋ 連結", palette.selectedStroke, () -> pick(f)));
            rows.addView(chips, RepeatDialog.margins(activity, 6));
        }
        if ((hidden > 0 || !loaded.closed.isEmpty()) && !readOnly) {
            FlowRow more = new FlowRow(activity);
            if (hidden > 0) {
                more.addView(chip("其他關聯欄位 " + hidden + " 個 ▾", palette.textSecondary, () -> {
                    expanded = true;
                    draw();
                }));
            }
            if (!loaded.closed.isEmpty()) {
                more.addView(chip(loaded.closed.size() + " 個欄位還沒授權", palette.textSecondary, () ->
                        CalendarDialogs.showError(activity, "這些欄位連到的資料庫還沒授權",
                                "「" + String.join("」「", loaded.closed) + "」\n\n"
                                        + "到 Notion 打開它連到的那個資料庫 → 右上角「⋯」→「連線（Connections）」"
                                        + "→ 選你給這個 App 用的整合，再回來重開這筆行程。")));
            }
            rows.addView(more, RepeatDialog.margins(activity, 8));
        }
        label.setText("Notion 關聯" + (!state.isEmpty() ? " · " + state
                : pageId.isEmpty() ? " · 儲存時一起寫入" : " · 選了立刻儲存"));
        View row = (View) view.getParent();
        (row == null ? view : row).setVisibility(rows.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private boolean birthdayMonth(NotionLinks.Page p) {
        LocalDate b = NotionLinks.birthday(p);
        return b != null && b.getMonthValue() == host.details().date.getMonthValue();
    }

    private TextView chip(String text, int color, Runnable onTap) {
        TextView chip = CalendarDialogs.makeChipButton(activity, text, color, palette.chipBg, 14f);
        chip.setPadding(CalendarDialogs.dp(activity, 13), 0, CalendarDialogs.dp(activity, 13), 0);
        chip.setMinHeight(CalendarDialogs.dp(activity, 40));
        chip.setMaxLines(1);
        chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.setOnClickListener(v -> onTap.run());
        return chip;
    }

    private void pick(NotionLinks.Field f) {
        PagePicker.show(activity, palette, f, chosen -> {
            Set<String> before = new HashSet<>();
            for (String id : ids(f)) before.add(NotionManager.normalizeUuid(id));
            Set<String> after = new HashSet<>();
            for (NotionLinks.Page p : chosen) after.add(NotionManager.normalizeUuid(p.id));
            Set<String> add = new HashSet<>(after);
            add.removeAll(before);
            before.removeAll(after);
            if (add.isEmpty() && before.isEmpty()) return;
            List<NotionLinks.Page> old = new ArrayList<>(f.linked);
            f.linked.clear();
            f.linked.addAll(chosen);
            touched.add(f.prop);
            state = pageId.isEmpty() ? "" : "正在存到 Notion…";
            draw();
            host.onLinksChanged();
            if (pageId.isEmpty()) return;
            NotionLinks.change(activity, sourceKey, pageId, f, add, before, new NotionManager.MutationCallback() {
                @Override
                public void onSuccess() {
                    state = "✓ 已存到 Notion";
                    draw();
                    host.onLinksSaved(f, add, before);
                    host.callbacks().onEventsMutated();
                }

                @Override
                public void onError(String message) {
                    f.linked.clear();
                    f.linked.addAll(old);
                    state = "";
                    draw();
                    host.onLinksChanged();
                    if (!activity.isDestroyed()) {
                        CalendarDialogs.showError(activity, "「" + f.prop + "」沒有存進去", message);
                    }
                }
            });
        });
    }
}
