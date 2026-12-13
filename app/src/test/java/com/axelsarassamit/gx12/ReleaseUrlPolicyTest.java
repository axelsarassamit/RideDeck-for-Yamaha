package com.axelsarassamit.gx12;
import org.junit.Test;
import static org.junit.Assert.*;
public class ReleaseUrlPolicyTest {
    @Test public void acceptsExpectedReleaseAndGithubAssetHosts()throws Exception{
        assertEquals("api.github.com",ReleaseUrlPolicy.validate("https://api.github.com/repos/axelsarassamit/RideDeck-for-Yamaha/releases/latest","axelsarassamit/RideDeck-for-Yamaha").getHost());
        assertEquals("github.com",ReleaseUrlPolicy.validate("https://github.com/axelsarassamit/RideDeck-for-Yamaha/releases/download/v0.12.64/checksums.txt","axelsarassamit/RideDeck-for-Yamaha").getHost());
        assertEquals("release-assets.githubusercontent.com",ReleaseUrlPolicy.validate("https://release-assets.githubusercontent.com/assets/a","axelsarassamit/RideDeck-for-Yamaha").getHost());
    }
    @Test public void rejectsUnexpectedSchemeAuthorityHostAndPath()throws Exception{
        for(String url:new String[]{"http://api.github.com/repos/axelsarassamit/RideDeck-for-Yamaha/releases/latest","https://api.github.com.evil.test/repos/axelsarassamit/RideDeck-for-Yamaha/releases/latest","https://api.github.com@evil.test/repos/axelsarassamit/RideDeck-for-Yamaha/releases/latest","https://github.com:444/axelsarassamit/RideDeck-for-Yamaha/releases/download/v1/a.apk","https://github.com/other/repo/releases/download/v1/a.apk","https://evil.test/a"}){
            try{ReleaseUrlPolicy.validate(url,"axelsarassamit/RideDeck-for-Yamaha");fail(url);}catch(SecurityException expected){}
        }
    }
}
