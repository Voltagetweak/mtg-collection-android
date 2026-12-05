package com.voltagetweak.mtgcollection;

import android.Manifest;
import android.app.*;
import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;

/** Checks only public GitHub release metadata. No collection credentials or data. */
final class UpdateAlerts {
    static final String OPEN="com.voltagetweak.mtgcollection.OPEN_UPDATE";
    static final int PERMISSION=104;
    private static final int JOB=3101,NOTICE=3102;
    private static final String CHANNEL="software_updates";
    static android.content.SharedPreferences prefs(Context c){return c.getSharedPreferences("update_alerts",Context.MODE_PRIVATE);}
    static boolean enabled(Context c){return prefs(c).getBoolean("enabled",true);}
    static boolean allowed(Context c){
        if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return false;
        NotificationManager n=c.getSystemService(NotificationManager.class);
        if(n==null||!n.areNotificationsEnabled())return false;
        NotificationChannel channel=n.getNotificationChannel(CHANNEL);
        return channel==null||channel.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }
    static void configure(Context c){
        NotificationManager n=c.getSystemService(NotificationManager.class);
        n.createNotificationChannel(new NotificationChannel(CHANNEL,"Software updates",NotificationManager.IMPORTANCE_DEFAULT));
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(!enabled(c)||!allowed(c)){scheduler.cancel(JOB);n.cancel(NOTICE);return;}
        if(scheduler.getPendingJob(JOB)==null){
            scheduler.schedule(new JobInfo.Builder(JOB,new ComponentName(c,UpdateCheckJob.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(6L*60*60*1000).setPersisted(true).build());
        }
    }
    static void enable(Context c,boolean enabled){prefs(c).edit().putBoolean("enabled",enabled).apply();configure(c);}
    static synchronized void publish(Context c,Updates.Release r){
        NotificationManager n=c.getSystemService(NotificationManager.class);
        if(r==null){n.cancel(NOTICE);return;}
        if(!enabled(c)||!allowed(c)||r.version.equals(prefs(c).getString("notified","")))return;
        Intent open=new Intent(c,MainActivity.class).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap=PendingIntent.getActivity(c,NOTICE,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification notice=new Notification.Builder(c,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("MTG update available – "+r.version).setContentText("Tap to review and install the signed update.")
            .setContentIntent(tap).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PUBLIC).build();
        try{n.notify(NOTICE,notice);prefs(c).edit().putString("notified",r.version).apply();}catch(SecurityException ignored){}
    }
}
