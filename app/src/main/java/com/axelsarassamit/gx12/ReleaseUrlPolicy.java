package com.axelsarassamit.gx12;

import java.net.URI;
import java.net.URL;
import java.util.Locale;

final class ReleaseUrlPolicy {
    static URL validate(String raw,String repository)throws Exception {
        URI uri=new URI(raw);String host=uri.getHost()==null?"":uri.getHost().toLowerCase(Locale.ROOT);
        if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getUserInfo()!=null||uri.getRawAuthority()==null||uri.getRawAuthority().contains("\\")||uri.getRawAuthority().contains("@")||(uri.getPort()!=-1&&uri.getPort()!=443))throw new SecurityException("Unexpected update URL");
        String path=uri.getPath()==null?"":uri.getPath();
        boolean api=host.equals("api.github.com")&&path.equals("/repos/"+repository+"/releases/latest");
        boolean download=host.equals("github.com")&&path.startsWith("/"+repository+"/releases/download/")&&path.length()>("/"+repository+"/releases/download/").length();
        boolean asset=(host.equals("release-assets.githubusercontent.com")||host.equals("objects.githubusercontent.com")||host.equals("github-releases.githubusercontent.com"))&&!path.isBlank();
        if(!(api||download||asset))throw new SecurityException("Update host or path is not allowlisted");
        return uri.toURL();
    }
    private ReleaseUrlPolicy(){}
}
