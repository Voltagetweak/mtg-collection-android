package com.voltagetweak.mtgcollection;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class MoneyLogicTest {
 @Test public void fixedConversions()throws Exception{
  assertEquals(143.75,MoneyLogic.entry("12,50","EUR","11.5").getDouble("nok"),0.001);
  assertEquals(51.35,MoneyLogic.entry("5.01","USD","10.25").getDouble("nok"),0.001);
  assertEquals(0.01,MoneyLogic.entry("0.01","EUR","0.5").getDouble("nok"),0.001);
  assertEquals(12.5,MoneyLogic.entry("12.50","NOK","999").getDouble("nok"),0.001);
 }
 @Test public void mixedHistoryPreservesLegacyTotal()throws Exception{
  JSONObject c=new JSONObject().put("name","Forest"),state=new JSONObject().put("paid:Forest",25),patch=new JSONObject();
  MoneyLogic.append(patch,c,state,MoneyLogic.entry("12.50","EUR","11.5"));
  assertEquals(168.75,patch.getDouble("paid:Forest"),0.001);
  assertEquals(2,MoneyLogic.history(c,patch).length());
  JSONObject next=new JSONObject();MoneyLogic.append(next,c,patch,MoneyLogic.entry("5.01","USD","10.25"));
  assertEquals(220.10,next.getDouble("paid:Forest"),0.001);
  assertEquals(3,MoneyLogic.history(c,next).length());
  JSONObject clear=new JSONObject();MoneyLogic.replace(clear,c,null);assertTrue(clear.isNull("paid:Forest"));assertTrue(clear.isNull(MoneyLogic.key(c)));
 }
 @Test public void invalidRateRejected()throws Exception{
  for(String rate:new String[]{"0","","-1","1.2.3","Infinity"}){try{MoneyLogic.entry("1","EUR",rate);fail("Invalid rate accepted");}catch(IllegalArgumentException expected){}}
 }
}
