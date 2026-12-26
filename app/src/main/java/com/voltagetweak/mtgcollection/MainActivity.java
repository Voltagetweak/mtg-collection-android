package com.voltagetweak.mtgcollection;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.core.content.FileProvider;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

public final class MainActivity extends Activity {
    static final int IMPORT=100,SCAN=101,EXPORT=102,UPDATE_PERMISSION=103;
    private final Api api=new Api();
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final ExecutorService updateWorker=Executors.newSingleThreadExecutor(),updateCheckWorker=Executors.newSingleThreadExecutor();
    private final ExecutorService priceSearchWorker=Executors.newSingleThreadExecutor();
    private final ExecutorService images=Executors.newFixedThreadPool(2);
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final android.util.LruCache<String,Bitmap> artCache=new android.util.LruCache<String,Bitmap>(16*1024*1024){protected int sizeOf(String k,Bitmap b){return b.getAllocationByteCount();}};
    private final Map<String,JSONObject> prints=new HashMap<>();
    private JSONArray decks=new JSONArray();
    private JSONObject current;
    private OfflineVault vault;
    private SessionVault sessionVault;
    private CancellationSignal sessionPrompt;
    private void rememberLogin(){
        if(!online||busy)return;
        new PrivacyDialogBuilder().setTitle("Enable fingerprint login?")
            .setMessage("After a full password and authenticator login, this phone can save an encrypted session. Your password and authenticator secret are not saved. A strong enrolled biometric unlocks the saved session. You can disable this at any time.")
            .setNegativeButton("Cancel",null).setPositiveButton("Enable",(d,w)->run("Preparing secure login…",()->api.prepareRemember(sessionVault),sealed->{
                busy=true;int token=generation;
                sessionPrompt=sessionVault.unlock(this,sealed,new SessionVault.Result(){
                    public void success(String ignored){if(token!=generation||isFinishing()||isDestroyed())return;busy=false;sessionPrompt=null;run("Saving encrypted session…",()->{api.enableRemember(sessionVault);return true;},v->info("Fingerprint login enabled on this phone."));}
                    public void fail(String reason){if(token!=generation||isFinishing()||isDestroyed())return;busy=false;sessionPrompt=null;info(reason);}
                });
            })).show();
    }
    private void fingerprintLogin(){
        if(busy||online||offline||!sessionVault.exists())return;
        run("Reading saved session…",sessionVault::read,sealed->{busy=true;int token=generation;info("Unlock your saved session…");sessionPrompt=sessionVault.unlock(this,sealed,new SessionVault.Result(){
            public void success(String saved){if(token!=generation||isFinishing()||isDestroyed())return;busy=false;sessionPrompt=null;run("Restoring secure session…",()->{api.restore(sessionVault,saved);return api.decks();},d->{decks=d;online=true;offline=false;chooseFirst();showCollection();refreshPrices();});}
            public void fail(String reason){if(token!=generation||isFinishing()||isDestroyed())return;busy=false;sessionPrompt=null;info(reason);}
        });});
    }
    private void forgetLogin(){
        if(busy)return;
        new PrivacyDialogBuilder().setTitle("Disable fingerprint login?")
            .setMessage("Remove the saved session from this phone. Your current online session and cloud collection are unchanged.")
            .setNegativeButton("Cancel",null).setPositiveButton("Disable",(d,w)->run("Removing saved session…",()->{api.forgetRemember();sessionVault.delete();return true;},v->{if(!online)showLogin();info("Fingerprint login disabled.");})).show();
    }
    private void lockLogin(){
        if(!online||busy)return;
        run("Locking collection…",()->{api.clear();return true;},v->{clearPrivate();showLogin();});
    }
    private void signOutLocal(){
        if(busy)return;
        run("Signing out…",()->{sessionVault.delete();api.signOut();return true;},v->{clearPrivate();showLogin();});
    }

    private String factor,exportText,query="",mode="All",offlineAt="";
    private boolean online=false,offline=false,busy=false,resumed=false,externalRequest=false;
    private int generation=0;
    private Updates.Release availableUpdate;
    private boolean checkingUpdates=false,openUpdateRequested=false;
    private long lastUpdateCheck=0;
    private void notificationPermission(boolean explicit){
        UpdateAlerts.enable(this,true);
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            if(explicit||!UpdateAlerts.prefs(this).getBoolean("asked",false)){
                UpdateAlerts.prefs(this).edit().putBoolean("asked",true).apply();
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},UpdateAlerts.PERMISSION);
            }
        }else if(explicit&&!UpdateAlerts.allowed(this)){
            startActivity(new Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,getPackageName()));
        }
    }
    private void toggleUpdateAlerts(){
        if(UpdateAlerts.enabled(this)&&UpdateAlerts.allowed(this)){UpdateAlerts.enable(this,false);info("Update notifications disabled.");}
        else{notificationPermission(true);lastUpdateCheck=0;checkUpdatesInBackground();info("Allow notifications in Android settings to receive update alerts.");}
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==UpdateAlerts.PERMISSION){UpdateAlerts.configure(this);lastUpdateCheck=0;checkUpdatesInBackground();}
    }
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);receiveUpdateIntent(intent);}
    private void receiveUpdateIntent(Intent intent){
        if(intent!=null&&UpdateAlerts.OPEN.equals(intent.getAction())){
            intent.setAction(Intent.ACTION_MAIN);openUpdateRequested=true;lastUpdateCheck=0;
            if(online)checkUpdatesInBackground();else info("Sign in to review the available software update.");
        }
    }
    private void maybeOfferNotifiedUpdate(){
        if(!openUpdateRequested||!online||busy||!resumed||checkingUpdates)return;
        if(availableUpdate!=null){openUpdateRequested=false;offerUpdate(availableUpdate);}
        else if(lastUpdateCheck>0){openUpdateRequested=false;info("No newer update available. Use Tools to check again.");}
    }
    private Button updateButton;
    private AlertDialog updateProgressDialog;
    private File pendingUpdate;
    private String pendingVersion;
    private void updateButtonLabel(){if(updateButton!=null){updateButton.setVisibility(availableUpdate==null?View.GONE:View.VISIBLE);if(availableUpdate!=null)updateButton.setText("Update available · "+availableUpdate.version);}}
    interface UpdateWork<T>{T get(Updates.Progress progress)throws Exception;}
    private void dismissUpdateProgress(){if(updateProgressDialog!=null){AlertDialog d=updateProgressDialog;updateProgressDialog=null;d.dismiss();openDialogs.remove(d);}}
    private <T> void runUpdateWork(String title,String initial,UpdateWork<T> task,Done<T> done){
        if(isFinishing()||isDestroyed()||!online)return;
        if(busy){Toast.makeText(this,"Another operation is running. Try again shortly.",Toast.LENGTH_SHORT).show();return;}
        busy=true;int token=generation;info(initial);
        LinearLayout body=column();body.setPadding(dp(20),dp(12),dp(20),dp(18));body.setBackgroundColor(bg);
        TextView stage=text(initial,16,0xfff4f7f1);body.addView(stage);
        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(1000);bar.setIndeterminate(true);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(accent));body.addView(bar,new LinearLayout.LayoutParams(-1,dp(12)));
        TextView amount=text("Please keep the app open.",13,0xffc3cec4);body.addView(amount);
        AlertDialog dialog=new PrivacyDialogBuilder().setTitle(title).setView(body).setCancelable(false).create();
        updateProgressDialog=dialog;showProtectedDialog(dialog);
        Updates.Progress progress=(phase,received,total)->runOnUiThread(()->{
            if(token!=generation||isFinishing()||isDestroyed()||updateProgressDialog!=dialog)return;
            stage.setText(phase);
            boolean transferring=phase.startsWith("Downloading")&&total>0;
            bar.setIndeterminate(!transferring);
            if(transferring){bar.setProgress((int)Math.min(1000,received*1000/total));amount.setText(String.format(Locale.UK,"%.1f / %.1f MB · %d%%",received/1048576.0,total/1048576.0,received*100/total));}
            else if(received>0&&total>0)amount.setText("Download complete. Checking security.");
            else amount.setText("Please keep the app open.");
        });
        updateWorker.execute(()->{try{
            T result=task.get(progress);
            runOnUiThread(()->{if(token!=generation||isFinishing()||isDestroyed())return;dismissUpdateProgress();busy=false;try{done.done(result);}catch(Exception e){info("Update not completed.");error("Update failed",e);}});
        }catch(Exception e){runOnUiThread(()->{if(token!=generation||isFinishing()||isDestroyed())return;dismissUpdateProgress();busy=false;info("Update not completed. Use Tools to retry.");error("Update failed",e);});}});
    }
    private void checkUpdatesInBackground(){
        if(!online||checkingUpdates)return;
        long now=SystemClock.elapsedRealtime();
        if(lastUpdateCheck>0&&now-lastUpdateCheck<15*60*1000){maybeOfferNotifiedUpdate();return;}
        checkingUpdates=true;int token=generation;
        updateCheckWorker.execute(()->{try{Updates.Release r=Updates.check();UpdateAlerts.publish(this,r);runOnUiThread(()->{if(token!=generation||!online||isFinishing())return;checkingUpdates=false;lastUpdateCheck=SystemClock.elapsedRealtime();availableUpdate=r;updateButtonLabel();maybeOfferNotifiedUpdate();});}catch(Exception ignored){runOnUiThread(()->{if(token!=generation)return;checkingUpdates=false;if(openUpdateRequested){openUpdateRequested=false;info("Update check unavailable. Use Tools to retry.");}});}});
    }
    private void checkUpdates(){
        if(!online)return;if(busy){Toast.makeText(this,"Another operation is running. Try again shortly.",Toast.LENGTH_SHORT).show();return;}
        runUpdateWork("Checking for updates","Connecting to GitHub…",progress->Updates.check(),r->{availableUpdate=r;UpdateAlerts.publish(this,r);updateButtonLabel();info("Synced · "+now());if(r==null)new PrivacyDialogBuilder().setTitle("Software update").setMessage("Version "+BuildConfig.VERSION_NAME+" is current. No newer published release found.").setPositiveButton("OK",null).show();else offerUpdate(r);});
    }
    private void offerUpdate(Updates.Release r){
        if(!online)return;if(busy){Toast.makeText(this,"Another operation is running. Try again shortly.",Toast.LENGTH_SHORT).show();return;}
        new PrivacyDialogBuilder().setTitle("Software update "+r.version).setMessage("Current version: "+BuildConfig.VERSION_NAME+"\\nDownload the signed update from your GitHub repository? The package, version, checksum and signing certificate will be checked before Android asks you to install it.").setNegativeButton("Cancel",null).setPositiveButton("Download and install",(d,w)->runUpdateWork("Downloading version "+r.version,"Connecting to GitHub…",progress->Updates.download(this,r,progress),file->{pendingUpdate=file;pendingVersion=r.version;requestUpdateInstall();})).show();
    }
    private void requestUpdateInstall(){
        if(!online||pendingUpdate==null||!resumed){info("Update downloaded. Check for updates again when ready.");return;}
        if(!getPackageManager().canRequestPackageInstalls()){
            new PrivacyDialogBuilder().setTitle("Android installation permission").setMessage("Android requires permission to install an update from this app. You can allow it for MTG Collection Manager only, then return. Keep Play Protect enabled. You can turn this permission off after updating.").setNegativeButton("Cancel",null).setPositiveButton("Open settings",(d,w)->{try{externalRequest=true;startActivityForResult(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+getPackageName())),UPDATE_PERMISSION);}catch(Exception e){externalRequest=false;error("Installation settings unavailable",e);}}).show();return;
        }
        File file=pendingUpdate;String version=pendingVersion;
        runUpdateWork("Preparing installation","Verifying signed APK…",progress->{Updates.verify(this,file,version);return file;},verified->{if(!resumed||!online){info("Update ready; reopen the update checker to install.");return;}Uri uri=FileProvider.getUriForFile(this,BuildConfig.APPLICATION_ID+".photos",verified);Intent i=new Intent(Intent.ACTION_VIEW);i.setDataAndType(uri,"application/vnd.android.package-archive");i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);i.setClipData(ClipData.newRawUri("verified update",uri));try{startActivity(i);info("Confirm the update in Android.");}catch(Exception e){error("Installer unavailable",e);}});
    }

    private boolean collectionVisible=false,privacyMode=false,loginVisible=false,passwordEntered=false;
    private final Set<Dialog> openDialogs=new HashSet<>();
    private Dialog toolsDialog;
    private boolean secureScreen(){return !resumed||privacyMode||(!collectionVisible&&(!loginVisible||passwordEntered));}
    private void protect(Window w){if(w==null)return;if(secureScreen())w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);else w.clearFlags(WindowManager.LayoutParams.FLAG_SECURE);}
    private void updateScreenshotProtection(){protect(getWindow());Iterator<Dialog> it=openDialogs.iterator();while(it.hasNext()){Dialog d=it.next();if(!d.isShowing())it.remove();else protect(d.getWindow());}}
    private void showProtectedDialog(AlertDialog d){protect(d.getWindow());d.show();openDialogs.add(d);updateScreenshotProtection();}
    private final class PrivacyDialogBuilder extends AlertDialog.Builder {
        PrivacyDialogBuilder(){super(MainActivity.this);}
        @Override public AlertDialog show(){AlertDialog d=create();showProtectedDialog(d);return d;}
    }
    private void togglePrivacy(){privacyMode=!privacyMode;getSharedPreferences("privacy",MODE_PRIVATE).edit().putBoolean("block_collection_screenshots",privacyMode).apply();updateScreenshotProtection();info(privacyMode?"Privacy mode on · screenshots blocked":"Privacy mode off · collection screenshots allowed");}
    private String privacyLabel(){return "Privacy mode: "+(privacyMode?"ON · screenshots blocked":"OFF · screenshots allowed");}

    private File scanFile;
    private Uri scanUri;
    private LinearLayout root;
    private TextView status,summary,themeText;
    private LinearLayout orderedSummary;
    private TextView orderedMarketText,orderedPaidText,orderedNote,filteredMarketLabel,filteredSecondLabel;
    private ProgressBar collectionProgress;
    private AbsListView list;
    private boolean gridView=true;
    private String revealPurchased="";
    private String displayedDeck="";
    private boolean listOptionsExpanded=false;
    private ScrollView listOptionsScroll;
    private Button listOptionsButton;
    private TextView compactFilterState;
    private void updateCompactFilterState(){
        if(compactFilterState==null)return;
        ArrayList<String> labels=new ArrayList<>();
        if(!"All".equals(mode))labels.add(mode);
        if(!"Deck order".equals(sortMode))labels.add(sortMode);
        compactFilterState.setText(String.join(" · ",labels));
        compactFilterState.setVisibility(!listOptionsExpanded&&!labels.isEmpty()?View.VISIBLE:View.GONE);
    }
    private void setListOptionsExpanded(boolean expanded){
        listOptionsExpanded=expanded;
        if(listOptionsScroll!=null)listOptionsScroll.setVisibility(expanded?View.VISIBLE:View.GONE);
        if(listOptionsButton!=null){
            listOptionsButton.setText(expanded?"Hide options":"List options");
            listOptionsButton.setContentDescription(expanded?"Hide list options":"Show list options");
        }
        updateCompactFilterState();
    }
    private String themeName="";
    private String sortMode="Deck order";
    private TextView boldText(String value,int size,int color){TextView t=text(value,size,color);t.setTypeface(null,Typeface.BOLD);return t;}
    private LinearLayout horizontal(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);return l;}
    private void half(LinearLayout row,View v){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,-2,1);p.setMargins(dp(3),dp(2),dp(3),dp(2));row.addView(v,p);}
    private Button compactButton(String title,Runnable r){
        Button b=button(title,r);b.setTextSize(13);b.setMinHeight(dp(44));b.setMinimumHeight(dp(44));b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(dp(5),dp(3),dp(5),dp(3));b.setSingleLine(true);b.setEllipsize(android.text.TextUtils.TruncateAt.END);return b;
    }
    private void toggleView(){if(busy){info("Wait for the current sync, then switch view.");return;}gridView=!gridView;listOptionsExpanded=false;getPreferences(MODE_PRIVATE).edit().putBoolean("grid_view",gridView).apply();showCollection();}
    private void editQuantities(JSONObject card,int initialOwned,int initialOrdered){
        if(!online||current==null||busy){info("Wait for sync before changing quantities.");return;}
        String deckId=current.optString("id");JSONObject before=state();
        CardSheet sheet=new CardSheet(card.optString("name"),"Deck requires "+card.optInt("qty")+" · Edit quantities",true);
        QuantityControls q=new QuantityControls(sheet.content,card,before,initialOwned,initialOrdered,true);
        sheet.guard(q::dirty);sheet.save.setOnClickListener(v->{if(!online||busy||current==null||!deckId.equals(current.optString("id"))){info("Wait for sync and try again.");return;}try{JSONObject patch=q.patch();sheet.dialog.dismiss();if(patch.length()>0)savePatch(patch,false);}catch(Exception e){q.have.setError("Enter whole numbers from 0 to 999.");}});
        sheet.show(460,.65f);
    }
    private void quickStatus(JSONObject card,int copy,boolean owned,boolean ordered){
        if(!online||current==null||busy){info("Wait for sync before changing status.");return;}
        if(copy<0||copy>=card.optInt("qty"))return;
        JSONObject saved=state();int a=DeckLogic.totalOwned(card,saved),b=DeckLogic.totalOrdered(card,saved);boolean wasOwned=saved.optBoolean(DeckLogic.key(card,copy)),wasOrdered=DeckLogic.isOrdered(card,copy,saved);
        if(ordered&&!wasOrdered){editQuantities(card,a,Math.min(DeckLogic.MAX_COPIES,b+1));return;}
        if(card.optInt("qty")>1||a>1||b>1||DeckLogic.extra(saved,DeckLogic.extraOwnedKey(card))>0||DeckLogic.extra(saved,DeckLogic.extraOrderedKey(card))>0){editQuantities(card,owned&&!wasOwned?Math.min(DeckLogic.MAX_COPIES,a+1):a,owned&&!wasOwned&&wasOrdered?Math.max(0,b-1):b);return;}
        try{savePatch(DeckLogic.quantityPatch(card,saved,owned?1:0,ordered?1:0),false);}catch(Exception e){error("Status not saved",e);}
    }

    private CardAdapter adapter;
    private int bg=0xff111815,panel=0xff192820,accent=0xffb5e0a3;
    private double rate=Double.NaN;
    private String marketAt="";
    private final Runnable tick=new Runnable(){public void run(){if(resumed&&online&&!busy&&!externalRequest&&getWindow().getDecorView().hasWindowFocus()){maybeOfferNotifiedUpdate();refresh(false);}timer.postDelayed(this,20000);}};
    interface Work<T>{T get()throws Exception;} interface Done<T>{void done(T value)throws Exception;}
    @Override public void onCreate(Bundle b){super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);privacyMode=getSharedPreferences("privacy",MODE_PRIVATE).getBoolean("block_collection_screenshots",false);gridView=getPreferences(MODE_PRIVATE).getBoolean("grid_view",true);vault=new OfflineVault(this);sessionVault=new SessionVault(this);purgePhotos();showLogin();UpdateAlerts.configure(this);receiveUpdateIntent(getIntent());timer.postDelayed(tick,20000);}
    @Override @SuppressWarnings("deprecation") public void onBackPressed(){
        if(busy){info("An operation is in progress. Please finish it first.");return;}
        if(collectionVisible){
            if(current!=null&&listOptionsExpanded){setListOptionsExpanded(false);return;}
            if(current!=null&&query.isEmpty()&&"All".equals(mode)){goHome();return;}
            if(!query.isEmpty()||!"All".equals(mode)){query="";mode="All";if(list!=null)list.setSelection(0);showCollection();return;}
            new PrivacyDialogBuilder().setTitle("Leave collection?").setMessage("Your saved collection stays intact.").setNegativeButton("Stay",null).setPositiveButton("Leave",(d,w)->moveTaskToBack(true)).show();return;
        }
        if(!loginVisible){signOutLocal();return;}
        super.onBackPressed();
    }
    @Override protected void onResume(){super.onResume();resumed=true;updateScreenshotProtection();UpdateAlerts.configure(this);if(online){checkUpdatesInBackground();maybeOfferNotifiedUpdate();}if(online&&!busy&&!externalRequest&&getWindow().getDecorView().hasWindowFocus())refresh(false);}
    @Override protected void onPause(){resumed=false;updateScreenshotProtection();super.onPause();}
    @Override protected void onStop(){super.onStop();resumed=false;if(offline){clearPrivate();showLogin();}}
    @Override protected void onDestroy(){dismissCardSheet();dismissUpdateProgress();if(toolsDialog!=null)toolsDialog.dismiss();generation++;if(sessionPrompt!=null)sessionPrompt.cancel();timer.removeCallbacksAndMessages(null);images.shutdownNow();priceSearchWorker.shutdownNow();super.onDestroy();}
    private void purgePhotos(){File dir=new File(getCacheDir(),"scan");File[] files=dir.listFiles();if(files!=null)for(File f:files)f.delete();}
    private int dp(float n){return (int)(n*getResources().getDisplayMetrics().density+.5f);}
    private TextView text(String value,int size,int color){TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(4),0,dp(4));return t;}
    private GradientDrawable round(int color,int border){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(10));d.setStroke(dp(1),border);return d;}
    private Button button(String title,Runnable r){Button b=new Button(this);b.setAllCaps(false);b.setText(title);b.setTextColor(0xfff4f5f2);b.setBackground(round(panel,accent));b.setMinHeight(dp(46));b.setPadding(dp(12),dp(7),dp(12),dp(7));b.setOnClickListener(v->r.run());LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(0,dp(4),0,dp(4));b.setLayoutParams(p);return b;}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private void base(boolean scrolling){root=column();root.setPadding(dp(14),dp(12),dp(14),dp(12));root.setBackgroundColor(bg);if(scrolling){ScrollView sv=new ScrollView(this);sv.setFillViewport(true);sv.addView(root);setContentView(sv);}else setContentView(root);getWindow().setStatusBarColor(bg);getWindow().setNavigationBarColor(bg);}
    private void heading(String title){TextView h=text(title,25,0xfff3f5f1);h.setTypeface(null,Typeface.BOLD);root.addView(h);}
    private EditText input(String hint,int type){EditText e=new EditText(this);e.setHint(hint);e.setInputType(type);e.setSingleLine(true);e.setTextColor(0xfff3f5f1);e.setHintTextColor(0xffadb5ad);e.setPadding(dp(8),dp(8),dp(8),dp(8));e.setMinHeight(dp(48));return e;}
    private void info(String s){if(status!=null)status.setText(s);}
    private void error(String title,Exception e){if(isFinishing())return;String m=e.getMessage();if(m==null)m="Operation failed";new PrivacyDialogBuilder().setTitle(title).setMessage(m).setPositiveButton("OK",null).show();}
    private <T> void run(String message,Work<T> task,Done<T> done){if(isFinishing())return;if(busy){info("An operation is in progress. Try again when it finishes.");return;}busy=true;int token=generation;info(message);worker.execute(()->{try{T result=task.get();runOnUiThread(()->{if(token!=generation||isFinishing())return;busy=false;try{done.done(result);}catch(Exception e){info("Action failed");error("Action failed",e);}});}catch(Exception e){runOnUiThread(()->{if(token!=generation||isFinishing())return;busy=false;if(e instanceof Api.AuthRequired){clearPrivate();showLogin();info(e.getMessage());}else{info("Not completed — retry when ready");error("Action failed",e);}});}});}
    private void clearPrivate(){dismissCardSheet();dismissUpdateProgress();if(toolsDialog!=null)toolsDialog.dismiss();availableUpdate=null;checkingUpdates=false;lastUpdateCheck=0;openUpdateRequested=false;updateButton=null;pendingUpdate=null;pendingVersion=null;collectionVisible=false;loginVisible=false;passwordEntered=false;updateScreenshotProtection();generation++;busy=false;online=false;offline=false;current=null;decks=new JSONArray();prints.clear();artCache.evictAll();query="";mode="All";revealPurchased="";displayedDeck="";listOptionsExpanded=false;listOptionsScroll=null;listOptionsButton=null;compactFilterState=null;list=null;adapter=null;marketAt="";offlineAt="";rate=Double.NaN;bg=0xff111815;panel=0xff192820;accent=0xffb5e0a3;}
    private TextView loginText(String value,int size,int color,boolean bold){
        TextView t=text(value,size,color);t.setGravity(Gravity.CENTER);if(bold)t.setTypeface(null,Typeface.BOLD);return t;
    }
    private void loginSpace(LinearLayout parent,int height){parent.addView(new View(this),new LinearLayout.LayoutParams(-1,dp(height)));}
    private Button loginButton(String label,Runnable action,boolean primary){
        Button b=button(label,action);b.setTextSize(15);b.setMinHeight(dp(52));b.setMinimumHeight(dp(52));
        b.setBackground(round(primary?accent:panel,primary?accent:blend(panel,accent,.36f)));
        b.setTextColor(primary?0xff16251a:0xffe8f1e6);b.setTypeface(null,primary?Typeface.BOLD:Typeface.NORMAL);return b;
    }
    private EditText loginField(LinearLayout parent,String label,String hint,int type){
        TextView l=text(label,13,0xffd6e4d5);parent.addView(l);EditText field=input(hint,type);
        field.setBackground(round(bg,blend(panel,accent,.35f)));field.setPadding(dp(12),dp(10),dp(12),dp(10));field.setTextSize(16);
        parent.addView(field,new LinearLayout.LayoutParams(-1,-2));return field;
    }
    private void showLogin(){
        // Block captures until the previous screen has been replaced.
        collectionVisible=false;loginVisible=false;passwordEntered=false;updateScreenshotProtection();
        bg=0xff111815;panel=0xff192820;accent=0xffb5e0a3;
        base(true);root.setPadding(dp(22),dp(20),dp(22),dp(18));root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setFocusableInTouchMode(true);root.requestFocus();
        LinearLayout content=column();int available=getResources().getConfiguration().screenWidthDp-44;
        root.addView(content,new LinearLayout.LayoutParams(dp(Math.max(1,Math.min(400,available))),-2));
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        loginSpace(content,12);
        ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.app_icon);logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);content.addView(logo,new LinearLayout.LayoutParams(dp(88),dp(88)));
        loginSpace(content,6);
        content.addView(loginText("MTG COLLECTION",12,accent,true));
        content.addView(loginText("Welcome back",30,0xfff4f7f1,true));
        content.addView(loginText("Your decks. Your cards. Your collection.",14,0xffb7c8b9,false));
        loginSpace(content,18);
        LinearLayout card=column();card.setPadding(dp(16),dp(14),dp(16),dp(14));card.setBackground(round(panel,blend(panel,accent,.25f)));content.addView(card,new LinearLayout.LayoutParams(-1,-2));
        boolean remembered=sessionVault.exists();
        card.addView(text(remembered?"Unlock your collection":"Sign in to your collection",19,0xfff4f7f1));
        status=text(remembered?"Use your fingerprint to continue.":"Sign in with your existing account.",13,0xffb7c8b9);card.addView(status);
        if(remembered)card.addView(loginButton("Sign in with fingerprint",this::fingerprintLogin,true));
        LinearLayout credentials=column();
        EditText email=loginField(credentials,"Email address","Email",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        email.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS);
        loginSpace(credentials,6);
        EditText pass=loginField(credentials,"Password","Password",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setAutofillHints(View.AUTOFILL_HINT_PASSWORD);
        pass.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){passwordEntered=s.length()>0;updateScreenshotProtection();}
            public void afterTextChanged(Editable e){}
        });
        loginSpace(credentials,8);
        credentials.addView(loginButton("Sign in",()->{
            if(busy)return;String address=email.getText().toString().trim(),password=pass.getText().toString();
            if(address.isEmpty()||password.isEmpty()){info("Enter your email and password.");return;}
            pass.setText("");run("Signing in…",()->{sessionVault.delete();return api.signIn(address,password);},f->{factor=f;showMfa();});
        },!remembered));
        if(remembered){
            Button fallback=loginButton("Use email and password",()->{},false);
            credentials.setVisibility(View.GONE);card.addView(fallback);
            fallback.setOnClickListener(v->{if(busy)return;boolean open=credentials.getVisibility()==View.VISIBLE;if(open){pass.setText("");credentials.setVisibility(View.GONE);fallback.setText("Use email and password");}else{credentials.setVisibility(View.VISIBLE);fallback.setText("Hide password login");}});
        }
        card.addView(credentials,new LinearLayout.LayoutParams(-1,-2));
        if(remembered){Button forget=loginButton("Forget saved login",this::forgetLogin,false);forget.setTextSize(13);card.addView(forget);}
        if(vault.exists()){
            loginSpace(content,12);LinearLayout offlineCard=column();offlineCard.setPadding(dp(12),dp(8),dp(12),dp(8));offlineCard.setBackground(round(panel,blend(panel,accent,.25f)));content.addView(offlineCard,new LinearLayout.LayoutParams(-1,-2));
            offlineCard.addView(text("Offline collection",16,0xffe8f1e6));
            offlineCard.addView(loginButton("Unlock offline copy",()->{if(busy)return;busy=true;vault.open(new OfflineVault.Result(){public void success(String s){busy=false;try{JSONObject snap=new JSONObject(s);decks=snap.getJSONArray("decks");offlineAt=snap.getString("saved_at");offline=true;online=false;chooseFirst();showCollection();}catch(Exception e){error("Offline copy invalid",e);}}public void fail(String s){busy=false;info(s);}});},false));
            offlineCard.addView(loginButton("Delete offline copy",()->new PrivacyDialogBuilder().setMessage("Delete the saved copy on this phone? Your online collection stays intact.").setNegativeButton("Cancel",null).setPositiveButton("Delete",(d,w)->{vault.delete();showLogin();}).show(),false));
        }
        loginSpace(content,14);
        content.addView(loginText("PRIVATE COLLECTION  •  ENCRYPTED LOGIN",11,accent,true));
        content.addView(loginText("Version "+BuildConfig.VERSION_NAME+"  ·  Two-factor authentication",12,0xffb7c8b9,false));
        content.addView(loginText("Set up your account in the web app. Passwords and authenticator secrets are never stored.",12,0xffb7c8b9,false));
        loginVisible=true;updateScreenshotProtection();
    }
    private void showMfa(){collectionVisible=false;loginVisible=false;passwordEntered=false;updateScreenshotProtection();base(true);heading("Authenticator verification");status=text("Enter the six-digit code from your existing authenticator.",15,0xffc3cec4);root.addView(status);EditText otp=input("Six-digit code",InputType.TYPE_CLASS_NUMBER);otp.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});root.addView(otp);root.addView(button("Verify",()->{String code=otp.getText().toString().trim();if(!code.matches("[0-9]{6}")){info("Enter all six digits.");return;}otp.setText("");run("Verifying…",()->{api.verify(factor,code);return api.decks();},d->{decks=d;online=true;offline=false;chooseFirst();showCollection();refreshPrices();});}));root.addView(button("Cancel",()->{signOutLocal();}));}
    private void chooseFirst(){current=null;}
    private void adopt(JSONArray data){String id=current==null?"":current.optString("id");decks=data;current=null;for(int i=0;i<data.length();i++){JSONObject d=data.optJSONObject(i);if(d!=null&&d.optString("id").equals(id)){current=d;break;}}if(current==null)chooseFirst();}
    private void replaceDeck(JSONObject row){for(int i=0;i<decks.length();i++)if(decks.optJSONObject(i).optString("id").equals(row.optString("id"))){try{decks.put(i,row);}catch(Exception ignored){}current=row;return;}decks.put(row);current=row;}
    private void refresh(boolean manual){if(!online||busy)return;run("Checking cloud…",api::decks,d->{String before=decks.toString();adopt(d);if(!before.equals(decks.toString())){showCollection();refreshPrices();}else info("Synced · "+now());});}
    private String now(){return java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(new Date());}
    private JSONArray cards(){return current==null?new JSONArray():current.optJSONArray("cards");}
    private JSONObject state(){return current==null?new JSONObject():DeckLogic.state(current);}
    private JSONObject actual(JSONObject c,int i){try{return DeckLogic.actual(c,i,state());}catch(Exception e){return c;}}
    private JSONObject printing(JSONObject c,int i){return prints.get(DeckLogic.printKey(actual(c,i)));}
    private String currency(double n){return String.format(Locale.UK,"%,.2f %s",Double.isFinite(rate)?n*rate:n,Double.isFinite(rate)?"NOK":"EUR");}
    private double price(JSONObject p,JSONObject v){if(p==null)return Double.NaN;JSONObject prices=p.optJSONObject("prices");if(prices==null)return Double.NaN;String f=v.optString("finish","unspecified");if(f.equals("unspecified")){JSONArray finishes=p.optJSONArray("finishes");f=finishes!=null&&finishes.toString().contains("\"nonfoil\"")?"nonfoil":finishes!=null&&finishes.toString().contains("\"foil\"")?"foil":"etched";}return prices.optDouble(f.equals("nonfoil")?"eur":"eur_"+f,Double.NaN);}
    private String art(JSONObject p){if(p==null)return null;JSONObject a=p.optJSONObject("image_uris");if(a==null&&p.optJSONArray("card_faces")!=null){JSONObject face=p.optJSONArray("card_faces").optJSONObject(0);a=face==null?null:face.optJSONObject("image_uris");}return a==null?null:a.optString(gridView?"normal":"small",a.optString("small",null));}
    private static int blend(int a,int b,float amount){return Color.rgb(Math.round(Color.red(a)*(1-amount)+Color.red(b)*amount),Math.round(Color.green(a)*(1-amount)+Color.green(b)*amount),Math.round(Color.blue(a)*(1-amount)+Color.blue(b)*amount));}
    private void applyTheme(){
        bg=0xff111815;panel=0xff192820;accent=0xffb5e0a3;themeName="";
        Set<String> colors=new HashSet<>();boolean found=false;JSONArray ca=cards();String manual=DeckLogic.theme(state());if(manual.equals("main")){themeName="Main theme";return;}
        if(!manual.equals("auto")){found=true;for(char c:manual.toCharArray())if(c!='C')colors.add(String.valueOf(c));}else if(ca!=null&&ca.length()>0){found=true;for(int i=0;i<ca.length();i++){JSONObject c=ca.optJSONObject(i);JSONObject p=c==null?null:printing(c,0);JSONArray ids=p==null?null:p.optJSONArray("color_identity");if(ids==null){found=false;break;}for(int j=0;j<ids.length();j++)colors.add(ids.optString(j));}}
        if(!found)return;
        String colorKey="";StringBuilder names=new StringBuilder();String[] colorIds={"W","U","B","R","G"},colorNames={"White","Blue","Black","Red","Green"};for(int i=0;i<colorIds.length;i++)if(colors.contains(colorIds[i])){colorKey+=colorIds[i];if(names.length()>0)names.append(" / ");names.append(colorNames[i]);}String guild="";switch(colorKey){case "WU":guild="Azorius";break;case "WB":guild="Orzhov";break;case "WR":guild="Boros";break;case "WG":guild="Selesnya";break;case "UB":guild="Dimir";break;case "UR":guild="Izzet";break;case "UG":guild="Simic";break;case "BR":guild="Rakdos";break;case "BG":guild="Golgari";break;case "RG":guild="Gruul";break;case "WUB":guild="Esper";break;case "WUR":guild="Jeskai";break;case "WUG":guild="Bant";break;case "WBR":guild="Mardu";break;case "WBG":guild="Abzan";break;case "WRG":guild="Naya";break;case "UBR":guild="Grixis";break;case "UBG":guild="Sultai";break;case "URG":guild="Temur";break;case "BRG":guild="Jund";break;case "WUBRG":guild="Five-color";break;}themeName=(colors.isEmpty()?"Colorless":(guild.isEmpty()?"":guild+" · ")+names)+(manual.equals("auto")?" · Auto":" · Custom");
        if(colors.isEmpty()){accent=0xffd0dbe6;bg=0xff191d24;panel=0xff272e38;return;}
        String[] ids={"W","U","B","R","G"};
        int[] tones={0xff9c8045,0xff326fb8,0xff65527a,0xffb94b40,0xff398c4b};
        int[] lights={0xfff6e1ae,0xffa3d0ff,0xffd1bce7,0xffffb39e,0xffb5e0a3};
        int r=0,g=0,b=0,ar=0,ag=0,ab=0,n=0;
        for(int i=0;i<ids.length;i++)if(colors.contains(ids[i])){int v=tones[i],l=lights[i];r+=Color.red(v);g+=Color.green(v);b+=Color.blue(v);ar+=Color.red(l);ag+=Color.green(l);ab+=Color.blue(l);n++;}
        if(n==0)return;
        int tone=Color.rgb(r/n,g/n,b/n);
        int baseColor=colors.contains("B")?0xff101015:0xff12161b;
        bg=blend(baseColor,tone,.18f);panel=blend(baseColor,tone,.34f);accent=Color.rgb(ar/n,ag/n,ab/n);
    }
    private void goHome(){if(busy){info("Wait for the current operation to finish.");return;}current=null;query="";mode="All";showCollection();}
    private void renderHome(){
        list=null;adapter=null;
        root.addView(boldText("Your collection",24,0xfff3f5f1));
        int deckCount=0,wishCount=0;for(int i=0;i<decks.length();i++){if(DeckLogic.isWishlist(decks.optJSONObject(i)))wishCount++;else deckCount++;}
        root.addView(text(deckCount+" decks · "+wishCount+" wishlists",14,accent));
        if(online){LinearLayout create=horizontal();half(create,compactButton("New list",()->openWishlist(true)));half(create,compactButton("Make a deck",this::makeDeck));root.addView(create);LinearLayout manage=horizontal();half(manage,compactButton("Search cards",this::openCardPriceSearch));Button delete=compactButton("Delete lists",this::chooseListsToDelete);delete.setEnabled(decks.length()>0);half(manage,delete);root.addView(manage);}
        ScrollView scroll=new ScrollView(this);LinearLayout content=column();scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if(decks.length()==0)content.addView(text("No lists yet. Create a wishlist or import a deck.",15,0xffc3cec4));
        for(boolean wishlist:new boolean[]{false,true}){
            content.addView(boldText(wishlist?"Wishlists":"Decks",17,accent));
            boolean any=false;
            for(int i=0;i<decks.length();i++){JSONObject row=decks.optJSONObject(i);if(row==null||DeckLogic.isWishlist(row)!=wishlist)continue;any=true;
                JSONArray ca=row.optJSONArray("cards");int total=0;if(ca!=null)for(int j=0;j<ca.length();j++){JSONObject card=ca.optJSONObject(j);if(card!=null)total+=card.optInt("qty");}
                Button open=button(row.optString("title")+" · "+total+" cards",()->{if(busy)return;current=row;query="";mode="All";showCollection();if(online)refreshPrices();});content.addView(open);
            }
            if(!any)content.addView(text(wishlist?"No wishlists yet.":"No decks yet.",13,0xffc3cec4));
        }
        updateButton=button("Update available",()->{if(availableUpdate!=null)offerUpdate(availableUpdate);});root.addView(updateButton);updateButtonLabel();checkUpdatesInBackground();if(online&&UpdateAlerts.enabled(this)&&!UpdateAlerts.prefs(this).getBoolean("asked",false))notificationPermission(false);
    }
    private void showCollection(){
        String deckId=current==null?"":current.optString("id");
        int anchor=list!=null&&deckId.equals(displayedDeck)?list.getFirstVisiblePosition():0;
        if(!deckId.equals(displayedDeck))listOptionsExpanded=false;
        displayedDeck=deckId;
        listOptionsScroll=null;listOptionsButton=null;compactFilterState=null;
        loginVisible=false;passwordEntered=false;applyTheme();base(false);root.setPadding(dp(10),dp(5),dp(10),dp(5));collectionVisible=true;updateScreenshotProtection();
        root.setFocusableInTouchMode(true);root.requestFocus();
        LinearLayout top=horizontal();top.setGravity(Gravity.CENTER_VERTICAL);
        if(current==null){
            TextView brand=boldText("MTG Collection",19,0xfff3f5f1);top.addView(brand,new LinearLayout.LayoutParams(0,-2,1));top.addView(text("v"+BuildConfig.VERSION_NAME,11,accent));
        }else{
            Button home=compactButton("Home",this::goHome);home.setContentDescription("Home · All lists");top.addView(home,new LinearLayout.LayoutParams(dp(58),dp(44)));
            TextView title=boldText(current.optString("title"),16,0xfff3f5f1);title.setMaxLines(2);title.setEllipsize(android.text.TextUtils.TruncateAt.END);title.setGravity(Gravity.CENTER_VERTICAL);title.setPadding(dp(8),0,0,0);top.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        }
        Button more=compactButton("Tools",this::menu);LinearLayout.LayoutParams moreP=new LinearLayout.LayoutParams(dp(62),dp(44));moreP.setMargins(dp(6),0,0,0);top.addView(more,moreP);root.addView(top);
        status=text(offline?"Offline · "+offlineAt+" · read-only":"Synced · "+now(),11,accent);status.setPadding(0,0,0,0);status.setMaxLines(2);root.addView(status);
        if(current==null){renderHome();return;}
        LinearLayout quick=horizontal();quick.setGravity(Gravity.CENTER_VERTICAL);
        EditText search=input("Find a card…",InputType.TYPE_CLASS_TEXT);search.setText(query);search.setTextSize(15);search.setMinHeight(dp(44));search.setPadding(dp(6),dp(3),dp(6),dp(3));search.setSingleLine(true);quick.addView(search,new LinearLayout.LayoutParams(0,dp(44),1));
        listOptionsButton=compactButton("List options",()->{
            if(!listOptionsExpanded){android.view.inputmethod.InputMethodManager keyboard=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);if(keyboard!=null)keyboard.hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();root.requestFocus();}
            setListOptionsExpanded(!listOptionsExpanded);
        });
        LinearLayout.LayoutParams optionsP=new LinearLayout.LayoutParams(dp(110),dp(44));optionsP.leftMargin=dp(6);quick.addView(listOptionsButton,optionsP);root.addView(quick);
        compactFilterState=text("",11,accent);compactFilterState.setPadding(dp(4),0,0,dp(2));root.addView(compactFilterState);
        // Expanded controls scroll within a bounded area, leaving space for cards even on short screens.
        listOptionsScroll=new ScrollView(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int cap=dp(Math.max(100,(int)(getResources().getConfiguration().screenHeightDp*.46f)));
                if(View.MeasureSpec.getMode(heightSpec)!=View.MeasureSpec.UNSPECIFIED)cap=Math.min(cap,View.MeasureSpec.getSize(heightSpec));
                super.onMeasure(widthSpec,View.MeasureSpec.makeMeasureSpec(Math.max(0,cap),View.MeasureSpec.AT_MOST));
            }
        };
        listOptionsScroll.setFillViewport(false);LinearLayout listOptions=column();listOptionsScroll.addView(listOptions,new ScrollView.LayoutParams(-1,-2));root.addView(listOptionsScroll,new LinearLayout.LayoutParams(-1,-2));
        Spinner picker=new Spinner(this);picker.setContentDescription("Select deck or wishlist");
        ArrayList<String> titles=new ArrayList<>();int selected=0;
        for(int i=0;i<decks.length();i++){JSONObject d=decks.optJSONObject(i);titles.add((DeckLogic.isWishlist(d)?"Wishlist · ":"")+d.optString("title"));if(current!=null&&current.optString("id").equals(d.optString("id")))selected=i;}
        picker.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,titles));if(!titles.isEmpty())picker.setSelection(selected);picker.setMinimumHeight(dp(44));listOptions.addView(picker,new LinearLayout.LayoutParams(-1,dp(44)));
        picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> p){}public void onItemSelected(AdapterView<?> p,View v,int pos,long id){JSONObject d=decks.optJSONObject(pos);if(d!=null&&!busy&&(current==null||!current.optString("id").equals(d.optString("id")))){current=d;query="";showCollection();if(online)refreshPrices();}else if(busy&&current!=null&&!current.optString("id").equals(d==null?"":d.optString("id"))){for(int j=0;j<decks.length();j++)if(current.optString("id").equals(decks.optJSONObject(j).optString("id"))){picker.setSelection(j);break;}}}});
        themeText=text(themeName,11,accent);themeText.setPadding(0,0,0,0);listOptions.addView(themeText);themeText.setVisibility(themeName.isEmpty()?View.GONE:View.VISIBLE);
        summary=boldText("",14,0xfff3f5f1);summary.setPadding(0,dp(2),0,dp(2));listOptions.addView(summary);
        collectionProgress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);collectionProgress.setMax(1000);collectionProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));collectionProgress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(blend(bg,accent,.16f)));LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(6));pp.setMargins(0,0,0,dp(3));listOptions.addView(collectionProgress,pp);
        LinearLayout actions=horizontal();half(actions,compactButton("Scan",this::scan));half(actions,compactButton("Statistics",this::showStatistics));half(actions,compactButton("Orders",this::showOrders));Button view=compactButton(gridView?"List":"Grid",this::toggleView);view.setContentDescription(gridView?"Switch to list view":"Switch to grid view");half(actions,view);listOptions.addView(actions);
        if(online&&DeckLogic.isWishlist(current))listOptions.addView(compactButton("Add card to wishlist",()->openWishlist(false)));
        LinearLayout filters=horizontal();Spinner filter=new Spinner(this);filter.setContentDescription("Ownership filter");String[] modes={"All","Missing","Owned","Ordered"};filter.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,modes));filter.setSelection(Arrays.asList(modes).indexOf(mode));half(filters,filter);
        Spinner sorter=new Spinner(this);sorter.setContentDescription("Sort cards");String[] sorts={"Deck order","Name A–Z","Price high","Price low"};sorter.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,sorts));sorter.setSelection(Arrays.asList(sorts).indexOf(sortMode));half(filters,sorter);listOptions.addView(filters,new LinearLayout.LayoutParams(-1,dp(44)));
        orderedSummary=column();orderedSummary.setPadding(dp(10),dp(7),dp(10),dp(7));orderedSummary.setBackground(round(panel,blend(panel,0xffe8c45a,.6f)));LinearLayout metrics=horizontal();LinearLayout marketGroup=column(),paidGroup=column();filteredMarketLabel=text("Market value",11,0xffc3cec4);marketGroup.addView(filteredMarketLabel);orderedMarketText=boldText("",15,0xffe8c45a);marketGroup.addView(orderedMarketText);filteredSecondLabel=text("Cards",11,0xffc3cec4);paidGroup.addView(filteredSecondLabel);orderedPaidText=boldText("",15,0xfff3f5f1);paidGroup.addView(orderedPaidText);metrics.addView(marketGroup,new LinearLayout.LayoutParams(0,-2,1));LinearLayout.LayoutParams secondMetric=new LinearLayout.LayoutParams(0,-2,1);secondMetric.leftMargin=dp(10);metrics.addView(paidGroup,secondMetric);orderedSummary.addView(metrics);orderedNote=text("",11,0xffc3cec4);orderedSummary.addView(orderedNote);for(TextView t:Arrays.asList(filteredMarketLabel,orderedMarketText,filteredSecondLabel,orderedPaidText,orderedNote)){t.setIncludeFontPadding(false);t.setPadding(0,dp(1),0,dp(1));}orderedNote.setPadding(0,dp(5),0,0);orderedSummary.setVisibility(View.GONE);LinearLayout.LayoutParams summaryParams=new LinearLayout.LayoutParams(-1,-2);summaryParams.setMargins(0,dp(2),0,dp(8));listOptions.addView(orderedSummary,summaryParams);
        setListOptionsExpanded(listOptionsExpanded);
        updateButton=button("Update available",()->{if(availableUpdate!=null)offerUpdate(availableUpdate);});root.addView(updateButton);updateButtonLabel();checkUpdatesInBackground();if(online&&UpdateAlerts.enabled(this)&&!UpdateAlerts.prefs(this).getBoolean("asked",false)){notificationPermission(false);}
        adapter=new CardAdapter();
        if(gridView){GridView grid=new GridView(this);grid.setNumColumns(Math.max(1,Math.min(4,(getResources().getConfiguration().screenWidthDp-20)/158)));grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);grid.setHorizontalSpacing(dp(8));grid.setVerticalSpacing(dp(8));list=grid;}
        else{ListView rows=new ListView(this);rows.setDivider(new android.graphics.drawable.ColorDrawable(bg));rows.setDividerHeight(dp(7));list=rows;}
        list.setAdapter(adapter);FrameLayout resultsArea=new FrameLayout(this);root.addView(resultsArea,new LinearLayout.LayoutParams(-1,0,1));resultsArea.addView(list,new FrameLayout.LayoutParams(-1,-1));TextView empty=text("No cards match. Try All or clear your search.",14,0xffc3cec4);empty.setGravity(Gravity.CENTER);empty.setPadding(dp(16),dp(12),dp(16),dp(12));resultsArea.addView(empty,new FrameLayout.LayoutParams(-1,-1));list.setEmptyView(empty);list.setOnItemClickListener((p,v,pos,id)->details(adapter.items.get(pos)));
        if(!revealPurchased.isEmpty()){for(int i=0;i<adapter.items.size();i++)if(revealPurchased.equals(adapter.items.get(i).optString("name"))){anchor=i;break;}revealPurchased="";}
        if(adapter.getCount()>0&&anchor>0)list.setSelection(Math.min(anchor,adapter.getCount()-1));
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int st,int before,int count){query=s.toString();adapter.rebuild();updateFilteredSummary();}public void afterTextChanged(Editable e){}});
        filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> p){}public void onItemSelected(AdapterView<?> p,View v,int pos,long id){String next=(String)p.getItemAtPosition(pos);if(!mode.equals(next)){mode=next;adapter.rebuild();updateFilteredSummary();updateCompactFilterState();list.setSelection(0);}}});
        sorter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> p){}public void onItemSelected(AdapterView<?> p,View v,int pos,long id){String next=(String)p.getItemAtPosition(pos);if(!sortMode.equals(next)){sortMode=next;adapter.rebuild();updateCompactFilterState();}}});
        updateSummary();
    }
    private String valueLabel(double amount,int priced,int count){if(count==0)return currency(0);if(priced==0)return "Unavailable";return currency(amount)+(priced<count?"*":"");}
    private static final class Totals {
        int total,owned,ordered,extraOwned,extraOrdered,priced,ownedPriced,missingPriced,orderedPriced,paidEntries,orderNames,orderCostsKnown,orderCostsComplete;double full,ownedTotal,remaining,orderedTotal,spent,orderedPaid;
    }
    private Totals totals(){
        Totals t=new Totals();JSONArray ca=cards();JSONObject saved=state();
        for(int j=0;j<ca.length();j++){JSONObject c=ca.optJSONObject(j);if(c==null)continue;int q=c.optInt("qty");t.total+=q;t.owned+=DeckLogic.owned(c,saved);t.ordered+=DeckLogic.ordered(c,saved);t.extraOwned+=DeckLogic.extra(saved,DeckLogic.extraOwnedKey(c));t.extraOrdered+=DeckLogic.extra(saved,DeckLogic.extraOrderedKey(c));
            double paid=saved.optDouble(DeckLogic.paid(c),Double.NaN);if(Double.isFinite(paid)){t.spent+=paid;t.paidEntries++;}
            if(DeckLogic.totalOrdered(c,saved)>0){t.orderNames++;JSONObject e=OrderCosts.known(c,saved);if(e!=null){t.orderCostsKnown++;t.orderedPaid+=e.optDouble("nok");if(e.optBoolean("complete"))t.orderCostsComplete++;}}
            for(int i=0;i<q;i++){double p=price(printing(c,i),actual(c,i));if(Double.isFinite(p)){t.priced++;t.full+=p;if(saved.optBoolean(DeckLogic.key(c,i))){t.ownedPriced++;t.ownedTotal+=p;}else if(DeckLogic.isOrdered(c,i,saved)){t.orderedPriced++;t.orderedTotal+=p;}else{t.missingPriced++;t.remaining+=p;}}}}
        return t;
    }
    private void updateSummary(){
        if(current==null){summary.setText("No deck selected");return;}
        Totals t=totals();int pct=t.total==0?0:Math.round(100f*t.owned/t.total);
        collectionProgress.setProgress(t.total==0?0:Math.round(1000f*t.owned/t.total));collectionProgress.setContentDescription("Collection completion: "+pct+" percent");
        summary.setText(t.owned+" / "+t.total+" owned · "+pct+"% · "+t.ordered+" ordered · "+(t.total-t.owned-t.ordered)+" needed");updateFilteredSummary();
    }
    private void statRow(LinearLayout parent,String label,String value,String detail){
        LinearLayout tile=column();tile.setPadding(dp(14),dp(8),dp(14),dp(8));tile.setBackground(round(panel,blend(panel,accent,.25f)));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);parent.addView(tile,lp);
        tile.addView(text(label,14,0xffd6e4d5));tile.addView(boldText(value,22,0xfff4f7f1));tile.addView(text(detail,12,0xffb7c8b9));
    }
    private String orderedPaidLabel(Totals t){if(t.orderNames==0)return "0.00 NOK";if(t.orderCostsKnown==0)return "Not recorded";return String.format(Locale.UK,"%,.2f NOK",t.orderedPaid)+(t.orderCostsComplete<t.orderNames?"*":"");}
    private boolean isBasicLand(JSONObject c){return c.optString("name").trim().matches("(?i)(?:Snow-Covered )?(?:Plains|Island|Swamp|Mountain|Forest|Wastes)");}
    private void updateFilteredSummary(){
        if(orderedSummary==null||current==null)return;
        boolean orderedMode="Ordered".equals(mode),ownedMode="Owned".equals(mode),missingMode="Missing".equals(mode),allMode="All".equals(mode);
        JSONObject saved=state();JSONArray ca=cards();int count=0,names=0,basics=0,priced=0,extras=0,known=0,complete=0;double value=0,paid=0;
        String q=query.toLowerCase(Locale.ROOT);
        for(int j=0;j<ca.length();j++){JSONObject c=ca.optJSONObject(j);if(c==null||!c.optString("name").toLowerCase(Locale.ROOT).contains(q))continue;int copies=0;
            for(int i=0;i<c.optInt("qty");i++){boolean owned=saved.optBoolean(DeckLogic.key(c,i)),ordered=DeckLogic.isOrdered(c,i,saved);
                if(!(allMode||ownedMode&&owned||orderedMode&&ordered||missingMode&&!owned&&!ordered))continue;
                copies++;double price=price(printing(c,i),actual(c,i));if(Double.isFinite(price)){priced++;value+=price;}
            }
            int extra=(allMode||ownedMode?DeckLogic.extra(saved,DeckLogic.extraOwnedKey(c)):0)+(allMode||orderedMode?DeckLogic.extra(saved,DeckLogic.extraOrderedKey(c)):0);
            extras+=extra;copies+=extra;if(copies==0)continue;count+=copies;names++;if(isBasicLand(c))basics+=copies;
            if(orderedMode){JSONObject e=OrderCosts.known(c,saved);if(e!=null){known++;paid+=e.optDouble("nok");if(e.optBoolean("complete"))complete++;}}
        }
        orderedSummary.setVisibility(View.VISIBLE);orderedSummary.setBackground(round(panel,blend(panel,orderedMode?0xffe8c45a:accent,.6f)));
        filteredMarketLabel.setText(missingMode?"Estimated cost to finish":"Market value");
        orderedMarketText.setTextColor(orderedMode?0xffe8c45a:accent);orderedMarketText.setText(valueLabel(value,priced,count));
        filteredSecondLabel.setText(orderedMode?"Amount paid":"Cards");
        orderedPaidText.setText(orderedMode?(names==0?"0.00 NOK":known==0?"Not recorded":String.format(Locale.UK,"%,.2f NOK",paid)+(complete<names?"*":"")):String.valueOf(count));
        orderedNote.setText((orderedMode?count+" cards · ":"")+(count-basics)+" other cards · "+basics+" basic "+(basics==1?"land":"lands")+(q.isEmpty()?"":" · Search results")+(extras>0?" · "+extras+" extra copies not priced":"")+(priced<count?" · "+priced+"/"+count+" priced":"")+(orderedMode&&complete<names?" · Paid cost incomplete":""));
    }
    private String orderedCardValue(JSONObject c,JSONObject saved){int count=DeckLogic.totalOrdered(c,saved),priced=0;double sum=0;for(int i=0;i<c.optInt("qty");i++)if(DeckLogic.isOrdered(c,i,saved)){double p=price(printing(c,i),actual(c,i));if(Double.isFinite(p)){sum+=p;priced++;}}return valueLabel(sum,priced,count);}
    private String orderedCardPaid(JSONObject c,JSONObject saved){JSONObject e=OrderCosts.known(c,saved);return e==null?"Not recorded":String.format(Locale.UK,"%,.2f NOK",e.optDouble("nok"))+(e.optBoolean("complete")?"":"*");}
    private String orderMoney(JSONObject e){return e==null?"Not recorded":e.optString("amount")+" "+e.optString("currency")+" · "+String.format(Locale.UK,"%.2f NOK",e.optDouble("nok"));}
    private void showOrders(){
        if(current==null||busy){info("Wait for sync before opening orders.");return;}
        JSONObject saved=state();JSONArray all=VendorOrders.list(saved);int active=0,pending=0,unassigned=0;
        for(int i=0;i<all.length();i++){JSONObject o=all.optJSONObject(i);if(o!=null&&VendorOrders.pending(o)>0){active++;pending+=VendorOrders.pending(o);}}
        JSONArray ca=cards();for(int i=0;i<ca.length();i++){JSONObject c=ca.optJSONObject(i);if(c!=null)unassigned+=Math.max(0,DeckLogic.totalOrdered(c,saved)-VendorOrders.reserved(saved,c.optString("name")));}
        CardSheet sheet=new CardSheet("Orders",current.optString("title"),false);
        LinearLayout summaryGroup=toolGroup(sheet.content);summaryGroup.setPadding(dp(12),dp(10),dp(12),dp(10));summaryGroup.addView(boldText(active+" active · "+pending+" copies on the way",16,accent));summaryGroup.addView(text(unassigned+" ordered copies not linked to a vendor",13,0xffb7c8b9));
        if(online)sheet.content.addView(button("Create order",()->{sheet.dialog.dismiss();createVendorOrder();}));
        if(all.length()==0)sheet.content.addView(text("No vendor orders yet. Group existing ordered cards or register a new order.",14,0xffb7c8b9));
        for(int i=all.length()-1;i>=0;i--){JSONObject o=all.optJSONObject(i);if(o==null)continue;LinearLayout group=toolGroup(sheet.content);group.setPadding(dp(12),dp(8),dp(12),dp(8));
            group.addView(boldText(o.optString("vendor"),17,0xfff3f5f1));group.addView(text(o.optString("date")+(o.optString("reference").isEmpty()?"":" · "+o.optString("reference")),12,0xffb7c8b9));
            group.addView(boldText(VendorOrders.label(o)+" · "+VendorOrders.pending(o)+" outstanding",14,VendorOrders.pending(o)>0?0xffe8c45a:accent));
            JSONObject goods=o.optJSONObject("goods"),shipping=o.optJSONObject("shipping");if(goods!=null||shipping!=null)group.addView(text("Cards: "+orderMoney(goods)+"\nShipping: "+orderMoney(shipping),12,0xffb7c8b9));
            group.addView(button("View order",()->{sheet.dialog.dismiss();viewVendorOrder(o.optString("id"));}));sheet.content.addView(new View(this),new LinearLayout.LayoutParams(-1,dp(8)));
        }
        sheet.save.setText("Done");sheet.show(740,.9f);
    }
    private interface OrderAction{JSONObject patch(JSONArray cards,JSONObject state)throws Exception;}
    private void commitOrder(String deckId,OrderAction action){
        if(!online||busy||current==null||!deckId.equals(current.optString("id"))){info("Wait for sync before saving an order.");return;}
        run("Checking and saving order…",()->{JSONArray latest=api.decks();JSONObject fresh=null;for(int i=0;i<latest.length();i++){JSONObject d=latest.optJSONObject(i);if(d!=null&&deckId.equals(d.optString("id"))){fresh=d;break;}}if(fresh==null)throw new IOException("Deck no longer available");
            JSONArray ca=fresh.getJSONArray("cards");JSONObject saved=DeckLogic.state(fresh),patch=action.patch(ca,saved);for(int i=0;i<ca.length();i++)OrderCosts.invalidate(ca.getJSONObject(i),saved,patch);return api.patchOrderSnapshot(fresh,patch);
        },row->{replaceDeck(row);mode="All";showCollection();showOrders();});
    }
    private EditText orderText(LinearLayout parent,String label,int type,String value){parent.addView(text(label,13,accent));EditText e=input(label,type);e.setText(value);parent.addView(e);return e;}
    private final class OrderStepper {
        final EditText input;final Button minus,plus;final LinearLayout row;int max;final Runnable changed;
        OrderStepper(String label,int limit,Runnable callback){
            max=limit;changed=callback;row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);
            input=MainActivity.this.input("0",InputType.TYPE_CLASS_NUMBER);input.setText("0");input.setTextSize(16);input.setGravity(Gravity.CENTER);input.setPadding(0,0,0,0);input.setSelectAllOnFocus(true);input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});input.setContentDescription(label+" quantity");input.setBackground(round(bg,blend(panel,accent,.3f)));
            minus=compactButton("−",()->set(value()-1));plus=compactButton("+",()->set(value()+1));minus.setTextSize(22);plus.setTextSize(22);minus.setContentDescription("Decrease "+label);plus.setContentDescription("Increase "+label);
            row.addView(minus,new LinearLayout.LayoutParams(dp(40),dp(48)));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(48),dp(48));p.setMargins(dp(4),0,dp(4),0);row.addView(input,p);row.addView(plus,new LinearLayout.LayoutParams(dp(40),dp(48)));
            input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){update();}public void afterTextChanged(Editable e){}});
            input.setOnFocusChangeListener((v,focus)->{if(!focus){try{set(value());}catch(Exception ignored){}}});update();
        }
        int value(){try{return Integer.parseInt(input.getText().toString().trim());}catch(NumberFormatException e){return 0;}}
        int checked(){int n=value();String raw=input.getText().toString().trim();if(!raw.isEmpty()&&!raw.matches("[0-9]+")||n<0||n>max)throw new IllegalArgumentException("Enter quantities from 0 to "+max+".");return n;}
        void update(){int n=value();minus.setEnabled(n>0);plus.setEnabled(n<max);input.setEnabled(max>0);changed.run();}
        void set(int n){input.setText(String.valueOf(Math.max(0,Math.min(max,n))));}
        void setMax(int n){max=n;set(value());}
    }
    private int bulkOrderQty(JSONObject c,JSONObject saved,boolean link){return link?Math.max(0,DeckLogic.totalOrdered(c,saved)-VendorOrders.reserved(saved,c.optString("name"))):Math.max(0,c.optInt("qty")-DeckLogic.totalOwned(c,saved)-DeckLogic.totalOrdered(c,saved));}

    private void createVendorOrder(){
        if(!online||current==null||busy)return;String deckId=current.optString("id");JSONObject saved=state();JSONArray ca=cards();
        CardSheet sheet=new CardSheet("Create order","Vendor and cards · "+current.optString("title"),true);
        EditText vendor=orderText(sheet.content,"Vendor",InputType.TYPE_CLASS_TEXT,""),reference=orderText(sheet.content,"Order reference (optional)",InputType.TYPE_CLASS_TEXT,""),date=orderText(sheet.content,"Order date (YYYY-MM-DD)",InputType.TYPE_CLASS_DATETIME,java.time.LocalDate.now().toString());
        toolSection(sheet.content,"ORDER COSTS (OPTIONAL)");sheet.content.addView(text("Card subtotal",13,accent));CurrencyFields goods=new CurrencyFields(sheet.content,newMoneyDraft(),true);sheet.content.addView(text("Shipping",13,accent));CurrencyFields shipping=new CurrencyFields(sheet.content,newMoneyDraft(),true);
        sheet.content.addView(text("Vendor totals are separate from recorded card prices to avoid counting the same purchase twice.",12,0xffb7c8b9));
        toolSection(sheet.content,"CARDS");CheckBox existing=new CheckBox(this);existing.setText("Link cards already marked Ordered");existing.setTextColor(0xfff1f3f0);existing.setChecked(true);sheet.content.addView(existing);
        TextView hint=text("Choose quantities from unassigned ordered copies.",12,0xffb7c8b9);sheet.content.addView(hint);
        EditText search=input("Find card…",InputType.TYPE_CLASS_TEXT);sheet.content.addView(search);
        LinearLayout toolbar=horizontal();Button addAll=compactButton("Add all unassigned",()->{}),clear=compactButton("Clear selection",()->{});half(toolbar,addAll);half(toolbar,clear);sheet.content.addView(toolbar);
        TextView selection=text("0 copies selected",13,accent);sheet.content.addView(selection);
        LinearLayout lines=column();sheet.content.addView(lines);ArrayList<JSONObject> choices=new ArrayList<>();ArrayList<OrderStepper> values=new ArrayList<>();ArrayList<View> lineViews=new ArrayList<>();ArrayList<TextView> labels=new ArrayList<>();
        Runnable countSelection=()->{int total=0,names=0;for(OrderStepper q:values){int n=Math.max(0,q.value());total+=n;if(n>0)names++;}selection.setText(total+" copies selected · "+names+" different cards");clear.setEnabled(total>0);};
        for(int i=0;i<ca.length();i++){JSONObject c=ca.optJSONObject(i);if(c==null)continue;String name=c.optString("name");int free=bulkOrderQty(c,saved,true);
            LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(0,dp(4),0,dp(4));TextView label=text(name+"\n"+free+" unassigned ordered",13,0xfff3f5f1);row.addView(label,new LinearLayout.LayoutParams(0,-2,1));OrderStepper count=new OrderStepper(name,free,countSelection);row.addView(count.row);lines.addView(row);choices.add(c);values.add(count);lineViews.add(row);labels.add(label);
        }
        Runnable filter=()->{String q=search.getText().toString().toLowerCase(Locale.ROOT);boolean link=existing.isChecked(),availableForBulk=false;hint.setText(link?"Add all includes every unassigned ordered copy, even when searching.":"Add all selects only copies still needed for the deck.");addAll.setText(link?"Add all unassigned":"Add all missing");for(int i=0;i<choices.size();i++){JSONObject c=choices.get(i);int n=bulkOrderQty(c,saved,link);if(n>0)availableForBulk=true;boolean available=!link||n>0;lineViews.get(i).setVisibility(available&&c.optString("name").toLowerCase(Locale.ROOT).contains(q)?View.VISIBLE:View.GONE);}addAll.setEnabled(availableForBulk);};
        existing.setOnCheckedChangeListener((b,link)->{for(int i=0;i<choices.size();i++){JSONObject c=choices.get(i);OrderStepper step=values.get(i);step.set(0);step.setMax(link?bulkOrderQty(c,saved,true):Math.max(0,999-DeckLogic.totalOrdered(c,saved)));labels.get(i).setText(c.optString("name")+"\n"+bulkOrderQty(c,saved,link)+(link?" unassigned ordered":" still needed"));}filter.run();countSelection.run();});
        addAll.setOnClickListener(v->{for(int i=0;i<choices.size();i++)values.get(i).set(bulkOrderQty(choices.get(i),saved,existing.isChecked()));countSelection.run();});
        clear.setOnClickListener(v->{for(OrderStepper q:values)q.set(0);countSelection.run();});
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){filter.run();}public void afterTextChanged(Editable e){}});filter.run();countSelection.run();
        sheet.save.setText("Save order");sheet.guard(()->true);sheet.save.setOnClickListener(v->{try{JSONArray selected=new JSONArray();for(int i=0;i<choices.size();i++){int n=values.get(i).checked();if(n>0)selected.put(Api.obj("name",choices.get(i).optString("name"),"qty",n,"received",0));}
            JSONObject draft=Api.obj("id",UUID.randomUUID().toString(),"vendor",vendor.getText().toString(),"reference",reference.getText().toString(),"date",date.getText().toString(),"lines",selected,"cancelled",false);JSONObject g=goods.entry(),sh=shipping.entry();if(g!=null)draft.put("goods",g);if(sh!=null)draft.put("shipping",sh);
            boolean link=existing.isChecked();VendorOrders.create(ca,saved,draft,link);sheet.dialog.dismiss();commitOrder(deckId,(c,st)->VendorOrders.create(c,st,draft,link));
        }catch(Exception e){error("Order not saved",e);}});sheet.show(740,.93f);
    }
    private void viewVendorOrder(String id){
        if(current==null||busy)return;String deckId=current.optString("id");JSONObject o=VendorOrders.find(state(),id);if(o==null){showOrders();return;}
        boolean editable=online&&VendorOrders.pending(o)>0;CardSheet sheet=new CardSheet(o.optString("vendor"),VendorOrders.label(o)+" · "+o.optString("date"),editable);
        if(!o.optString("reference").isEmpty())sheet.content.addView(text("Order reference: "+o.optString("reference"),14,accent));
        JSONObject g=o.optJSONObject("goods"),sh=o.optJSONObject("shipping");sheet.content.addView(text("Card subtotal: "+orderMoney(g)+"\nShipping: "+orderMoney(sh),13,0xffb7c8b9));if(g!=null&&sh!=null)sheet.content.addView(boldText(String.format(Locale.UK,"Total: %.2f NOK",g.optDouble("nok")+sh.optDouble("nok")),16,accent));
        toolSection(sheet.content,"CARDS");JSONArray lines=o.optJSONArray("lines");ArrayList<OrderStepper> receive=new ArrayList<>();
        TextView selection=text("0 of "+VendorOrders.pending(o)+" copies selected to receive",13,accent);Runnable countSelection=()->{int total=0;for(OrderStepper q:receive)if(q!=null)total+=Math.max(0,q.value());selection.setText(total+" of "+VendorOrders.pending(o)+" copies selected to receive");};
        if(editable){LinearLayout toolbar=horizontal();Button all=compactButton("Select all remaining",()->{for(OrderStepper q:receive)if(q!=null)q.set(q.max);}),clear=compactButton("Clear selection",()->{for(OrderStepper q:receive)if(q!=null)q.set(0);});half(toolbar,all);half(toolbar,clear);sheet.content.addView(toolbar);sheet.content.addView(selection);}
        for(int i=0;i<lines.length();i++){JSONObject l=lines.optJSONObject(i);int left=l.optInt("qty")-l.optInt("received");LinearLayout group=toolGroup(sheet.content);group.setPadding(dp(10),dp(5),dp(10),dp(5));LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);LinearLayout label=column();label.addView(boldText(l.optString("name"),14,0xfff3f5f1));label.addView(text(l.optInt("received")+" / "+l.optInt("qty")+" received",12,accent));row.addView(label,new LinearLayout.LayoutParams(0,-2,1));
            OrderStepper q=editable&&left>0?new OrderStepper("Receive "+l.optString("name"),left,countSelection):null;if(q!=null)row.addView(q.row);else if(left==0)row.addView(text("Received",12,accent));receive.add(q);group.addView(row);sheet.content.addView(new View(this),new LinearLayout.LayoutParams(-1,dp(6)));}
        countSelection.run();
        Runnable back=()->{sheet.dialog.dismiss();showOrders();};sheet.close.setText("Back");sheet.close.setOnClickListener(v->back.run());sheet.dialog.setOnCancelListener(d->showOrders());
        if(editable){
            sheet.content.addView(button("Unlink order",()->new PrivacyDialogBuilder().setTitle("Unlink this order?").setMessage("Cards stay marked Ordered and can be assigned to another vendor. Received copies and prices are unchanged.").setNegativeButton("Cancel",null).setPositiveButton("Unlink",(d,w)->{sheet.dialog.dismiss();commitOrder(deckId,(c,st)->VendorOrders.unlink(c,st,id));}).show()));
            sheet.save.setText("Confirm receipt");sheet.save.setOnClickListener(v->{try{JSONObject quantities=new JSONObject();for(int i=0;i<lines.length();i++)quantities.put(lines.optJSONObject(i).optString("name"),receive.get(i)==null?0:receive.get(i).checked());VendorOrders.receive(cards(),state(),id,quantities);sheet.dialog.dismiss();commitOrder(deckId,(c,st)->{JSONObject latest=VendorOrders.find(st,id);if(latest==null||!latest.toString().equals(o.toString()))throw new IOException("Order changed. Sync and retry.");return VendorOrders.receive(c,st,id,quantities);});}catch(Exception e){error("Receipt not saved",e);}});
        }else{sheet.save.setText("Done");sheet.save.setOnClickListener(v->back.run());}sheet.show(740,.92f);
    }
    private String[] themeKeys(){java.util.ArrayList<String> keys=new java.util.ArrayList<>();keys.add("main");keys.add("auto");keys.add("C");String ids="WUBRG";for(int n=1;n<=5;n++)for(int mask=1;mask<32;mask++){if(Integer.bitCount(mask)!=n)continue;String k="";for(int i=0;i<5;i++)if((mask&(1<<i))!=0)k+=ids.charAt(i);keys.add(k);}return keys.toArray(new String[0]);}
    private String themeLabel(String key){if("main".equals(key))return "Main theme";if("auto".equals(key))return "Automatic (card colors)";if("C".equals(key))return "Colorless";String[] names={"White","Blue","Black","Red","Green"};String label="";for(int i=0;i<5;i++)if(key.indexOf("WUBRG".charAt(i))>=0)label+=(label.isEmpty()?"":" / ")+names[i];return label;}
    private Spinner themePicker(String selected){Spinner picker=new Spinner(this);picker.setContentDescription("List theme");String[] keys=themeKeys(),labels=new String[keys.length];for(int i=0;i<keys.length;i++)labels[i]=themeLabel(keys[i]);picker.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,labels));picker.setSelection(Math.max(0,Arrays.asList(keys).indexOf(selected)));return picker;}
    private void renameList(){
        if(!online||busy||current==null)return;
        JSONObject target=current;String oldTitle=target.optString("title");
        EditText name=input("List name",InputType.TYPE_CLASS_TEXT);name.setText(oldTitle);name.selectAll();
        LinearLayout body=column();body.setPadding(dp(20),dp(8),dp(20),dp(8));body.addView(name);
        AlertDialog dialog=new PrivacyDialogBuilder().setTitle("Rename list").setView(body).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String title=name.getText().toString().trim();
            if(title.isEmpty()||title.length()>200){name.setError("Enter a name of 1 to 200 characters.");return;}
            if(!online||busy||current==null||!target.optString("id").equals(current.optString("id"))){name.setError("Collection changed. Reopen Rename list.");return;}
            if(title.equals(oldTitle)){dialog.dismiss();return;}
            if(!oldTitle.equals(current.optString("title"))){name.setError("The name changed on another device. Reopen Rename list.");return;}
            JSONObject snapshot=current;dialog.dismiss();run("Renaming list…",()->api.renameList(snapshot,title),row->{replaceDeck(row);showCollection();});
        }));showProtectedDialog(dialog);
    }
    private void changeTheme(){if(!online||busy||current==null)return;JSONObject target=current;Spinner picker=themePicker(DeckLogic.theme(state()));new PrivacyDialogBuilder().setTitle("List theme").setView(picker).setNegativeButton("Cancel",null).setPositiveButton("Save",(dialog,which)->{if(busy||current==null||!target.optString("id").equals(current.optString("id")))return;String key=themeKeys()[picker.getSelectedItemPosition()];run("Saving theme…",()->api.patchOrderSnapshot(target,Api.obj("listTheme",key)),row->{replaceDeck(row);showCollection();});}).show();}
    private void openWishlist(boolean create){
        if(!online||busy||!create&&!DeckLogic.isWishlist(current)){info("Wait for sync before editing a wishlist.");return;}
        String deckId=current==null?"":current.optString("id");CardSheet sheet=new CardSheet(create?"Create wishlist":"Add card to wishlist","Search English paper cards",false);
        EditText title=create?orderText(sheet.content,"Wishlist name",InputType.TYPE_CLASS_TEXT,"Wishlist"):null;
        Spinner theme=create?themePicker("main"):null;if(create){sheet.content.addView(text("List theme",13,accent));sheet.content.addView(theme);}if(create)sheet.content.addView(compactButton("Save empty wishlist",()->{if(busy||!sheet.dialog.isShowing())return;String name=title.getText().toString().trim();if(name.isEmpty()||name.length()>200){title.setError("Enter a wishlist name.");return;}sheet.dialog.dismiss();saveWishlistCard(true,deckId,name,null,themeKeys()[theme.getSelectedItemPosition()]);}));
        EditText query=orderText(sheet.content,"Card name",InputType.TYPE_CLASS_TEXT,"");query.setSingleLine(true);
        TextView notice=text("Find a card, then enter the desired quantity.",13,accent);LinearLayout results=column();
        Button search=button("Search Scryfall",()->{String term=query.getText().toString().trim();if(term.isEmpty()||busy)return;results.removeAllViews();notice.setText("Searching…");
            run("Searching Scryfall…",()->api.scry("/cards/search?unique=cards&order=name&q="+Api.enc("game:paper lang:en "+term.replace("\"","")),null),data->{if(!sheet.dialog.isShowing())return;JSONArray found=data.optJSONArray("data");notice.setText("Choose a card. Change its printing later in card details.");if(found==null||found.length()==0){notice.setText("No matching cards.");return;}
                for(int i=0;i<Math.min(30,found.length());i++){JSONObject d=found.optJSONObject(i);if(d==null||!"en".equals(d.optString("lang")))continue;LinearLayout group=toolGroup(results);group.setPadding(dp(8),dp(6),dp(8),dp(6));LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);row.addView(image,new LinearLayout.LayoutParams(dp(48),dp(68)));loadArt(image,art(d));LinearLayout labels=column();labels.setPadding(dp(8),0,0,0);labels.addView(boldText(d.optString("name"),14,0xfff3f5f1));labels.addView(text(d.optString("set").toUpperCase(Locale.ROOT)+" #"+d.optString("collector_number"),11,accent));row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));group.addView(row);LinearLayout actions=horizontal();OrderStepper quantity=new OrderStepper("Desired copies",250,()->{});quantity.set(1);actions.addView(quantity.row);Button add=compactButton("Add",()->{try{if(busy||!sheet.dialog.isShowing())return;JSONObject card=DeckLogic.wishCard(d,quantity.checked());String name=create?title.getText().toString().trim():"";if(create&&(name.isEmpty()||name.length()>200))throw new IllegalArgumentException("Enter a wishlist name.");sheet.dialog.dismiss();saveWishlistCard(create,deckId,name,card,create?themeKeys()[theme.getSelectedItemPosition()]:"auto");}catch(Exception e){error("Card not added",e);}});actions.addView(add,new LinearLayout.LayoutParams(0,dp(48),1));if(!create&&VendorOrders.card(cards(),d.optString("name"))!=null){add.setEnabled(false);add.setText("Added");}group.addView(actions);results.addView(new View(this),new LinearLayout.LayoutParams(-1,dp(6)));}
            });
        });sheet.content.addView(search);sheet.content.addView(notice);sheet.content.addView(results);sheet.show(740,.93f);
    }
    private void saveWishlistCard(boolean create,String deckId,String name,JSONObject card,String theme){
        if(!online||busy)return;
        run("Saving wishlist…",()->{if(create){JSONArray list=new JSONArray();if(card!=null)list.put(card);return api.add(Api.obj("title",name,"cards",list,"state",Api.obj("wishlistCards",list,"listTheme",theme)));}
            JSONArray latest=api.decks();JSONObject fresh=null;for(int i=0;i<latest.length();i++){JSONObject d=latest.getJSONObject(i);if(deckId.equals(d.optString("id"))){fresh=d;break;}}if(!DeckLogic.isWishlist(fresh))throw new IOException("Wishlist unavailable.");JSONArray list=DeckLogic.addWish(fresh.getJSONArray("cards"),card);return api.patchOrderSnapshot(fresh,Api.obj("wishlistCards",list));
        },row->{replaceDeck(row);query="";mode="All";showCollection();refreshPrices();});
    }
    private void chooseListsToDelete(){
        if(!online||busy||decks.length()==0)return;
        ArrayList<JSONObject> targets=new ArrayList<>();
        for(int i=0;i<decks.length();i++){JSONObject d=decks.optJSONObject(i);if(d!=null)targets.add(d);}
        String[] labels=new String[targets.size()];boolean[] selected=new boolean[targets.size()];
        for(int i=0;i<targets.size();i++){JSONObject d=targets.get(i);labels[i]=(DeckLogic.isWishlist(d)?"Wishlist · ":"Deck · ")+d.optString("title");}
        AlertDialog dialog=new PrivacyDialogBuilder().setTitle("Delete lists").setMultiChoiceItems(labels,selected,(d,which,checked)->{selected[which]=checked;boolean any=false;for(boolean b:selected)any|=b;((AlertDialog)d).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(any);})
            .setNegativeButton("Cancel",null).setPositiveButton("Review deletion",(d,w)->{ArrayList<JSONObject> chosen=new ArrayList<>();for(int i=0;i<targets.size();i++)if(selected[i])chosen.add(targets.get(i));confirmDeleteLists(chosen);}).create();
        showProtectedDialog(dialog);dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
    }
    private void deleteWishlist(){
        if(!online||busy||current==null)return;
        confirmDeleteLists(Collections.singletonList(current));
    }
    private void confirmDeleteLists(List<JSONObject> targets){
        if(!online||busy||targets.isEmpty())return;
        StringBuilder names=new StringBuilder();
        for(JSONObject d:targets)names.append("• ").append(d.optString("title")).append("\n");
        new PrivacyDialogBuilder().setTitle("Permanently delete "+targets.size()+(targets.size()==1?" list?":" lists?"))
            .setMessage(names+"\nAll cards, ownership, purchases and order history in these lists will be removed from every device. This cannot be undone.")
            .setNegativeButton("Cancel",null).setPositiveButton("Delete",(dialog,which)->deleteSelectedLists(targets)).show();
    }
    private static final class ListDeletionResult {
        final Set<String> deleted=new HashSet<>();JSONArray latest;String warning="";
    }
    private void deleteSelectedLists(List<JSONObject> targets){
        if(!online||busy||targets.isEmpty())return;
        run("Deleting lists…",()->{
            ListDeletionResult result=new ListDeletionResult();
            // Validate every confirmed revision before making any destructive request.
            ListDeletionPlan.validate(targets,api.decks());
            for(JSONObject target:targets){try{api.deleteWishlist(target);result.deleted.add(target.getString("id"));}catch(Api.AuthRequired e){throw e;}catch(Exception e){result.warning="Stopped after a list could not be confirmed deleted. Sync before retrying.";break;}}
            try{result.latest=api.decks();}catch(Api.AuthRequired e){throw e;}catch(Exception e){result.warning+=(result.warning.isEmpty()?"":" ")+"Could not refresh the collection. Sync when connected.";}
            return result;
        },result->{
            if(result.latest==null){JSONArray remaining=new JSONArray();for(int i=0;i<decks.length();i++){JSONObject row=decks.optJSONObject(i);if(row!=null&&!result.deleted.contains(row.optString("id")))remaining.put(row);}adopt(remaining);}else adopt(result.latest);
            query="";mode="All";showCollection();refreshPrices();
            String message="Confirmed deleted: "+result.deleted.size()+" of "+targets.size()+" list"+(targets.size()==1?"":"s")+".";
            if(!result.warning.isEmpty())new PrivacyDialogBuilder().setTitle("Deletion result").setMessage(message+" "+result.warning).setPositiveButton("OK",null).show();else info(message);
        });
    }
    private void removeWishlistCard(JSONObject card){
        if(!online||busy||!DeckLogic.isWishlist(current)||!DeckLogic.canRemoveWish(card,state()))return;String deckId=current.optString("id");
        new PrivacyDialogBuilder().setTitle("Remove from wishlist?").setMessage(card.optString("name")).setNegativeButton("Cancel",null).setPositiveButton("Remove",(dialog,which)->run("Removing card…",()->{
            JSONArray latest=api.decks();JSONObject fresh=null;for(int i=0;i<latest.length();i++){JSONObject d=latest.getJSONObject(i);if(deckId.equals(d.optString("id"))){fresh=d;break;}}if(!DeckLogic.isWishlist(fresh))throw new IOException("Wishlist unavailable.");JSONArray list=fresh.getJSONArray("cards"),out=new JSONArray();JSONObject saved=DeckLogic.state(fresh),target=VendorOrders.card(list,card.optString("name"));if(target==null||!DeckLogic.canRemoveWish(target,saved))throw new IOException("Wishlist changed. Sync and retry.");for(int i=0;i<list.length();i++){JSONObject c=list.getJSONObject(i);if(!c.optString("name").equals(target.optString("name")))out.put(c);}
            JSONObject patch=Api.obj("wishlistCards",out);for(int i=0;i<target.optInt("qty");i++){patch.put(DeckLogic.key(target,i),false);patch.put(DeckLogic.orderKey(target,i),false);patch.put(DeckLogic.version(target,i),JSONObject.NULL);}patch.put(DeckLogic.extraOwnedKey(target),0);patch.put(DeckLogic.extraOrderedKey(target),0);patch.put(DeckLogic.paid(target),JSONObject.NULL);patch.put(MoneyLogic.key(target),JSONObject.NULL);patch.put(OrderCosts.key(target),JSONObject.NULL);return api.patchOrderSnapshot(fresh,patch);
        },row->{replaceDeck(row);showCollection();refreshPrices();})).show();
    }
    private void showStatistics(){
        if(current==null||busy){info("Wait for sync before opening statistics.");return;}
        Totals t=totals();LinearLayout body=column();body.setPadding(dp(16),dp(10),dp(16),dp(12));body.setBackgroundColor(bg);
        body.addView(boldText(current.optString("title"),16,0xfff4f7f1));body.addView(text(t.owned+" of "+t.total+" cards owned",14,accent));if(t.extraOwned+t.extraOrdered>0)body.addView(text("Extra copies: "+t.extraOwned+" owned · "+t.extraOrdered+" ordered",14,accent));
        statRow(body,"Estimated cost to finish",valueLabel(t.remaining,t.missingPriced,t.total-t.owned-t.ordered),"Market estimate for cards you still need; shipping not included.");
        statRow(body,"Ordered market value",valueLabel(t.orderedTotal,t.orderedPriced,t.ordered+t.extraOrdered),(t.ordered+t.extraOrdered)+" copies on order. Extra copies have no individual market estimate.");
        statRow(body,"Ordered amount paid",orderedPaidLabel(t),t.orderCostsComplete+" / "+t.orderNames+" ordered card entries fully priced. *Partial or unallocated costs.");
        statRow(body,"Recorded spending",String.format(Locale.UK,"%,.2f NOK",t.spent),t.paidEntries==0?"No purchase prices recorded yet.":"Total of entered purchase prices, not a market estimate.");
        statRow(body,"Estimated value of owned cards",valueLabel(t.ownedTotal,t.ownedPriced,t.owned),"Current market estimate for cards marked as owned.");
        statRow(body,"Estimated full deck value",valueLabel(t.full,t.priced,t.total),"Current market estimate for all selected printings.");
        body.addView(text(offline?"Market prices unavailable offline.":t.priced==0?"Market prices not loaded.":t.priced+" / "+t.total+" copies priced · "+marketAt+(t.priced<t.total?" · *Partial estimates":"")+(Double.isFinite(rate)?" · EUR converted to NOK":" · EUR; NOK rate unavailable"),12,0xffb7c8b9));
        ScrollView scroll=new ScrollView(this);scroll.addView(body);new PrivacyDialogBuilder().setTitle("Deck statistics").setView(scroll).setPositiveButton("Close",null).show();
    }
    private int tileLineHeight(int sp,int lines){float scale=getResources().getDisplayMetrics().scaledDensity/getResources().getDisplayMetrics().density;return (int)Math.ceil(sp*scale*1.45f*lines+4);}
    private void tileText(LinearLayout parent,TextView view,int sp,int lines,boolean grid){
        view.setMaxLines(lines);view.setEllipsize(android.text.TextUtils.TruncateAt.END);view.setPadding(0,0,0,0);view.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(view,new LinearLayout.LayoutParams(-1,grid?dp(tileLineHeight(sp,lines)):-2));
    }
    private int displayCopy(JSONObject c){JSONObject saved=state();if("Ordered".equals(mode))for(int i=0;i<c.optInt("qty");i++)if(DeckLogic.isOrdered(c,i,saved))return i;if("Owned".equals(mode))for(int i=0;i<c.optInt("qty");i++)if(saved.optBoolean(DeckLogic.key(c,i)))return i;for(int i=0;i<c.optInt("qty");i++)if(DeckLogic.missing(c,i,saved))return i;for(int i=0;i<c.optInt("qty");i++)if(DeckLogic.isOrdered(c,i,saved))return i;return 0;}
    private final class CardAdapter extends BaseAdapter{
        final ArrayList<JSONObject> items=new ArrayList<>();CardAdapter(){rebuild();}
        void rebuild(){items.clear();JSONArray ca=cards();JSONObject saved=state();String q=query.toLowerCase(Locale.ROOT);String active=mode;
            if(ca!=null)for(int i=0;i<ca.length();i++){JSONObject c=ca.optJSONObject(i);if(c==null)continue;int o=DeckLogic.owned(c,saved);if(c.optString("name").toLowerCase(Locale.ROOT).contains(q)&&(active.equals("All")||active.equals("Missing")&&o+DeckLogic.ordered(c,saved)<c.optInt("qty")||active.equals("Owned")&&DeckLogic.totalOwned(c,saved)>0||active.equals("Ordered")&&DeckLogic.totalOrdered(c,saved)>0))items.add(c);}
            if(sortMode.equals("Name A–Z"))items.sort(Comparator.comparing(c->c.optString("name").toLowerCase(Locale.ROOT)));
            else if(sortMode.startsWith("Price"))items.sort((a,b)->{int ac=displayCopy(a),bc=displayCopy(b);double x=price(printing(a,ac),actual(a,ac)),y=price(printing(b,bc),actual(b,bc));if(!Double.isFinite(x))return Double.isFinite(y)?1:0;if(!Double.isFinite(y))return -1;return sortMode.equals("Price high")?Double.compare(y,x):Double.compare(x,y);});
            notifyDataSetChanged();}
        public int getCount(){return items.size();}public Object getItem(int p){return items.get(p);}public long getItemId(int p){return p;}
        public View getView(int pos,View convert,ViewGroup parent){
            JSONObject c=items.get(pos),saved=state();int count=DeckLogic.owned(c,saved),qty=c.optInt("qty"),shown=displayCopy(c);int ordered=DeckLogic.ordered(c,saved),totalOwned=DeckLogic.totalOwned(c,saved),totalOrdered=DeckLogic.totalOrdered(c,saved);boolean full=qty>0&&count>=qty,onOrder=!full&&ordered>0,grid=gridView;
            JSONObject v=actual(c,shown);JSONObject meta=printing(c,shown);
            LinearLayout row=grid?column():horizontal();row.setGravity(grid?Gravity.TOP:Gravity.CENTER_VERTICAL);row.setPadding(dp(8),dp(6),dp(8),dp(6));
            row.setBackground(round(full?blend(panel,0xff32764d,.32f):onOrder?blend(panel,0xffb48b25,.18f):panel,full?0xffa6dba4:onOrder?0xffe8c45a:blend(panel,accent,.34f)));
            int cols=Math.max(1,Math.min(4,(getResources().getConfiguration().screenWidthDp-20)/158));
            int artHeight=Math.min(220,Math.max(135,(int)(((getResources().getConfiguration().screenWidthDp-20-(cols-1)*8)/(float)cols-16)*1.39f)));
            if(grid)row.setLayoutParams(new AbsListView.LayoutParams(-1,dp(6)*2+dp(artHeight)+dp(tileLineHeight(14,2))+dp(tileLineHeight(11,1))*2+dp(tileLineHeight(13,1))+dp(88)));
            ImageView image=new ImageView(MainActivity.this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            row.addView(image,new LinearLayout.LayoutParams(grid?-1:dp(72),dp(grid?artHeight:105)));
            image.setContentDescription(c.optString("name")+" artwork; open card details");image.setOnClickListener(w->details(c));image.setFocusable(false);loadArt(image,art(meta));
            LinearLayout col=column();if(!grid)col.setPadding(dp(10),0,0,0);row.addView(col,new LinearLayout.LayoutParams(grid?-1:0,-2,grid?0:1));
            TextView title=boldText(c.optString("name"),grid?14:16,0xfff1f3f0);tileText(col,title,grid?14:16,2,grid);title.setOnClickListener(w->details(c));title.setFocusable(false);
            tileText(col,text(v.optString("set").toUpperCase(Locale.ROOT)+" #"+v.optString("number")+(qty>1?" · copy "+(shown+1):""),11,0xffc3cec4),11,1,grid);
            double p=price(meta,v);tileText(col,boldText("Ordered".equals(mode)?"Est. "+orderedCardValue(c,saved):Double.isFinite(p)?"Est. "+currency(p):"Price unavailable",13,accent),13,1,grid);
            double paid=saved.optDouble(DeckLogic.paid(c),Double.NaN);
            String paidLabel="Ordered".equals(mode)?"Paid: "+orderedCardPaid(c,saved):Double.isFinite(paid)?"Paid"+(qty>1?" total":"")+": "+String.format(Locale.UK,"%,.2f NOK",paid):"";
            if(grid||!paidLabel.isEmpty())tileText(col,text(paidLabel,11,0xffc3cec4),11,1,grid);
            LinearLayout controls=grid?column():horizontal();controls.setGravity(Gravity.CENTER_VERTICAL);
            boolean copyOwned=saved.optBoolean(DeckLogic.key(c,shown)),copyOrdered=DeckLogic.isOrdered(c,shown,saved);
            CheckBox ownedCheck=new CheckBox(MainActivity.this),orderCheck=new CheckBox(MainActivity.this);
            ownedCheck.setText(totalOwned>1?"Owned ("+totalOwned+")":"Owned");orderCheck.setText(totalOrdered>1?"Ordered ("+totalOrdered+")":"Ordered");
            ownedCheck.setTextColor(0xffeaf2e8);orderCheck.setTextColor(0xffe8c45a);
            ownedCheck.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));orderCheck.setButtonTintList(android.content.res.ColorStateList.valueOf(0xffe8c45a));
            ownedCheck.setChecked(copyOwned);orderCheck.setChecked(copyOrdered);
            ownedCheck.setContentDescription(c.optString("name")+(qty>1?" copy "+(shown+1):"")+" owned");
            orderCheck.setContentDescription(c.optString("name")+(qty>1?" copy "+(shown+1):"")+" ordered");
            for(CheckBox check:Arrays.asList(ownedCheck,orderCheck)){check.setTextSize(12);check.setMinHeight(dp(44));check.setFocusable(false);check.setEnabled(online);controls.addView(check,new LinearLayout.LayoutParams(grid?-1:0,dp(44),grid?0:1));}
            ownedCheck.setOnClickListener(w->{boolean wanted=ownedCheck.isChecked();ownedCheck.setChecked(copyOwned);quickStatus(c,shown,wanted,false);});
            orderCheck.setOnClickListener(w->{boolean wanted=orderCheck.isChecked();orderCheck.setChecked(copyOrdered);quickStatus(c,shown,false,wanted);});
            if(full){orderCheck.setVisibility(View.INVISIBLE);if(totalOrdered>0){int index=controls.indexOfChild(orderCheck);controls.removeView(orderCheck);TextView pending=text("Ordered ("+totalOrdered+")",12,0xffe8c45a);pending.setGravity(Gravity.CENTER_VERTICAL);pending.setPadding(dp(8),0,0,0);controls.addView(pending,index,new LinearLayout.LayoutParams(grid?-1:0,dp(44),grid?0:1));pending.setOnClickListener(w->editQuantities(c,totalOwned,totalOrdered));}}
            col.addView(controls,new LinearLayout.LayoutParams(-1,grid?dp(88):-2));
            row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);row.setClickable(false);return row;
        }
    }

    private String marketLink(JSONObject meta,String set,String number){
        if(meta!=null&&set.equalsIgnoreCase(meta.optString("set"))&&number.equalsIgnoreCase(meta.optString("collector_number"))){
            JSONObject links=meta.optJSONObject("purchase_uris");
            if(links!=null)try{
                URI url=URI.create(links.optString("cardmarket"));String host=url.getHost();
                if("https".equalsIgnoreCase(url.getScheme())&&("www.cardmarket.com".equalsIgnoreCase(host)||"cardmarket.com".equalsIgnoreCase(host))&&url.getPort()==-1&&url.getUserInfo()==null&&url.getPath()!=null&&url.getPath().contains("/Products/"))return url.toASCIIString();
            }catch(Exception ignored){}
        }
        return null;
    }
    private String exactPrintingLink(String set,String number)throws Exception{
        if(!set.matches("[A-Za-z0-9]{2,12}")||number.trim().isEmpty()||number.length()>99)throw new IOException("Printing address unavailable.");
        return "https://scryfall.com/card/"+Api.enc(set)+"/"+Api.enc(number);
    }
    private void openMarket(JSONObject meta,String set,String number){
        try{
            String url=marketLink(meta,set,number);
            if(url==null)url=exactPrintingLink(set,number);
            Intent browser=new Intent(Intent.ACTION_VIEW,Uri.parse(url));browser.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(browser);
        }catch(Exception e){error("Unable to open printing",e);}
    }
    private Button marketButton(JSONObject meta,String set,String number){return marketButton(meta,set,number,"Current printing");}
    private Button marketButton(JSONObject meta,String set,String number,String label){
        String link=marketLink(meta,set,number);
        Button b=compactButton(label,()->openMarket(meta,set,number));
        b.setContentDescription((link!=null?"Open Cardmarket listing for ":"Open Scryfall exact printing for ")+set.toUpperCase(Locale.ROOT)+" "+number);
        b.setTextSize(12);b.setTextColor(accent);b.setFocusable(false);return b;
    }
    private void loadArt(ImageView view,String url){view.setTag(null);view.setImageResource(android.R.drawable.ic_menu_gallery);if(url==null||offline)return;Bitmap cached=artCache.get(url);if(cached!=null){view.setImageBitmap(cached);return;}view.setTag(url);int token=generation;images.execute(()->{try{URI uri=URI.create(url);String host=uri.getHost();if(!"https".equals(uri.getScheme())||uri.getPort()!=-1||uri.getUserInfo()!=null||!("cards.scryfall.io".equals(host)||"c1.scryfall.com".equals(host)))return;HttpsURLConnection c=(HttpsURLConnection)uri.toURL().openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(10000);c.setReadTimeout(10000);try{if(c.getResponseCode()!=200)return;Bitmap bmp;try(InputStream in=c.getInputStream()){bmp=BitmapFactory.decodeStream(in);}if(bmp!=null){artCache.put(url,bmp);runOnUiThread(()->{if(token==generation&&url.equals(view.getTag()))view.setImageBitmap(bmp);});}}finally{c.disconnect();}}catch(Exception ignored){}});}
    private void refreshPrices(){if(!online||current==null||busy)return;JSONArray ca=cards();JSONObject s=state();String deckId=current.optString("id");run("Loading exact printings…",()->{LinkedHashMap<String,JSONObject> ids=new LinkedHashMap<>();for(int j=0;j<ca.length();j++){JSONObject c=ca.getJSONObject(j);for(int i=0;i<c.getInt("qty");i++){JSONObject v=DeckLogic.actual(c,i,s);ids.put(DeckLogic.printKey(v),Api.obj("set",v.getString("set"),"collector_number",v.getString("number")));}}ArrayList<JSONObject> all=new ArrayList<>(ids.values());Map<String,JSONObject> result=new HashMap<>();for(int j=0;j<all.size();j+=75){JSONArray batch=new JSONArray();for(int k=j;k<Math.min(j+75,all.size());k++)batch.put(all.get(k));JSONArray got=api.scry("/cards/collection",Api.obj("identifiers",batch)).getJSONArray("data");for(int k=0;k<got.length();k++){JSONObject d=got.getJSONObject(k);result.put(d.getString("set").toLowerCase(Locale.ROOT)+"/"+d.getString("collector_number").toLowerCase(Locale.ROOT),d);}Thread.sleep(150);}double fx;try{fx=api.fx();}catch(Exception e){fx=Double.NaN;}return new Object[]{result,fx};},result->{if(current==null||!current.optString("id").equals(deckId))return;prints.clear();for(Map.Entry<?,?> entry:((Map<?,?>)result[0]).entrySet())prints.put((String)entry.getKey(),(JSONObject)entry.getValue());rate=(double)result[1];marketAt="updated "+now();showCollection();});}
    // Shared themed card editor, matching the existing Tools bottom sheet.
    private Dialog cardSheet;
    private void dismissCardSheet(){if(cardSheet!=null){Dialog d=cardSheet;cardSheet=null;d.dismiss();openDialogs.remove(d);}}
    private final class CardSheet {
        final Dialog dialog=new Dialog(MainActivity.this);
        final LinearLayout body=column(),content=column(),header=horizontal();
        final Button close,save;
        CardSheet(String heading,String subtitle,boolean editable){
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            body.setBackground(sheetBackground());body.setPadding(dp(16),dp(8),dp(16),dp(12));
            header.setGravity(Gravity.CENTER_VERTICAL);LinearLayout labels=column();header.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
            TextView title=boldText(heading,20,0xfff4f7f1);title.setMaxLines(3);labels.addView(title);labels.addView(text(subtitle,12,accent));
            close=compactButton("Close",dialog::dismiss);header.addView(close,new LinearLayout.LayoutParams(dp(68),dp(44)));body.addView(header);
            ScrollView scroll=new ScrollView(MainActivity.this);scroll.setFillViewport(false);content.setPadding(0,dp(4),0,dp(8));scroll.addView(content,new ScrollView.LayoutParams(-1,-2));body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
            save=button(editable?"Save changes":"Done",dialog::dismiss);save.setBackground(round(blend(panel,accent,.18f),accent));body.addView(save,new LinearLayout.LayoutParams(-1,dp(50)));
        }
        void show(int maxDp,float fraction){
            dismissCardSheet();if(isFinishing()||isDestroyed())return;cardSheet=dialog;dialog.setContentView(body);dialog.setCancelable(true);dialog.setCanceledOnTouchOutside(false);
            dialog.setOnDismissListener(d->{openDialogs.remove(dialog);if(cardSheet==dialog)cardSheet=null;});
            Window w=dialog.getWindow();if(w!=null){w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);w.setDimAmount(.55f);w.setGravity(Gravity.BOTTOM);w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);protect(w);}
            body.setFocusableInTouchMode(true);body.requestFocus();dialog.show();openDialogs.add(dialog);updateScreenshotProtection();
            if(w!=null){int h=getWindow().getDecorView().getHeight();if(h<=0)h=getResources().getDisplayMetrics().heightPixels;int width=getWindow().getDecorView().getWidth();if(width<=0)width=getResources().getDisplayMetrics().widthPixels;int spec=View.MeasureSpec.makeMeasureSpec(Math.max(1,width-dp(32)),View.MeasureSpec.EXACTLY),unspecified=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED);header.measure(spec,unspecified);content.measure(spec,unspecified);int desired=header.getMeasuredHeight()+content.getMeasuredHeight()+dp(70);w.setLayout(-1,Math.min(desired,Math.min(dp(maxDp),Math.round(h*fraction))));w.setGravity(Gravity.BOTTOM);}
        }
        void leave(java.util.function.BooleanSupplier dirty,Runnable action){
            if(!dirty.getAsBoolean()){dialog.dismiss();action.run();return;}
            new PrivacyDialogBuilder().setTitle("Unsaved changes").setMessage("Save your changes before leaving, or discard them.").setNegativeButton("Keep editing",null).setPositiveButton("Discard",(d,w)->{dialog.dismiss();action.run();}).show();
        }
        void guard(java.util.function.BooleanSupplier dirty){
            close.setOnClickListener(v->leave(dirty,()->{}));
            dialog.setOnKeyListener((d,key,event)->{if(key!=KeyEvent.KEYCODE_BACK)return false;if(event.getAction()==KeyEvent.ACTION_UP)leave(dirty,()->{});return true;});
        }
    }
    private JSONObject cloneState(JSONObject s){try{return new JSONObject(s.toString());}catch(JSONException e){throw new IllegalStateException(e);}}
    private final class QuantityControls {
        final JSONObject card,before;JSONObject base,draft;final boolean editable;
        final EditText have,pending;final Button receive,minusOwned,plusOwned,minusOrdered,plusOrdered;final TextView hint;
        final ArrayList<CheckBox> checks=new ArrayList<>(),orders=new ArrayList<>();boolean updating=false;
        QuantityControls(LinearLayout parent,JSONObject c,JSONObject saved,int a,int b,boolean canEdit){
            card=c;before=saved;base=cloneState(saved);draft=cloneState(saved);editable=canEdit;
            toolSection(parent,"QUANTITIES");LinearLayout group=toolGroup(parent);group.setPadding(dp(12),dp(8),dp(12),dp(8));
            have=field("Owned copies",0xfff3f5f1);pending=field("Ordered copies",0xffe8c45a);
            minusOwned=stepButton("−","Decrease owned",()->step(have,-1));plusOwned=stepButton("+","Increase owned",()->step(have,1));
            minusOrdered=stepButton("−","Decrease ordered",()->step(pending,-1));plusOrdered=stepButton("+","Increase ordered",()->step(pending,1));
            addRow(group,"Owned",0xfff1f3f0,have,minusOwned,plusOwned);
            View line=new View(MainActivity.this);line.setBackgroundColor(blend(panel,accent,.2f));group.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
            addRow(group,"Ordered",0xffe8c45a,pending,minusOrdered,plusOrdered);
            receive=button("Receive one copy",()->{int x=number(have),y=number(pending);if(x>=0&&x<DeckLogic.MAX_COPIES&&y>0){setCounts(x+1,y-1);rebuild();}});group.addView(receive);
            hint=text("",12,0xffb7c8b9);hint.setPadding(dp(3),dp(6),dp(3),0);group.addView(hint);
            setCounts(a,b);TextWatcher watcher=new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int count,int after){}public void onTextChanged(CharSequence s,int st,int before,int count){if(!updating)rebuild();}public void afterTextChanged(Editable e){}};
            have.addTextChangedListener(watcher);pending.addTextChangedListener(watcher);rebuild();
        }
        EditText field(String description,int color){EditText e=input("0",InputType.TYPE_CLASS_NUMBER);e.setContentDescription(description);e.setTextColor(color);e.setTextSize(20);e.setGravity(Gravity.CENTER);e.setPadding(0,0,0,0);e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});e.setSelectAllOnFocus(true);e.setBackground(round(bg,blend(panel,accent,.3f)));e.setEnabled(editable);return e;}
        Button stepButton(String label,String description,Runnable action){Button b=compactButton(label,action);b.setTextSize(22);b.setContentDescription(description);return b;}
        void addRow(LinearLayout group,String title,int color,EditText value,Button minus,Button plus){
            LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(0,dp(5),0,dp(5));row.addView(boldText(title,16,color),new LinearLayout.LayoutParams(0,-2,1));
            row.addView(minus,new LinearLayout.LayoutParams(dp(44),dp(48)));LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(dp(56),dp(48));vp.setMargins(dp(6),0,dp(6),0);row.addView(value,vp);row.addView(plus,new LinearLayout.LayoutParams(dp(44),dp(48)));group.addView(row);
        }
        int number(EditText e){try{int n=Integer.parseInt(e.getText().toString().trim());return n>=0&&n<=DeckLogic.MAX_COPIES?n:-1;}catch(NumberFormatException ex){return -1;}}
        boolean valid(){return number(have)>=0&&number(pending)>=0;}
        void setCounts(int a,int b){updating=true;have.setText(String.valueOf(a));pending.setText(String.valueOf(b));updating=false;}
        void step(EditText field,int delta){int n=number(field);if(n<0)n=0;field.setText(String.valueOf(Math.max(0,Math.min(DeckLogic.MAX_COPIES,n+delta))));}
        void rebuild(){
            int a=number(have),b=number(pending);boolean ok=a>=0&&b>=0;
            minusOwned.setEnabled(editable&&a>0);plusOwned.setEnabled(editable&&a<DeckLogic.MAX_COPIES);minusOrdered.setEnabled(editable&&b>0);plusOrdered.setEnabled(editable&&b<DeckLogic.MAX_COPIES);
            receive.setVisibility(editable&&b>0?View.VISIBLE:View.GONE);receive.setEnabled(editable&&ok&&a<DeckLogic.MAX_COPIES&&b>0);
            if(ok){try{draft=cloneState(base);JSONObject patch=DeckLogic.quantityPatch(card,base,a,b);for(Iterator<String> keys=patch.keys();keys.hasNext();){String k=keys.next();draft.put(k,patch.get(k));}}catch(Exception e){throw new IllegalStateException(e);}
                int required=card.optInt("qty"),covered=Math.min(required,a),transit=Math.min(required-covered,b);
                hint.setText(covered+" / "+required+" in deck · "+transit+" ordered · "+(required-covered-transit)+" needed"+(a>required||b>required-covered?"\nExtra copies tracked separately.":""));
            }else hint.setText("Enter whole numbers from 0 to 999.");
            syncChecks();
        }
        void addCopyControls(LinearLayout group,int i){
            CheckBox o=new CheckBox(MainActivity.this),r=new CheckBox(MainActivity.this);o.setText("Owned");r.setText("Ordered");o.setTextColor(0xfff3f5f1);r.setTextColor(0xffe8c45a);
            o.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));r.setButtonTintList(android.content.res.ColorStateList.valueOf(0xffe8c45a));checks.add(o);orders.add(r);
            LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);row.addView(o,new LinearLayout.LayoutParams(0,dp(44),1));row.addView(r,new LinearLayout.LayoutParams(0,dp(44),1));group.addView(row);
            o.setOnCheckedChangeListener((v,checked)->chooseCopy(i,checked,false));r.setOnCheckedChangeListener((v,checked)->chooseCopy(i,false,checked));syncChecks();
        }
        void syncChecks(){boolean enabled=editable&&valid()&&DeckLogic.extra(draft,DeckLogic.extraOwnedKey(card))==0&&DeckLogic.extra(draft,DeckLogic.extraOrderedKey(card))==0;
            updating=true;for(int i=0;i<checks.size();i++){CheckBox o=checks.get(i),r=orders.get(i);o.setChecked(draft.optBoolean(DeckLogic.key(card,i)));r.setChecked(DeckLogic.isOrdered(card,i,draft));o.setEnabled(enabled);r.setEnabled(enabled);}updating=false;}
        void chooseCopy(int i,boolean owned,boolean ordered){
            if(updating||!editable||!valid())return;try{draft.put(DeckLogic.key(card,i),owned);draft.put(DeckLogic.orderKey(card,i),ordered&&!owned);base=cloneState(draft);setCounts(DeckLogic.totalOwned(card,draft),DeckLogic.totalOrdered(card,draft));rebuild();}catch(JSONException e){throw new IllegalStateException(e);}
        }
        JSONObject patch()throws JSONException{
            if(!valid())throw new IllegalArgumentException("Enter whole numbers from 0 to 999.");JSONObject p=new JSONObject();
            for(int i=0;i<card.optInt("qty");i++){boolean o=draft.optBoolean(DeckLogic.key(card,i)),r=DeckLogic.isOrdered(card,i,draft);if(o!=before.optBoolean(DeckLogic.key(card,i))||r!=DeckLogic.isOrdered(card,i,before)){p.put(DeckLogic.key(card,i),o);p.put(DeckLogic.orderKey(card,i),r);}}
            for(String k:Arrays.asList(DeckLogic.extraOwnedKey(card),DeckLogic.extraOrderedKey(card))){int n=DeckLogic.extra(draft,k);if(n!=DeckLogic.extra(before,k))p.put(k,n);}return p;
        }
        boolean dirty(){try{return patch().length()>0;}catch(Exception e){return true;}}
    }
    private static final ExecutorService purchaseFxWorker=Executors.newSingleThreadExecutor();
    private String preferredCurrency(){String c=getPreferences(MODE_PRIVATE).getString("purchase_currency","NOK");return MoneyLogic.CURRENCIES.contains(c)?c:"NOK";}
    private static final class MoneyDraft {
        final String amount,currency,rate;
        MoneyDraft(String a,String c,String r){amount=a;currency=c;rate=r;}
    }
    private MoneyDraft newMoneyDraft(){String c=preferredCurrency();return new MoneyDraft("",c,"NOK".equals(c)?"1":"");}
    private MoneyDraft recordedDraft(JSONObject card,JSONObject before){
        JSONArray h=MoneyLogic.history(card,before);if(h!=null&&h.length()==1){JSONObject e=h.optJSONObject(0);return new MoneyDraft(e.optString("amount"),e.optString("currency"),e.optString("rate"));}
        if(!before.isNull(DeckLogic.paid(card))){double value=before.optDouble(DeckLogic.paid(card));if(Double.isFinite(value))return new MoneyDraft(java.math.BigDecimal.valueOf(value).setScale(2,java.math.RoundingMode.HALF_UP).toPlainString(),"NOK","1");}
        return newMoneyDraft();
    }
    private final class CurrencyFields {
        final EditText amount,rate;final Spinner selector;final LinearLayout rateRow;final TextView preview;final MoneyDraft original;
        String currency;int requestId=0;boolean editable,loading=false;
        CurrencyFields(LinearLayout parent,MoneyDraft initial,boolean canEdit){
            original=initial;editable=canEdit;currency=initial.currency;
            LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);
            amount=input("Amount paid",InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);amount.setText(initial.amount);amount.setContentDescription("Purchase amount");
            row.addView(amount,new LinearLayout.LayoutParams(0,dp(48),1));selector=new Spinner(MainActivity.this);selector.setAdapter(new ArrayAdapter<>(MainActivity.this,android.R.layout.simple_spinner_dropdown_item,MoneyLogic.CURRENCIES));selector.setSelection(MoneyLogic.CURRENCIES.indexOf(currency));selector.setContentDescription("Purchase currency");row.addView(selector,new LinearLayout.LayoutParams(dp(88),dp(48)));parent.addView(row);
            rateRow=column();rateRow.addView(text("Exchange rate · NOK per "+currency,12,accent));rate=input("Enter exchange rate",InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);rate.setContentDescription("NOK per unit of purchase currency");rate.setText(initial.rate);rateRow.addView(rate);parent.addView(rateRow);
            preview=text("",13,accent);parent.addView(preview);amount.setEnabled(canEdit);rate.setEnabled(canEdit);selector.setEnabled(canEdit);
            TextWatcher watcher=new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){render();}public void afterTextChanged(Editable e){}};
            amount.addTextChangedListener(watcher);rate.addTextChangedListener(watcher);
            selector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> p){}public void onItemSelected(AdapterView<?> p,View view,int pos,long id){String next=MoneyLogic.CURRENCIES.get(pos);if(next.equals(currency))return;currency=next;requestId++;loading=false;((TextView)rateRow.getChildAt(0)).setText("Exchange rate · NOK per "+currency);rate.setText("NOK".equals(currency)?"1":"");render();fetchRate();}});
            render();fetchRate();
        }
        void fetchRate(){if(!editable||"NOK".equals(currency)||!rate.getText().toString().trim().isEmpty())return;
            final int request=++requestId,token=generation;final String code=currency;loading=true;render();
            purchaseFxWorker.execute(()->{String result="";try{double n=api.purchaseFx(code);if(Double.isFinite(n)&&n>0)result=java.math.BigDecimal.valueOf(n).setScale(6,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();}catch(Exception ignored){}final String value=result;runOnUiThread(()->{if(isDestroyed()||token!=generation||request!=requestId||!code.equals(currency))return;loading=false;if(rate.getText().toString().trim().isEmpty()&&!value.isEmpty())rate.setText(value);render();});});
        }
        MoneyDraft draft(){return new MoneyDraft(amount.getText().toString().trim(),currency,"NOK".equals(currency)?"1":rate.getText().toString().trim());}
        JSONObject entry()throws JSONException{MoneyDraft d=draft();return d.amount.isEmpty()?null:MoneyLogic.entry(d.amount,d.currency,d.rate);}
        void render(){rateRow.setVisibility("NOK".equals(currency)?View.GONE:View.VISIBLE);try{JSONObject e=entry();if(e==null)preview.setText(loading?"Loading reference exchange rate…":"Leave blank if unknown.");else preview.setText(String.format(Locale.UK,"Recorded value: %,.2f NOK",e.getDouble("nok")));}catch(Exception e){preview.setText(loading?"Loading reference exchange rate…":"Enter a valid amount and exchange rate.");}}
        boolean dirty(){MoneyDraft d=draft();if(d.amount.isEmpty()&&original.amount.isEmpty())return false;if(d.amount.isEmpty()||original.amount.isEmpty()||!d.currency.equals(original.currency))return true;
            try{return MoneyLogic.decimal(d.amount,2).compareTo(MoneyLogic.decimal(original.amount,2))!=0||MoneyLogic.decimal(d.rate,6).compareTo(MoneyLogic.decimal(original.rate,6))!=0;}catch(Exception e){return true;}}
        void remember(){getPreferences(MODE_PRIVATE).edit().putString("purchase_currency",currency).apply();}
    }
    private void details(JSONObject card){
        if(current==null||busy){info("An operation is in progress. Try again.");return;}
        String deckId=current.optString("id");JSONObject before=state();int qty=card.optInt("qty");CardSheet sheet=new CardSheet(card.optString("name"),(DeckLogic.isWishlist(current)?"Wishlist target: ":"Deck requires ")+qty+(qty==1?" copy":" copies"),online);
        LinearLayout preview=horizontal();preview.setGravity(Gravity.CENTER_VERTICAL);preview.setPadding(dp(8),dp(6),dp(8),dp(6));
        int shown=displayCopy(card);JSONObject v=actual(card,shown),meta=printing(card,shown);
        ImageView picture=new ImageView(this);picture.setScaleType(ImageView.ScaleType.FIT_CENTER);picture.setContentDescription(card.optString("name")+" artwork");preview.addView(picture,new LinearLayout.LayoutParams(dp(78),dp(109)));loadArt(picture,art(meta));
        LinearLayout labels=column();labels.setPadding(dp(12),0,0,0);preview.addView(labels,new LinearLayout.LayoutParams(0,-2,1));labels.addView(boldText(v.optString("set").toUpperCase(Locale.ROOT)+" #"+v.optString("number"),15,0xfff4f7f1));labels.addView(text(finishLabel(v.optString("finish","unspecified")),12,0xffb7c8b9));
        double estimate=price(meta,v);labels.addView(boldText(Double.isFinite(estimate)?"Est. "+currency(estimate):"Price unavailable",15,accent));sheet.content.addView(preview);
        QuantityControls q=new QuantityControls(sheet.content,card,before,DeckLogic.totalOwned(card,before),DeckLogic.totalOrdered(card,before),online);
        LinearLayout priceContent=column();CurrencyFields paid=new CurrencyFields(priceContent,recordedDraft(card,before),online);
        java.util.function.BooleanSupplier dirty=()->q.dirty()||paid.dirty();if(online&&DeckLogic.isWishlist(current)&&DeckLogic.canRemoveWish(card,before))sheet.content.addView(compactButton("Remove from wishlist",()->sheet.leave(dirty,()->removeWishlistCard(card))));
        if(online&&DeckLogic.owned(card,before)+DeckLogic.ordered(card,before)<qty)sheet.content.addView(button("Record purchase",()->sheet.leave(dirty,()->startPurchase(card,Collections.emptyList()))));
        toolSection(sheet.content,"PRINTING"+(qty>1?"S":""));
        for(int i=0;i<qty;i++){final int copy=i;JSONObject p=actual(card,i);LinearLayout group=toolGroup(sheet.content);group.setPadding(dp(10),dp(5),dp(10),dp(7));
            group.addView(boldText((qty>1?"Copy "+(i+1)+" · ":"")+p.optString("set").toUpperCase(Locale.ROOT)+" #"+p.optString("number"),14,0xfff3f5f1));
            if(qty>1)q.addCopyControls(group,i);
            if(online){LinearLayout actions=horizontal();half(actions,marketButton(printing(card,i),p.optString("set"),p.optString("number")));half(actions,compactButton("Change printing",()->sheet.leave(dirty,()->versions(card,copy))));group.addView(actions);}
            if(i+1<qty)sheet.content.addView(new View(this),new LinearLayout.LayoutParams(-1,dp(6)));
        }
        toolSection(sheet.content,"RECORDED PURCHASE PRICE");LinearLayout cost=toolGroup(sheet.content);cost.setPadding(dp(10),dp(4),dp(10),dp(6));cost.addView(priceContent);JSONArray history=MoneyLogic.history(card,before);cost.addView(text(history!=null&&history.length()>1?"Total from "+history.length()+" purchase entries. Editing replaces the recorded total and its currency history.":"Total paid for this card. The NOK value is fixed when saved.",12,0xffb7c8b9));
        if(history!=null&&history.length()>1){LinearLayout entries=column();entries.setVisibility(View.GONE);for(int n=0;n<history.length();n++){JSONObject e=history.optJSONObject(n);entries.addView(text(e.optString("amount")+" "+e.optString("currency")+" × "+e.optString("rate")+" = "+String.format(Locale.UK,"%,.2f NOK",e.optDouble("nok")),12,0xffb7c8b9));}Button showHistory=compactButton("View purchase breakdown",()->entries.setVisibility(entries.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));cost.addView(showHistory);cost.addView(entries);}
        if(DeckLogic.totalOrdered(card,before)>0){toolSection(sheet.content,"ORDERED COST");LinearLayout allocation=toolGroup(sheet.content);allocation.setPadding(dp(10),dp(5),dp(10),dp(7));allocation.addView(text("Paid for ordered copies: "+orderedCardPaid(card,before),14,0xffe8c45a));if(online)allocation.addView(compactButton("Allocate ordered cost",()->sheet.leave(dirty,()->editOrderedCost(card))));}
        sheet.guard(dirty);sheet.save.setOnClickListener(w->{
            if(!online){sheet.dialog.dismiss();return;}if(current==null||!deckId.equals(current.optString("id"))||busy){info("Wait for sync and try again; changes have not been saved.");return;}
            try{JSONObject patch=q.patch();if(paid.dirty()){MoneyLogic.replace(patch,card,paid.entry());paid.remember();}
                Runnable commit=()->{sheet.dialog.dismiss();if(patch.length()>0)savePatch(patch,false);};if(paid.dirty()&&history!=null&&history.length()>1)new PrivacyDialogBuilder().setTitle("Replace purchase total?").setMessage("This replaces the existing purchase breakdown.").setNegativeButton("Cancel",null).setPositiveButton("Replace",(d,b)->commit.run()).show();else commit.run();
            }catch(Exception e){if(!q.valid())q.have.setError("Enter 0 to 999 copies.");else paid.amount.setError("Enter a valid amount and exchange rate.");}
        });sheet.show(740,.90f);
    }
    private void editOrderedCost(JSONObject card){
        if(!online||busy||current==null)return;String id=current.optString("id");JSONObject before=state();double total=OrderCosts.total(card,before);
        if(!Double.isFinite(total)){info("Record the purchase price first.");details(card);return;}
        CardSheet sheet=new CardSheet(card.optString("name"),"Allocate recorded spending to ordered copies",true);LinearLayout group=toolGroup(sheet.content);group.setPadding(dp(12),dp(8),dp(12),dp(8));
        group.addView(text(String.format(Locale.UK,"Recorded total: %,.2f NOK",total),14,accent));group.addView(text("Enter the part of the total paid for copies still on order. This does not change total spending.",13,0xffc3cec4));
        EditText amount=input("Ordered amount paid (NOK)",InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);JSONObject known=OrderCosts.known(card,before);if(known!=null)amount.setText(java.math.BigDecimal.valueOf(known.optDouble("nok")).toPlainString());group.addView(amount);
        group.addView(text("Leave blank if unknown.",12,0xffb7c8b9));sheet.save.setOnClickListener(v->{if(!online||busy||current==null||!id.equals(current.optString("id")))return;try{String raw=amount.getText().toString().trim();JSONObject patch=Api.obj(OrderCosts.key(card),raw.isEmpty()?JSONObject.NULL:OrderCosts.allocation(card,state(),MoneyLogic.decimal(raw,2).doubleValue(),true));sheet.dialog.dismiss();savePatch(patch,false);}catch(Exception e){amount.setError("Enter an amount between 0 and the recorded total.");}});sheet.show(400,.6f);
    }
    private void savePatch(JSONObject patch,boolean pricesChanged){if(!online||current==null)return;if(busy){error("Not saved",new IOException("Another operation is running. Please reopen the card and retry your changes."));return;}try{JSONArray ca=cards();JSONObject before=state();for(int i=0;i<ca.length();i++){JSONObject c=ca.optJSONObject(i);if(c!=null)OrderCosts.invalidate(c,before,patch);}VendorOrders.guard(ca,before,patch);}catch(Exception e){error("Not saved",e);return;}JSONObject snapshot=current;String id=snapshot.optString("id");run("Saving changes…",()->api.patchOrderSnapshot(snapshot,patch),row->{replaceDeck(row);
        if(!"All".equals(mode)){JSONArray ca=cards();for(int j=0;j<ca.length();j++){JSONObject c=ca.optJSONObject(j);if(c==null)continue;boolean ownershipChanged=patch.has(DeckLogic.extraOwnedKey(c))||patch.has(DeckLogic.extraOrderedKey(c));for(int i=0;i<c.optInt("qty");i++)if((patch.opt(DeckLogic.key(c,i)) instanceof Boolean||patch.opt(DeckLogic.orderKey(c,i)) instanceof Boolean)){ownershipChanged=true;break;}if(!ownershipChanged)continue;int owned=DeckLogic.owned(c,state()),ordered=DeckLogic.ordered(c,state());if(("Missing".equals(mode)&&owned+ordered>=c.optInt("qty"))||("Owned".equals(mode)&&owned==0)||("Ordered".equals(mode)&&DeckLogic.totalOrdered(c,state())==0)){mode="All";revealPurchased=c.optString("name");break;}}}
        showCollection();if(pricesChanged)refreshPrices();});}
    private String printingArt(JSONObject p,String size){
        if(p==null)return null;JSONObject images=p.optJSONObject("image_uris");
        if(images==null&&p.optJSONArray("card_faces")!=null){JSONObject face=p.optJSONArray("card_faces").optJSONObject(0);if(face!=null)images=face.optJSONObject("image_uris");}
        return images==null?null:images.optString(size,images.optString("small",null));
    }
    private boolean samePrinting(JSONObject p,JSONObject v){
        return p!=null&&v!=null&&p.optString("set").equalsIgnoreCase(v.optString("set"))&&p.optString("collector_number").equalsIgnoreCase(v.optString("number"));
    }
    private String finishLabel(String finish){switch(finish){case "nonfoil":return "Nonfoil";case "foil":return "Foil";case "etched":return "Etched foil";default:return "Unspecified";}}
    private ArrayList<String> paperFinishes(JSONObject p){
        ArrayList<String> result=new ArrayList<>();JSONArray fs=p.optJSONArray("finishes");if(fs!=null)for(int i=0;i<fs.length();i++){String f=fs.optString(i);if(Arrays.asList("nonfoil","foil","etched").contains(f)&&!result.contains(f))result.add(f);}return result;
    }
    private ArrayList<JSONObject> fetchPrintings(JSONObject card,List<String> scanLines)throws Exception{
        String next;
        try{JSONObject original=api.scry("/cards/"+Api.enc(card.getString("set"))+"/"+Api.enc(card.getString("number")),null);next=original.optString("prints_search_uri");}
        catch(Exception e){if(e instanceof Api.AuthRequired)throw e;next="/cards/search?unique=prints&q="+Api.enc("!\""+card.getString("name").replace("\"","")+"\" game:paper");}
        ArrayList<JSONObject> options=new ArrayList<>();Set<String> seen=new HashSet<>();
        for(int page=0;!next.isEmpty()&&page<12;page++){
            JSONObject data=api.scry(next,null);JSONArray found=data.getJSONArray("data");
            for(int j=0;j<found.length();j++){JSONObject p=found.getJSONObject(j);JSONArray games=p.optJSONArray("games");String id=p.optString("set")+"/"+p.optString("collector_number");if("en".equals(p.optString("lang"))&&games!=null&&games.toString().contains("\"paper\"")&&!paperFinishes(p).isEmpty()&&seen.add(id))options.add(p);}
            next=data.optBoolean("has_more")?data.optString("next_page"):"";if(!next.isEmpty())Thread.sleep(150);
        }
        options.sort((x,y)->{int score=Integer.compare(PurchaseLogic.printingScore(y.optString("set"),y.optString("collector_number"),scanLines),PurchaseLogic.printingScore(x.optString("set"),x.optString("collector_number"),scanLines));return score!=0?score:y.optString("released_at").compareTo(x.optString("released_at"));});
        return options;
    }
    private String printingPrices(JSONObject p){
        ArrayList<String> values=new ArrayList<>();for(String f:paperFinishes(p)){try{double v=price(p,Api.obj("finish",f));if(Double.isFinite(v))values.add(finishLabel(f)+": "+currency(v));}catch(Exception ignored){}}
        return values.isEmpty()?"Market estimate unavailable":String.join(" · ",values);
    }
    private void openCardPriceSearch(){showCardPriceSearch("",null);}
    private void expandPriceSheet(CardSheet sheet){
        Window w=sheet.dialog.getWindow();if(w!=null){int h=getWindow().getDecorView().getHeight();if(h<=0)h=getResources().getDisplayMetrics().heightPixels;w.setLayout(-1,Math.round(h*.93f));}
    }
    private void showCardPriceSearch(String previous,JSONObject cached){
        if(!online||busy||isFinishing()||isDestroyed())return;
        CardSheet sheet=new CardSheet("Search cards","Check prices or add an exact printing to a list",false);
        EditText input=orderText(sheet.content,"Card name",InputType.TYPE_CLASS_TEXT,previous);input.setSingleLine(true);input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});
        TextView notice=text("Type at least 2 characters to see suggestions.",13,accent);LinearLayout results=column();
        final int[] revision={0};final Runnable[] delayed={null};final Future<?>[] pending={null};final int session=generation;
        Runnable cancelSearch=()->{revision[0]++;if(delayed[0]!=null)timer.removeCallbacks(delayed[0]);if(pending[0]!=null)pending[0].cancel(true);};
        java.util.function.Consumer<JSONObject> render=data->{
            results.removeAllViews();List<JSONObject> found=CardLookup.suggestions(data.optJSONArray("data"),input.getText().toString());int count=0;
            for(JSONObject p:found){
                if(count>=20)break;count++;
                LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(6),dp(5),dp(6),dp(5));row.setBackground(round(panel,blend(panel,accent,.24f)));
                ImageView art=new ImageView(this);art.setScaleType(ImageView.ScaleType.FIT_CENTER);art.setContentDescription(p.optString("name")+" artwork");row.addView(art,new LinearLayout.LayoutParams(dp(62),dp(88)));loadArt(art,printingArt(p,"small"));
                LinearLayout labels=column();labels.setPadding(dp(8),0,0,0);row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));labels.addView(boldText(p.optString("name"),15,0xfff4f7f1));labels.addView(text(p.optString("type_line"),12,0xffc3cec4));labels.addView(text("View printings & prices",13,accent));
                row.setContentDescription(p.optString("name")+" · View prices");
                row.setOnClickListener(v->{if(!online||busy||!sheet.dialog.isShowing())return;cancelSearch.run();String term=input.getText().toString().trim();notice.setText("Loading printings…");
                    ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(input.getWindowToken(),0);
                    run("Loading card prices…",()->api.lookupCardPrintings(p),options->{if(!sheet.dialog.isShowing())return;sheet.dialog.dismiss();showPricePrintings(p,options,()->showCardPriceSearch(term,data));info("Price check · "+now());});
                });results.addView(row);results.addView(new View(this),new LinearLayout.LayoutParams(-1,dp(6)));
            }
            notice.setText(count==0?"No matching cards.":count+" matching "+(count==1?"card":"cards")+". Choose a card." +(data.optBoolean("has_more")||found.size()>20?" Refine the name for more results.":""));
        };
        java.util.function.Consumer<Boolean> search=immediate->{
            cancelSearch.run();String term=CardLookup.cleanName(input.getText().toString());int request=revision[0];
            results.removeAllViews();
            if(term.length()<2){notice.setText("Type at least 2 characters to see suggestions.");return;}
            notice.setText("Searching…");
            Runnable work=()->{
                if(request!=revision[0]||session!=generation||!sheet.dialog.isShowing()||!online)return;
                pending[0]=priceSearchWorker.submit(()->{
                    try{JSONObject data=api.lookupCardNames(term);runOnUiThread(()->{
                        if(session==generation&&request==revision[0]&&sheet.dialog.isShowing()&&online)render.accept(data);
                    });}catch(Exception e){runOnUiThread(()->{
                        if(session==generation&&request==revision[0]&&sheet.dialog.isShowing())notice.setText("Search unavailable. Tap the keyboard search button to retry.");
                    });}
                });
            };
            delayed[0]=work;timer.postDelayed(work,immediate?0:350);
        };
        sheet.content.addView(notice);sheet.content.addView(results);sheet.save.setVisibility(View.GONE);
        input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){search.accept(false);}public void afterTextChanged(Editable e){}});
        input.setOnEditorActionListener((view,action,event)->{if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){search.accept(true);return true;}return false;});
        if(cached!=null)render.accept(cached);sheet.show(740,.93f);expandPriceSheet(sheet);
        sheet.dialog.setOnDismissListener(d->{cancelSearch.run();openDialogs.remove(sheet.dialog);if(cardSheet==sheet.dialog)cardSheet=null;});
    }
    private void showPricePrintings(JSONObject card,CardLookup.Printings options,Runnable back){
        showPrintingGallery(card,0,options.cards,Collections.emptyList(),false,()->{},back,p->showPriceDetail(card,p,options,back),true,options.rate,options.partial);
    }
    private void showPriceDetail(JSONObject card,JSONObject printing,CardLookup.Printings options,Runnable back){
        if(!online||isFinishing()||isDestroyed())return;
        CardSheet sheet=new CardSheet(printing.optString("name"),printing.optString("set_name")+" · "+printing.optString("set").toUpperCase(Locale.ROOT)+" #"+printing.optString("collector_number"),false);
        ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);sheet.content.addView(image,new LinearLayout.LayoutParams(-1,dp(300)));loadArt(image,printingArt(printing,"normal"));
        sheet.content.addView(boldText(CardLookup.prices(printing,options.rate),17,accent));sheet.content.addView(text("Scryfall market estimates per card, excluding shipping and fees.",12,0xffc3cec4));
        sheet.content.addView(marketButton(printing,printing.optString("set"),printing.optString("collector_number"),"View printing"));
        sheet.close.setText("Back");Runnable returnToGallery=()->{sheet.dialog.dismiss();showPricePrintings(card,options,back);};sheet.close.setOnClickListener(v->returnToGallery.run());sheet.save.setText("Add to list");sheet.save.setOnClickListener(v->{if(busy||!online)return;sheet.dialog.dismiss();showPriceAdd(printing,options.rate,()->showPriceDetail(card,printing,options,back),back);});sheet.dialog.setOnCancelListener(d->showPricePrintings(card,options,back));sheet.show(740,.93f);
    }
    private void showPriceAdd(JSONObject printing,double lookupRate,Runnable back,Runnable searchBack){
        if(!online||isFinishing()||isDestroyed())return;
        CardSheet sheet=new CardSheet("Add to list",printing.optString("name")+" · "+printing.optString("set").toUpperCase(Locale.ROOT)+" #"+printing.optString("collector_number"),true);
        LinearLayout preview=horizontal();preview.setGravity(Gravity.CENTER_VERTICAL);
        ImageView art=new ImageView(this);art.setScaleType(ImageView.ScaleType.FIT_CENTER);preview.addView(art,new LinearLayout.LayoutParams(dp(78),dp(110)));loadArt(art,printingArt(printing,"small"));
        LinearLayout labels=column();labels.setPadding(dp(10),0,0,0);preview.addView(labels,new LinearLayout.LayoutParams(0,-2,1));labels.addView(boldText(printing.optString("set_name"),16,0xfff4f7f1));labels.addView(text(CardLookup.prices(printing,lookupRate),13,accent));sheet.content.addView(preview);
        ArrayList<JSONObject> destinations=new ArrayList<>();ArrayList<String> titles=new ArrayList<>();titles.add("Choose a list");
        for(int i=0;i<decks.length();i++){JSONObject row=decks.optJSONObject(i);if(row==null)continue;destinations.add(row);titles.add((DeckLogic.isWishlist(row)?"Wishlist · ":"Deck · ")+row.optString("title"));}
        sheet.content.addView(text("Destination",13,accent));
        Spinner destination=new Spinner(this);destination.setContentDescription("Destination list");destination.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,titles));sheet.content.addView(destination,new LinearLayout.LayoutParams(-1,dp(48)));
        ArrayList<String> finishes=paperFinishes(printing),finishNames=new ArrayList<>();for(String finish:finishes)finishNames.add(finishLabel(finish));
        sheet.content.addView(text("Finish",13,accent));Spinner finish=new Spinner(this);finish.setContentDescription("Card finish");finish.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,finishNames));sheet.content.addView(finish,new LinearLayout.LayoutParams(-1,dp(48)));
        EditText quantity=orderText(sheet.content,"Quantity",InputType.TYPE_CLASS_NUMBER,"1");quantity.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});quantity.setSelectAllOnFocus(true);
        TextView message=text(destinations.isEmpty()?"Create a list before adding cards.":"New copies will be marked as needed, not owned or ordered.",13,accent);sheet.content.addView(message);
        sheet.close.setText("Back");sheet.close.setOnClickListener(v->{if(busy)return;sheet.dialog.dismiss();back.run();});sheet.dialog.setOnCancelListener(d->{if(!busy)back.run();});
        sheet.save.setText("Add to list");sheet.save.setEnabled(!destinations.isEmpty()&&!finishes.isEmpty());
        sheet.save.setOnClickListener(v->{
            if(!online||busy)return;int pos=destination.getSelectedItemPosition()-1,style=finish.getSelectedItemPosition();
            if(pos<0||pos>=destinations.size()){message.setText("Choose a destination list first.");return;}
            int qty;try{qty=Integer.parseInt(quantity.getText().toString().trim());if(qty<1||qty>250)throw new NumberFormatException();}catch(NumberFormatException e){quantity.setError("Enter 1 to 250 copies.");return;}
            if(style<0||style>=finishes.size())return;JSONObject entry;try{entry=ListCardAddition.entry(printing,qty,finishes.get(style));}catch(Exception e){message.setText(e.getMessage());return;}
            String id=destinations.get(pos).optString("id");message.setText("Saving selected copies. If saving fails, you can retry.");
            ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(quantity.getWindowToken(),0);
            run("Adding card to list…",()->api.addCardToList(id,entry),row->{
                boolean found=false;for(int i=0;i<decks.length();i++){if(id.equals(decks.optJSONObject(i).optString("id"))){decks.put(i,row);found=true;break;}}if(!found)decks.put(row);
                if(current!=null&&id.equals(current.optString("id"))){current=row;prints.put(DeckLogic.printKey(entry),printing);if(Double.isFinite(lookupRate)&&lookupRate>0)rate=lookupRate;}
                showCollection();String confirmation="Added "+qty+" × "+entry.optString("name")+" to "+row.optString("title")+".";info(confirmation);
                if(sheet.dialog.isShowing()){
                    message.setText(confirmation);destination.setEnabled(false);finish.setEnabled(false);quantity.setEnabled(false);
                    sheet.save.setText("Continue searching");sheet.save.setOnClickListener(w->{sheet.dialog.dismiss();searchBack.run();});
                }
            });
        });
        sheet.show(740,.93f);
    }
    private void showPrintingGallery(JSONObject card,int copy,List<JSONObject> options,List<String> scanLines,boolean allowRestore,Runnable restore,Runnable back,java.util.function.Consumer<JSONObject> pick){
        showPrintingGallery(card,copy,options,scanLines,allowRestore,restore,back,pick,false,Double.NaN,false);
    }
    private void showPrintingGallery(JSONObject card,int copy,List<JSONObject> options,List<String> scanLines,boolean allowRestore,Runnable restore,Runnable back,java.util.function.Consumer<JSONObject> pick,boolean priceOnly,double lookupRate,boolean partial){
        if(!online||(!priceOnly&&current==null)||isFinishing()||isDestroyed())return;
        JSONObject selected=priceOnly?null:actual(card,copy);
        Dialog sheet=new Dialog(this);sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout body=column();body.setBackground(sheetBackground());body.setPadding(dp(14),dp(10),dp(14),dp(12));
        LinearLayout header=horizontal();header.setGravity(Gravity.CENTER_VERTICAL);LinearLayout headings=column();header.addView(headings,new LinearLayout.LayoutParams(0,-2,1));headings.addView(boldText("Choose printing",21,0xfff4f7f1));headings.addView(text(card.optString("name")+(card.optInt("qty")>1?" · Copy "+(copy+1):""),14,accent));Button close=compactButton("Back",()->{sheet.dismiss();back.run();});header.addView(close,new LinearLayout.LayoutParams(dp(64),dp(44)));body.addView(header);
        EditText search=input("Search set, code or collector number",InputType.TYPE_CLASS_TEXT);search.setTextSize(14);body.addView(search,new LinearLayout.LayoutParams(-1,dp(48)));
        TextView count=text("",12,0xffb7c8b9);body.addView(count);
        if(allowRestore){Button original=compactButton("Restore Forge · "+card.optString("set").toUpperCase(Locale.ROOT)+" #"+card.optString("number"),()->{sheet.dismiss();restore.run();});body.addView(original,new LinearLayout.LayoutParams(-1,dp(44)));}
        ArrayList<JSONObject> filtered=new ArrayList<>();
        ListView list=new ListView(this);list.setDivider(new android.graphics.drawable.ColorDrawable(bg));list.setDividerHeight(dp(7));list.setPadding(0,dp(5),0,0);list.setClipToPadding(false);
        BaseAdapter rows=new BaseAdapter(){
            public int getCount(){return filtered.size();}public Object getItem(int i){return filtered.get(i);}public long getItemId(int i){return i;}
            public View getView(int pos,View convert,ViewGroup parent){
                JSONObject p=filtered.get(pos);boolean active=!priceOnly&&samePrinting(p,selected),original=!priceOnly&&samePrinting(p,card);
                LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(8),dp(8),dp(8),dp(8));row.setBackground(round(active?blend(panel,0xff32764d,.30f):panel,active?accent:blend(panel,accent,.24f)));
                ImageView picture=new ImageView(MainActivity.this);picture.setScaleType(ImageView.ScaleType.FIT_CENTER);picture.setContentDescription(p.optString("set_name")+" card artwork");row.addView(picture,new LinearLayout.LayoutParams(dp(92),dp(129)));loadArt(picture,printingArt(p,"small"));
                LinearLayout labels=column();labels.setPadding(dp(12),0,0,0);row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
                labels.addView(boldText(p.optString("set_name"),16,0xfff4f7f1));
                labels.addView(text(p.optString("set").toUpperCase(Locale.ROOT)+" #"+p.optString("collector_number")+" · "+p.optString("released_at"),12,0xffc3cec4));
                ArrayList<String> names=new ArrayList<>();for(String f:paperFinishes(p))names.add(finishLabel(f));labels.addView(text(String.join(" / ",names),12,0xffc3cec4));
                labels.addView(text(priceOnly?CardLookup.prices(p,lookupRate):printingPrices(p),12,accent));
                String badge=(active?"Current printing":"")+(original?(active?" · Original Forge":"Original Forge"):"");
                if(PurchaseLogic.printingScore(p.optString("set"),p.optString("collector_number"),scanLines)>=90)badge+=(badge.isEmpty()?"":" · ")+"Possible scan match";
                if(!badge.isEmpty())labels.addView(boldText(badge,12,accent));
                return row;
            }
        };
        FrameLayout area=new FrameLayout(this);body.addView(area,new LinearLayout.LayoutParams(-1,0,1));area.addView(list,new FrameLayout.LayoutParams(-1,-1));TextView empty=text("No matching printings",15,0xffc3cec4);empty.setGravity(Gravity.CENTER);area.addView(empty,new FrameLayout.LayoutParams(-1,-1));list.setAdapter(rows);list.setEmptyView(empty);
        Runnable rebuild=()->{filtered.clear();String q=search.getText().toString().trim().toLowerCase(Locale.ROOT);for(JSONObject p:options){String hay=(p.optString("set_name")+" "+p.optString("set")+" #"+p.optString("collector_number")+" "+p.optString("released_at")).toLowerCase(Locale.ROOT);boolean match=true;for(String word:q.split("\\s+"))if(!hay.contains(word)){match=false;break;}if(match)filtered.add(p);}rows.notifyDataSetChanged();count.setText(filtered.size()+" of "+options.size()+" English paper printings"+(priceOnly?(partial?" · Partial results":"")+" · Scryfall estimates per card":""));list.setSelection(0);};rebuild.run();
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int a,int b,int c){rebuild.run();}public void afterTextChanged(Editable e){}});
        list.setOnItemClickListener((p,v,pos,id)->{JSONObject selectedPrint=filtered.get(pos);sheet.dismiss();pick.accept(selectedPrint);});
        sheet.setContentView(body);sheet.setCancelable(true);sheet.setCanceledOnTouchOutside(false);sheet.setOnCancelListener(d->back.run());sheet.setOnDismissListener(d->openDialogs.remove(sheet));
        Window w=sheet.getWindow();if(w!=null){w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);w.setDimAmount(.55f);w.setGravity(Gravity.BOTTOM);w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);protect(w);}
        body.setFocusableInTouchMode(true);body.requestFocus();sheet.show();openDialogs.add(sheet);updateScreenshotProtection();if(w!=null){int h=getWindow().getDecorView().getHeight();if(h<=0)h=getResources().getDisplayMetrics().heightPixels;w.setLayout(-1,Math.round(h*.93f));w.setGravity(Gravity.BOTTOM);}
    }
    private void versions(JSONObject card,int copy){
        if(!online||busy||current==null)return;String deckId=current.optString("id");
        run("Loading paper printings…",()->fetchPrintings(card,Collections.emptyList()),opts->{if(current==null||!deckId.equals(current.optString("id")))return;openVersionGallery(deckId,card,copy,opts);info("Synced · "+now());});
    }
    private void openVersionGallery(String deckId,JSONObject card,int copy,List<JSONObject> opts){
        if(!online||current==null||!deckId.equals(current.optString("id")))return;
        showPrintingGallery(card,copy,opts,Collections.emptyList(),true,()->{
            new PrivacyDialogBuilder().setTitle("Restore original printing?").setMessage(card.optString("set").toUpperCase(Locale.ROOT)+" #"+card.optString("number")+" · This only changes the printing, not ownership or purchase price.").setNegativeButton("Back",(d,w)->openVersionGallery(deckId,card,copy,opts)).setPositiveButton("Restore",(d,w)->{try{if(current!=null&&deckId.equals(current.optString("id")))savePatch(Api.obj(DeckLogic.version(card,copy),JSONObject.NULL),true);}catch(Exception e){error("Printing failed",e);}}).show();
        },()->returnToCard(deckId,card),p->confirmPrinting(deckId,card,copy,p,()->openVersionGallery(deckId,card,copy,opts)));
    }
    private void confirmPrinting(String deckId,JSONObject card,int copy,JSONObject p,Runnable back){
        if(!online||current==null||!deckId.equals(current.optString("id")))return;
        LinearLayout box=column();box.setPadding(dp(16),dp(8),dp(16),dp(8));box.setBackgroundColor(bg);ScrollView scroll=new ScrollView(this);scroll.addView(box);
        ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);box.addView(image,new LinearLayout.LayoutParams(-1,dp(260)));loadArt(image,printingArt(p,"normal"));
        box.addView(boldText(p.optString("set_name"),18,0xfff4f7f1));box.addView(text(p.optString("set").toUpperCase(Locale.ROOT)+" #"+p.optString("collector_number")+" · "+p.optString("released_at"),13,accent));
        box.addView(marketButton(p,p.optString("set"),p.optString("collector_number"),"View printing"));
        ArrayList<String> finishes=paperFinishes(p),labels=new ArrayList<>();for(String f:finishes)labels.add(finishLabel(f));if(finishes.isEmpty()){back.run();return;}
        box.addView(text("Choose finish",14,accent));Spinner f=new Spinner(this);f.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,labels));JSONObject v=actual(card,copy);if(samePrinting(p,v)&&finishes.contains(v.optString("finish")))f.setSelection(finishes.indexOf(v.optString("finish")));box.addView(f);
        TextView market=text("",14,accent);box.addView(market);Runnable showPrice=()->{int i=f.getSelectedItemPosition();if(i<0||i>=finishes.size())return;try{double value=price(p,Api.obj("finish",finishes.get(i)));market.setText(Double.isFinite(value)?"Market estimate: "+currency(value):"Market estimate unavailable");}catch(Exception ignored){market.setText("Market estimate unavailable");}};f.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> p){}public void onItemSelected(AdapterView<?> p,View view,int pos,long id){showPrice.run();}});showPrice.run();
        AlertDialog dialog=new PrivacyDialogBuilder().setTitle("Confirm printing").setView(scroll).setNegativeButton("Back",(d,w)->back.run()).setPositiveButton("Use printing",(d,w)->{try{if(!online||busy||current==null||!deckId.equals(current.optString("id"))){info("Printing not saved. Reopen the card.");return;}savePatch(Api.obj(DeckLogic.version(card,copy),Api.obj("set",p.getString("set"),"number",p.getString("collector_number"),"finish",finishes.get(f.getSelectedItemPosition()))),true);}catch(Exception e){error("Printing failed",e);}}).create();dialog.setOnCancelListener(d->back.run());showProtectedDialog(dialog);
    }
    // Themed, scrollable tools sheet; existing action methods remain the source of truth.
    private GradientDrawable sheetBackground(){GradientDrawable d=new GradientDrawable();d.setColor(bg);float r=dp(24);d.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});return d;}
    private void toolSection(LinearLayout parent,String name){
        TextView label=boldText(name,12,accent);label.setPadding(dp(5),dp(15),dp(5),dp(5));parent.addView(label);
    }
    private LinearLayout toolGroup(LinearLayout parent){
        LinearLayout group=column();group.setBackground(round(panel,blend(panel,accent,.24f)));group.setClipToOutline(true);parent.addView(group,new LinearLayout.LayoutParams(-1,-2));return group;
    }
    private void toolSeparator(LinearLayout group){
        if(group.getChildCount()==0)return;View line=new View(this);line.setBackgroundColor(blend(panel,accent,.16f));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(1));lp.setMargins(dp(48),0,dp(12),0);group.addView(line,lp);
    }
    private void toolAction(Dialog sheet,Runnable action){
        if(busy){sheet.dismiss();info("Wait for sync, then open Tools again.");return;}
        sheet.dismiss();action.run();
    }
    private void toolRow(LinearLayout group,Dialog sheet,String glyph,String label,String subtitle,Boolean checked,boolean danger,Runnable action){
        toolSeparator(group);
        LinearLayout row=horizontal();row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(9),dp(12),dp(9));row.setMinimumHeight(dp(60));
        int tone=danger?0xffffa7a7:accent;
        android.content.res.ColorStateList ripple=android.content.res.ColorStateList.valueOf(blend(panel,tone,.20f));
        row.setBackground(new android.graphics.drawable.RippleDrawable(ripple,null,new android.graphics.drawable.ColorDrawable(Color.WHITE)));
        ToolGlyph symbol=new ToolGlyph(glyph,tone);symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(symbol,new LinearLayout.LayoutParams(dp(25),dp(25)));
        LinearLayout labels=column();labels.setPadding(dp(12),0,dp(8),0);row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        TextView title=boldText(label,15,danger?tone:0xfff4f7f1);title.setPadding(0,0,0,0);labels.addView(title);
        TextView note=text(subtitle,12,0xffb7c8b9);note.setPadding(0,dp(2),0,0);labels.addView(note);
        if(checked!=null){
            Switch toggle=new Switch(this);toggle.setShowText(false);toggle.setChecked(checked);toggle.setContentDescription(label);
            int[][] states={{android.R.attr.state_checked},{}};
            toggle.setThumbTintList(new android.content.res.ColorStateList(states,new int[]{accent,0xffb6c0b7}));
            toggle.setTrackTintList(new android.content.res.ColorStateList(states,new int[]{blend(panel,accent,.55f),0xff57635a}));
            row.addView(toggle,new LinearLayout.LayoutParams(-2,-2));
            Runnable changeSetting=()->{if("privacy".equals(glyph)&&!busy){action.run();toggle.setChecked(privacyMode);note.setText(privacyMode?"Screenshots blocked":"Screenshots allowed");}else{toggle.setChecked(checked);toolAction(sheet,action);}};
            toggle.setOnClickListener(v->changeSetting.run());row.setOnClickListener(v->changeSetting.run());
        }else{
            if(!danger){TextView arrow=text("›",22,accent);arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(arrow);}
            row.setOnClickListener(v->toolAction(sheet,action));
        }
        row.setFocusable(true);group.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }
    private final class ToolGlyph extends View {
        final String kind;final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        ToolGlyph(String kind,int color){super(MainActivity.this);this.kind=kind;p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.7f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);}
        private void lines(Canvas c,float... xy){Path path=new Path();path.moveTo(xy[0],xy[1]);for(int i=2;i<xy.length;i+=2)path.lineTo(xy[i],xy[i+1]);c.drawPath(path,p);}
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);float scale=Math.min(getWidth(),getHeight())/24f;c.save();c.translate((getWidth()-24*scale)/2,(getHeight()-24*scale)/2);c.scale(scale,scale);
            switch(kind){
                case "sync":c.drawArc(4,4,20,20,190,150,false,p);c.drawArc(4,4,20,20,10,150,false,p);lines(c,19,4,19,9,14,9);lines(c,5,20,5,15,10,15);break;
                case "price":lines(c,3,3,12,3,21,12,12,21,3,12,3,3);c.drawCircle(7.5f,7.5f,1.2f,p);break;
                case "import":lines(c,12,3,12,15,8,11);lines(c,12,15,16,11);lines(c,4,15,4,20,20,20,20,15);break;
                case "export":lines(c,12,15,12,3,8,7);lines(c,12,3,16,7);lines(c,4,15,4,20,20,20,20,15);break;
                case "offline":c.drawRoundRect(6,2,18,22,2,2,p);lines(c,9,12,11,14,15,10);c.drawLine(10,19,14,19,p);break;
                case "lock":c.drawRoundRect(4,10,20,21,2,2,p);c.drawArc(7,3,17,13,180,180,false,p);c.drawLine(7,8,7,10,p);c.drawLine(17,8,17,10,p);c.drawCircle(12,15,1,p);c.drawLine(12,16,12,18,p);break;
                case "finger":c.drawArc(3,3,21,21,205,210,false,p);c.drawArc(6,6,18,18,185,230,false,p);c.drawArc(9,9,15,15,180,225,false,p);lines(c,12,12,12,16,10,21);lines(c,6,13,6,16,5,18);lines(c,18,13,18,16,16,21);break;
                case "privacy":lines(c,12,2,20,5,20,12,18,17,12,22,6,17,4,12,4,5,12,2);lines(c,8,12,11,15,16,9);break;
                case "update":c.drawRoundRect(5,2,19,22,2,2,p);lines(c,12,17,12,7,8,11);lines(c,12,7,16,11);break;
                case "bell":lines(c,4,17,6,14,6,9);c.drawArc(6,3,18,15,180,180,false,p);lines(c,18,9,18,14,20,17,4,17);c.drawArc(10,17,14,21,0,180,false,p);break;
                case "exit":lines(c,11,3,4,3,4,21,11,21);lines(c,9,12,21,12,17,8);lines(c,21,12,17,16);break;
                default:c.drawCircle(12,12,8,p);break;
            }c.restore();
        }
    }
    private void confirmToolSignOut(){
        new PrivacyDialogBuilder().setTitle("Sign out?").setMessage("This removes your saved login from this phone. Your decks and encrypted offline copy remain unchanged. You will need your password and authenticator to sign in again.").setNegativeButton("Cancel",null).setPositiveButton("Sign out",(d,w)->signOutLocal()).show();
    }
    private void menu(){
        if(busy){info("An operation is in progress.");return;}
        if(toolsDialog!=null&&toolsDialog.isShowing())return;
        Dialog sheet=new Dialog(this);toolsDialog=sheet;sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout body=column();body.setBackground(sheetBackground());body.setPadding(dp(16),dp(10),dp(16),dp(12));
        
        LinearLayout header=horizontal();header.setGravity(Gravity.CENTER_VERTICAL);LinearLayout headings=column();header.addView(headings,new LinearLayout.LayoutParams(0,-2,1));
        TextView title=boldText("Collection tools",22,0xfff4f7f1);title.setPadding(0,0,0,0);headings.addView(title);TextView subtitle=text(online?"Manage your collection and app":"Offline collection · read-only",13,0xffb7c8b9);headings.addView(subtitle);
        Button close=compactButton("Close",sheet::dismiss);close.setTextSize(12);header.addView(close,new LinearLayout.LayoutParams(dp(64),dp(44)));body.addView(header);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);scroll.setClipToPadding(false);LinearLayout sections=column();sections.setPadding(0,0,0,dp(10));scroll.addView(sections,new ScrollView.LayoutParams(-1,-2));body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if(online){
            toolSection(sections,"COLLECTION");LinearLayout collection=toolGroup(sections);
            toolRow(collection,sheet,"sync","Sync collection","Get the latest cloud changes",null,false,()->refresh(true));
            toolRow(collection,sheet,"price","Search cards","Check prices without adding cards",null,false,this::openCardPriceSearch);
            if(current!=null)toolRow(collection,sheet,"price","Update prices","Refresh current market values",null,false,this::refreshPrices);
            toolRow(collection,sheet,"import","Make a deck","Paste a deck list or import a file",null,false,this::makeDeck);toolRow(collection,sheet,"import","New list","Create a named list of wanted cards",null,false,()->openWishlist(true));if(DeckLogic.isWishlist(current))toolRow(collection,sheet,"import","Add wishlist card","Search for a card to add",null,false,()->openWishlist(false));if(current!=null){toolRow(collection,sheet,"import","Rename list","Change the name without changing cards",null,false,this::renameList);toolRow(collection,sheet,"import","List theme","Automatic or custom mana colors",null,false,this::changeTheme);toolRow(collection,sheet,"import","Delete list","Permanently remove this list",null,true,this::deleteWishlist);}
            if(current!=null)toolRow(collection,sheet,"export","Export backup","Save the selected deck and its collection data",null,false,this::exportBackup);
            toolRow(collection,sheet,"offline","Save offline copy","Encrypted, read-only access",null,false,this::saveOffline);
        }
        toolSection(sections,"SECURITY");LinearLayout security=toolGroup(sections);
        if(online){
            toolRow(security,sheet,"lock","Lock app","Return to the login screen",null,false,this::lockLogin);
            boolean remembered=sessionVault.exists();toolRow(security,sheet,"finger","Fingerprint login",remembered?"Enabled on this phone":"Use your fingerprint to sign in",remembered,false,()->{if(sessionVault.exists())forgetLogin();else rememberLogin();});
        }else toolRow(security,sheet,"lock","Lock offline copy","Return to the login screen",null,false,()->{clearPrivate();showLogin();});
        toolRow(security,sheet,"privacy","Privacy mode",privacyMode?"Screenshots blocked":"Screenshots allowed",privacyMode,false,this::togglePrivacy);
        if(online){
            toolSection(sections,"APP");LinearLayout app=toolGroup(sections);
            toolRow(app,sheet,"update","Check for updates","Installed version "+BuildConfig.VERSION_NAME,null,false,this::checkUpdates);
            boolean alerts=UpdateAlerts.enabled(this)&&UpdateAlerts.allowed(this);toolRow(app,sheet,"bell","Update notifications",alerts?"Notify me about new versions":UpdateAlerts.enabled(this)?"Permission needed":"Notifications disabled",alerts,false,this::toggleUpdateAlerts);
            toolSection(sections,"ACCOUNT");LinearLayout account=toolGroup(sections);
            toolRow(account,sheet,"exit","Sign out","Remove saved login from this phone",null,true,this::confirmToolSignOut);
        }
        sheet.setContentView(body);sheet.setCancelable(true);sheet.setCanceledOnTouchOutside(true);
        sheet.setOnDismissListener(d->{openDialogs.remove(sheet);if(toolsDialog==sheet)toolsDialog=null;});
        Window w=sheet.getWindow();if(w!=null){w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);w.setDimAmount(.55f);w.setGravity(Gravity.BOTTOM);protect(w);}
        sheet.show();openDialogs.add(sheet);updateScreenshotProtection();
        if(w!=null){int available=getWindow().getDecorView().getHeight();if(available<=0)available=getResources().getDisplayMetrics().heightPixels;w.setLayout(-1,Math.min(dp(online?740:340),Math.round(available*.88f)));w.setGravity(Gravity.BOTTOM);}
    }
    private void saveOffline(){if(!online||busy)return;try{String s=Api.obj("saved_at",new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.ROOT).format(new Date()),"decks",decks).toString();busy=true;vault.save(s,new OfflineVault.Result(){public void success(String t){busy=false;info(t);}public void fail(String s){busy=false;info(s);}});}catch(Exception e){busy=false;error("Offline copy failed",e);}}
    private void makeDeck(){
        if(!online||busy)return;
        new PrivacyDialogBuilder().setTitle("Make a deck").setItems(new String[]{"Paste deck list (Moxfield, Archidekt, Arena…)","Import text (.txt, .dec)","Import CSV (.csv)","Import Magic Online (.dek)","Import Cockatrice (.cod)","Import Forge deck (.dck)","Import full backup (.json)"},(dialog,which)->{if(which==0)pasteDeck();else pickImport();}).setNegativeButton("Cancel",null).show();
    }
    private void pasteDeck(){pasteDeck("");}
    private void pasteDeck(String initial){
        CardSheet sheet=new CardSheet("Make a deck","Paste a deck list",false);
        EditText name=orderText(sheet.content,"Deck name",InputType.TYPE_CLASS_TEXT,"");
        Spinner theme=themePicker("main");sheet.content.addView(text("List theme",13,accent));sheet.content.addView(theme);
        EditText lines=orderText(sheet.content,"Deck list",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE,initial);lines.setSingleLine(false);lines.setMinLines(7);lines.setGravity(Gravity.TOP);lines.setHint("1 Sol Ring\n24 Forest\n\nCommander\n1 Savra, Queen of the Golgari");
        sheet.content.addView(text("Optional printing: 1 Sol Ring (CMM) 396. Names without a printing use Scryfall's returned English paper edition; change it later. Sideboards are not supported; remove them before importing.",13,0xffc3cec4));
        sheet.content.addView(button("Review deck",()->{if(busy)return;String title=name.getText().toString().trim(),raw=lines.getText().toString(),key=themeKeys()[theme.getSelectedItemPosition()];try{
            if(title.isEmpty()||title.length()>200)throw new IllegalArgumentException("Enter a deck name.");JSONArray entries=DeckLogic.parsePasted(raw);
            run("Matching cards…",()->{JSONArray resolved=new JSONArray();for(int i=0;i<entries.length();i+=75){JSONArray ids=new JSONArray();for(int j=i;j<Math.min(i+75,entries.length());j++){JSONObject e=entries.getJSONObject(j);ids.put(e.has("set")?Api.obj("set",e.getString("set"),"collector_number",e.getString("number")):Api.obj("name",e.getString("name")));}JSONArray found=api.scry("/cards/collection",Api.obj("identifiers",ids)).getJSONArray("data");for(int j=i;j<Math.min(i+75,entries.length());j++)resolved.put(DeckLogic.resolvePasted(entries.getJSONObject(j),found));if(i+75<entries.length())Thread.sleep(200);}return DeckLogic.validate(Api.obj("title",title,"cards",resolved,"state",Api.obj("listTheme",key)));},deck->{if(!sheet.dialog.isShowing())return;JSONArray ca=deck.getJSONArray("cards");int count=0;for(int i=0;i<ca.length();i++)count+=ca.getJSONObject(i).getInt("qty");new PrivacyDialogBuilder().setTitle("Create deck?").setMessage(title+" · "+count+" cards\nAll names matched. Unspecified printings were selected by Scryfall. You can change them after saving.").setNegativeButton("Back",null).setPositiveButton("Create",(dlg,w)->{sheet.dialog.dismiss();run("Creating deck…",()->api.add(deck),row->{replaceDeck(row);query="";mode="All";showCollection();refreshPrices();});}).show();});
        }catch(Exception e){error("Deck list invalid",e);}}));sheet.show(740,.93f);
    }
    private void pickImport(){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("*/*");i.addCategory(Intent.CATEGORY_OPENABLE);try{externalRequest=true;startActivityForResult(i,IMPORT);}catch(Exception e){externalRequest=false;error("File picker unavailable",e);}}
    private void exportBackup(){if(current==null)return;try{exportText=Api.obj("format","mtg-cloud-v1","title",current.getString("title"),"cards",cards(),"state",state()).toString(2);Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType("application/json");i.addCategory(Intent.CATEGORY_OPENABLE);i.putExtra(Intent.EXTRA_TITLE,"mtg-collection-backup.json");externalRequest=true;startActivityForResult(i,EXPORT);}catch(Exception e){externalRequest=false;error("Backup failed",e);}}
    private void scan(){if(busy||externalRequest||!online){info("Online scan is available after signing in.");return;}try{File dir=new File(getCacheDir(),"scan");if(!dir.exists()&&!dir.mkdirs())throw new IOException("Unable to create photo directory");purgePhotos();scanFile=File.createTempFile("card-",".jpg",dir);scanUri=FileProvider.getUriForFile(this,BuildConfig.APPLICATION_ID+".photos",scanFile);Intent i=new Intent(MediaStore.ACTION_IMAGE_CAPTURE);i.putExtra(MediaStore.EXTRA_OUTPUT,scanUri);i.setClipData(ClipData.newRawUri("card image",scanUri));i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);externalRequest=true;startActivityForResult(i,SCAN);}catch(Exception e){externalRequest=false;purgePhotos();error("Camera unavailable",e);}}
    @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);externalRequest=false;if(req==UPDATE_PERMISSION){if(online&&getPackageManager().canRequestPackageInstalls())timer.postDelayed(()->{if(online&&resumed)requestUpdateInstall();},400);else info("Installation permission not granted; no update installed.");return;}if(req==SCAN){if(result==RESULT_OK&&scanUri!=null&&online){try{revokeUriPermission(scanUri,Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);InputImage image=InputImage.fromFilePath(this,scanUri);info("Reading card text on your phone…");externalRequest=true;busy=true;int scanGeneration=generation;com.google.mlkit.vision.text.TextRecognizer scanner=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);scanner.process(image).addOnCompleteListener(task->{scanner.close();purgePhotos();scanUri=null;externalRequest=false;if(scanGeneration!=generation||!online||isFinishing()||isDestroyed())return;busy=false;if(task.isSuccessful())scanResults(task.getResult());else error("Scan failed",task.getException()==null?new IOException("Unable to read card text"):task.getException());});}catch(Exception e){busy=false;externalRequest=false;purgePhotos();scanUri=null;error("Scan failed",e);}}else{purgePhotos();scanUri=null;}return;}if(result!=RESULT_OK||data==null||data.getData()==null||!online)return;Uri uri=data.getData();if(req==IMPORT){run("Reading deck…",()->{try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("Cannot read file");String raw=Api.read(in,2_000_000);String clean=raw.replaceFirst("^\\uFEFF","").trim();if(clean.startsWith("{"))return DeckLogic.validate(new JSONObject(clean));if(clean.toLowerCase(Locale.ROOT).startsWith("[metadata]")||clean.matches("(?s).*\\|[^\\n]+\\|\\[[^\\]]+\\].*"))return DeckLogic.parseForge(clean);return Api.obj("pasteText",DeckImport.toText(clean));}},deck->{if(deck.has("pasteText")){pasteDeck(deck.optString("pasteText"));return;}info("Deck ready to import");Spinner theme=themePicker(DeckLogic.theme(DeckLogic.state(deck)));new PrivacyDialogBuilder().setTitle("Import private deck?").setMessage(deck.optString("title")+"\nChoose a list theme. Existing decks are unchanged.").setView(theme).setNegativeButton("Cancel",null).setPositiveButton("Import",(d,w)->run("Importing…",()->{deck.getJSONObject("state").put("listTheme",themeKeys()[theme.getSelectedItemPosition()]);return api.add(deck);},row->{replaceDeck(row);showCollection();refreshPrices();})).show();});}else if(req==EXPORT&&exportText!=null){String payload=exportText;exportText=null;run("Exporting backup…",()->{try(OutputStream out=getContentResolver().openOutputStream(uri,"wt")){if(out==null)throw new IOException("Cannot write backup");out.write(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));}return true;},v->info("Backup exported"));}}
    private static final class ScanMatch {
        final JSONObject deck,card;final int score;
        ScanMatch(JSONObject deck,JSONObject card,int score){this.deck=deck;this.card=card;this.score=score;}
    }
    private void scanResults(com.google.mlkit.vision.text.Text recognized){
        if(!online||isFinishing()||busy)return;
        ArrayList<com.google.mlkit.vision.text.Text.Line> ordered=new ArrayList<>();
        for(com.google.mlkit.vision.text.Text.TextBlock block:recognized.getTextBlocks())ordered.addAll(block.getLines());
        ordered.sort(Comparator.comparingInt(l->l.getBoundingBox()==null?Integer.MAX_VALUE:l.getBoundingBox().top));
        ArrayList<String> lines=new ArrayList<>();for(com.google.mlkit.vision.text.Text.Line line:ordered)lines.add(line.getText());
        ArrayList<ScanMatch> matches=new ArrayList<>();
        for(int i=0;i<decks.length();i++){JSONObject d=decks.optJSONObject(i);JSONArray ca=d.optJSONArray("cards");if(ca==null)continue;
            for(int j=0;j<ca.length();j++){JSONObject c=ca.optJSONObject(j);if(c==null)continue;int score=PurchaseLogic.nameScore(c.optString("name"),lines);if(score>0)matches.add(new ScanMatch(d,c,score));}}
        matches.sort((x,y)->Integer.compare(y.score,x.score));
        info("Scan finished · confirm card and printing");
        if(matches.isEmpty()){new PrivacyDialogBuilder().setTitle("No confident match in your decks").setMessage("Photograph one upright card in good light, including its title and bottom edge. You can also search manually. No collection data changed.").setPositiveButton("Scan again",(d,w)->scan()).setNegativeButton("Close",null).show();return;}
        int count=Math.min(30,matches.size());String[] labels=new String[count];for(int i=0;i<count;i++){ScanMatch m=matches.get(i);int owned=DeckLogic.owned(m.card,DeckLogic.state(m.deck));labels[i]=m.card.optString("name")+" · "+owned+"/"+m.card.optInt("qty")+" owned\n"+m.deck.optString("title")+(m.score<100?" · Possible match":"");}
        new PrivacyDialogBuilder().setTitle("Confirm scanned card").setItems(labels,(d,i)->{
            ScanMatch m=matches.get(i);current=m.deck;query="";mode="All";showCollection();
            if(DeckLogic.owned(m.card,state())>=m.card.optInt("qty")){details(m.card);return;}
            startPurchase(m.card,lines);
        }).setNegativeButton("Cancel",null).show();
    }
    private void returnToCard(String deckId,JSONObject card){if(online&&!busy&&current!=null&&deckId.equals(current.optString("id")))details(card);}
    private void startPurchase(JSONObject card,List<String> scanLines){
        if(!online||busy||current==null){info("Wait for sync before recording a purchase.");return;}
        ArrayList<Integer> missing=new ArrayList<>();for(int i=0;i<card.optInt("qty");i++)if(DeckLogic.missing(card,i,state()))missing.add(i);
        if(missing.isEmpty()){details(card);return;}
        String deckId=current.optString("id");
        if(missing.size()==1){purchaseEditor(deckId,card,missing.get(0),null,newMoneyDraft(),scanLines,false);return;}
        String[] labels=new String[missing.size()];for(int i=0;i<missing.size();i++){int copy=missing.get(i);JSONObject p=actual(card,copy);labels[i]="Copy "+(copy+1)+" · "+p.optString("set").toUpperCase(Locale.ROOT)+" #"+p.optString("number");}
        AlertDialog copyDialog=new PrivacyDialogBuilder().setTitle("Which missing copy?").setItems(labels,(d,i)->purchaseEditor(deckId,card,missing.get(i),null,newMoneyDraft(),scanLines,false)).setNegativeButton("Back",(d,w)->returnToCard(deckId,card)).create();copyDialog.setOnCancelListener(d->returnToCard(deckId,card));showProtectedDialog(copyDialog);
    }
    private boolean purchaseActive(String deckId,JSONObject card,int copy){return online&&!busy&&current!=null&&deckId.equals(current.optString("id"))&&DeckLogic.missing(card,copy,state());}
    private void purchaseEditor(String deckId,JSONObject card,int copy,JSONObject selected,MoneyDraft entered,List<String> scanLines,boolean orderedDraft){
        if(!purchaseActive(deckId,card,copy)){info("Purchase not saved. Check the current deck and copy.");return;}
        JSONObject target=actual(card,copy);JSONObject meta=selected!=null?selected:printing(card,copy);
        String set=selected!=null?selected.optString("set"):target.optString("set"),number=selected!=null?selected.optString("collector_number"):target.optString("number");
        LinearLayout content=column();content.setPadding(dp(16),dp(8),dp(16),dp(12));ScrollView scroll=new ScrollView(this);scroll.addView(content);
        ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.FIT_CENTER);content.addView(image,new LinearLayout.LayoutParams(-1,dp(200)));loadArt(image,printingArt(meta,"normal"));
        content.addView(boldText(card.optString("name"),18,0xfff1f3f0));content.addView(text("Copy "+(copy+1)+" · "+set.toUpperCase(Locale.ROOT)+" #"+number+(meta!=null?" · "+meta.optString("set_name"):""),13,accent));
        if(!scanLines.isEmpty())content.addView(text(PurchaseLogic.printingScore(set,number,scanLines)>=90?"Possible set / number match from photo. Verify the artwork and finish.":"Printing not confirmed by photo. Verify set, number and finish.",12,0xffc3cec4));
        ArrayList<String> finishes=new ArrayList<>();JSONArray fs=meta==null?null:meta.optJSONArray("finishes");if(fs!=null)for(int i=0;i<fs.length();i++){String v=fs.optString(i);if(Arrays.asList("nonfoil","foil","etched").contains(v)&&!finishes.contains(v))finishes.add(v);}
        String originalFinish=target.optString("finish","unspecified");if(selected==null&&!finishes.contains(originalFinish))finishes.add(0,originalFinish);if(finishes.isEmpty())finishes.add("unspecified");
        content.addView(text("Finish",13,accent));Spinner finish=new Spinner(this);finish.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,finishes));if(selected==null&&finishes.contains(originalFinish))finish.setSelection(finishes.indexOf(originalFinish));content.addView(finish);
        TextView market=text("",13,accent);content.addView(market);content.addView(marketButton(meta,set,number,"View printing"));
        Runnable priceLabel=()->{try{double v=price(meta,Api.obj("finish",finish.getSelectedItem().toString()));market.setText(Double.isFinite(v)?"Market estimate: "+currency(v):"Market estimate unavailable");}catch(Exception ignored){market.setText("Market estimate unavailable");}};
        finish.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> p){}public void onItemSelected(AdapterView<?> p,View v,int pos,long id){priceLabel.run();}});priceLabel.run();
        content.addView(text("Purchase price for this copy",14,0xfff1f3f0));
        CurrencyFields amount=new CurrencyFields(content,entered,true);
        double previous=state().optDouble(DeckLogic.paid(card),0);content.addView(text("Previously recorded total: "+String.format(Locale.UK,"%,.2f NOK",previous)+". This purchase is added to that total.",12,0xffc3cec4));
        CheckBox order=new CheckBox(this);order.setText("Ordered");order.setTextColor(0xffe8c45a);order.setChecked(orderedDraft);content.addView(order);
        CheckBox verify=new CheckBox(this);verify.setText("I have checked the card, printing and finish");content.addView(verify);
        Button change=button("Choose another printing",()->{});content.addView(change);
        AlertDialog dialog=new PrivacyDialogBuilder().setTitle("Record purchase").setView(scroll).setNegativeButton("Back",(d,w)->returnToCard(deckId,card)).setPositiveButton("Save purchase",null).create();dialog.setOnCancelListener(d->returnToCard(deckId,card));
        change.setOnClickListener(v->{if(!purchaseActive(deckId,card,copy)){info("Wait for sync before changing printing.");return;}MoneyDraft draft=amount.draft();dialog.dismiss();choosePurchasePrinting(deckId,card,copy,selected,draft,scanLines,order.isChecked());});
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(!verify.isChecked()){info("Confirm the printing before saving.");verify.setError("Confirm the card first");return;}
            if(!purchaseActive(deckId,card,copy)){dialog.dismiss();info("Purchase not saved. Reopen the card after sync.");return;}
            try{
                String f=finish.getSelectedItem().toString();JSONObject version=null;
                if(selected!=null||!f.equals(originalFinish))version=Api.obj("set",set,"number",number,"finish",f);
                JSONObject entry=amount.entry();
                JSONObject validation=PurchaseLogic.patch(card,copy,state(),version,"");MoneyLogic.append(validation,card,state(),entry);
                amount.remember();dialog.dismiss();savePurchase(deckId,card,copy,target,version,entry,order.isChecked());
            }catch(Exception e){amount.amount.setError(e.getMessage());}
        }));
        showProtectedDialog(dialog);
    }
    private void savePurchase(String deckId,JSONObject card,int copy,JSONObject expected,JSONObject version,JSONObject entry,boolean ordered){
        if(!purchaseActive(deckId,card,copy))return;
        run("Checking collection and saving purchase…",()->{
            JSONArray latest=api.decks();JSONObject deck=null;for(int i=0;i<latest.length();i++){JSONObject d=latest.optJSONObject(i);if(d!=null&&deckId.equals(d.optString("id"))){deck=d;break;}}
            if(deck==null)throw new IOException("Deck no longer available. Refresh the collection.");
            JSONArray freshCards=deck.getJSONArray("cards");JSONObject fresh=null;for(int i=0;i<freshCards.length();i++){JSONObject c=freshCards.optJSONObject(i);if(c!=null&&card.optString("name").equals(c.optString("name"))){fresh=c;break;}}
            if(fresh==null||copy>=fresh.optInt("qty"))throw new IOException("Card changed. Refresh the collection before recording the purchase.");
            JSONObject saved=DeckLogic.state(deck),actual=DeckLogic.actual(fresh,copy,saved);
            if(!DeckLogic.printKey(expected).equals(DeckLogic.printKey(actual))||!expected.optString("finish","unspecified").equals(actual.optString("finish","unspecified")))throw new IOException("Printing changed on another device. Refresh before saving.");
            JSONObject patch=PurchaseLogic.patch(fresh,copy,saved,version,"");MoneyLogic.append(patch,fresh,saved,entry==null?null:DeckLogic.isWishlist(deck)?new JSONObject(entry.toString()).put("copy",copy):entry);if(ordered){patch.put(DeckLogic.key(fresh,copy),false);patch.put(DeckLogic.orderKey(fresh,copy),true);}OrderCosts.purchase(fresh,saved,patch,entry,ordered);return api.patchOrderSnapshot(deck,patch);
        },row->{replaceDeck(row);if("Missing".equals(mode))mode="All";revealPurchased=card.optString("name");showCollection();info((ordered?"Order saved · ":"Purchase saved · ")+card.optString("name"));if(version!=null)refreshPrices();});
    }
    private void choosePurchasePrinting(String deckId,JSONObject card,int copy,JSONObject selected,MoneyDraft entered,List<String> scanLines,boolean orderedDraft){
        if(!purchaseActive(deckId,card,copy))return;
        run("Finding paper printings…",()->fetchPrintings(card,scanLines),options->{
            if(!purchaseActive(deckId,card,copy))return;
            showPrintingGallery(card,copy,options,scanLines,false,()->{},()->purchaseEditor(deckId,card,copy,selected,entered,scanLines,orderedDraft),picked->purchaseEditor(deckId,card,copy,picked,entered,scanLines,orderedDraft));
        });
    }
}
