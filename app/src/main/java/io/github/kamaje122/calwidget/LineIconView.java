package io.github.kamaje122.calwidget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/** Single-weight line icons (24-unit grid) used instead of emoji. */
final class LineIconView extends View {
    static final int NONE = -1;
    static final int CLOCK = 0;
    static final int CALENDAR = 1;
    static final int PIN = 2;
    static final int NOTE = 3;
    static final int TAG = 4;
    static final int LINK = 5;
    static final int BELL = 6;
    static final int TRASH = 7;
    static final int SHARE = 8;
    static final int COPY = 9;
    static final int ALARM = 10;
    static final int CLIP = 11;
    static final int PERSON = 12;
    static final int MONEY = 13;
    static final int MIC = 14;
    static final int REPEAT = 15;
    static final int SHIFTS = 16;
    static final int TIMER = 17;
    static final int ROUTE = 18;
    static final int GAP = 19;
    static final int BARS = 20;
    static final int IN_OUT = 21;
    static final int ADD_ICON = 22;
    static final int CAR = 23;
    static final int SCOOTER = 24;
    static final int TRANSIT = 25;
    static final int WALK = 26;
    static final int PENCIL = 27;
    static final int CHECK = 28;
    static final int NEXT = 29;
    /** A clock that is crossed out: the time is not settled. */
    static final int HOLD = 30;

    private final float scale;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Path path;

    LineIconView(Context context, int icon, int color) {
        this(context, icon, color, 1f);
    }

    LineIconView(Context context, int icon, int color, float scale) {
        super(context);
        this.scale = scale;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.6f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        look(icon, color);
    }

    /** Shows another icon, or the same one in another color. */
    void look(int icon, int color) {
        path = shape(icon);
        paint.setColor(color);
        invalidate();
    }

    LineIconView bold() {
        paint.setStrokeWidth(2.2f);
        return this;
    }

    /** The lines of an icon, on the 24-unit grid. */
    static Path shape(int icon) {
        Path path = new Path();
        switch (icon) {
            case CLOCK:
                path.addCircle(12f, 12f, 8f, Path.Direction.CW);
                line(path, 12f, 7.5f, 12f, 12f, 15f, 13.8f);
                break;
            case CALENDAR:
                path.addRoundRect(4f, 5.5f, 20f, 20f, 2.5f, 2.5f, Path.Direction.CW);
                line(path, 4f, 10f, 20f, 10f);
                line(path, 8.5f, 3.5f, 8.5f, 7f);
                line(path, 15.5f, 3.5f, 15.5f, 7f);
                break;
            case PIN:
                path.moveTo(12f, 21f);
                path.cubicTo(8f, 16.5f, 5.5f, 13.5f, 5.5f, 10f);
                path.cubicTo(5.5f, 1.5f, 18.5f, 1.5f, 18.5f, 10f);
                path.cubicTo(18.5f, 13.5f, 16f, 16.5f, 12f, 21f);
                path.close();
                path.addCircle(12f, 10f, 2.4f, Path.Direction.CW);
                break;
            case NOTE:
                line(path, 5f, 6f, 19f, 6f);
                line(path, 5f, 10f, 19f, 10f);
                line(path, 5f, 14f, 19f, 14f);
                line(path, 5f, 18f, 13f, 18f);
                break;
            case TAG:
                line(path, 4f, 4.5f, 11.5f, 4.5f, 20f, 13f, 13f, 20f, 4f, 11.5f);
                path.close();
                path.addCircle(8f, 8.5f, 1.1f, Path.Direction.CW);
                break;
            case LINK:
                line(path, 10f, 5.5f, 5f, 5.5f, 5f, 19f, 18.5f, 19f, 18.5f, 14f);
                line(path, 13.5f, 5f, 19f, 5f, 19f, 10.5f);
                line(path, 19f, 5f, 11.5f, 12.5f);
                break;
            case CLIP:
                line(path, 18.5f, 11f, 11.5f, 18f);
                path.cubicTo(8f, 21.5f, 2.5f, 16f, 6f, 12.5f);
                line(path, 6f, 12.5f, 13f, 5.5f);
                path.cubicTo(15.5f, 3f, 19.5f, 7f, 17f, 9.5f);
                line(path, 17f, 9.5f, 10.2f, 16.3f);
                path.cubicTo(8.8f, 17.7f, 6.8f, 15.7f, 8.2f, 14.3f);
                line(path, 8.2f, 14.3f, 14.5f, 8f);
                break;
            case PERSON:
                path.addCircle(12f, 8f, 3.8f, Path.Direction.CW);
                path.moveTo(4.5f, 20f);
                path.cubicTo(5f, 12.5f, 19f, 12.5f, 19.5f, 20f);
                break;
            case MONEY:
                path.addCircle(12f, 12f, 8.5f, Path.Direction.CW);
                path.moveTo(14.8f, 9.6f);
                path.cubicTo(14f, 7.6f, 9.4f, 7.7f, 9.4f, 10f);
                path.cubicTo(9.4f, 12.6f, 14.8f, 11.4f, 14.8f, 14f);
                path.cubicTo(14.8f, 16.4f, 10f, 16.4f, 9.2f, 14.4f);
                line(path, 12f, 6.4f, 12f, 17.6f);
                break;
            case BELL:
                path.moveTo(5f, 17f);
                path.cubicTo(7f, 15f, 6.8f, 13f, 6.8f, 10f);
                path.cubicTo(6.8f, 3f, 17.2f, 3f, 17.2f, 10f);
                path.cubicTo(17.2f, 13f, 17f, 15f, 19f, 17f);
                path.close();
                line(path, 10f, 20f, 14f, 20f);
                break;
            case TRASH:
                line(path, 5f, 7f, 19f, 7f);
                line(path, 9f, 7f, 9.5f, 4.5f, 14.5f, 4.5f, 15f, 7f);
                line(path, 6.5f, 7f, 7.3f, 19.5f, 16.7f, 19.5f, 17.5f, 7f);
                line(path, 10.3f, 10.5f, 10.5f, 16f);
                line(path, 13.7f, 10.5f, 13.5f, 16f);
                break;
            case SHARE:
                path.addCircle(17.5f, 5.5f, 2.5f, Path.Direction.CW);
                path.addCircle(6.5f, 12f, 2.5f, Path.Direction.CW);
                path.addCircle(17.5f, 18.5f, 2.5f, Path.Direction.CW);
                line(path, 8.7f, 10.7f, 15.3f, 6.8f);
                line(path, 8.7f, 13.3f, 15.3f, 17.2f);
                break;
            case COPY:
                path.addRoundRect(8.5f, 8.5f, 20f, 20f, 2f, 2f, Path.Direction.CW);
                line(path, 5.5f, 15.5f, 4f, 15.5f, 4f, 4f, 15.5f, 4f, 15.5f, 5.5f);
                break;
            case ALARM:
                path.addCircle(12f, 13f, 7f, Path.Direction.CW);
                line(path, 12f, 9f, 12f, 13f, 14.6f, 14.8f);
                line(path, 3.8f, 7.2f, 7f, 4.2f);
                line(path, 17f, 4.2f, 20.2f, 7.2f);
                line(path, 7.2f, 18.2f, 5.6f, 20.2f);
                line(path, 16.8f, 18.2f, 18.4f, 20.2f);
                break;
            case MIC:
                path.addRoundRect(9.2f, 3.5f, 14.8f, 14.1f, 2.8f, 2.8f, Path.Direction.CW);
                path.addArc(6f, 5.3f, 18f, 17.3f, 0f, 180f);
                line(path, 12f, 17.3f, 12f, 20.5f);
                line(path, 9f, 20.5f, 15f, 20.5f);
                break;
            case REPEAT:
                line(path, 5f, 11.5f, 5f, 9.5f, 7.5f, 7f, 18.5f, 7f);
                line(path, 16f, 4.2f, 18.8f, 7f, 16f, 9.8f);
                line(path, 19f, 12.5f, 19f, 14.5f, 16.5f, 17f, 5.5f, 17f);
                line(path, 8f, 14.2f, 5.2f, 17f, 8f, 19.8f);
                break;
            case SHIFTS:
                path.addRoundRect(4f, 5.5f, 20f, 20f, 2.5f, 2.5f, Path.Direction.CW);
                line(path, 8.5f, 3.5f, 8.5f, 7f);
                line(path, 15.5f, 3.5f, 15.5f, 7f);
                line(path, 7.8f, 12f, 10.4f, 12f);
                line(path, 13.6f, 12f, 16.2f, 12f);
                line(path, 7.8f, 16f, 10.4f, 16f);
                line(path, 13.6f, 16f, 16.2f, 16f);
                break;
            case TIMER:
                path.addCircle(12f, 13.5f, 7f, Path.Direction.CW);
                line(path, 12f, 9.8f, 12f, 13.5f);
                line(path, 9.6f, 3.6f, 14.4f, 3.6f);
                line(path, 12f, 3.6f, 12f, 6.5f);
                line(path, 17.8f, 7.4f, 19.2f, 6f);
                break;
            case ROUTE:
                path.addCircle(6f, 18f, 2.3f, Path.Direction.CW);
                path.addCircle(18f, 6f, 2.3f, Path.Direction.CW);
                line(path, 8.3f, 18f, 15.5f, 18f);
                path.cubicTo(19.5f, 18f, 19.5f, 12f, 15.5f, 12f);
                path.lineTo(8.5f, 12f);
                path.cubicTo(4.5f, 12f, 4.5f, 6f, 8.5f, 6f);
                path.lineTo(15.7f, 6f);
                break;
            case GAP:
                path.addRoundRect(4f, 3.5f, 20f, 7.5f, 1.5f, 1.5f, Path.Direction.CW);
                path.addRoundRect(4f, 16.5f, 20f, 20.5f, 1.5f, 1.5f, Path.Direction.CW);
                line(path, 12f, 10f, 12f, 14f);
                line(path, 10f, 12f, 14f, 12f);
                break;
            case BARS:
                line(path, 4.5f, 20f, 19.5f, 20f);
                line(path, 7.5f, 16.3f, 7.5f, 12.5f);
                line(path, 12f, 16.3f, 12f, 5f);
                line(path, 16.5f, 16.3f, 16.5f, 9f);
                break;
            case IN_OUT:
                line(path, 8f, 4.5f, 8f, 19f);
                line(path, 4.5f, 15.5f, 8f, 19f, 11.5f, 15.5f);
                line(path, 16f, 19.5f, 16f, 5f);
                line(path, 12.5f, 8.5f, 16f, 5f, 19.5f, 8.5f);
                break;
            case ADD_ICON:
                path.addRoundRect(4f, 4f, 10.5f, 10.5f, 1.8f, 1.8f, Path.Direction.CW);
                path.addRoundRect(13.5f, 4f, 20f, 10.5f, 1.8f, 1.8f, Path.Direction.CW);
                path.addRoundRect(4f, 13.5f, 10.5f, 20f, 1.8f, 1.8f, Path.Direction.CW);
                line(path, 16.75f, 13.6f, 16.75f, 19.9f);
                line(path, 13.6f, 16.75f, 19.9f, 16.75f);
                break;
            case CAR:
                line(path, 4f, 17f, 4f, 12.5f, 6.2f, 6.5f, 17.8f, 6.5f, 20f, 12.5f, 20f, 17f);
                path.close();
                line(path, 4f, 12.5f, 20f, 12.5f);
                line(path, 6f, 17f, 6f, 19.2f);
                line(path, 18f, 17f, 18f, 19.2f);
                line(path, 7.5f, 14.8f, 7.52f, 14.8f);
                line(path, 16.5f, 14.8f, 16.52f, 14.8f);
                break;
            case SCOOTER:
                path.addCircle(6f, 18.8f, 2.3f, Path.Direction.CW);
                path.addCircle(18f, 18.8f, 2.3f, Path.Direction.CW);
                line(path, 8.3f, 18.8f, 14.5f, 18.8f);
                path.cubicTo(14.5f, 15.8f, 15.5f, 13.8f, 17f, 12.5f);
                line(path, 17f, 12.5f, 15.5f, 5f, 13f, 5f);
                line(path, 4f, 12.5f, 11.5f, 12.5f, 11.5f, 15.3f);
                path.cubicTo(8.5f, 15.3f, 6f, 15.3f, 4f, 16.3f);
                break;
            case TRANSIT:
                line(path, 5.5f, 4.5f, 18.5f, 4.5f, 18.5f, 16.5f, 5.5f, 16.5f);
                path.close();
                line(path, 5.5f, 11f, 18.5f, 11f);
                line(path, 8f, 16.5f, 8f, 19.2f);
                line(path, 16f, 16.5f, 16f, 19.2f);
                line(path, 8.5f, 13.8f, 8.52f, 13.8f);
                line(path, 15.5f, 13.8f, 15.52f, 13.8f);
                break;
            case WALK:
                path.addCircle(13f, 4.6f, 1.4f, Path.Direction.CW);
                line(path, 12.5f, 8.5f, 10.8f, 14f, 14f, 16.5f, 14.8f, 21f);
                line(path, 10.8f, 14f, 7.8f, 20.5f);
                line(path, 12.5f, 8.5f, 9f, 10.5f, 8.2f, 13.7f);
                line(path, 12.8f, 9f, 14.8f, 11.8f, 17.5f, 12.7f);
                break;
            case PENCIL:
                line(path, 5f, 19f, 6f, 15f, 16f, 5f, 19f, 8f, 9f, 18f);
                path.close();
                line(path, 14f, 7f, 17f, 10f);
                break;
            case CHECK:
                line(path, 5f, 12.5f, 9.5f, 17f, 19f, 7.5f);
                break;
            case HOLD:
                path.addCircle(12f, 12f, 8f, Path.Direction.CW);
                line(path, 12f, 7.5f, 12f, 12f, 15f, 13.8f);
                line(path, 3f, 21f, 21f, 3f);
                break;
            case NEXT:
                line(path, 9f, 5f, 16f, 12f, 9f, 19f);
                break;
            default:
                break;
        }
        return path;
    }

    private static void line(Path path, float... pts) {
        path.moveTo(pts[0], pts[1]);
        for (int i = 2; i < pts.length; i += 2) {
            path.lineTo(pts[i], pts[i + 1]);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float s = scale * 21f / 24f * getResources().getDisplayMetrics().density;
        canvas.save();
        canvas.translate((getWidth() - 24f * s) * 0.5f, (getHeight() - 24f * s) * 0.5f);
        canvas.scale(s, s);
        canvas.drawPath(path, paint);
        canvas.restore();
    }
}
