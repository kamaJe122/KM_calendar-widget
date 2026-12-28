package io.github.kamaje122.calwidget;

/** The gold colors, which are painted as metal instead of one flat color, and colors that go well with them. */
final class Gold {

    static final int GOLD = 0xFFD4AF37;

    static final int[] COLORS = {GOLD, 0xFFE3CDA4, 0xFFD9A08B, 0xFF8F6229};
    static final String[] NAMES = {"金色", "香檳金", "玫瑰金", "古銅金"};

    static final int[] PARTNERS = {0xFF2C4F85, 0xFF1F6B57, 0xFF8C2F45};
    static final String[] PARTNER_NAMES = {"夜幕藍", "墨綠", "酒紅"};

    /** Where the tones of {@link #metal} sit between the lit edge and the far one. */
    static final float[] STOPS = {0f, 0.38f, 0.72f, 1f};

    private static final int[][] TONES = {
            {0xFFF8E6A0, 0xFFDDB945, 0xFFC0932A, 0xFFE6C760},
            {0xFFFBF1DC, 0xFFE8D5AF, 0xFFD2B788, 0xFFF0E2C4},
            {0xFFF8DBCF, 0xFFDFAB98, 0xFFC68C78, 0xFFECC4B4},
            {0xFFAA7737, 0xFF8F6229, 0xFF74501F, 0xFF9A6C2F},
    };

    private Gold() {
    }

    /** The tones of a gold color from the lit edge to the far one, or null for every other color. */
    static int[] metal(int color) {
        int opaque = color | 0xFF000000;
        for (int i = 0; i < COLORS.length; i++) {
            if (COLORS[i] == opaque) return TONES[i];
        }
        return null;
    }

    static boolean is(int color) {
        return metal(color) != null;
    }

    /** What a color of this class is called, or null for every other color. */
    static String name(int color) {
        int opaque = color | 0xFF000000;
        for (int i = 0; i < COLORS.length; i++) if (COLORS[i] == opaque) return NAMES[i];
        for (int i = 0; i < PARTNERS.length; i++) if (PARTNERS[i] == opaque) return PARTNER_NAMES[i];
        return null;
    }
}
