package dalvik.system;
public class VMRuntime { static final VMRuntime R=new VMRuntime(); public static VMRuntime getRuntime(){return R;} public static boolean is64Bit(){return true;}
 public Object newUnpaddedArray(Class<?> c,int n){return java.lang.reflect.Array.newInstance(c,n);} }
