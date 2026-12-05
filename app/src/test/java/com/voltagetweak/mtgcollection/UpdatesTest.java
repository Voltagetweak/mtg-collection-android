package com.voltagetweak.mtgcollection;
import org.junit.Test;
import static org.junit.Assert.*;
public class UpdatesTest {
 @Test public void comparesVersionsNumerically(){assertTrue(Updates.compare("0.2.10","0.2.2")>0);assertEquals(0,Updates.compare("0.2.2","0.2.2"));assertTrue(Updates.compare("0.1.9","0.2.0")<0);}
 @Test(expected=IllegalArgumentException.class) public void rejectsInvalidVersion(){Updates.compare("0.2.3-beta","0.2.2");}
}
