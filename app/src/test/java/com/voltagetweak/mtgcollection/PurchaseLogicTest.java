package com.voltagetweak.mtgcollection;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.Arrays;
import org.json.*;

public class PurchaseLogicTest {
    @Test public void exactTitleBeatsRulesText(){
        assertTrue(PurchaseLogic.nameScore("Abrupt Decay",Arrays.asList("Abrupt Decay","Instant","Destroy target permanent","Abrupt Decay cannot be countered"))>PurchaseLogic.nameScore("Destroy",Arrays.asList("Abrupt Decay","Instant","Destroy target permanent")));
        assertTrue(PurchaseLogic.nameScore("Abrupt Decay",Arrays.asList("Abrupt Decav","Instant"))>0);
        assertEquals(0,PurchaseLogic.nameScore("Lightning Bolt",Arrays.asList("Abrupt Decay","Instant")));
        assertTrue(PurchaseLogic.nameScore("Fire // Ice",Arrays.asList("Ice","Instant"))>0);
    }
    @Test public void printingNeedsSetAndNumber(){
        assertTrue(PurchaseLogic.printingScore("RVR","440",Arrays.asList("Savra","Legendary Creature","R 0440","RVR EN"))>=90);
        assertEquals(0,PurchaseLogic.printingScore("RVR","441",Arrays.asList("R 0440","RVR EN")));
        assertEquals(0,PurchaseLogic.printingScore("MKM","440",Arrays.asList("R 0440","RVR EN")));
        assertEquals(0,PurchaseLogic.printingScore("RVR","440",Arrays.asList("R 0440")));
    }
    @Test public void oneCopyAddsToExistingPaidTotal()throws Exception{
        JSONObject card=new JSONObject().put("name","Forest").put("qty",3);
        JSONObject state=new JSONObject().put("Forest#0",true).put("paid:Forest",12.5);
        JSONObject version=new JSONObject().put("set","rvr").put("number","440").put("finish","foil");
        JSONObject patch=PurchaseLogic.patch(card,1,state,version,"10,25");
        assertTrue(patch.getBoolean("Forest#1"));
        assertEquals(22.75,patch.getDouble("paid:Forest"),0.001);
        assertEquals("foil",patch.getJSONObject("version:Forest#1").getString("finish"));
        assertFalse(patch.has("Forest#0"));assertFalse(patch.has("Forest#2"));
        assertEquals(4,patch.length());assertFalse(patch.getBoolean("ordered:Forest#1"));
        assertFalse(state.has("Forest#1"));
    }
    @Test public void unknownPriceLeavesExistingTotalAndZeroIsValid()throws Exception{
        JSONObject card=new JSONObject().put("name","Forest").put("qty",2);
        JSONObject state=new JSONObject().put("paid:Forest",20);
        assertFalse(PurchaseLogic.patch(card,0,state,null," ").has("paid:Forest"));
        assertEquals(20,PurchaseLogic.patch(card,0,state,null,"0").getDouble("paid:Forest"),0.001);
    }
    @Test public void orderedCopiesAreNotOwnedOrMissing()throws Exception{
        JSONObject card=new JSONObject().put("name","Forest").put("qty",3);
        JSONObject state=new JSONObject().put("Forest#0",true).put("ordered:Forest#1",true);
        assertEquals(1,DeckLogic.owned(card,state));
        assertEquals(1,DeckLogic.ordered(card,state));
        assertFalse(DeckLogic.missing(card,1,state));
        assertTrue(DeckLogic.missing(card,2,state));
        try{PurchaseLogic.patch(card,1,state,null,"5");fail("already ordered");}catch(IllegalArgumentException expected){}
        state.put("Forest#1",true);
        assertEquals(0,DeckLogic.ordered(card,state));
        assertEquals(2,DeckLogic.owned(card,state));
    }
    @Test public void quantityChangesKeepExtrasOutsideDeck()throws Exception{
        JSONObject card=new JSONObject().put("name","Forest").put("qty",1);
        JSONObject state=new JSONObject().put("Forest#0",true);
        JSONObject patch=DeckLogic.quantityPatch(card,state,2,3);
        for(java.util.Iterator<?> it=patch.keys();it.hasNext();){String k=(String)it.next();state.put(k,patch.get(k));}
        assertEquals(1,DeckLogic.owned(card,state));
        assertEquals(0,DeckLogic.ordered(card,state));
        assertEquals(2,DeckLogic.totalOwned(card,state));
        assertEquals(3,DeckLogic.totalOrdered(card,state));
        patch=DeckLogic.quantityPatch(card,state,0,3);
        for(java.util.Iterator<?> it=patch.keys();it.hasNext();){String k=(String)it.next();state.put(k,patch.get(k));}
        assertEquals(0,DeckLogic.owned(card,state));
        assertEquals(1,DeckLogic.ordered(card,state));
        assertEquals(3,DeckLogic.totalOrdered(card,state));
    }
    @Test public void quantityChangesPreserveExistingPrintingsAndStatuses()throws Exception{
        JSONObject card=new JSONObject().put("name","Forest").put("qty",3);
        JSONObject state=new JSONObject().put("Forest#1",true).put("ordered:Forest#2",true);
        JSONObject patch=DeckLogic.quantityPatch(card,state,2,2);
        assertTrue(patch.getBoolean("Forest#0"));
        assertFalse(patch.has("Forest#1"));
        assertFalse(patch.has("ordered:Forest#2"));
        assertEquals(1,patch.getInt("extraOrdered:Forest"));
        assertFalse(patch.has("version:Forest#0"));
    }
    @Test public void rejectsDuplicateAndInvalidAmount()throws Exception{
        JSONObject card=new JSONObject().put("name","Forest").put("qty",1);
        JSONObject state=new JSONObject().put("Forest#0",true);
        try{PurchaseLogic.patch(card,0,state,null,"5");fail("already owned");}catch(IllegalArgumentException expected){}
        for(String input:Arrays.asList("-1","NaN","1.234","1,2,3","1e3")){
            try{PurchaseLogic.amount(input);fail("invalid amount "+input);}catch(IllegalArgumentException expected){}
        }
    }
}
