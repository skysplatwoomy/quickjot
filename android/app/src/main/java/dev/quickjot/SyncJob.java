package dev.quickjot;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** One uploader for both the fast path and Android's persistent, network-constrained job. */
public final class SyncJob extends JobService {
    static final int ID = 4011;
    static final ScheduledExecutorService WORK = Executors.newSingleThreadScheduledExecutor();
    // Only touched on WORK. JobScheduler can batch even a ready job for minutes.
    private static ScheduledFuture<?> retry;
    private static ConnectivityManager.NetworkCallback reconnect;
    private JobParameters running;

    static void retry(Context context) {
        Context app = context.getApplicationContext();
        WORK.execute(() -> {
            Vault vault = new Vault(app);
            if (!vault.connected()) return;
            try {
                // Ignore the local delay only. Delivery still enforces Notion's Retry-After.
                Outbox.get(app).retryFirst();
                vault.prefs.edit().remove("paused").remove("error").apply();
                request(app);
            } catch (android.database.SQLException e) {
                vault.prefs.edit().putString("error", "Couldn’t open the local queue. Check free space.").apply();
            }
        });
    }

    static void request(Context context) {
        Context app = context.getApplicationContext();
        Vault vault = new Vault(app);
        if (!vault.connected() || vault.prefs.getBoolean("paused", false)) return;
        // Hand responsibility to the OS before the foreground process can go away.
        schedule(app, 0);
        WORK.execute(() -> tryNow(app));
    }

    private static void tryNow(Context app) {
        ConnectivityManager manager = app.getSystemService(ConnectivityManager.class);
        NetworkCapabilities net = manager.getNetworkCapabilities(manager.getActiveNetwork());
        if (net != null && net.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            flush(app);
        } else if (reconnect == null && new Vault(app).connected()) {
            reconnect = new ConnectivityManager.NetworkCallback() {
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
                        WORK.execute(() -> { if (reconnect == this) tryNow(app); });
                }
            };
            try {
                manager.registerDefaultNetworkCallback(reconnect);
            } catch (RuntimeException unavailable) {
                reconnect = null; // The persisted job is still scheduled.
            }
        }
    }

    static void cancelFastPath(Context app) {
        if (retry != null) retry.cancel(false);
        retry = null;
        if (reconnect != null) {
            app.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(reconnect);
            reconnect = null;
        }
    }

    static void schedule(Context app, long delay) {
        JobInfo.Builder job = new JobInfo.Builder(ID, new ComponentName(app, SyncJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true);
        if (delay > 0) job.setMinimumLatency(delay);
        try {
            int result = app.getSystemService(JobScheduler.class).schedule(job.build());
            if (result == JobScheduler.RESULT_SUCCESS) return;
        } catch (IllegalStateException ignored) {
            // An OEM may limit scheduled jobs. Retry on the next app launch too.
        }
        new Vault(app).prefs.edit().putString("error", "Background sync is unavailable. Reopen Quickjot to retry.").apply();
    }

    private static long flush(Context app) {
        cancelFastPath(app);
        long delay = deliver(app);
        if (delay >= 0) retry = WORK.schedule(() -> tryNow(app), delay, TimeUnit.MILLISECONDS);
        return delay;
    }

    private static long deliver(Context app) {
        Vault vault = new Vault(app);
        if (!vault.connected()) return -1;
        try {
            return new Delivery(Outbox.get(app), vault.prefs, vault.client()).flush();
        } catch (GeneralSecurityException | IOException | IllegalArgumentException e) {
            vault.prefs.edit().putString("error", "Couldn’t unlock the token. Reconnect Notion.")
                    .putBoolean("paused", true).apply();
            return -1;
        } catch (android.database.SQLException e) {
            vault.prefs.edit().putString("error", "Couldn’t open the local queue. Retrying shortly.").apply();
            return 60000;
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        running = params;
        WORK.execute(() -> {
            long delay = flush(getApplicationContext());
            new Handler(Looper.getMainLooper()).post(() -> {
                if (running != params) return;
                running = null;
                jobFinished(params, false);
                if (delay >= 0) schedule(this, delay);
            });
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (running == params) running = null;
        return true;
    }
}
