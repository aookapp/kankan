package app.kankantv.player;

import android.app.job.*;
import android.content.*;
import java.util.concurrent.TimeUnit;

public final class MonitorJob extends JobService {
    private static final int ID = 2301;
    private JobParameters current;
    private static final int RETRY=2302;

    static void migrate(Context c) {
        JobInfo info = c.getSystemService(JobScheduler.class).getPendingJob(ID);
        if (info==null) return;
        if (Node.tv(c)) schedule(c,false);
        else if(info.getIntervalMillis()!=TimeUnit.DAYS.toMillis(1)) schedule(c,true);
    }

    private void retry() {
        if(!scheduled(this)||Node.tv(this)) return;
        JobInfo info=new JobInfo.Builder(RETRY,new ComponentName(this,MonitorJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresCharging(true)
                .setRequiresBatteryNotLow(true).setPersisted(true)
                .setMinimumLatency(TimeUnit.MINUTES.toMillis(15)).build();
        getSystemService(JobScheduler.class).schedule(info);
    }

    static boolean scheduled(Context c) {
        return c.getSystemService(JobScheduler.class).getPendingJob(ID) != null;
    }

    static boolean schedule(Context c, boolean enabled) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (!enabled) { jobs.cancel(ID); jobs.cancel(RETRY); return true; }
        if (Node.tv(c)) return false;
        JobInfo info = new JobInfo.Builder(ID, new ComponentName(c, MonitorJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresCharging(true)
            .setRequiresBatteryNotLow(true).setPersisted(true)
            .setPeriodic(TimeUnit.DAYS.toMillis(1)).build();
        return jobs.schedule(info) == JobScheduler.RESULT_SUCCESS;
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (Node.tv(this)) {schedule(this,false);return false;}
        JobInfo primary=getSystemService(JobScheduler.class).getPendingJob(ID);
        if(primary==null)return false;
        if(primary.getIntervalMillis()!=TimeUnit.DAYS.toMillis(1)){migrate(this);return false;}
        if(params.getJobId()==RETRY && Node.prefs(this).getInt(Node.resumeKey(this),0)==0)return false;
        if (!Node.start(this, false, () -> {
            if (current == params) {
                current = null;
                jobFinished(params, false);
                if(Node.prefs(this).getInt(Node.resumeKey(this),0)>0)retry();
            }
        })) return false;
        current = params;
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (current == params) { current = null; Node.cancel(); return true; }
        return false;
    }
}
