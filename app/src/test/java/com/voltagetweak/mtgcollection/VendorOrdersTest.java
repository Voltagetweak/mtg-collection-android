package com.voltagetweak.mtgcollection;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class VendorOrdersTest {
 private final JSONObject card=new JSONObject();
 private JSONArray cards()throws Exception{card.put("name","Forest").put("qty",1);return new JSONArray().put(card);}
 private JSONObject draft(String id,int qty)throws Exception{return Api.obj("id",id,"vendor","Vendor "+id,"reference","123","date","2026-12-07","lines",new JSONArray().put(Api.obj("name","Forest","qty",qty,"received",0)),"cancelled",false,"goods",MoneyLogic.entry("12.50","EUR","11.5"));}
 @Test public void linkReceiveAndUnlink()throws Exception{
  JSONArray cards=cards();JSONObject s=Api.obj("ordered:Forest#0",true);
  s=VendorOrders.merge(s,VendorOrders.create(cards,s,draft("one",1),true));
  assertEquals(1,DeckLogic.totalOrdered(card,s));assertEquals(1,VendorOrders.reserved(s,"Forest"));
  try{VendorOrders.create(cards,s,draft("two",1),true);fail("Duplicate reservation");}catch(IllegalArgumentException expected){}
  try{VendorOrders.guard(cards,s,Api.obj("ordered:Forest#0",false));fail("Linked card should be protected");}catch(IllegalArgumentException expected){}
  s=VendorOrders.merge(s,VendorOrders.create(cards,s,draft("two",2),false));assertEquals(3,DeckLogic.totalOrdered(card,s));
  s=VendorOrders.merge(s,VendorOrders.receive(cards,s,"two",Api.obj("Forest",1)));
  assertEquals(1,DeckLogic.totalOwned(card,s));assertEquals(2,DeckLogic.totalOrdered(card,s));assertEquals("Partially received",VendorOrders.label(VendorOrders.find(s,"two")));
  s=VendorOrders.merge(s,VendorOrders.receive(cards,s,"one",Api.obj("Forest",1)));
  assertEquals(2,DeckLogic.totalOwned(card,s));assertEquals(1,DeckLogic.totalOrdered(card,s));
  try{VendorOrders.receive(cards,s,"one",Api.obj("Forest",1));fail("Duplicate receipt");}catch(IllegalArgumentException expected){}
  s=VendorOrders.merge(s,VendorOrders.unlink(cards,s,"two"));assertEquals(0,VendorOrders.reserved(s,"Forest"));assertEquals(1,DeckLogic.totalOrdered(card,s));
  assertEquals(2,VendorOrders.cleanList(s,cards).length());assertEquals(143.75,VendorOrders.find(s,"one").getJSONObject("goods").getDouble("nok"),0.001);
 }
 @Test public void rejectsOverReceiptAndBadDate()throws Exception{
  JSONArray cards=cards();JSONObject s=VendorOrders.merge(new JSONObject(),VendorOrders.create(cards,new JSONObject(),draft("one",1),false));
  try{VendorOrders.receive(cards,s,"one",Api.obj("Forest",2));fail("Over receipt");}catch(IllegalArgumentException expected){}
  try{VendorOrders.create(cards,s,draft("bad",1).put("date","2026-02-30"),false);fail("Bad date");}catch(java.time.DateTimeException expected){}
 }
}
