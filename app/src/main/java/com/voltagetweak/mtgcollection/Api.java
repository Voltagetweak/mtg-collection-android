package com.voltagetweak.mtgcollection;

import android.util.Base64;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import java.util.*;

/** HTTPS only. Optional biometric vault stores only the rotated refresh token. */
final class Api {
    private String access, refresh;
    private long expiresAt;
    private SessionVault remembered;
    static final class AuthRequired extends IOException {AuthRequired(){super("Session expired or no longer authorized. Sign in with password and authenticator again.");}}
    private static final class HttpFailure extends IOException {final int status;HttpFailure(int status,String message){super(message);this.status=status;}}
    byte[] prepareRemember(SessionVault vault)throws Exception{requireAal2();return vault.prepare(refresh);}
    void enableRemember(SessionVault vault)throws Exception{requireAal2();vault.save(refresh);remembered=vault;}
    void forgetRemember(){if(remembered!=null)remembered.delete();remembered=null;}
    private void persistRotation()throws Exception{if(remembered!=null){try{remembered.save(refresh);}catch(Exception e){forgetRemember();throw new IOException("Session refreshed, but secure storage failed. Fingerprint login was disabled; retry or enable it again.");}}}
    void restore(SessionVault vault,String saved)throws Exception{clear();remembered=vault;try{renew(saved);}catch(Exception e){clear();throw e;}}
    private void renew(String saved)throws Exception{
        try{session(auth("/token?grant_type=refresh_token","POST",obj("refresh_token",saved),null));requireAal2();}
        catch(HttpFailure e){if(e.status==400||e.status==401||e.status==403){forgetRemember();clear();throw new AuthRequired();}throw e;}
        catch(AuthRequired e){forgetRemember();clear();throw e;}
        persistRotation();
    }

    private final String base=BuildConfig.SUPABASE_URL, key=BuildConfig.SUPABASE_KEY;
    static JSONObject obj(Object... pairs) throws JSONException { JSONObject o=new JSONObject(); for(int i=0;i<pairs.length;i+=2)o.put((String)pairs[i],pairs[i+1]);return o; }
    static String enc(String s) throws Exception { return URLEncoder.encode(s,"UTF-8").replace("+","%20"); }
    private Object request(String url,String method,JSONObject body,boolean cloud,String bearer,String prefer) throws Exception {
        URI uri=URI.create(url); String host=uri.getHost();
        if(!"https".equals(uri.getScheme())||uri.getUserInfo()!=null||uri.getPort()!=-1)throw new IOException("Unsafe endpoint");
        if(cloud?!URI.create(base).getHost().equals(host):!("api.scryfall.com".equals(host)||"api.frankfurter.dev".equals(host)))throw new IOException("Unexpected endpoint");
        HttpsURLConnection c=(HttpsURLConnection)uri.toURL().openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(20000);c.setRequestMethod(method);
        c.setRequestProperty("Accept","application/json");c.setRequestProperty("User-Agent","MTGCollectionManager/0.2 (personal collection)");
        if(cloud){if(!key.startsWith("sb_publishable_"))throw new IOException("App setup: publishable key missing");c.setRequestProperty("apikey",key);if(bearer!=null)c.setRequestProperty("Authorization","Bearer "+bearer);if(prefer!=null)c.setRequestProperty("Prefer",prefer);}
        try { if(body!=null){byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");try(OutputStream out=c.getOutputStream()){out.write(bytes);}}
            int status=c.getResponseCode();InputStream in=status>=200&&status<300?c.getInputStream():c.getErrorStream();String raw=in==null?"":read(in,8_000_000);
            if(status<200||status>=300){String message="HTTP "+status;try{JSONObject e=new JSONObject(raw);String code=e.optString("error_code",e.optString("code",""));if(code.matches("[a-zA-Z0-9_]{1,80}"))message+=" ("+code+")";}catch(Exception ignored){}throw new HttpFailure(status,message);}
            if(raw.trim().isEmpty())return new JSONObject();return new JSONTokener(raw).nextValue();
        }finally{c.disconnect();}
    }
    static String read(InputStream input,int limit)throws IOException{try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){if(out.size()+n>limit)throw new IOException("File or response too large");out.write(buf,0,n);}return out.toString("UTF-8");}}
    private JSONObject auth(String path,String method,JSONObject body,String token)throws Exception{return (JSONObject)request(base+"/auth/v1"+path,method,body,true,token,null);}
    private void session(JSONObject j)throws Exception{String a=j.getString("access_token"),r=j.getString("refresh_token");if(a.isEmpty()||r.isEmpty())throw new IOException("Invalid session");access=a;refresh=r;expiresAt=System.currentTimeMillis()+j.optLong("expires_in",3600)*1000L;}
    String signIn(String email,String password)throws Exception{clear();try{session(auth("/token?grant_type=password","POST",obj("email",email,"password",password),null));JSONObject u=auth("/user","GET",null,access);JSONArray factors=u.optJSONArray("factors");if(factors!=null)for(int i=0;i<factors.length();i++){JSONObject f=factors.getJSONObject(i);if("totp".equals(f.optString("factor_type"))&&"verified".equals(f.optString("status")))return f.getString("id");}throw new IOException("Set up your authenticator in the existing web app first");}catch(Exception e){clear();throw e;}}
    void verify(String factor,String code)throws Exception{if(!factor.matches("[a-fA-F0-9-]{36}")||!code.matches("[0-9]{6}"))throw new IOException("Invalid authenticator input");JSONObject challenge=auth("/factors/"+factor+"/challenge","POST",obj(),access);session(auth("/factors/"+factor+"/verify","POST",obj("challenge_id",challenge.getString("id"),"code",code),access));requireAal2();}
    private void requireAal2()throws Exception{if(access==null)throw new IOException("Sign in first");String[] p=access.split("\\.");if(p.length!=3||!"aal2".equals(new JSONObject(new String(Base64.decode(p[1],Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING),StandardCharsets.UTF_8)).optString("aal")))throw new AuthRequired();}
    private String token()throws Exception{requireAal2();if(System.currentTimeMillis()+60000>=expiresAt){renew(refresh);}return access;}
    JSONArray decks()throws Exception{JSONArray rows=(JSONArray)request(base+"/rest/v1/mtg_decks?select=id,title,cards,state,updated_at&order=title","GET",null,true,token(),null);for(int i=0;i<rows.length();i++)DeckLogic.normalizeList(rows.getJSONObject(i));return rows;}
    JSONObject renameList(JSONObject row,String name)throws Exception{
        String title=name.trim();if(title.isEmpty()||title.length()>200)throw new IllegalArgumentException("Enter a name of 1 to 200 characters.");
        String stamp=row.getString("updated_at");
        java.time.Instant old=java.time.OffsetDateTime.parse(stamp).toInstant(),next=java.time.Instant.now();if(next.isBefore(old.plusMillis(1)))next=old.plusMillis(1);
        String path="/rest/v1/mtg_decks?id=eq."+enc(row.getString("id"))+"&updated_at=eq."+enc(stamp)+"&select=id,title,cards,state,updated_at";
        Object result=request(base+path,"PATCH",obj("title",title,"updated_at",next.toString()),true,token(),"return=representation");
        if(!(result instanceof JSONArray)||((JSONArray)result).length()!=1)throw new IOException("Collection changed on another device. Sync and retry.");
        return DeckLogic.normalizeList(((JSONArray)result).getJSONObject(0));
    }
    void deleteWishlist(JSONObject row)throws Exception{
        if(row==null)throw new IOException("List unavailable.");
        String path="/rest/v1/mtg_decks?id=eq."+enc(row.getString("id"))+"&updated_at=eq."+enc(row.getString("updated_at"))+"&select=id";
        Object result=request(base+path,"DELETE",null,true,token(),"return=representation");
        if(!(result instanceof JSONArray)||((JSONArray)result).length()!=1||!row.getString("id").equals(((JSONArray)result).getJSONObject(0).optString("id")))throw new IOException("List changed or unavailable. Sync and retry.");
    }
    JSONObject addCardToList(String id,JSONObject card)throws Exception{
        JSONArray latest=decks();JSONObject row=null;
        for(int i=0;i<latest.length();i++)if(id.equals(latest.getJSONObject(i).optString("id"))){row=latest.getJSONObject(i);break;}
        if(row==null)throw new IOException("List unavailable. Refresh and choose another list.");
        JSONObject body=ListCardAddition.patch(row,card);String stamp=row.getString("updated_at");
        java.time.Instant old=java.time.OffsetDateTime.parse(stamp).toInstant(),next=java.time.Instant.now();if(next.isBefore(old.plusMillis(1)))next=old.plusMillis(1);
        body.put("updated_at",next.toString());
        String path="/rest/v1/mtg_decks?id=eq."+enc(id)+"&updated_at=eq."+enc(stamp)+"&select=id,title,cards,state,updated_at";
        Object result=request(base+path,"PATCH",body,true,token(),"return=representation");
        if(!(result instanceof JSONArray)||((JSONArray)result).length()!=1||!id.equals(((JSONArray)result).getJSONObject(0).optString("id")))throw new IOException("List changed on another device. Sync and retry.");
        return DeckLogic.normalizeList(((JSONArray)result).getJSONObject(0));
    }
    JSONObject patchOrderSnapshot(JSONObject row,JSONObject patch)throws Exception{
        String id=row.getString("id"),stamp=row.getString("updated_at");JSONObject merged=VendorOrders.merge(DeckLogic.state(row),patch);
        java.time.Instant old=java.time.OffsetDateTime.parse(stamp).toInstant(),next=java.time.Instant.now();if(next.isBefore(old.plusMillis(1)))next=old.plusMillis(1);
        String path="/rest/v1/mtg_decks?id=eq."+java.net.URLEncoder.encode(id,"UTF-8")+"&updated_at=eq."+java.net.URLEncoder.encode(stamp,"UTF-8")+"&select=id,title,cards,state,updated_at";
        Object result=request(base+path,"PATCH",obj("state",merged,"updated_at",next.toString()),true,token(),"return=representation");
        if(!(result instanceof JSONArray)||((JSONArray)result).length()!=1)throw new IOException("Collection changed on another device. Sync and retry.");
        return DeckLogic.normalizeList(((JSONArray)result).getJSONObject(0));
    }
    JSONObject patch(String id,JSONObject patch)throws Exception{Object r=request(base+"/rest/v1/rpc/mtg_patch","POST",obj("p_id",id,"p_patch",patch),true,token(),null);return DeckLogic.normalizeList(r instanceof JSONArray?((JSONArray)r).getJSONObject(0):(JSONObject)r);}
    JSONObject add(JSONObject deck)throws Exception{JSONObject body=obj("title",deck.getString("title"),"cards",deck.getJSONArray("cards"),"state",deck.optJSONObject("state")!=null?deck.getJSONObject("state"):obj());return DeckLogic.normalizeList(((JSONArray)request(base+"/rest/v1/mtg_decks?select=id,title,cards,state,updated_at","POST",body,true,token(),"return=representation")).getJSONObject(0));}
    void signOut(){forgetRemember();try{if(access!=null){if(System.currentTimeMillis()+60000>=expiresAt)renew(refresh);auth("/logout?scope=local","POST",obj(),access);}}catch(Exception ignored){}finally{clear();}}
    void clear(){access=null;refresh=null;expiresAt=0;remembered=null;}
    JSONObject scry(String path,JSONObject body)throws Exception{String url=path.startsWith("https://")?path:"https://api.scryfall.com"+path;return (JSONObject)request(url,body==null?"GET":"POST",body,false,null,null);}
    JSONObject lookupCardNames(String term)throws Exception{
        try{return scry(CardLookup.namePath(term),null);}catch(HttpFailure e){if(e.status==404)return obj("data",new JSONArray(),"has_more",false);throw e;}
    }
    CardLookup.Printings lookupCardPrintings(JSONObject card)throws Exception{
        ArrayList<JSONObject> cards=new ArrayList<>();Set<String> seen=new HashSet<>();String next=CardLookup.printingPath(card);
        for(int page=0;!next.isEmpty()&&page<12;page++){
            JSONObject data;
            try{data=scry(next,null);}catch(HttpFailure e){if(e.status==404&&page==0){next="";break;}throw e;}
            JSONArray found=data.optJSONArray("data");
            if(found!=null)for(int i=0;i<found.length();i++){JSONObject p=found.optJSONObject(i);if(CardLookup.paper(p)&&seen.add(p.optString("id",p.optString("set")+"/"+p.optString("collector_number"))))cards.add(p);}
            next=data.optBoolean("has_more")?data.optString("next_page"):"";if(!next.isEmpty())Thread.sleep(150);
        }
        double rate;try{rate=fx();}catch(Exception ignored){rate=Double.NaN;}
        return new CardLookup.Printings(cards,!next.isEmpty(),rate);
    }
    double purchaseFx(String currency)throws Exception{if(!MoneyLogic.CURRENCIES.contains(currency))throw new IOException("Unsupported currency");if("NOK".equals(currency))return 1;return ((JSONObject)request("https://api.frankfurter.dev/v1/latest?base="+currency+"&symbols=NOK","GET",null,false,null,null)).getJSONObject("rates").getDouble("NOK");}
    double fx()throws Exception{return ((JSONObject)request("https://api.frankfurter.dev/v1/latest?base=EUR&symbols=NOK","GET",null,false,null,null)).getJSONObject("rates").getDouble("NOK");}
}
