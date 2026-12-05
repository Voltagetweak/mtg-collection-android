package com.voltagetweak.mtgcollection;
import android.app.job.JobService;
import android.app.job.JobParameters;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicBoolean;

/** Public metadata only. Android controls actual scheduling and network availability. */
public final class UpdateCheckJob extends JobService {
    private AtomicBoolean active;
    @Override public boolean onStartJob(JobParameters params){
        if(!UpdateAlerts.enabled(this)||!UpdateAlerts.allowed(this))return false;
        AtomicBoolean running=new AtomicBoolean(true);active=running;
        new Thread(()->{
            try{Updates.Release r=Updates.check();if(running.get())UpdateAlerts.publish(this,r);}catch(Exception ignored){}
            finally{new Handler(Looper.getMainLooper()).post(()->{if(running.getAndSet(false))jobFinished(params,false);});}
        },"mtg-update-check").start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters params){if(active!=null)active.set(false);return true;}
}
