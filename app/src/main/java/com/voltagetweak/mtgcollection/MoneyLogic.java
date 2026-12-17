package com.voltagetweak.mtgcollection;

import java.math.*;
import java.util.*;
import org.json.*;

final class MoneyLogic {
    static final List<String> CURRENCIES=Arrays.asList("NOK","EUR","USD","GBP","SEK","DKK");
    static String key(JSONObject c){return "purchaseCurrency:"+c.optString("name");}
    static BigDecimal decimal(String raw,int places){
        String s=raw.trim().replace(',','.');
        if(!s.matches("[0-9]{1,9}(\\.[0-9]{1,"+places+"})?"))throw new IllegalArgumentException("Enter a valid amount or rate.");
        return new BigDecimal(s);
    }
    static JSONObject entry(String raw,String currency,String rate)throws JSONException{
        if(!CURRENCIES.contains(currency))throw new IllegalArgumentException("Unsupported currency");
        BigDecimal a=decimal(raw,2),r="NOK".equals(currency)?BigDecimal.ONE:decimal(rate,6);
        if(r.signum()<=0||r.compareTo(new BigDecimal("100000"))>0)throw new IllegalArgumentException("Enter a positive exchange rate.");
        BigDecimal n=a.multiply(r).setScale(2,RoundingMode.HALF_UP);
        if(n.compareTo(new BigDecimal("999999999.99"))>0)throw new IllegalArgumentException("Converted amount is too large.");
        return Api.obj("amount",a.toPlainString(),"currency",currency,"rate",r.toPlainString(),"nok",n.doubleValue());
    }
    static BigDecimal nok(JSONObject e){return BigDecimal.valueOf(e.optDouble("nok")).setScale(2,RoundingMode.HALF_UP);}
    static JSONArray history(JSONObject c,JSONObject s){
        JSONArray raw=s.optJSONArray(key(c));if(raw==null||raw.length()==0||raw.length()>500)return null;
        try{JSONArray clean=new JSONArray();BigDecimal total=BigDecimal.ZERO;
            for(int i=0;i<raw.length();i++){JSONObject e=raw.getJSONObject(i),v=entry(e.getString("amount"),e.getString("currency"),e.getString("rate"));if(nok(e).compareTo(nok(v))!=0)return null;Object copy=e.opt("copy");if(copy instanceof Number){double index=((Number)copy).doubleValue();if(index>=0&&index<c.optInt("qty")&&index==Math.floor(index))v.put("copy",(int)index);}clean.put(v);total=total.add(nok(v));}
            return !s.isNull(DeckLogic.paid(c))&&total.compareTo(BigDecimal.valueOf(s.optDouble(DeckLogic.paid(c))).setScale(2,RoundingMode.HALF_UP))==0?clean:null;
        }catch(Exception e){return null;}
    }
    static void replace(JSONObject patch,JSONObject c,JSONObject entry)throws JSONException{
        patch.put(DeckLogic.paid(c),entry==null?JSONObject.NULL:entry.getDouble("nok"));
        patch.put(key(c),entry==null?JSONObject.NULL:new JSONArray().put(entry));
    }
    static void append(JSONObject patch,JSONObject c,JSONObject s,JSONObject entry)throws JSONException{
        if(entry==null)return;JSONArray h=history(c,s);if(h==null){h=new JSONArray();if(!s.isNull(DeckLogic.paid(c))){BigDecimal old=BigDecimal.valueOf(s.optDouble(DeckLogic.paid(c))).setScale(2,RoundingMode.HALF_UP);h.put(entry(old.toPlainString(),"NOK","1"));}}
        if(h.length()>=500)throw new IllegalArgumentException("Purchase history is full. Edit the recorded total instead.");
        h.put(entry);BigDecimal total=BigDecimal.ZERO;for(int i=0;i<h.length();i++)total=total.add(nok(h.getJSONObject(i)));
        patch.put(DeckLogic.paid(c),total.doubleValue());patch.put(key(c),h);
    }
}
