package io.github.kamaje122.calwidget;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;

/** Children side by side, continuing on the next line when the width is used up. */
final class FlowRow extends ViewGroup {

    private final int gap;

    FlowRow(Context context) {
        super(context);
        gap = CalendarDialogs.dp(context, 7);
    }

    /** Chips to pick from; {@code repaint} on the returned row shows which are picked. */
    static FlowRow choices(Context ctx, AppTheme.Palette palette, List<String> labels,
                           IntPredicate picked, IntConsumer onPick) {
        FlowRow row = new FlowRow(ctx);
        for (int i = 0; i < labels.size(); i++) {
            final int index = i;
            TextView chip = CalendarDialogs.makeChipButton(ctx, labels.get(i), palette.textPrimary, palette.chipBg, 14f);
            chip.setPadding(CalendarDialogs.dp(ctx, 13), 0, CalendarDialogs.dp(ctx, 13), 0);
            chip.setMinHeight(CalendarDialogs.dp(ctx, 40));
            chip.setMinWidth(CalendarDialogs.dp(ctx, 40));
            chip.setOnClickListener(v -> {
                onPick.accept(index);
                row.repaint(palette, picked);
            });
            row.addView(chip);
        }
        row.repaint(palette, picked);
        return row;
    }

    void repaint(AppTheme.Palette palette, IntPredicate picked) {
        for (int i = 0; i < getChildCount(); i++) {
            TextView chip = (TextView) getChildAt(i);
            boolean on = picked.test(i);
            chip.setSelected(on);
            chip.setTextColor(on ? palette.todayText : palette.textPrimary);
            chip.setBackground(CalendarDialogs.roundedBg(on ? palette.todayFill : palette.chipBg,
                    CalendarDialogs.dp(getContext(), 10)));
        }
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int max = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
                ? Integer.MAX_VALUE : MeasureSpec.getSize(widthSpec);
        int used = place(max, false);
        setMeasuredDimension(max == Integer.MAX_VALUE ? used : max, lastHeight);
    }

    private int lastHeight;

    private int place(int max, boolean layout) {
        int x = 0;
        int y = 0;
        int line = 0;
        int widest = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            if (c.getVisibility() == GONE) continue;
            if (!layout) {
                c.measure(max == Integer.MAX_VALUE ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                                : MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            }
            int w = c.getMeasuredWidth();
            if (x > 0 && x + w > max) {
                x = 0;
                y += line + gap;
                line = 0;
            }
            if (layout) c.layout(x, y, x + w, y + c.getMeasuredHeight());
            x += w + gap;
            widest = Math.max(widest, x - gap);
            line = Math.max(line, c.getMeasuredHeight());
        }
        lastHeight = y + line;
        return widest;
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        place(r - l, true);
    }
}
