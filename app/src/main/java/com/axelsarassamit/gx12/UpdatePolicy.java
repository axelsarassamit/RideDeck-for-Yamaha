package com.axelsarassamit.gx12;
import java.util.Set;
final class UpdatePolicy {
    static final long MAX_APK_BYTES=150L*1024*1024,MAX_TEXT_BYTES=1024L*1024;
    static int versionCode(String tag){if(tag==null||!tag.matches("v?[0-9]{1,3}\\.[0-9]{1,2}\\.[0-9]{1,2}"))throw new IllegalArgumentException("Release tag must use numeric major.minor.patch.");String[] p=tag.replaceFirst("^v","").split("\\.");return Integer.parseInt(p[0])*10000+Integer.parseInt(p[1])*100+Integer.parseInt(p[2]);}
    static boolean candidate(String installedPackage,String archivePackage,long installedVersion,long archiveVersion,long releaseVersion,Set<String> installedSigners,Set<String> archiveSigners){return installedPackage.equals(archivePackage)&&archiveVersion>installedVersion&&archiveVersion==releaseVersion&&!installedSigners.isEmpty()&&installedSigners.equals(archiveSigners);}
    private UpdatePolicy(){}
}
