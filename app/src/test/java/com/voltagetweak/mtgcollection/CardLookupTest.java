package com.voltagetweak.mtgcollection;
import org.json.*;
import org.junit.Test;
import java.net.URLDecoder;
import java.util.*;
import static org.junit.Assert.*;
public class CardLookupTest {
    @Test public void namesAndPrintingsUsePaperEnglishQueries()throws Exception{
        String q=URLDecoder.decode(CardLookup.namePath("Sol Ring"),"UTF-8");
        assertTrue(q.contains("game:paper lang:en name:\"Sol Ring\""));
        JSONObject card=new JSONObject().put("name","Island").put("oracle_id","12345678-1234-4234-9234-123456789abc");
        String printing=URLDecoder.decode(CardLookup.printingPath(card),"UTF-8");
        assertTrue(printing.contains("unique=prints"));assertTrue(printing.contains("oracleid:12345678-1234-4234-9234-123456789abc game:paper lang:en"));
    }
    @Test public void suggestionsPrioritizeExactThenPrefixMatches()throws Exception{
        JSONArray data=new JSONArray();
        for(String name:Arrays.asList("Ancient Island","Island // Island","Island","Islander"))
            data.put(Api.obj("name",name,"games",new JSONArray().put("paper"),"lang","en","finishes",new JSONArray().put("nonfoil")));
        List<JSONObject> result=CardLookup.suggestions(data,"island");
        assertEquals("Island",result.get(0).getString("name"));assertEquals("Ancient Island",result.get(3).getString("name"));
    }
    @Test public void finishAvailabilityAndCurrency()throws Exception{
        JSONObject p=new JSONObject("{\"lang\":\"en\",\"games\":[\"paper\"],\"finishes\":[\"foil\"],\"prices\":{\"eur\":\"1.00\",\"eur_foil\":\"2.50\"}}");
        assertTrue(CardLookup.paper(p));assertTrue(Double.isNaN(CardLookup.euro(p,"nonfoil")));
        assertEquals("Nonfoil: Unavailable\nFoil: 25.00 NOK",CardLookup.prices(p,10));
        assertEquals("Nonfoil: Unavailable\nFoil: 2.50 EUR",CardLookup.prices(p,Double.NaN));
        p.put("lang","ja");assertFalse(CardLookup.paper(p));
    }
    @Test public void nullAndEtchedPrices()throws Exception{
        JSONObject p=new JSONObject("{\"finishes\":[\"nonfoil\",\"foil\",\"etched\"],\"prices\":{\"eur\":null,\"eur_foil\":\"0.00\",\"eur_etched\":\"4.00\"}}");
        assertEquals("Nonfoil: Unavailable\nFoil: 0.00 NOK\nEtched foil: 40.00 NOK",CardLookup.prices(p,10));
    }
    @Test public void selectedListsMustMatchCurrentRevisions()throws Exception{
        JSONObject a=new JSONObject().put("id","a").put("updated_at","1"),b=new JSONObject().put("id","b").put("updated_at","2");
        JSONArray latest=new JSONArray().put(a).put(b);
        ListDeletionPlan.validate(Arrays.asList(a,b),latest);
        for(List<JSONObject> invalid:Arrays.asList(Collections.<JSONObject>emptyList(),Arrays.asList(a,a),Collections.singletonList(new JSONObject().put("id","a").put("updated_at","0")),Collections.singletonList(new JSONObject().put("id","c").put("updated_at","1")))){
            try{ListDeletionPlan.validate(invalid,latest);fail("Expected rejection");}catch(java.io.IOException expected){}
        }
    }
}
