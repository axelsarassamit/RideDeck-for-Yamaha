package com.axelsarassamit.gx12;
import org.junit.Test;
import java.util.Collections;
import java.util.Set;
import static org.junit.Assert.*;
public class UpdatePolicyTest {
 @Test public void encodesStrictNumericVersion(){assertEquals(1264,UpdatePolicy.versionCode("v0.12.64"));for(String s:new String[]{"v1.2","v1.100.0","v1..2","v1.2.100","latest"})try{UpdatePolicy.versionCode(s);fail(s);}catch(IllegalArgumentException expected){}}
 @Test public void requiresExactPackageVersionAndSigner(){Set<String> signer=Collections.singleton("release");assertTrue(UpdatePolicy.candidate("yamaha","yamaha",1263,1264,1264,signer,signer));assertFalse(UpdatePolicy.candidate("yamaha","other",1263,1264,1264,signer,signer));assertFalse(UpdatePolicy.candidate("yamaha","yamaha",1263,1264,1264,signer,Collections.singleton("debug")));}
}
