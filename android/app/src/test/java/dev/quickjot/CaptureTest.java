package dev.quickjot;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteFullException;
import android.provider.Settings;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.time.OffsetDateTime;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class CaptureTest {
    Context app;
    Outbox db;

    @Before public void init() {
        app = RuntimeEnvironment.getApplication();
        db = Outbox.get(app);
        db.getWritableDatabase().delete("notes", null, null);
        new Vault(app).prefs.edit().clear().commit();
    }

    @After public void close() {
        db.close();
    }

    @Test public void launcherAndAssistantBothResolveToFocusedCapture() {
        PackageManager pm = app.getPackageManager();
        Intent launcher = pm.getLaunchIntentForPackage(app.getPackageName());
        assertNotNull(launcher);
        Intent assist = new Intent(Intent.ACTION_ASSIST).setPackage(app.getPackageName());
        assertEquals(launcher.getComponent(), assist.resolveActivity(pm));
        assertEquals(CaptureActivity.class.getName(), assist.resolveActivity(pm).getClassName());
        for (Intent intent : new Intent[] {launcher, assist}) {
            intent.putExtra("untrusted", "Never captured");
            Activity capture = Robolectric.buildActivity(CaptureActivity.class, intent).setup().get();
            EditText field = capture.findViewById(R.id.idea);
            assertTrue(field.hasFocus());
            assertEquals("", field.getText().toString());
            assertNull(capture.getIntent().getExtras());
            capture.finish();
        }
    }

    @Test public void aDraftLeavingTheAssistantReachesTheActivityOnceAndJoinsItsOwn() {
        CaptureActivity.receive("Pack the tent");
        var first = Robolectric.buildActivity(CaptureActivity.class).setup();
        EditText field = first.get().findViewById(R.id.idea);
        assertEquals("Pack the tent", field.getText().toString());
        CaptureActivity.receive("and the stove");
        CaptureActivity.receive("");
        first.newIntent(new Intent());
        first.newIntent(new Intent());
        assertEquals("Pack the tent and the stove", field.getText().toString());
        first.get().finish();
        Activity second = Robolectric.buildActivity(CaptureActivity.class).setup().get();
        assertEquals("", ((EditText) second.findViewById(R.id.idea)).getText().toString());
        second.finish();
    }

    @Test public void enterPersistsOnceThenDismisses() {
        CaptureActivity capture = Robolectric.buildActivity(CaptureActivity.class).setup().get();
        EditText field = capture.findViewById(R.id.idea);
        field.setText("  New idea 📌 ");
        field.onEditorAction(EditorInfo.IME_ACTION_DONE);
        capture.findViewById(R.id.save).performClick();
        assertTrue(capture.isFinishing());
        assertEquals(1, db.count());
        Outbox.Note note = db.pending(1).get(0);
        assertEquals("New idea 📌", note.body());
        assertNotNull(OffsetDateTime.parse(note.captured()));
    }

    @Test public void assistantButtonOpensTheSystemPicker() {
        SettingsActivity settings = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        settings.findViewById(R.id.assistant).performClick();
        Intent request = Shadows.shadowOf(settings).getNextStartedActivity();
        assertNotNull(request);
        assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, request.getAction());
        settings.finish();
    }

    @Test public void blankAndFailedSavesStayOpen() {
        FailingCapture capture = Robolectric.buildActivity(FailingCapture.class).setup().get();
        EditText field = capture.findViewById(R.id.idea);
        field.setText("  ");
        capture.findViewById(R.id.save).performClick();
        assertFalse(capture.isFinishing());
        field.setText("Don’t lose this");
        capture.findViewById(R.id.save).performClick();
        assertFalse(capture.isFinishing());
        assertTrue(field.hasFocus());
        assertEquals("Don’t lose this", field.getText().toString());
        assertEquals(View.VISIBLE, capture.findViewById(R.id.warning).getVisibility());
        assertEquals(0, db.count());
    }

    @Test public void relevantJobSurvivesRebootAndWaitsForConnectivity() {
        SyncJob.schedule(app, 35000);
        JobInfo info = app.getSystemService(JobScheduler.class).getPendingJob(SyncJob.ID);
        assertNotNull(info);
        assertTrue(info.isPersisted());
        assertEquals(JobInfo.NETWORK_TYPE_ANY, info.getNetworkType());
        assertEquals(35000, info.getMinLatencyMillis());
    }

    public static class FailingCapture extends CaptureActivity {
        @Override void persist(String text) { throw new SQLiteFullException("Disk full"); }
    }
}
