package com.voltagetweak.mtgcollection;

import org.json.*;
import java.net.URLEncoder;
import java.io.UnsupportedEncodingException;
import java.util.*;

/** Standalone, read-only paper card search. No collection state is required. */
final class CardLookup {
    static String cleanName(String name){return name.replace('"',' ').replace('\\',' ').trim();}
    private static String encode(String value){try{return URLEncoder.encode(value,"UTF-8");}catch(UnsupportedEncodingException e){throw new AssertionError(e);}}
    static String namePath(String name){
        return "/cards/search?unique=cards&order=name&q="+encode("game:paper lang:en name:\""+cleanName(name)+"\"");
    }
    static String printingPath(JSONObject card){
        String id=card.optString("oracle_id");
        String q=id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")?"oracleid:"+id:"!\""+cleanName(card.optString("name"))+"\"";
        return "/cards/search?unique=prints&order=released&dir=desc&q="+encode(q+" game:paper lang:en");
    }
    static boolean contains(JSONArray a,String value){if(a!=null)for(int i=0;i<a.length();i++)if(value.equals(a.optString(i)))return true;return false;}
    static boolean paper(JSONObject p){return p!=null&&"en".equals(p.optString("lang"))&&contains(p.optJSONArray("games"),"paper")&&(contains(p.optJSONArray("finishes"),"nonfoil")||contains(p.optJSONArray("finishes"),"foil")||contains(p.optJSONArray("finishes"),"etched"));}
    static double euro(JSONObject p,String finish){
        if(!contains(p.optJSONArray("finishes"),finish))return Double.NaN;
        JSONObject prices=p.optJSONObject("prices");if(prices==null)return Double.NaN;
        double value=prices.optDouble("nonfoil".equals(finish)?"eur":"eur_"+finish,Double.NaN);
        return Double.isFinite(value)&&value>=0?value:Double.NaN;
    }
    static String prices(JSONObject p,double rate){
        boolean nok=Double.isFinite(rate)&&rate>0;
        ArrayList<String> rows=new ArrayList<>();
        for(String finish:Arrays.asList("nonfoil","foil","etched")){
            if("etched".equals(finish)&&!contains(p.optJSONArray("finishes"),finish))continue;
            double amount=euro(p,finish);String label="nonfoil".equals(finish)?"Nonfoil":"foil".equals(finish)?"Foil":"Etched foil";
            rows.add(label+": "+(Double.isFinite(amount)?String.format(Locale.UK,"%,.2f %s",nok?amount*rate:amount,nok?"NOK":"EUR"):"Unavailable"));
        }
        return String.join("\n",rows);
    }
    static final class Printings {
        final ArrayList<JSONObject> cards;final boolean partial;final double rate;
        Printings(ArrayList<JSONObject> cards,boolean partial,double rate){this.cards=cards;this.partial=partial;this.rate=rate;}
    }
}
