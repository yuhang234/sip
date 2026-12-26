package ai.qiaomu.sip;

import android.content.Context;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import androidx.work.WorkManager;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Interruptible WorkManager periodic background worker refreshing HTTPS RSS/Atom feeds
 * and running multi-domain WebDAV sync when network constraints are met.
 */
public final class SipSyncWorker extends Worker {
    public static final String WORK_NAME = "sip_periodic_feed_and_cloud_sync";

    public SipSyncWorker(Context context, WorkerParameters params) {
        super(context, params);
    }

    public static void schedulePeriodic(Context context, boolean enabled) {
        WorkManager wm = WorkManager.getInstance(context);
        if (!enabled) {
            wm.cancelUniqueWork(WORK_NAME);
            return;
        }
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build();
        PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(
                SipSyncWorker.class, 6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build();
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req);
    }

    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        String coreDbPath = new java.io.File(ctx.getFilesDir(), "sip-core.db").getAbsolutePath();
        if (!SipCoreBridge.initStore(coreDbPath)) {
            return Result.success();
        }
        try {
            if (!SipCredentialStore.getWebDavUrl(ctx).isEmpty()) {
                try {
                    SipWebDavSync.syncNow(ctx);
                } catch (Exception ignored) {
                }
            }
            List<SipCoreBridge.FeedItem> feeds = SipCoreBridge.listFeeds();
            int limit = Math.min(feeds.size(), 25);
            for (int i = 0; i < limit; i++) {
                if (isStopped()) return Result.retry();
                SipCoreBridge.FeedItem feed = feeds.get(i);
                if (!feed.url.startsWith("https://")) continue;
                fetchSingleFeed(feed);
            }
            return Result.success();
        } catch (Exception ignored) {
            return Result.retry();
        }
    }

    private static void fetchSingleFeed(SipCoreBridge.FeedItem feed) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(feed.url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", "SipAndroid/0.1");
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int total = 0, n;
                int maxBytes = 6 * 1024 * 1024;
                while (total < maxBytes && (n = in.read(buf, 0, Math.min(buf.length, maxBytes - total))) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
                String xml = new String(out.toByteArray(), StandardCharsets.UTF_8);
                SipCoreBridge.upsertFeedAndArticles(
                        feed.url, feed.title, feed.groupName, xml, System.currentTimeMillis());
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
