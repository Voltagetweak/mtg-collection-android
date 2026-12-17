package com.voltagetweak.mtgcollection;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class WishlistTest {
 private JSONObject card(String name,int qty)throws Exception{return Api.obj("name",name,"qty",qty,"set","cmm","number","396","finish","nonfoil","commander",false);}
 @Test public void editableListAndBackup()throws Exception{
  JSONObject first=card("Sol Ring",1),second=card("Forest",3);JSONArray list=DeckLogic.addWish(new JSONArray().put(first),second);
  JSONObject state=Api.obj("wishlistCards",list,"Sol Ring#0",true),row=Api.obj("title","Wishlist","cards",new JSONArray().put(first),"state",state);
  assertTrue(DeckLogic.isWishlist(row));DeckLogic.normalizeList(row);assertEquals(2,row.getJSONArray("cards").length());
  JSONObject backup=DeckLogic.validate(row);assertEquals(2,backup.getJSONObject("state").getJSONArray("wishlistCards").length());assertTrue(backup.getJSONObject("state").getBoolean("Sol Ring#0"));
  assertFalse(DeckLogic.canRemoveWish(first,state));assertTrue(DeckLogic.canRemoveWish(second,state));
  try{DeckLogic.addWish(list,first);fail("Duplicate added");}catch(IllegalArgumentException expected){}
 }
 @Test public void emptyWishlistAndFirstCard()throws Exception{
  JSONArray empty=new JSONArray();JSONObject row=DeckLogic.validate(Api.obj("title","New wishlist","cards",empty,"state",Api.obj("wishlistCards",empty)));
  assertTrue(DeckLogic.isWishlist(row));assertEquals(0,DeckLogic.normalizeList(row).getJSONArray("cards").length());
  assertEquals(1,DeckLogic.addWish(row.getJSONArray("cards"),card("Forest",1)).length());
  try{DeckLogic.validate(Api.obj("title","Deck","cards",empty,"state",new JSONObject()));fail("Empty deck accepted");}catch(IllegalArgumentException expected){}
 }
 @Test public void mainThemeDefaultAndOverrides()throws Exception{
  assertEquals("main",DeckLogic.theme(new JSONObject()));
  assertEquals("main",DeckLogic.theme(Api.obj("listTheme","invalid")));
  for(String key:new String[]{"main","auto","BR","C","WUBRG"}){
   JSONObject row=DeckLogic.validate(Api.obj("title","Wishlist","cards",new JSONArray(),"state",Api.obj("wishlistCards",new JSONArray(),"listTheme",key)));
   assertEquals(key,DeckLogic.theme(DeckLogic.state(row)));
  }
 }
 @Test public void pastedDeckParsing()throws Exception{
  JSONArray parsed=DeckLogic.parsePasted("Commander\n1 Savra, Queen of the Golgari\nDeck\n1 Sol Ring (CMM) 396\n24 Forest");
  assertEquals(3,parsed.length());assertTrue(parsed.getJSONObject(0).getBoolean("commander"));assertFalse(parsed.getJSONObject(1).getBoolean("commander"));assertEquals("cmm",parsed.getJSONObject(1).getString("set"));assertEquals(24,parsed.getJSONObject(2).getInt("qty"));
  try{DeckLogic.parsePasted("Sideboard");fail("Unsupported section accepted");}catch(IllegalArgumentException expected){}
 }
 @Test public void csvImportPreservesNamesAndPrintings()throws Exception{
  String text=DeckImport.toText("Quantity,Name,Set code,Collector number,Zone\n1,\"Savra, Queen of the Golgari\",RVR,440,Commander\n24,Forest,,,Main");
  JSONArray parsed=DeckLogic.parsePasted(text);assertEquals(2,parsed.length());assertTrue(parsed.getJSONObject(0).getBoolean("commander"));assertEquals("rvr",parsed.getJSONObject(0).getString("set"));assertEquals("Savra, Queen of the Golgari",parsed.getJSONObject(0).getString("name"));
 }
 @Test public void normalDeckUnchanged()throws Exception{JSONObject deck=Api.obj("title","Deck","cards",new JSONArray().put(card("Forest",1)),"state",new JSONObject());assertFalse(DeckLogic.isWishlist(DeckLogic.validate(deck)));}
}
