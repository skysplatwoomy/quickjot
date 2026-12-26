package dev.quickjot;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.stream.IntStream;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Quickjot's look, for the activities and for the editor the assistant shows without one. */
interface Kit {
    Context getContext();

    int INK = 0xff191e27;
    int WHITE = 0xffedf1f7;
    int MUTED = 0xffb5bfce;
    int MINT = 0xff85e5c1;
    int GOLD = 0xffffdb92;
    int EDGE = 0xff404751;
    int ERROR = 0xffffba9a;

    default int dp(int n) {
        return Math.round(n * getContext().getResources().getDisplayMetrics().density);
    }

    default GradientDrawable rounded(int color, int radius, boolean stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(radius));
        shape.setColor(color);
        if (stroke) shape.setStroke(dp(1), EDGE);
        return shape;
    }

    default RippleDrawable touch(int color, int radius) {
        return new Touch(rounded(color, radius, false), rounded(WHITE, radius, false));
    }

    /** A ripple animates its background, invisibly, whenever the window gains focus. This one ignores that. */
    final class Touch extends RippleDrawable {
        private int[] known;

        Touch(Drawable content, Drawable mask) { super(ColorStateList.valueOf(0x32ffffff), content, mask); }

        @Override protected boolean onStateChange(int[] state) {
            int[] next = IntStream.concat(IntStream.of(android.R.attr.state_window_focused),
                    IntStream.of(state).filter(s -> s != android.R.attr.state_window_focused)).toArray();
            if (Arrays.equals(next, known)) return false;
            known = next;
            return super.onStateChange(next);
        }
    }

    default LinearLayout stack(boolean horizontal) {
        LinearLayout result = new LinearLayout(getContext());
        result.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (horizontal) result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    default TextView text(String content, int size, int color) {
        TextView label = new TextView(getContext());
        label.setText(content);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setIncludeFontPadding(false);
        return label;
    }

    default TextView button(String title, int color, View.OnClickListener listener) {
        TextView view = text(title, 14, color);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(8), 0, dp(8), 0);
        view.setMinHeight(dp(48));
        view.setBackground(touch(0, 10));
        view.setOnClickListener(listener);
        view.setFocusable(true);
        return view;
    }

    default EditText field(String hint, int id) {
        EditText view = new EditText(getContext());
        view.setId(id);
        view.setSingleLine(true);
        view.setHint(hint);
        view.setTextColor(WHITE);
        view.setTextSize(16);
        view.setHintTextColor(0xff929dad);
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setMinHeight(dp(50));
        view.setBackground(rounded(0xff121820, 10, true));
        view.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        return view;
    }

    default void divider(LinearLayout target) {
        View line = new View(getContext());
        line.setBackgroundColor(0xff303742);
        target.addView(line, MATCH_PARENT, dp(1));
    }

    default void add(LinearLayout layout, View view, int before) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = dp(before);
        layout.addView(view, params);
    }

    default void fit(Window window, View root) {
        if (Build.VERSION.SDK_INT < 30) return;
        window.setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener((view, info) -> {
            Insets insets = info.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return info;
        });
    }
}
