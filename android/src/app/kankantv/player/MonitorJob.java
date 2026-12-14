package app.kankantv.player;

import android.app.job.*;
import android.content.*;
import android.os.Build;
import android.os.PersistableBundle;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class MonitorJob extends JobService {
    private static final int ID = 2301;
    private JobParameters current;
    private static final int RETRY=2302;
    // Old jobs were restricted to a named Wi-Fi. Never expand them to every unmetered network.
    private static final String OPT_IN="monitor.unmetered";
    private static final String RESUME="monitor.resume";

    private static JobInfo primaryJob(Context c) {
        JobScheduler jobs=c.getSystemService(JobScheduler.class);
        if(jobs==null)return null;
        if(Build.VERSION.SDK_INT>=24)return jobs.getPendingJob(ID);
        List<JobInfo> pending=jobs.getAllPendingJobs();
        if(pending!=null)for(JobInfo info:pending)if(info.getId()==ID)return info;
        return null;
    }

    private static JobInfo.Builder monitor(Context c,int id,String resume) {
        PersistableBundle extras=new PersistableBundle();
        extras.putBoolean(OPT_IN,true);
        if(resume!=null)extras.putString(RESUME,resume);
        JobInfo.Builder builder=new JobInfo.Builder(id,new ComponentName(c,MonitorJob.class))
                .setExtras(extras)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresCharging(true).setPersisted(true);
        // Android 6 and 7 support the charging constraint, but not battery-not-low.
        if(Build.VERSION.SDK_INT>=26)builder.setRequiresBatteryNotLow(true);
        return builder;
    }

    private static boolean allowed(Context c) {
        return Terms.ready(c) && Terms.testing(c) && !Node.tv(c);
    }

    private static boolean optedIn(PersistableBundle extras) {
        return extras!=null && extras.getBoolean(OPT_IN,false);
    }
    static void migrate(Context c) {
        JobInfo info=primaryJob(c);
        if(!allowed(c)||info==null||!optedIn(info.getExtras()))schedule(c,false);
    }

    private void retry(String resume) {
        if(!scheduled(this) || !resume.equals(Node.resumeKey(this)))return;
        JobInfo info=monitor(this,RETRY,resume).setMinimumLatency(TimeUnit.MINUTES.toMillis(15)).build();
        JobScheduler jobs=getSystemService(JobScheduler.class);
        if(jobs!=null)jobs.schedule(info);
    }

    static boolean scheduled(Context c) {
        JobInfo info=primaryJob(c);
        return allowed(c)&&info!=null&&optedIn(info.getExtras());
    }

    static boolean schedule(Context c, boolean enabled) {
        JobScheduler jobs = c.getSystemService(JobScheduler.class);
        if (jobs==null) return false;
        if (!enabled || !allowed(c)) {
            jobs.cancel(ID); jobs.cancel(RETRY);
            return !enabled;
        }
        JobInfo info=monitor(c,ID,null).setPeriodic(TimeUnit.DAYS.toMillis(1)).build();
        if(jobs.schedule(info)!=JobScheduler.RESULT_SUCCESS)return false;
        jobs.cancel(RETRY);
        return true;
    }

    @Override public boolean onStartJob(JobParameters params) {
        if(!scheduled(this)){schedule(this,false);return false;}
        if(!optedIn(params.getExtras()))return false;
        String resume=Node.resumeKey(this);
        if(params.getJobId()==RETRY && (!resume.equals(params.getExtras().getString(RESUME)) ||
                Node.prefs(this).getInt(resume,0)==0))return false;
        if (!Node.start(this, false, () -> {
            if (current == params) {
                current = null;
                jobFinished(params, false);
                if(Node.prefs(this).getInt(resume,0)>0)retry(resume);
            }
        })) return false;
        current = params;
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (current == params) {
            current = null;
            Node.cancel();
            return scheduled(this) && (params.getJobId()!=RETRY ||
                    Node.resumeKey(this).equals(params.getExtras().getString(RESUME)));
        }
        return false;
    }
}
