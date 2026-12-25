package android.content;import java.io.*;import android.content.res.AssetManager;public class Context {public File files,cache;public AssetManager assets=new AssetManager();public File getNoBackupFilesDir(){return new File(files,"no-backup");}public File getFilesDir(){return files;}public File getCacheDir(){return cache;}public Context getApplicationContext(){return this;}public int checkSelfPermission(String p){return android.os.Environment.allowed?0:-1;}public AssetManager getAssets(){return assets;}public ContentResolver getContentResolver(){return new ContentResolver();}private final SharedPreferences onlineSpeed = new SharedPreferences();
public SharedPreferences getSharedPreferences(String name,int mode){
 if (!"rm64-online-speed".equals(name)) throw new AssertionError("legacy preferences touched");
 return onlineSpeed;
}}
