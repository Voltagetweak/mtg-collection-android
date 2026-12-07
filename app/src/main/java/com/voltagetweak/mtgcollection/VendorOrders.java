package com.voltagetweak.mtgcollection;

import org.json.*;
import java.util.*;
import java.math.*;

final class VendorOrders {
    static final String KEY="vendorOrders";
    static JSONObject card(JSONArray cards,String name){for(int i=0;i<cards.length();i++){JSONObject c=cards.optJSONObject(i);if(c!=null&&name.equals(c.optString("name")))return c;}return null;}
    static JSONArray list(JSONObject state){JSONArray a=state.optJSONArray(KEY);return a==null?new JSONArray():a;}
    static int pending(JSONObject o){int n=0;JSONArray a=o.optJSONArray("lines");if(a!=null)for(int i=0;i<a.length();i++){JSONObject l=a.optJSONObject(i);if(l!=null)n+=l.optInt("qty")-l.optInt("received");}return o.optBoolean("cancelled")?0:n;}
    static int reserved(JSONObject state,String name){int n=0;JSONArray a=list(state);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o==null||o.optBoolean("cancelled"))continue;JSONArray lines=o.optJSONArray("lines");if(lines!=null)for(int j=0;j<lines.length();j++){JSONObject l=lines.optJSONObject(j);if(l!=null&&name.equals(l.optString("name")))n+=Math.max(0,l.optInt("qty")-l.optInt("received"));}}return n;}
    static JSONObject merge(JSONObject state,JSONObject patch)throws JSONException{JSONObject out=new JSONObject(state.toString());for(Iterator<String> it=patch.keys();it.hasNext();){String k=it.next();out.put(k,patch.get(k));}return out;}
    static void guard(JSONArray cards,JSONObject before,JSONObject patch)throws JSONException{
        JSONObject after=merge(before,patch);
        for(int i=0;i<cards.length();i++){JSONObject c=cards.optJSONObject(i);if(c==null)continue;String name=c.optString("name");int reserved=reserved(after,name),available=DeckLogic.totalOrdered(c,after);
            if(reserved>available&&(patch.has(KEY)||available<DeckLogic.totalOrdered(c,before)))throw new IllegalArgumentException(name+" is linked to an active vendor order. Receive it or unlink it in Orders.");
        }
    }
    static String label(JSONObject o){if(o.optBoolean("cancelled"))return "Unlinked";return pending(o)==0?"Received":hasReceived(o)?"Partially received":"Ordered";}
    static boolean hasReceived(JSONObject o){JSONArray a=o.optJSONArray("lines");if(a!=null)for(int i=0;i<a.length();i++)if(a.optJSONObject(i)!=null&&a.optJSONObject(i).optInt("received")>0)return true;return false;}
    static JSONObject find(JSONObject s,String id){JSONArray a=list(s);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&id.equals(o.optString("id")))return o;}return null;}
    static JSONObject money(JSONObject raw)throws JSONException{if(raw==null)return null;JSONObject m=MoneyLogic.entry(raw.getString("amount"),raw.getString("currency"),raw.getString("rate"));if(Math.abs(raw.getDouble("nok")-m.getDouble("nok"))>.000001)throw new IllegalArgumentException("Invalid recorded order amount");return m;}
    static String field(JSONObject o,String k,int max,boolean required){String s=o.optString(k,"").trim();if(s.length()>max||required&&s.isEmpty())throw new IllegalArgumentException("Invalid "+k);return s;}
    static JSONObject clean(JSONObject raw,JSONArray cards)throws Exception{
        String id=field(raw,"id",80,true),vendor=field(raw,"vendor",120,true),ref=field(raw,"reference",120,false),date=field(raw,"date",10,true);
        if(!id.matches("[A-Za-z0-9_-]+")||!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw new IllegalArgumentException("Invalid order ID or date");java.time.LocalDate.parse(date);
        JSONArray src=raw.getJSONArray("lines"),lines=new JSONArray();if(src.length()<1||src.length()>500)throw new IllegalArgumentException("Select cards for the order");HashSet<String> names=new HashSet<>();
        for(int i=0;i<src.length();i++){JSONObject l=src.getJSONObject(i);String name=field(l,"name",200,true);int q=l.getInt("qty"),r=l.getInt("received");if(card(cards,name)==null||!names.add(name)||q<1||q>999||r<0||r>q||l.getDouble("qty")!=q||l.getDouble("received")!=r)throw new IllegalArgumentException("Invalid order quantity");lines.put(Api.obj("name",name,"qty",q,"received",r));}
        JSONObject out=Api.obj("id",id,"vendor",vendor,"reference",ref,"date",date,"lines",lines,"cancelled",raw.optBoolean("cancelled"));
        JSONObject goods=money(raw.optJSONObject("goods")),shipping=money(raw.optJSONObject("shipping"));if(goods!=null)out.put("goods",goods);if(shipping!=null)out.put("shipping",shipping);return out;
    }
    static JSONArray cleanList(JSONObject state,JSONArray cards)throws Exception{
        JSONArray src=list(state),out=new JSONArray();if(src.length()>300)throw new IllegalArgumentException("Order history exceeds limit");HashSet<String> ids=new HashSet<>();
        for(int i=0;i<src.length();i++){JSONObject o=clean(src.getJSONObject(i),cards);if(!ids.add(o.optString("id")))throw new IllegalArgumentException("Duplicate order");out.put(o);}return out;
    }
    static JSONObject create(JSONArray cards,JSONObject state,JSONObject draft,boolean linkExisting)throws Exception{
        JSONObject o=clean(draft,cards);if(o.optBoolean("cancelled")||hasReceived(o)||find(state,o.optString("id"))!=null)throw new IllegalArgumentException("Invalid new order");
        JSONArray a=cleanList(state,cards);if(a.length()>=300)throw new IllegalArgumentException("Order history is full");JSONObject patch=new JSONObject();
        JSONArray lines=o.getJSONArray("lines");for(int i=0;i<lines.length();i++){JSONObject l=lines.getJSONObject(i),c=card(cards,l.getString("name"));int q=l.getInt("qty"),ordered=DeckLogic.totalOrdered(c,state),free=Math.max(0,ordered-reserved(state,c.optString("name")));
            if(linkExisting){if(q>free)throw new IllegalArgumentException(c.optString("name")+": only "+free+" unassigned ordered copies.");}
            else{JSONObject p=DeckLogic.quantityPatch(c,state,DeckLogic.totalOwned(c,state),ordered+q);for(Iterator<String> it=p.keys();it.hasNext();){String k=it.next();patch.put(k,p.get(k));}}
        }
        a.put(o);patch.put(KEY,a);guard(cards,state,patch);return patch;
    }
    static JSONObject receive(JSONArray cards,JSONObject state,String id,JSONObject quantities)throws Exception{
        JSONArray a=cleanList(state,cards);JSONObject patch=new JSONObject();boolean found=false,changed=false;
        for(int i=0;i<a.length();i++){JSONObject o=a.getJSONObject(i);if(!id.equals(o.optString("id")))continue;found=true;if(o.optBoolean("cancelled"))throw new IllegalArgumentException("Order is unlinked");
            JSONArray lines=o.getJSONArray("lines");for(int j=0;j<lines.length();j++){JSONObject l=lines.getJSONObject(j);String name=l.getString("name");int n=quantities.optInt(name,0);if(n<0||n>l.getInt("qty")-l.getInt("received"))throw new IllegalArgumentException("Receipt exceeds remaining quantity");if(n==0)continue;
                JSONObject c=card(cards,name);int ord=DeckLogic.totalOrdered(c,state);if(ord<reserved(state,name)||n>ord)throw new IllegalArgumentException(name+": ordered count changed. Unlink or correct the count before receiving.");
                JSONObject p=DeckLogic.quantityPatch(c,state,DeckLogic.totalOwned(c,state)+n,ord-n);for(Iterator<String> it=p.keys();it.hasNext();){String k=it.next();patch.put(k,p.get(k));}
                l.put("received",l.getInt("received")+n);changed=true;
            }
        }
        if(!found||!changed)throw new IllegalArgumentException("Select copies to receive");patch.put(KEY,a);guard(cards,state,patch);return patch;
    }
    static JSONObject unlink(JSONArray cards,JSONObject state,String id)throws Exception{
        JSONArray a=cleanList(state,cards);boolean found=false;for(int i=0;i<a.length();i++){JSONObject o=a.getJSONObject(i);if(id.equals(o.optString("id"))&&pending(o)>0){o.put("cancelled",true);found=true;}}
        if(!found)throw new IllegalArgumentException("Order is no longer active");return Api.obj(KEY,a);
    }
}
