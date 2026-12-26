package dev.quickjot;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.database.SQLException;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.ColorDrawable;
import android.net.ConnectivityManager;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Browse recent ideas and change the Done checkbox without leaving Quickjot. */
public final class InboxActivity extends Ui {
    private final ExecutorService reads = Executors.newSingleThreadExecutor();
    private final List<Recent.Item> remote = new ArrayList<>();
    private final Rows rows = new Rows();
    private List<Outbox.Note> pending = Collections.emptyList();
    private List<Outbox.Check> checks = Collections.emptyList();
    private List<Recent.Row> ideas = Collections.emptyList();
    // Each activity makes its own, since a language change recreates it.
    private final DateTimeFormatter timeToday = DateTimeFormatter.ofPattern("'Today' · HH:mm");
    private final DateTimeFormatter timeThisYear = DateTimeFormatter.ofPattern("d MMM · HH:mm");
    private final DateTimeFormatter timeEarlier = DateTimeFormatter.ofPattern("d MMM yyyy · HH:mm");
    private Vault vault;
    private Recent notion;
    private TextView status, filter, refresh, more, openList, empty, active, done;
    private EditText search;
    private ListView list;
    private Dialog detail;
    private boolean images, completed, loading, refreshAfterLoad;
    private boolean hasDone = true;
    private String next;
    private final Runnable refreshSoon = () -> load(false);
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> {
        if ("error".equals(key) && prefs.contains("error")) {
            readQueue();
            showBlocked();
        }
        if ("lastSent".equals(key)) {
            status.removeCallbacks(refreshSoon);
            status.postDelayed(refreshSoon, 700);
        }
    };

    @Override protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        vault = new Vault(this);
        FrameLayout root = new FrameLayout(this);
        root.setOnClickListener(v -> finish());
        LinearLayout panel = stack(false);
        panel.setClickable(true);
        panel.setFocusableInTouchMode(true);
        panel.setBackground(rounded(INK, 22, true));
        panel.setPadding(dp(16), dp(10), dp(16), dp(6));
        int width = Math.min(dp(580), getResources().getDisplayMetrics().widthPixels - dp(20));
        FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(width, MATCH_PARENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        layout.topMargin = Math.min(dp(110), getResources().getDisplayMetrics().heightPixels / 9);
        layout.bottomMargin = dp(10);
        root.addView(panel, layout);
        LinearLayout header = stack(true);
        TextView title = text("Inbox", 24, WHITE);
        title.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_mark, 0, 0, 0);
        title.setCompoundDrawablePadding(dp(8));
        header.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        title.setGravity(Gravity.CENTER_VERTICAL);
        refresh = button("Refresh", MUTED, v -> {
            list.setSelection(0);
            load(false);
        });
        header.addView(refresh);
        header.addView(button("Close", MINT, v -> finish()));
        panel.addView(header);

        LinearLayout tools = stack(true);
        search = field("Search loaded ideas", R.id.search);
        search.setTextSize(15);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((v, action, event) -> {
            hideKeyboard();
            return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) { render(); }
        });
        tools.addView(search, new LinearLayout.LayoutParams(0, dp(48), 1));
        filter = button("", MINT, v -> {
            images = !images;
            hideKeyboard();
            controls();
            render();
        });
        filter.setId(R.id.filter);
        filter.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_screenshot, 0, 0, 0);
        filter.setContentDescription("Show screenshots only");
        LinearLayout.LayoutParams filterSize = new LinearLayout.LayoutParams(dp(50), dp(48));
        filterSize.leftMargin = dp(8);
        filter.setPadding(dp(15), 0, dp(15), 0);
        tools.addView(filter, filterSize);
        add(panel, tools, 8);

        LinearLayout views = stack(true);
        active = button("Open", MINT, v -> selectView(false));
        active.setId(R.id.open_items);
        done = button("Done", MUTED, v -> selectView(true));
        done.setId(R.id.done_items);
        views.addView(active);
        views.addView(done);
        status = text("", 12, MUTED);
        status.setPadding(dp(8), dp(5), dp(3), dp(5));
        status.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        views.addView(status, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        add(panel, views, 6);
        divider(panel);
        list = new ListView(this);
        list.setId(R.id.results);
        list.setDivider(new ColorDrawable(0xff303742));
        list.setDividerHeight(dp(1));
        list.setOnItemClickListener((parent, view, position, id) -> showItem(rows.getItem(position)));
        list.setAdapter(rows);
        controls();
        panel.addView(list, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        empty = text("", 16, MUTED);
        empty.setGravity(Gravity.CENTER);
        panel.addView(empty, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        list.setEmptyView(empty);
        divider(panel);
        LinearLayout footer = stack(true);
        openList = button("", MINT, v -> {
            if (!vault.connected()) startActivity(new Intent(this, SettingsActivity.class));
            else if (open(vault.url())) finishAffinity();
        });
        openList.setId(R.id.open_notion);
        footer.addView(openList);
        footer.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        more = button("Load more", MUTED, v -> load(true));
        more.setVisibility(View.GONE);
        footer.addView(more);
        panel.addView(footer);
        content(root);
        panel.requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        vault.prefs.registerOnSharedPreferenceChangeListener(changes);
        load(false);
    }

    @Override protected void onPause() {
        vault.prefs.unregisterOnSharedPreferenceChangeListener(changes);
        status.removeCallbacks(refreshSoon);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (detail != null) detail.dismiss();
        reads.shutdownNow();
        super.onDestroy();
    }

    private void selectView(boolean showDone) {
        if (completed == showDone) return;
        hideKeyboard();
        completed = showDone;
        next = null;
        list.setSelection(0);
        controls();
        recall();
        merge();
        load(false);
    }

    private boolean readQueue() {
        try {
            Outbox store = Outbox.get(this);
            pending = store.recent(200);
            checks = store.checks();
            return true;
        } catch (SQLException e) {
            status.setText(R.string.queue_failure);
            return false;
        }
    }

    private void showBlocked() {
        for (Outbox.Check change : checks) {
            if (change.due() < 0) {
                status.setText(change.error());
                return;
            }
        }
    }

    private void toggle(Recent.Item item) {
        if (!hasDone && !item.syncing()) {
            status.setText(R.string.need_done);
            rows.notifyDataSetChanged();
            return;
        }
        try {
            Outbox.get(this).check(item, !item.done());
        } catch (SQLException e) {
            Toast.makeText(this, R.string.change_failure, Toast.LENGTH_LONG).show();
            rows.notifyDataSetChanged();
            return;
        }
        if (detail != null) detail.dismiss();
        remote.removeIf(entry -> entry.id().equals(item.id()));
        Recent.forget(item);
        if (readQueue()) merge();
        SyncJob.request(this);
    }

    /** Shows what Notion last answered for this view until it answers again. */
    private void recall() {
        Recent.Batch last = Recent.cached(vault, completed);
        if (last == null || remote.stream().anyMatch(item -> item.done() == completed)) return;
        remote.addAll(last.items());
        next = last.next();
        hasDone = last.hasDone();
    }

    private void load(boolean append) {
        if (isDestroyed() || isFinishing()) return;
        if (loading) {
            // A queued upload can finish after the list request left the device.
            if (!append) refreshAfterLoad = true;
            return;
        }
        openList.setText(vault.connected() ? "Open in Notion ↗" : "Connect Notion");
        refresh.setVisibility(vault.connected() ? View.VISIBLE : View.GONE);
        if (!readQueue()) return;
        if (!vault.connected()) {
            remote.clear();
            next = null;
            notion = null;
            status.setText(R.string.on_device);
            merge();
            return;
        }
        recall();
        if (getSystemService(ConnectivityManager.class).getActiveNetwork() == null) {
            status.setText(R.string.offline);
            merge();
            return;
        }
        String cursor = append ? next : null;
        boolean view = completed;
        loading = true;
        refresh.setEnabled(false);
        status.setText(R.string.checking_notion);
        merge();
        reads.execute(() -> {
            try {
                if (notion == null) notion = new Recent(vault.client(), vault.source());
                Recent.Batch batch = notion.fetch(cursor, view);
                if (!append) notion.cache(vault, view, batch);
                runOnUiThread(() -> loaded(batch, append, view, null));
            } catch (Notion.Problem e) {
                runOnUiThread(() -> loaded(null, append, view, e.getMessage()));
            } catch (GeneralSecurityException | IOException | JSONException | RuntimeException e) {
                runOnUiThread(() -> loaded(null, append, view, "Couldn’t reach Notion. Tap Refresh to retry."));
            }
        });
    }

    private void loaded(Recent.Batch batch, boolean append, boolean view, String error) {
        if (isDestroyed() || isFinishing()) return;
        loading = false;
        refresh.setEnabled(true);
        if (view != completed) {
            refreshAfterLoad = false;
            load(false);
            return;
        }
        if (batch != null) {
            hasDone = batch.hasDone();
            if (!append) remote.removeIf(item -> item.done() == view);
            remote.addAll(batch.items());
            next = batch.next();
        }
        status.setText(error != null ? error : !hasDone ? getString(R.string.need_done) : "Newest first");
        readQueue();
        showBlocked();
        // Stay where the person has scrolled to, but show what is new to someone reading the top.
        boolean top = !list.canScrollVertically(-1);
        merge();
        if (top || list.getFirstVisiblePosition() >= rows.getCount()) list.setSelection(0);
        if (refreshAfterLoad) {
            refreshAfterLoad = false;
            load(false);
        }
    }

    private void controls() {
        active.setSelected(!completed);
        active.setTextColor(completed ? MUTED : MINT);
        active.setBackground(touch(completed ? 0 : 0xff213b38, 10));
        done.setSelected(completed);
        done.setTextColor(completed ? MINT : MUTED);
        done.setBackground(touch(completed ? 0xff213b38 : 0, 10));
        filter.setBackground(touch(images ? 0xff225044 : 0xff121820, 10));
        filter.setSelected(images);
        filter.setContentDescription(images ? "Show all ideas" : "Show screenshots only");
    }

    private void merge() {
        ideas = Recent.merge(pending, remote, checks);
        render();
    }

    private void render() {
        String query = search.getText().toString();
        rows.items = Recent.filter(ideas, query, images, completed);
        rows.notifyDataSetChanged();
        more.setVisibility(next == null ? View.GONE : View.VISIBLE);
        more.setEnabled(!loading);
        empty.setText(loading ? "" : !query.trim().isEmpty() ? "No matching ideas" :
                images ? "No screenshots here yet" : completed ? "No completed ideas yet" : "No ideas here yet");
    }

    private void hideKeyboard() {
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    private String when(Instant instant) {
        if (instant.equals(Instant.EPOCH)) return "";
        ZonedDateTime local = instant.atZone(ZoneId.systemDefault());
        LocalDate today = LocalDate.now();
        return local.format(local.toLocalDate().equals(today) ? timeToday
                : local.getYear() == today.getYear() ? timeThisYear : timeEarlier);
    }

    private String timestamp(Recent.Item item) {
        String time = when(item.captured());
        return item.local() || item.syncing() ? getString(R.string.pending_time, time) : time;
    }

    private final class Rows extends BaseAdapter {
        List<Recent.Row> items = Collections.emptyList();
        @Override public int getCount() { return items.size(); }
        @Override public Recent.Item getItem(int index) { return items.get(index).item; }
        @Override public long getItemId(int index) { return getItem(index).id().hashCode(); }
        @Override public boolean hasStableIds() { return true; }

        @Override public View getView(int position, View convert, ViewGroup parent) {
            Recent.Item item = getItem(position);
            LinearLayout row = (LinearLayout) convert;
            if (row == null) {
                row = stack(true);
                CheckBox box = new CheckBox(InboxActivity.this);
                box.setId(R.id.tick);
                box.setFocusable(false);
                box.setButtonTintList(new ColorStateList(
                        new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}}, new int[]{MINT, MUTED}));
                row.addView(box, dp(48), dp(52));
                LinearLayout description = stack(false);
                description.setPadding(0, dp(13), dp(4), dp(13));
                row.addView(description, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
                TextView label = text("", 16, WHITE);
                label.setMaxLines(2);
                label.setEllipsize(TextUtils.TruncateAt.END);
                label.setCompoundDrawablePadding(dp(9));
                description.addView(label);
                add(description, text("", 13, MUTED), 6);
            }
            // Searching and refreshing mostly bring back rows that are already on screen.
            Recent.Row entry = items.get(position), last = (Recent.Row) row.getTag();
            if (entry.time == null) entry.time = timestamp(item);
            if (last != null && last.item.equals(item) && last.time.equals(entry.time)) return row;
            row.setTag(entry);
            CheckBox box = (CheckBox) row.getChildAt(0);
            box.setChecked(item.done());
            box.setContentDescription((item.done() ? "Reopen " : "Mark done ") + item.body());
            box.setOnClickListener(v -> {
                box.setChecked(item.done());
                toggle(item);
            });
            LinearLayout description = (LinearLayout) row.getChildAt(1);
            TextView label = (TextView) description.getChildAt(0);
            label.setText(item.body());
            label.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    item.screenshot() ? R.drawable.ic_screenshot : 0, 0, 0, 0);
            TextView meta = (TextView) description.getChildAt(1);
            meta.setText(entry.time);
            meta.setTextColor(item.local() || item.syncing() ? GOLD : MUTED);
            return row;
        }
    }

    private void showItem(Recent.Item item) {
        hideKeyboard();
        Dialog dialog = new Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar);
        detail = dialog;
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.getWindow().setBackgroundDrawable(rounded(INK, 20, true));
        LinearLayout card = stack(false);
        card.setPadding(dp(15), dp(6), dp(15), dp(8));
        LinearLayout actions = stack(true);
        actions.addView(button("‹ Inbox", MINT, v -> dialog.dismiss()));
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        actions.addView(button(item.done() ? "Reopen" : "Mark done", MINT, v -> toggle(item)));
        actions.addView(button("Copy", MUTED, v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Idea", item.body()));
            if (android.os.Build.VERSION.SDK_INT < 33)
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        }));
        card.addView(actions);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = stack(false);
        scroll.addView(content);
        add(content, text(timestamp(item), 13, MUTED), 6);
        TextView title = text(item.body(), 18, WHITE);
        title.setTextIsSelectable(true);
        add(content, title, 9);
        if (item.screenshot()) preview(dialog, content, item);
        content.setPadding(dp(6), 0, dp(6), dp(16));
        card.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1));
        if (!item.local()) {
            divider(card);
            card.addView(button("Open in Notion ↗", MINT, v -> {
                if (open(item.url())) finishAffinity();
            }));
        }
        dialog.setContentView(card);
        dialog.setOnDismissListener(d -> detail = null);
        dialog.show();
        int w = getResources().getDisplayMetrics().widthPixels;
        dialog.getWindow().setLayout(Math.min(dp(570), w - dp(28)), WRAP_CONTENT);
    }

    private void preview(Dialog dialog, LinearLayout content, Recent.Item item) {
        TextView message = text("Loading screenshot…", 14, MUTED);
        add(content, message, 14);
        ImageView image = new ImageView(this);
        image.setAdjustViewBounds(true);
        image.setContentDescription("Saved screenshot");
        add(content, image, 0);
        (item.local() ? Screenshots.DISK : reads).execute(() -> {
            Bitmap result = null;
            try {
                byte[] bytes = item.local() ? Outbox.get(this).screenshot(item.id()) : notion.image(item);
                if (bytes != null) {
                    BitmapFactory.Options info = new BitmapFactory.Options();
                    info.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, info);
                    if (info.outWidth > 0 && info.outHeight > 0 && info.outWidth <= 3072 && info.outHeight <= 3072) {
                        // A desktop screenshot is often more than twice as wide as this screen.
                        int shrink = info.outWidth / getResources().getDisplayMetrics().widthPixels;
                        info.inSampleSize = Integer.highestOneBit(Math.max(1, shrink));
                        info.inJustDecodeBounds = false;
                        result = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, info);
                    }
                }
            } catch (RuntimeException | IOException | JSONException | OutOfMemoryError ignored) {}
            Bitmap bitmap = result;
            runOnUiThread(() -> {
                if (!dialog.isShowing()) return;
                if (bitmap == null) message.setText(R.string.preview_unavailable);
                else {
                    message.setText("");
                    message.setHeight(0);
                    image.setImageBitmap(bitmap);
                }
            });
        });
    }
}
