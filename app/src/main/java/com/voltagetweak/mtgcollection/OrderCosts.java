package com.voltagetweak.mtgcollection;
import org.json.*;
import java.util.*;

final class OrderCosts {
    static String key(JSONObject c){return "orderedCost:"+c.optString("name");}
    static double total(JSONObject c,JSONObject s){double n=s.optDouble(DeckLogic.paid(c),Double.NaN);return Double.isFinite(n)&&n>=0?n:Double.NaN;}
    static JSONObject merged(JSONObject s,JSONObject p)throws JSONException{JSONObject out=new JSONObject(s.toString());for(Iterator<String> i=p.keys();i.hasNext();){String k=i.next();out.put(k,p.get(k));}return out;}
    static boolean valid(JSONObject c,JSONObject s,JSONObject e){
        if(e==null||DeckLogic.totalOrdered(c,s)==0)return false;double t=total(c,s),v=e.optDouble("nok",Double.NaN);
        return Double.isFinite(t)&&Double.isFinite(v)&&v>=0&&v<=t&&e.optInt("owned",-1)==DeckLogic.totalOwned(c,s)&&e.optInt("ordered",-1)==DeckLogic.totalOrdered(c,s)&&e.optDouble("total",Double.NaN)==t&&e.opt("complete") instanceof Boolean;
    }
    static JSONObject allocation(JSONObject c,JSONObject s,double nok,boolean complete)throws JSONException{
        double t=total(c,s);if(DeckLogic.totalOrdered(c,s)==0||!Double.isFinite(t)||!Double.isFinite(nok)||nok<0||nok>t)throw new IllegalArgumentException("Ordered cost must be within the recorded purchase total.");
        return Api.obj("owned",DeckLogic.totalOwned(c,s),"ordered",DeckLogic.totalOrdered(c,s),"total",t,"nok",nok,"complete",complete);
    }
    static JSONObject known(JSONObject c,JSONObject s){
        JSONObject e=s.optJSONObject(key(c));if(valid(c,s,e))return e;
        if(s.has(key(c))&&!s.isNull(key(c)))return null;
        if(DeckLogic.totalOrdered(c,s)>0&&DeckLogic.totalOwned(c,s)==0&&Double.isFinite(total(c,s)))try{return allocation(c,s,total(c,s),true);}catch(Exception ignored){}
        return null;
    }
    static boolean changed(JSONObject c,JSONObject s,JSONObject p){
        if(p.has(DeckLogic.paid(c))||p.has(DeckLogic.extraOwnedKey(c))||p.has(DeckLogic.extraOrderedKey(c)))return true;
        for(int i=0;i<c.optInt("qty");i++)if(p.has(DeckLogic.key(c,i))||p.has(DeckLogic.orderKey(c,i)))return true;
        return false;
    }
    static void invalidate(JSONObject c,JSONObject s,JSONObject p)throws JSONException{
        if(!p.has(key(c))&&changed(c,s,p)&&s.has(key(c))&&!s.isNull(key(c)))p.put(key(c),JSONObject.NULL);
    }
    static void purchase(JSONObject c,JSONObject before,JSONObject patch,JSONObject entry,boolean ordered)throws JSONException{
        JSONObject after=merged(before,patch),old=known(c,before);
        if(DeckLogic.totalOrdered(c,after)==0){if(before.has(key(c)))patch.put(key(c),JSONObject.NULL);return;}
        if(!ordered){if(old!=null)patch.put(key(c),allocation(c,after,old.getDouble("nok"),old.getBoolean("complete")));else invalidate(c,before,patch);return;}
        if(entry==null){if(old!=null)patch.put(key(c),allocation(c,after,old.getDouble("nok"),false));else invalidate(c,before,patch);return;}
        double n=entry.getDouble("nok")+(old==null?0:old.getDouble("nok"));
        n=Math.round(n*100)/100.0;
        boolean complete=DeckLogic.totalOrdered(c,before)==0||old!=null&&old.getBoolean("complete");
        patch.put(key(c),allocation(c,after,n,complete));
    }
}
