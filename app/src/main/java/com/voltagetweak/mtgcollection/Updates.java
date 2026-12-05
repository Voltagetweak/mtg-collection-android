package com.voltagetweak.mtgcollection;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

final class Updates {
    private static final String REPO="https://github.com/Voltagetweak/mtg-collection-android/releases/download/";
    private static final String API="https://api.github.com/repos/Voltagetweak/mtg-collection-android/releases/latest";
    private static final long MAX=150L*1024*1024;
    static final class Release {
        final String version,url,digest; final long size;
        Release(String version,String url,String digest,long size){this.version=version;this.url=url;this.digest=digest;this.size=size;}
    }
    static int compare(String a,String b) {
        if(!a.matches("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}")||!b.matches("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}"))throw new IllegalArgumentException("Invalid release version");
        String[] x=a.split("\\."),y=b.split("\\.");
        for(int i=0;i<3;i++){int c=Integer.compare(Integer.parseInt(x[i]),Integer.parseInt(y[i]));if(c!=0)return c;}return 0;
    }
    private static HttpsURLConnection connect(String url, boolean asset)throws IOException {
        for(int i=0;i<6;i++){
            URI u=URI.create(url);String h=u.getHost();
            boolean trusted=asset?("github.com".equals(h)||"release-assets.githubusercontent.com".equals(h)||"objects.githubusercontent.com".equals(h)):"api.github.com".equals(h);
            if(!"https".equals(u.getScheme())||!trusted||u.getPort()!=-1||u.getUserInfo()!=null)throw new IOException("Untrusted update address");
            HttpsURLConnection c=(HttpsURLConnection)u.toURL().openConnection();
            c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(30000);c.setRequestProperty("User-Agent","MTG-Collection-Manager");c.setRequestProperty("Accept",asset?"application/octet-stream":"application/vnd.github+json");
            int status=c.getResponseCode();
            if(asset&&(status==301||status==302||status==303||status==307||status==308)){String next=c.getHeaderField("Location");c.disconnect();if(next==null)throw new IOException("Missing download redirect");url=u.resolve(next).toString();continue;}
            return c;
        }
        throw new IOException("Too many download redirects");
    }
    static Release check()throws Exception{
        HttpsURLConnection c=connect(API,false);
        try{
            int status=c.getResponseCode();
            if(status==404)return null;
            if(status!=200)throw new IOException("GitHub update check failed (HTTP "+status+")");
            JSONObject r;try(InputStream in=c.getInputStream()){r=new JSONObject(Api.read(in,1000000));}
            if(r.optBoolean("draft")||r.optBoolean("prerelease"))return null;
            String tag=r.optString("tag_name");
            if(!tag.matches("v[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}"))throw new IOException("Unexpected release tag");
            String v=tag.substring(1);
            if(compare(v,BuildConfig.VERSION_NAME)<=0)return null;
            String name="MTG-Collection-Manager-"+v+".apk";
            JSONArray assets=r.getJSONArray("assets");
            for(int i=0;i<assets.length();i++){
                JSONObject a=assets.getJSONObject(i);
                if(!name.equals(a.optString("name")))continue;
                String url=REPO+tag+"/"+name;
                String hash=a.optString("digest");long size=a.optLong("size",-1);
                if(!url.equals(a.optString("browser_download_url"))||!hash.matches("sha256:[a-fA-F0-9]{64}")||size<=0||size>MAX||!"uploaded".equals(a.optString("state")))throw new IOException("Release asset metadata is incomplete or invalid");
                return new Release(v,url,hash.substring(7).toLowerCase(Locale.ROOT),size);
            }
            throw new IOException("New release has no signed APK with the expected filename");
        }finally{c.disconnect();}
    }
    interface Progress { void update(String stage,long received,long total); }
    static File download(Context context,Release release)throws Exception{return download(context,release,(stage,received,total)->{});}
    static File download(Context context,Release release,Progress progress)throws Exception{
        progress.update("Connecting to GitHub…",0,release.size);
        File dir=new File(context.getCacheDir(),"updates");if(!dir.exists()&&!dir.mkdirs())throw new IOException("Cannot create private update directory");
        File temp=new File(dir,"pending.apk");if(temp.exists()&&!temp.delete())throw new IOException("Cannot replace old download");
        HttpsURLConnection c=connect(release.url,true);boolean ok=false;
        try{
            if(c.getResponseCode()!=200)throw new IOException("Download failed (HTTP "+c.getResponseCode()+")");
            MessageDigest md=MessageDigest.getInstance("SHA-256");long count=0,lastReport=0;
            progress.update("Downloading update…",0,release.size);
            try(InputStream in=c.getInputStream();OutputStream out=new FileOutputStream(temp)){
                byte[] buf=new byte[32768];int n;
                while((n=in.read(buf))!=-1){count+=n;if(count>release.size||count>MAX)throw new IOException("Download exceeds expected size");md.update(buf,0,n);out.write(buf,0,n);long now=System.nanoTime();if(now-lastReport>=200_000_000L||count==release.size){lastReport=now;progress.update("Downloading update…",count,release.size);}}
            }
            progress.update("Verifying checksum and signing certificate…",count,release.size);
            StringBuilder hex=new StringBuilder();for(byte b:md.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
            if(count!=release.size||!hex.toString().equals(release.digest))throw new IOException("Downloaded file failed integrity verification");
            verify(context,temp,release.version);ok=true;return temp;
        }finally{c.disconnect();if(!ok)temp.delete();}
    }
    @SuppressWarnings("deprecation")
    static void verify(Context context,File apk,String version)throws Exception{
        PackageManager pm=context.getPackageManager();
        PackageInfo installed=pm.getPackageInfo(context.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo candidate=pm.getPackageArchiveInfo(apk.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
        if(candidate==null||!context.getPackageName().equals(candidate.packageName)||!version.equals(candidate.versionName)||candidate.getLongVersionCode()<=installed.getLongVersionCode()||candidate.signingInfo==null||installed.signingInfo==null)throw new IOException("APK identity or version mismatch");
        Signature[] current=installed.signingInfo.getApkContentsSigners(),next=candidate.signingInfo.getApkContentsSigners();
        if(current==null||next==null||current.length!=1||next.length!=1||!Arrays.equals(current[0].toByteArray(),next[0].toByteArray()))throw new IOException("APK does not match your existing signing certificate");
    }
}
