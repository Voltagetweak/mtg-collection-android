package com.voltagetweak.mtgcollection;

import org.json.*;
import java.util.Locale;

/** Append desired copies without changing the list's existing printings, ownership or order history. */
final class ListCardAddition {
    static JSONObject entry(JSONObject printing,int qty,String finish)throws Exception{
        if(!CardLookup.paper(printing)||!CardLookup.contains(printing.optJSONArray("finishes"),finish))
            throw new IllegalArgumentException("Choose an available paper printing and finish.");
        JSONObject card=Api.obj("name",printing.getString("name"),"qty",qty,"set",printing.getString("set").toLowerCase(Locale.ROOT),
            "number",printing.getString("collector_number"),"finish",finish,"commander",false);
        validate(card);return card;
    }
    private static void validate(JSONObject c)throws Exception{
        String name=c.getString("name");int qty=c.getInt("qty");
        if(name.trim().isEmpty()||name.length()>200||qty<1||qty>250||!DeckLogic.validVersion(c))
            throw new IllegalArgumentException("Invalid card or quantity (1 to 250 copies).");
    }
    static JSONObject patch(JSONObject row,JSONObject card)throws Exception{
        validate(card);
        JSONObject state=new JSONObject(DeckLogic.state(row).toString());
        boolean wish=DeckLogic.isWishlist(row);
        JSONArray source=wish?state.optJSONArray("wishlistCards"):row.optJSONArray("cards");
        if(source==null)throw new IllegalArgumentException("List unavailable.");
        JSONArray cards=new JSONArray(source.toString());String name=card.getString("name");int qty=card.getInt("qty"),total=qty,oldQty=0;JSONObject existing=null;
        for(int i=0;i<cards.length();i++){
            JSONObject c=cards.getJSONObject(i);validate(c);total+=c.getInt("qty");
            if(name.equals(c.getString("name"))){
                if(existing!=null)throw new IllegalArgumentException("List contains duplicate card entries. Sync and retry.");
                existing=c;oldQty=c.getInt("qty");
            }
        }
        if(oldQty+qty>250)throw new IllegalArgumentException("Maximum 250 copies per card name.");
        if(total>1000||cards.length()+(existing==null?1:0)>500)throw new IllegalArgumentException("List size limit reached.");
        if(existing==null)cards.put(new JSONObject(card.toString()));else existing.put("qty",oldQty+qty);
        for(int i=oldQty;i<oldQty+qty;i++){
            state.put(DeckLogic.key(card,i),false);state.put(DeckLogic.orderKey(card,i),false);
            state.put(DeckLogic.version(card,i),Api.obj("set",card.getString("set"),"number",card.getString("number"),"finish",card.getString("finish")));
        }
        if(wish){
            state.put("wishlistCards",cards);
            JSONArray empty=state.optJSONArray("wishlistEmptyPrintings");
            if(empty!=null){JSONArray keep=new JSONArray();for(int i=0;i<empty.length();i++){JSONObject v=empty.optJSONObject(i);
                if(v==null||!name.equals(v.optString("name"))||!card.getString("set").equalsIgnoreCase(v.optString("set"))||!card.getString("number").equalsIgnoreCase(v.optString("number"))||!card.getString("finish").equals(v.optString("finish","unspecified")))keep.put(empty.get(i));
            }state.put("wishlistEmptyPrintings",keep);}
            return Api.obj("state",state);
        }
        return Api.obj("cards",cards,"state",state);
    }
}
