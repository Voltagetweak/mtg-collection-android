package com.voltagetweak.mtgcollection;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
import org.json.*;
final class DeckLogic {
    static String key(JSONObject c,int copy){return c.optString("name")+"#"+copy;}
    static String orderKey(JSONObject c,int copy){return "ordered:"+key(c,copy);}
    static boolean isOrdered(JSONObject c,int copy,JSONObject state){return !state.optBoolean(key(c,copy))&&state.optBoolean(orderKey(c,copy));}
    static int ordered(JSONObject c,JSONObject state){int n=0;for(int i=0;i<c.optInt("qty");i++)if(isOrdered(c,i,state))n++;return n;}
    static boolean missing(JSONObject c,int copy,JSONObject state){return !state.optBoolean(key(c,copy))&&!isOrdered(c,copy,state);}
    static final int MAX_COPIES=999;
    static String extraOwnedKey(JSONObject c){return "extraOwned:"+c.optString("name");}
    static String extraOrderedKey(JSONObject c){return "extraOrdered:"+c.optString("name");}
    static int extra(JSONObject state,String k){Object x=state.opt(k);if(!(x instanceof Number))return 0;double n=((Number)x).doubleValue();return Double.isFinite(n)&&n>=0&&n<=MAX_COPIES&&n==Math.floor(n)?(int)n:0;}
    static int totalOwned(JSONObject c,JSONObject s){return owned(c,s)+extra(s,extraOwnedKey(c));}
    static int totalOrdered(JSONObject c,JSONObject s){return ordered(c,s)+extra(s,extraOrderedKey(c));}
    static JSONObject quantityPatch(JSONObject c,JSONObject s,int own,int order)throws JSONException{
        if(own<0||order<0||own>MAX_COPIES||order>MAX_COPIES)throw new IllegalArgumentException("Enter 0 to 999 copies.");
        int qty=c.optInt("qty"),wantOwned=Math.min(qty,own),wantOrdered=Math.min(qty-wantOwned,order);
        int[] slots=new int[qty];int left=wantOwned;
        for(int pass=0;pass<3;pass++)for(int i=0;i<qty&&left>0;i++)if(slots[i]==0&&(pass==0?s.optBoolean(key(c,i)):pass==1?missing(c,i,s):isOrdered(c,i,s))){slots[i]=1;left--;}
        left=wantOrdered;
        for(int pass=0;pass<3;pass++)for(int i=0;i<qty&&left>0;i++)if(slots[i]==0&&(pass==0?isOrdered(c,i,s):pass==1?missing(c,i,s):s.optBoolean(key(c,i)))){slots[i]=2;left--;}
        JSONObject patch=new JSONObject();for(int i=0;i<qty;i++){boolean a=slots[i]==1,b=slots[i]==2;if(s.optBoolean(key(c,i))!=a||isOrdered(c,i,s)!=b){patch.put(key(c,i),a);patch.put(orderKey(c,i),b);}}
        patch.put(extraOwnedKey(c),own-wantOwned);patch.put(extraOrderedKey(c),order-wantOrdered);return patch;
    }
    static String paid(JSONObject c){return "paid:"+c.optString("name");}
    static String version(JSONObject c,int copy){return "version:"+key(c,copy);}
    static JSONObject actual(JSONObject c,int copy,JSONObject state)throws JSONException{JSONObject v=state.optJSONObject(version(c,copy));return v==null?Api.obj("set",c.getString("set"),"number",c.getString("number"),"finish",c.optString("finish","unspecified")):v;}
    static String printKey(JSONObject c){return c.optString("set").toLowerCase(Locale.ROOT)+"/"+c.optString("number").toLowerCase(Locale.ROOT);}
    static JSONObject state(JSONObject deck){JSONObject s=deck.optJSONObject("state");return s==null?new JSONObject():s;}
    static int owned(JSONObject card,JSONObject state){int n=0;for(int i=0;i<card.optInt("qty");i++)if(state.optBoolean(key(card,i)))n++;return n;}
    static JSONArray parsePasted(String raw)throws Exception{
        if(raw.length()>100000)throw new IllegalArgumentException("Deck list too large.");JSONArray out=new JSONArray();boolean commander=false;int total=0;
        Pattern line=Pattern.compile("^(\\d+)\\s*[xX]?\\s+(.+?)$"),printing=Pattern.compile("^(.+?)\\s+\\(([A-Za-z0-9]{2,12})\\)\\s+(\\S+)$");
        for(String source:raw.split("\\r?\\n")){String s=source.trim();if(s.isEmpty()||s.startsWith("//"))continue;String header=s.replaceAll("[\\[\\]:]","").toLowerCase(Locale.ROOT);
            if(header.equals("commander")||header.equals("commanders")){commander=true;continue;}if(header.equals("deck")||header.equals("main")||header.equals("mainboard")){commander=false;continue;}
            Matcher m=line.matcher(s);if(!m.matches())throw new IllegalArgumentException("Use quantity and card name: "+s);int qty=Integer.parseInt(m.group(1));if(qty<1||qty>250||(total+=qty)>1000||out.length()>=500)throw new IllegalArgumentException("Deck size or quantity invalid.");
            String name=m.group(2).trim();Matcher p=printing.matcher(name);JSONObject e=Api.obj("qty",qty,"name",name,"commander",commander);
            if(p.matches()){e.put("name",p.group(1).trim());e.put("set",p.group(2).toLowerCase(Locale.ROOT));e.put("number",p.group(3));}out.put(e);
        }if(out.length()==0)throw new IllegalArgumentException("Paste at least one card.");return out;
    }
    static JSONObject resolvePasted(JSONObject entry,JSONArray found)throws Exception{
        String name=entry.getString("name");for(int i=0;i<found.length();i++){JSONObject d=found.getJSONObject(i);if(!name.equalsIgnoreCase(d.optString("name"))||!"en".equals(d.optString("lang")))continue;
            JSONArray games=d.optJSONArray("games");if(games==null||!games.toString().contains("\"paper\""))continue;
            if(entry.has("set")&&(!entry.getString("set").equalsIgnoreCase(d.optString("set"))||!entry.getString("number").equalsIgnoreCase(d.optString("collector_number"))))continue;
            return Api.obj("name",d.getString("name"),"qty",entry.getInt("qty"),"set",d.getString("set"),"number",d.getString("collector_number"),"finish","unspecified","commander",entry.optBoolean("commander"));
        }throw new IllegalArgumentException("No exact English paper match: "+name);
    }
    static JSONObject parseForge(String text)throws Exception{String section="",title="Imported deck";JSONArray main=new JSONArray(),commander=new JSONArray();Pattern line=Pattern.compile("^(\\d+) (.+?)\\|([^|]+)\\|\\[([^\\]]+)]$");for(String raw:text.split("\\r?\\n")){String s=raw.trim();if(s.isEmpty())continue;if(s.startsWith("[")&&s.endsWith("]")){section=s.toLowerCase(Locale.ROOT);continue;}if(section.equals("[metadata]")&&s.startsWith("Name="))title=s.substring(5).trim();if(!section.equals("[main]")&&!section.equals("[commander]"))continue;Matcher m=line.matcher(s);if(!m.matches())throw new IllegalArgumentException("Forge card requires a set and collector number: "+s);boolean cmd=section.equals("[commander]");(cmd?commander:main).put(Api.obj("qty",Integer.parseInt(m.group(1)),"name",m.group(2),"set",m.group(3).toLowerCase(Locale.ROOT),"number",m.group(4),"finish","unspecified","commander",cmd));}for(int i=0;i<main.length();i++)commander.put(main.get(i));return validate(Api.obj("title",title,"cards",commander,"state",new JSONObject()));}
    static String theme(JSONObject state){String key=state.optString("listTheme","main");return key.equals("main")||key.equals("auto")||key.equals("C")||(!key.isEmpty()&&key.matches("W?U?B?R?G?"))?key:"main";}
    static boolean isWishlist(JSONObject row){return row!=null&&state(row).optJSONArray("wishlistCards")!=null;}
    static JSONObject normalizeList(JSONObject row)throws JSONException{if(isWishlist(row))row.put("cards",state(row).getJSONArray("wishlistCards"));return row;}
    static JSONArray addWish(JSONArray list,JSONObject card)throws Exception{JSONArray out=new JSONArray(list.toString());for(int i=0;i<out.length();i++)if(card.getString("name").equals(out.getJSONObject(i).getString("name")))throw new IllegalArgumentException("This card is already in the wishlist.");out.put(card);return validate(Api.obj("title","Wishlist","cards",out,"state",new JSONObject())).getJSONArray("cards");}
    static JSONObject wishCard(JSONObject d,int qty)throws Exception{JSONArray finishes=d.optJSONArray("finishes"),games=d.optJSONArray("games");if(!"en".equals(d.optString("lang"))||games==null||!games.toString().contains("\"paper\"")||finishes==null||finishes.length()==0)throw new IllegalArgumentException("Choose an English paper printing.");String finish=finishes.toString().contains("\"nonfoil\"")?"nonfoil":finishes.toString().contains("\"foil\"")?"foil":finishes.toString().contains("\"etched\"")?"etched":"unspecified";JSONObject c=Api.obj("name",d.getString("name"),"qty",qty,"set",d.getString("set"),"number",d.getString("collector_number"),"finish",finish,"commander",false);return addWish(new JSONArray(),c).getJSONObject(0);}
    static boolean canRemoveWish(JSONObject c,JSONObject s){if(totalOwned(c,s)>0||totalOrdered(c,s)>0||!s.isNull(paid(c)))return false;JSONArray all=VendorOrders.list(s);for(int i=0;i<all.length();i++){JSONArray lines=all.optJSONObject(i).optJSONArray("lines");if(lines!=null)for(int j=0;j<lines.length();j++)if(c.optString("name").equals(lines.optJSONObject(j).optString("name")))return false;}return true;}
    static JSONObject validate(JSONObject input)throws Exception{String title=input.getString("title");JSONArray cards=input.getJSONArray("cards");if(title.trim().isEmpty()||title.length()>200||(!isWishlist(input)&&cards.length()==0)||cards.length()>500)throw new IllegalArgumentException("Invalid deck");HashSet<String> seen=new HashSet<>();JSONArray out=new JSONArray();JSONObject clean=new JSONObject(),s=state(input);int total=0;for(int j=0;j<cards.length();j++){JSONObject c=cards.getJSONObject(j);String name=c.getString("name");int qty=c.getInt("qty");if(name.trim().isEmpty()||name.length()>200||!seen.add(name)||qty<1||qty>250||(total+=qty)>1000||!validVersion(c))throw new IllegalArgumentException("Invalid card entry: "+name);JSONObject v=Api.obj("name",name,"qty",qty,"set",c.getString("set").toLowerCase(Locale.ROOT),"number",c.getString("number"),"finish",c.optString("finish","unspecified"),"commander",c.optBoolean("commander"));out.put(v);for(int i=0;i<qty;i++){String k=key(c,i),vk=version(c,i);if(s.opt(k) instanceof Boolean)clean.put(k,s.get(k));if(s.opt(orderKey(c,i)) instanceof Boolean)clean.put(orderKey(c,i),isOrdered(c,i,s));JSONObject p=s.optJSONObject(vk);if(validVersion(p))clean.put(vk,Api.obj("set",p.getString("set").toLowerCase(Locale.ROOT),"number",p.getString("number"),"finish",p.optString("finish","unspecified")));}if(s.has(extraOwnedKey(c)))clean.put(extraOwnedKey(c),extra(s,extraOwnedKey(c)));if(s.has(extraOrderedKey(c)))clean.put(extraOrderedKey(c),extra(s,extraOrderedKey(c)));double p=s.optDouble(paid(c),Double.NaN);if(Double.isFinite(p)&&p>=0)clean.put(paid(c),p);JSONArray history=MoneyLogic.history(c,s);if(history!=null)clean.put(MoneyLogic.key(c),history);JSONObject allocation=s.optJSONObject(OrderCosts.key(c));if(OrderCosts.valid(c,s,allocation))clean.put(OrderCosts.key(c),allocation);else if(s.has(OrderCosts.key(c)))clean.put(OrderCosts.key(c),JSONObject.NULL);}if(s.has(VendorOrders.KEY))clean.put(VendorOrders.KEY,VendorOrders.cleanList(s,out));if(s.optJSONArray("wishlistCards")!=null)clean.put("wishlistCards",out);if(s.has("listTheme"))clean.put("listTheme",theme(s));return Api.obj("title",title,"cards",out,"state",clean);}
    private static boolean validVersion(JSONObject v){return v!=null&&v.optString("set").matches("[A-Za-z0-9]{2,12}")&&v.optString("number").matches("[^\\p{Cntrl}<>]{1,99}")&&Arrays.asList("unspecified","foil","etched","nonfoil").contains(v.optString("finish","unspecified"));}
    static String normalize(String s){return Normalizer.normalize(s,Normalizer.Form.NFKD).replaceAll("\\p{M}","").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+"," ").trim();}
    static int scanScore(String name,String text){String n=normalize(name),t=normalize(text);if(n.isEmpty()||t.isEmpty())return 0;if((" "+t+" ").contains(" "+n+" "))return 100;return 0;}
}
