package io.github.dreamgallery.idoly.localify;

import android.content.Context;
import android.util.Log;
import org.json.JSONObject;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/** Selects the SDK account belonging to this launch; an independent auth service can also handle photo storage. */
final class ServerFirebase {
    private static final String LOOPBACK="127.0.0.1";
    private static final String PHOTO_BUCKET="gs://udc-idolypride";

    private final Context context;
    private final ClassLoader loader;
    private final Class<?> appClass,authClass,storageClass;
    private final Method appName,authForApp,authEmulator,storageForBucket,storageEmulator;
    private final String profileHash,privateAppName;
    private final int port;
    private final Map<String,Object> stores=new HashMap<>();
    private Object namedApp,auth;

    private ServerFirebase(Context context,ClassLoader loader,JSONObject profile,String namespace) throws Exception {
        this.context=context;
        this.loader=loader;
        port=ServerProfiles.usesSdk(profile) ? profile.getInt("auth_port") : 0;
        profileHash=namespace;
        // Keep the SDK's historical app name for an existing local-auth account.
        privateAppName=(port==0 ? "idoly-token-" : "sumire-")+profileHash.substring(0,16);
        appClass=loader.loadClass("com.google.firebase.FirebaseApp");
        authClass=loader.loadClass("com.google.firebase.auth.FirebaseAuth");
        storageClass=loader.loadClass("com.google.firebase.storage.FirebaseStorage");
        appName=appClass.getMethod("getName");
        authForApp=authClass.getMethod("getInstance",appClass);
        authEmulator=authClass.getMethod("useEmulator",String.class,int.class);
        storageForBucket=storageClass.getMethod("getInstance",appClass,String.class);
        storageEmulator=storageClass.getMethod("useEmulator",String.class,int.class);
    }

    static boolean install(Context context,ClassLoader loader,JSONObject profile,String namespace) {
        try {
            ServerFirebase session=new ServerFirebase(context,loader,profile,namespace);
            XC_MethodHook select=new XC_MethodHook(){
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object[] args=param.args;
                        // Firebase may initialize Auth for our named app while creating its
                        // components. Other game app instances always select the private service.
                        if(param.method.getDeclaringClass()==session.authClass && args.length==1 &&
                            session.privateAppName.equals(session.appName.invoke(args[0])))return;
                        if(param.method.getDeclaringClass()==session.authClass)param.setResult(session.privateAuth());
                        else {
                            String bucket=args.length>0 && args[args.length-1] instanceof String
                                ?(String)args[args.length-1]:PHOTO_BUCKET;
                            param.setResult(session.privateStorage(bucket));
                        }
                    } catch(Throwable error) {
                        // An unavailable private service must not fall through to the default project.
                        Log.e("IdolyServer","Private Firebase initialization failed ("+error.getClass().getSimpleName()+")");
                        param.setThrowable(new IllegalStateException("无法初始化私服 Firebase 服务"));
                    }
                }
            };
            for(Method method:new Method[]{session.authForApp,session.authClass.getMethod("getInstance"),
                session.storageForBucket,session.storageClass.getMethod("getInstance",session.appClass),
                session.storageClass.getMethod("getInstance",String.class),session.storageClass.getMethod("getInstance")})
                XposedBridge.hookMethod(method,select);
            return true;
        } catch(Throwable error) {
            Log.e("IdolyServer","Private Firebase profile could not be installed ("+error.getClass().getSimpleName()+")");
            return false;
        }
    }

    private synchronized Object privateAuth() throws Throwable {
        if(auth!=null)return auth;
        if(namedApp==null){
            Class<?> options=loader.loadClass("com.google.firebase.FirebaseOptions");
            Object appOptions;
            if(port==0){
                // Token-only servers configure gRPC only. SDK services retain the game's
                // service addresses but use their own named app and account record.
                Object defaultApp=appClass.getMethod("getInstance").invoke(null);
                appOptions=appClass.getMethod("getOptions").invoke(defaultApp);
            }else{
                Class<?> builderClass=loader.loadClass("com.google.firebase.FirebaseOptions$Builder");
                Object builder=builderClass.getConstructor().newInstance();
                builderClass.getMethod("setProjectId",String.class).invoke(builder,"demo-"+privateAppName);
                builderClass.getMethod("setApplicationId",String.class).invoke(builder,"1:100000000000:android:"+profileHash.substring(0,32));
                builderClass.getMethod("setStorageBucket",String.class).invoke(builder,PHOTO_BUCKET.substring(5));
                builderClass.getMethod("setApiKey",String.class).invoke(builder,"A"+profileHash.substring(0,38));
                appOptions=builderClass.getMethod("build").invoke(builder);
            }
            namedApp=appClass.getMethod("initializeApp",Context.class,options,String.class).invoke(null,context,appOptions,privateAppName);
            appClass.getMethod("setDataCollectionDefaultEnabled",boolean.class).invoke(namedApp,false);
        }
        Object service=XposedBridge.invokeOriginalMethod(authForApp,null,new Object[]{namedApp});
        if(port!=0)authEmulator.invoke(service,LOOPBACK,port);
        auth=service;
        Log.i("IdolyServer","Private Firebase account selected");
        return auth;
    }

    private synchronized Object privateStorage(String bucket) throws Throwable {
        URI uri=URI.create(bucket);
        if(!"gs".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null ||
            uri.getPort()!=-1 || uri.getQuery()!=null || uri.getFragment()!=null ||
            !(uri.getPath().isEmpty() || "/".equals(uri.getPath())))
            throw new IllegalArgumentException("Invalid private bucket");
        bucket="gs://"+uri.getHost().toLowerCase(Locale.ROOT);
        if(stores.containsKey(bucket))return stores.get(bucket);
        privateAuth();
        Object service=XposedBridge.invokeOriginalMethod(storageForBucket,null,new Object[]{namedApp,bucket});
        if(port!=0)storageEmulator.invoke(service,LOOPBACK,port);
        stores.put(bucket,service);
        Log.i("IdolyServer","Private photo storage selected");
        return service;
    }
}
