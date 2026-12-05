package com.voltagetweak.mtgcollection;
import org.json.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class DeckLogicTest {
    @Test public void forgeImportPreservesPrintsAndCopies() throws Exception {
        JSONObject d=DeckLogic.parseForge("[metadata]\nName=Test deck\n[Main]\n7 Forest|ZNR|[278]\n1 Blood Artist|AVR|[86]\n[Commander]\n1 Savra, Queen of the Golgari|RVR|[440]\n");
        JSONArray c=d.getJSONArray("cards");assertEquals(3,c.length());assertTrue(c.getJSONObject(0).getBoolean("commander"));assertEquals("440",c.getJSONObject(0).getString("number"));assertEquals(7,c.getJSONObject(1).getInt("qty"));assertEquals("Forest#6",DeckLogic.key(c.getJSONObject(1),6));
    }
    @Test public void copyVersionsAndOwnershipMatchWebSchema() throws Exception {
        JSONObject c=Api.obj("name","Forest","qty",7,"set","znr","number","278");JSONObject s=Api.obj("Forest#0",true,"Forest#6",true,"version:Forest#6",Api.obj("set","unf","number","244","finish","foil"),"paid:Forest",28.5);assertEquals(2,DeckLogic.owned(c,s));assertEquals("unf/244",DeckLogic.printKey(DeckLogic.actual(c,6,s)));assertEquals("znr/278",DeckLogic.printKey(DeckLogic.actual(c,1,s)));assertEquals("paid:Forest",DeckLogic.paid(c));
    }
    @Test public void scanDoesNotMatchSubstrings() { assertEquals(100,DeckLogic.scanScore("Blood Artist","BLOOD ARTIST\nCreature — Vampire"));assertEquals(0,DeckLogic.scanScore("Forest","Deforestation"));assertEquals(0,DeckLogic.scanScore("Blood Artist","Bloodthirsty Artist")); }
    @Test(expected=IllegalArgumentException.class) public void rejectMissingPrinting()throws Exception{DeckLogic.parseForge("[Main]\n1 Forest\n");}
    @Test(expected=IllegalArgumentException.class) public void rejectDuplicateEntries()throws Exception{DeckLogic.parseForge("[Main]\n1 Forest|ZNR|[278]\n1 Forest|ZNR|[278]\n");}
}
