package br.com.gastoradar;

import android.app.*;
import android.content.*;
import android.hardware.*;
import android.os.*;
import android.graphics.*;
import android.view.*;
import java.io.*;

public class RadarApp extends Application {
 @Override public void onCreate(){ super.onCreate();
  AdIntegration.installDevelopmentProvider(this);
  final Thread.UncaughtExceptionHandler previous=Thread.getDefaultUncaughtExceptionHandler();
  Thread.setDefaultUncaughtExceptionHandler((thread,error)->{try{
   PendingIntent sender=PendingIntent.getBroadcast(this,0,new Intent("dev.appmama.action.REPORT_CRASH").setPackage(getPackageName()),PendingIntent.FLAG_IMMUTABLE);
   startActivity(new Intent("dev.appmama.action.REPORT_CRASH").setPackage("dev.appmama").putExtra("dev.appmama.extra.PACKAGE",getPackageName()).putExtra("dev.appmama.extra.SENDER",sender).putExtra("dev.appmama.extra.TRACE",stack(error)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  }catch(Throwable ignored){} if(previous!=null)previous.uncaughtException(thread,error);else{android.os.Process.killProcess(android.os.Process.myPid());System.exit(10);}});
  boolean installed=false; try{getPackageManager().getPackageInfo("dev.appmama",0);installed=true;}catch(Exception ignored){}
  if(installed)registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks(){ SensorManager sm=getSystemService(SensorManager.class); SensorEventListener listener; int jolts; long first,last;
   public void onActivityResumed(Activity a){if(sm==null)return;Sensor s=sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);if(s==null)return;jolts=0;listener=new SensorEventListener(){public void onSensorChanged(SensorEvent e){float x=e.values[0],y=e.values[1],z=e.values[2];if(x*x+y*y+z*z<26f*26f)return;long n=SystemClock.elapsedRealtime();if(n-last<200)return;if(n-first>1500){jolts=0;first=n;}last=n;if(++jolts==3)shot(a);}public void onAccuracyChanged(Sensor s,int a){}};sm.registerListener(listener,s,SensorManager.SENSOR_DELAY_UI);}
   void shot(Activity a){View v=a.getWindow().getDecorView();if(v.getWidth()==0||v.getHeight()==0)return;Bitmap b=Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888);PixelCopy.request(a.getWindow(),b,result->{if(result!=PixelCopy.SUCCESS)return;float q=Math.min(1f,1080f/Math.max(b.getWidth(),b.getHeight()));Bitmap small=Bitmap.createScaledBitmap(b,Math.max(1,(int)(b.getWidth()*q)),Math.max(1,(int)(b.getHeight()*q)),true);ByteArrayOutputStream out=new ByteArrayOutputStream();small.compress(Bitmap.CompressFormat.JPEG,75,out);try{PendingIntent sender=PendingIntent.getBroadcast(RadarApp.this,1,new Intent("dev.appmama.action.SEND_FEEDBACK").setPackage(getPackageName()),PendingIntent.FLAG_IMMUTABLE);a.startActivity(new Intent("dev.appmama.action.SEND_FEEDBACK").setPackage("dev.appmama").putExtra("dev.appmama.extra.PACKAGE",getPackageName()).putExtra("dev.appmama.extra.SENDER",sender).putExtra("dev.appmama.extra.SCREENSHOT",out.toByteArray()));}catch(Throwable ignored){}},new Handler(Looper.getMainLooper()));}
   public void onActivityPaused(Activity a){if(listener!=null&&sm!=null)sm.unregisterListener(listener);listener=null;}public void onActivityCreated(Activity a,Bundle b){}public void onActivityStarted(Activity a){}public void onActivityStopped(Activity a){}public void onActivitySaveInstanceState(Activity a,Bundle b){}public void onActivityDestroyed(Activity a){}
  });
 }
 static String stack(Throwable t){StringWriter s=new StringWriter();t.printStackTrace(new PrintWriter(s));return s.toString();}
}
