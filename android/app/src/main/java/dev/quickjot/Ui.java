package dev.quickjot;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

class Ui extends Activity {
    static final int INK = 0xff191e27;
    static final int WHITE = 0xffedf1f7;
    static final int MUTED = 0xffb5bfce;
    static final int MINT = 0xff85e5c1;
    static final int GOLD = 0xffffdb92;
    static final int EDGE = 0xff404751;
    static final int ERROR = 0xffffba9a;

    int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    GradientDrawable rounded(int color, int radius, boolean stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(radius));
        shape.setColor(color);
        if (stroke) shape.setStroke(dp(1), EDGE);
        return shape;
    }

    RippleDrawable touch(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x32ffffff),
                rounded(color, radius, false), rounded(WHITE, radius, false));
    }

    LinearLayout stack(boolean horizontal) {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (horizontal) result.setGravity(Gravity.CENTER_VERTICAL);
        return result;
    }

    TextView text(String content, int size, int color) {
        TextView label = new TextView(this);
        label.setText(content);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setIncludeFontPadding(false);
        return label;
    }

    TextView button(String title, int color, View.OnClickListener listener) {
        TextView view = text(title, 14, color);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(8), 0, dp(8), 0);
        view.setMinHeight(dp(48));
        view.setBackground(touch(0, 10));
        view.setOnClickListener(listener);
        view.setFocusable(true);
        return view;
    }

    EditText field(String hint, int id) {
        EditText view = new EditText(this);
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

    void divider(LinearLayout target) {
        View line = new View(this);
        line.setBackgroundColor(0xff303742);
        target.addView(line, MATCH_PARENT, dp(1));
    }

    void content(View root) {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, info) -> {
                Insets insets = info.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(insets.left, insets.top, insets.right, insets.bottom);
                return info;
            });
        }
        setContentView(root);
    }

    boolean open(String link) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
            return true;
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No app can open this link.", Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    void add(LinearLayout layout, View view, int before) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = dp(before);
        layout.addView(view, params);
    }
}
