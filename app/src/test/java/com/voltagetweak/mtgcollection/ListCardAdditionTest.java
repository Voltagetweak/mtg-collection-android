package com.voltagetweak.mtgcollection;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ListCardAdditionTest {
    private JSONObject printing()throws Exception{return new JSONObject("{\"name\":\"Island\",\"lang\":\"en\",\"games\":[\"paper\"],\"finishes\":[\"foil\"],\"set\":\"dmu\",\"collector_number\":\"278\"}");}
    @Test public void addNewCardAndIgnoreStaleCopyState()throws Exception{
        JSONObject state=new JSONObject().put("Island#0",true).put("ordered:Island#0",true).put("listTheme","green");
        JSONObject row=Api.obj("cards",new JSONArray(),"state",state);
        JSONObject result=ListCardAddition.patch(row,ListCardAddition.entry(printing(),2,"foil"));
        JSONObject next=result.getJSONObject("state"),card=result.getJSONArray("cards").getJSONObject(0);
        assertEquals(2,card.getInt("qty"));assertEquals("dmu",card.getString("set"));assertEquals("278",card.getString("number"));
        assertFalse(next.getBoolean("Island#0"));assertFalse(next.getBoolean("ordered:Island#0"));assertEquals("foil",DeckLogic.actual(card,1,next).getString("finish"));
        assertTrue(state.getBoolean("Island#0"));assertEquals("green",next.getString("listTheme"));
    }
    @Test public void appendDifferentPrintingPreservesExistingCopiesAndHistory()throws Exception{
        JSONObject card=Api.obj("name","Island","qty",2,"set","m21","number","265","finish","nonfoil","commander",false);
        JSONObject state=Api.obj("Island#0",true,"ordered:Island#1",true,"extraOwned:Island",2,"purchaseHistory",new JSONArray().put("keep"));
        JSONObject row=Api.obj("cards",new JSONArray().put(card),"state",state);
        JSONObject result=ListCardAddition.patch(row,ListCardAddition.entry(printing(),1,"foil")),next=result.getJSONObject("state"),updated=result.getJSONArray("cards").getJSONObject(0);
        assertEquals(3,updated.getInt("qty"));assertEquals("m21",updated.getString("set"));assertTrue(next.getBoolean("Island#0"));assertTrue(next.getBoolean("ordered:Island#1"));assertFalse(next.getBoolean("Island#2"));
        assertEquals("dmu",DeckLogic.actual(updated,2,next).getString("set"));assertEquals("foil",DeckLogic.actual(updated,2,next).getString("finish"));assertEquals(2,next.getInt("extraOwned:Island"));
        assertEquals("keep",next.getJSONArray("purchaseHistory").getString(0));assertEquals(2,card.getInt("qty"));
    }
    @Test public void wishlistOnlyPatchesStateAndClearsMatchingEmptyPrinting()throws Exception{
        JSONObject card=ListCardAddition.entry(printing(),1,"foil"),other=new JSONObject(card.toString()).put("finish","nonfoil");
        JSONObject row=Api.obj("cards",new JSONArray(),"state",Api.obj("wishlistCards",new JSONArray(),"wishlistEmptyPrintings",new JSONArray().put(card).put(other),"wishlistListings",new JSONArray().put("keep")));
        JSONObject patch=ListCardAddition.patch(row,card),state=patch.getJSONObject("state");
        assertFalse(patch.has("cards"));assertEquals(1,state.getJSONArray("wishlistCards").length());assertEquals("nonfoil",state.getJSONArray("wishlistEmptyPrintings").getJSONObject(0).getString("finish"));assertEquals("keep",state.getJSONArray("wishlistListings").getString(0));
    }
    @Test public void rejectsUnavailableFinishAndQuantityLimit()throws Exception{
        try{ListCardAddition.entry(printing(),1,"nonfoil");fail();}catch(IllegalArgumentException expected){}
        try{ListCardAddition.entry(printing(),251,"foil");fail();}catch(IllegalArgumentException expected){}
        JSONObject card=ListCardAddition.entry(printing(),250,"foil"),row=Api.obj("cards",new JSONArray().put(card),"state",new JSONObject());
        try{ListCardAddition.patch(row,ListCardAddition.entry(printing(),1,"foil"));fail();}catch(IllegalArgumentException expected){}
    }
}
