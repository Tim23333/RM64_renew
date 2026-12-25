package android.database.sqlite;
import java.io.*;import java.sql.*;import java.util.*;import android.database.*;import android.content.ContentValues;
/** Test-only Android API adapter backed by real SQLite JDBC, not Android runtime evidence. */
public class SQLiteDatabase implements AutoCloseable {
 public static final int OPEN_READONLY=1,OPEN_READWRITE=0;public static Runnable afterSettingRead;public static int opens;public static String failSettingScope;private final Connection c;private final boolean readOnly;private boolean successful;private final File temporary;
 private SQLiteDatabase(File p,boolean readOnly,boolean temp){this.readOnly=readOnly;try{Class.forName("org.sqlite.JDBC");org.sqlite.SQLiteConfig config=new org.sqlite.SQLiteConfig();config.setReadOnly(readOnly);c=DriverManager.getConnection("jdbc:sqlite:"+p.getAbsolutePath(),config.toProperties());temporary=temp?p:null;opens++;}catch(Exception e){throw new SQLiteException(e);}}
 public static SQLiteDatabase openDatabase(String path,Object factory,int flags){return openDatabase(path,factory,flags,null);}
 public static SQLiteDatabase openDatabase(String path,Object f,int flags,DatabaseErrorHandler h){File p=new File(path);if(!p.isFile())throw new SQLiteException("missing database");return new SQLiteDatabase(p,flags==OPEN_READONLY,false);}
 public static SQLiteDatabase openOrCreateDatabase(File p,Object f,DatabaseErrorHandler h){return new SQLiteDatabase(p,false,false);}
 public static SQLiteDatabase openOrCreateDatabase(String p,Object f,DatabaseErrorHandler h){return openOrCreateDatabase(new File(p),f,h);}
 public static SQLiteDatabase create(Object f){try{return new SQLiteDatabase(File.createTempFile("v5-reference-",".sqlite"),false,true);}catch(IOException e){throw new SQLiteException(e);}}
 public Cursor rawQuery(String sql,String[] args){try(PreparedStatement s=c.prepareStatement(sql)){if(args!=null)for(int i=0;i<args.length;i++)s.setString(i+1,args[i]);try(ResultSet r=s.executeQuery()){Cursor out=new Cursor(r);if(afterSettingRead!=null&&(sql.contains(" LEFT JOIN settings ")||sql.contains(" FROM settings "))){Runnable hook=afterSettingRead;afterSettingRead=null;hook.run();}return out;}}catch(SQLException e){throw new SQLiteException(e);}}
 public void execSQL(String sql){execSQL(sql,new Object[0]);}
 public void execSQL(String sql,Object[] args){
  // Android dispatches BEGIN through its transaction manager, even for BEGIN DEFERRED.
  if(readOnly&&sql.trim().regionMatches(true,0,"BEGIN",0,5))throw new SQLiteException("read-only BEGIN");
  if(sql.startsWith("INSERT OR IGNORE INTO settings")&&args.length>1&&args[1].equals(failSettingScope)){failSettingScope=null;throw new SQLiteException("injected second-mode write failure");}try(PreparedStatement s=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);s.execute();}catch(SQLException e){throw new SQLiteException(e);}}
 public int getVersion(){try(Cursor r=rawQuery("PRAGMA user_version",null)){r.moveToFirst();return r.getInt(0);}}
 public void setVersion(int n){execSQL("PRAGMA user_version="+n);}public void disableWriteAheadLogging(){try(Cursor r=rawQuery("PRAGMA journal_mode=DELETE",null)){r.moveToFirst();}}
 public void setForeignKeyConstraintsEnabled(boolean v){execSQL("PRAGMA foreign_keys="+(v?1:0));}
 public void beginTransaction(){execSQL("BEGIN IMMEDIATE");successful=false;}public void beginTransactionNonExclusive(){beginTransaction();}public void setTransactionSuccessful(){successful=true;}public void endTransaction(){execSQL(successful?"COMMIT":"ROLLBACK");successful=false;}
 public long insertOrThrow(String table,String hack,ContentValues row){List<String> keys=new ArrayList<>(row.keySet());Object[] args=new Object[keys.size()];for(int i=0;i<keys.size();i++)args[i]=row.get(keys.get(i));execSQL("INSERT INTO "+table+"("+String.join(",",keys)+") VALUES("+String.join(",",Collections.nCopies(keys.size(),"?"))+")",args);return 1;}
 public void close(){try{c.close();if(temporary!=null)java.nio.file.Files.deleteIfExists(temporary.toPath());}catch(Exception e){throw new SQLiteException(e);}}
}
