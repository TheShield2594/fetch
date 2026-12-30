package android.os;
public class SystemProperties {
  public static String get(String k){ return k.contains("sdk")?"34":""; } public static String get(String k,String d){ return k.contains("version.sdk")?"34":d; }
  public static int getInt(String k,int d){ return k.contains("version.sdk")?34:d; } public static long getLong(String k,long d){return d;} public static boolean getBoolean(String k,boolean d){return d;}
}
