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
 @Test public void normalDeckUnchanged()throws Exception{JSONObject deck=Api.obj("title","Deck","cards",new JSONArray().put(card("Forest",1)),"state",new JSONObject());assertFalse(DeckLogic.isWishlist(DeckLogic.validate(deck)));}
}
