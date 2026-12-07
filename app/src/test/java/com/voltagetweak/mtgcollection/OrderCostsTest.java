package com.voltagetweak.mtgcollection;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class OrderCostsTest {
    private JSONObject card()throws Exception{return new JSONObject().put("name","Forest").put("qty",2);}
    @Test public void legacyAndMixedCosts()throws Exception{
        JSONObject c=card(),s=Api.obj("ordered:Forest#0",true,"paid:Forest",50);
        assertEquals(50,OrderCosts.known(c,s).getDouble("nok"),0.001);
        JSONObject p=Api.obj("Forest#1",true,"paid:Forest",70);
        OrderCosts.purchase(c,s,p,MoneyLogic.entry("20","NOK","1"),false);
        s=OrderCosts.merged(s,p);
        assertEquals(50,OrderCosts.known(c,s).getDouble("nok"),0.001);
        p=Api.obj("Forest#0",true,"ordered:Forest#0",false);
        OrderCosts.invalidate(c,s,p);
        assertNull(OrderCosts.known(c,OrderCosts.merged(s,p)));
    }
    @Test public void unknownMixedCostAndExplicitAllocation()throws Exception{
        JSONObject c=card(),s=Api.obj("Forest#0",true,"ordered:Forest#1",true,"paid:Forest",70);
        assertNull(OrderCosts.known(c,s));
        s.put(OrderCosts.key(c),OrderCosts.allocation(c,s,45,true));
        assertEquals(45,OrderCosts.known(c,s).getDouble("nok"),0.001);
        JSONObject p=Api.obj("paid:Forest",80);OrderCosts.invalidate(c,s,p);
        assertNull(OrderCosts.known(c,OrderCosts.merged(s,p)));
    }
    @Test public void newOrdersAndPartialCosts()throws Exception{
        JSONObject c=card(),s=Api.obj("Forest#0",true,"paid:Forest",30),p=Api.obj("ordered:Forest#1",true,"paid:Forest",65);
        OrderCosts.purchase(c,s,p,MoneyLogic.entry("35","NOK","1"),true);
        JSONObject e=OrderCosts.known(c,OrderCosts.merged(s,p));
        assertEquals(35,e.getDouble("nok"),0.001);assertTrue(e.getBoolean("complete"));
        s=Api.obj("ordered:Forest#0",true);p=Api.obj("ordered:Forest#1",true,"paid:Forest",35);
        OrderCosts.purchase(c,s,p,MoneyLogic.entry("35","NOK","1"),true);
        e=OrderCosts.known(c,OrderCosts.merged(s,p));assertEquals(35,e.getDouble("nok"),0.001);assertFalse(e.getBoolean("complete"));
    }
    @Test public void zeroCostIsKnown()throws Exception{
        JSONObject c=card(),s=Api.obj("ordered:Forest#0",true,"paid:Forest",0);
        assertEquals(0,OrderCosts.known(c,s).getDouble("nok"),0.001);
    }
}
