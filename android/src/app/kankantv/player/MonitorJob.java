package app.kankantv.player;

import android.app.job.*;
import android.content.*;
import java.util.concurrent.TimeUnit;

public final class MonitorJob extends JobService {
    private static final int ID = 2301;
    private JobParameters current;

    static boolean scheduled(Context c) {
        return c.getSystemService(JobScheduler.class).getPendingJob(ID) != null;
    }

    static boolean schedule(Context c, boolean enabled) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (!enabled) { jobs.cancel(ID); return true; }
        JobInfo info = new JobInfo.Builder(ID, new ComponentName(c, MonitorJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresCharging(true)
            .setRequiresBatteryNotLow(true).setPersisted(true)
            .setPeriodic(TimeUnit.HOURS.toMillis(2)).build();
        return jobs.schedule(info) == JobScheduler.RESULT_SUCCESS;
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (!Node.start(this, false, () -> {
            if (current == params) { current = null; jobFinished(params, false); }
        })) return false;
        current = params;
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (current == params) { current = null; Node.cancel(); }
        return false;
    }
}
