package io.github.kamaje122.calwidget;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** The photos and files of an event in its editor. */
final class AttachmentsRow {

    private static final int THUMB_DP = 76;

    final LinearLayout view;
    private final Activity activity;
    private final AppTheme.Palette palette;
    private final String key;
    private final String pageId;
    private final Runnable listener = this::draw;

    AttachmentsRow(Activity activity, AppTheme.Palette palette, String key, String pageId) {
        this.activity = activity;
        this.palette = palette;
        this.key = key;
        this.pageId = pageId;
        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        view.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(android.view.View v) {
                Attachments.onChange = listener;
                draw();
            }

            @Override
            public void onViewDetachedFromWindow(android.view.View v) {
                if (Attachments.onChange == listener) Attachments.onChange = null;
            }
        });
        draw();
    }

    private boolean toNotion() {
        return !pageId.isEmpty() && Features.on(activity, Features.FILES_TO_NOTION);
    }

    private void draw() {
        view.removeAllViews();
        List<Attachments.Item> items = Attachments.load(activity, key);
        if (!items.isEmpty()) {
            LinearLayout strip = new LinearLayout(activity);
            for (Attachments.Item item : items) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        CalendarDialogs.dp(activity, THUMB_DP), ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMarginEnd(CalendarDialogs.dp(activity, 8));
                strip.addView(cell(item), lp);
            }
            HorizontalScrollView scroll = new HorizontalScrollView(activity);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.addView(strip);
            view.addView(scroll, RepeatDialog.margins(activity, 6));
        }
        TextView add = RepeatDialog.text(activity, palette, 15f, false);
        add.setText(items.isEmpty() ? "加照片或檔案" : "＋ 加照片或檔案");
        if (!items.isEmpty()) add.setTextColor(palette.selectedStroke);
        add.setPadding(0, CalendarDialogs.dp(activity, 9), 0, CalendarDialogs.dp(activity, 9));
        add.setOnClickListener(v -> new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(toNotion() ? "加到行程和 Notion 頁面" : "加到這個行程（存在手機裡）")
                .setItems(new String[]{"拍照", "選照片", "選檔案（PDF、錄音…）"}, (d, i) -> AttachActivity.start(activity,
                        new String[]{AttachActivity.CAMERA, AttachActivity.PHOTOS, AttachActivity.FILES}[i],
                        key, toNotion() ? pageId : ""))
                .show());
        view.addView(add);
    }

    private LinearLayout cell(Attachments.Item item) {
        int size = CalendarDialogs.dp(activity, THUMB_DP);
        LinearLayout cell = new LinearLayout(activity);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setContentDescription(item.name);
        if (item.isImage()) {
            ImageView image = new ImageView(activity);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackground(CalendarDialogs.roundedBg(palette.chipBg, CalendarDialogs.dp(activity, 10)));
            image.setClipToOutline(true);
            cell.addView(image, new LinearLayout.LayoutParams(size, size));
            new Thread(() -> {
                try {
                    Bitmap b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(Attachments.file(activity, item)),
                            (decoder, info, src) -> {
                                float k = size / (float) Math.min(info.getSize().getWidth(), info.getSize().getHeight());
                                if (k < 1f) {
                                    decoder.setTargetSize(Math.max(1, Math.round(info.getSize().getWidth() * k)),
                                            Math.max(1, Math.round(info.getSize().getHeight() * k)));
                                }
                            });
                    activity.runOnUiThread(() -> image.setImageBitmap(b));
                } catch (java.io.IOException | RuntimeException ignored) {
                }
            }, "km-thumb").start();
        } else {
            TextView name = RepeatDialog.text(activity, palette, 12f, true);
            name.setText(item.name);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(4);
            int pad = CalendarDialogs.dp(activity, 5);
            name.setPadding(pad, pad, pad, pad);
            name.setBackground(CalendarDialogs.roundedBg(palette.chipBg, CalendarDialogs.dp(activity, 10)));
            cell.addView(name, new LinearLayout.LayoutParams(size, size));
        }
        if (item.state != Attachments.LOCAL) {
            TextView state = RepeatDialog.text(activity, palette, 11f, false);
            state.setText(item.state == Attachments.UPLOADING ? "上傳中…"
                    : item.state == Attachments.IN_NOTION ? "✓ Notion" : "沒傳上去");
            if (item.state == Attachments.FAILED) state.setTextColor(AppTheme.warningText(palette));
            state.setGravity(Gravity.CENTER);
            cell.addView(state);
        }
        cell.setOnClickListener(v -> menu(item));
        return cell;
    }

    private void menu(Attachments.Item item) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("打開");
        actions.add(() -> Phones.start(activity, Attachments.viewIntent(activity, item), "沒有 App 可以打開這種檔案"));
        labels.add("分享");
        actions.add(() -> Phones.start(activity, Attachments.shareIntent(activity, item), "找不到可以分享的 App"));
        if (!pageId.isEmpty() && item.state != Attachments.IN_NOTION) {
            labels.add(item.state == Attachments.FAILED ? "再傳一次到 Notion" : "放進 Notion 頁面");
            actions.add(() -> Attachments.upload(activity, key, item, pageId));
        }
        labels.add("刪除");
        actions.add(() -> new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle("刪除「" + item.name + "」？")
                .setMessage(item.state == Attachments.IN_NOTION
                        ? "只會從手機刪除，已經放進 Notion 頁面的那一份會留著。" : "刪除後無法復原。")
                .setPositiveButton("刪除", (d, w) -> Attachments.remove(activity, key, item))
                .setNegativeButton("取消", null)
                .show());
        new AlertDialog.Builder(activity, AppTheme.dialogTheme(activity))
                .setTitle(item.state == Attachments.FAILED && !Attachments.lastError.isEmpty()
                        ? "沒傳上去：" + Attachments.lastError : item.name)
                .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .show();
    }
}
