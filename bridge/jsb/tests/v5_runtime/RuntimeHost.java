package com.cocos.game;
import android.app.Activity;
import android.database.Cursor;
import android.database.sqlite.*;
import android.os.Environment;
import com.cocos.lib.GlobalObject;
import org.json.*;
import java.io.*;import java.nio.file.*;import java.nio.charset.StandardCharsets;import java.lang.reflect.*;import java.util.*;
public final class RuntimeHost {
 static File work;static Activity activity;static int checks,scenario;
 static void check(boolean condition,String name){checks++;if(!condition)throw new AssertionError(name);}
 interface Action{void run()throws Exception;}
 static void fails(String code,Action action)throws Exception {try{action.run();throw new AssertionError("accepted "+code);}catch(Rm64LibrarySchema.Failure e){check(e.code.equals(code),"wrong failure "+e.code);} }
 static void ioFailure(Action action)throws Exception {try{action.run();throw new AssertionError("unexpected success");}catch(IOException e){checks++;}}
 static File scenario()throws Exception {
  Environment.allowed=true;Environment.forbidRoot=false;Environment.external=new File(work,"shared-"+(++scenario));
  Files.createDirectories(Environment.external.toPath());return Rm64LibraryLocation.resolve(activity);
 }
 static SQLiteDatabase create(File root,String id)throws Exception {
  Files.createDirectories(root.toPath());SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(new File(root,"RM-library.sqlite"),null,null);
  db.beginTransaction();try {Rm64LibrarySchema.create(db);db.execSQL("INSERT INTO metadata(id,schema_version,library_id,storage_state,created_at,updated_at) VALUES(1,5,?,'READY',1,1)",new Object[]{id});db.execSQL("INSERT INTO profiles(profile_id,profile_uuid) VALUES('shared','p')");db.setTransactionSuccessful();}finally{db.endTransaction();}return db;
 }
 static void put(SQLiteDatabase db,String scope,String key,String value){db.execSQL("INSERT OR REPLACE INTO settings(profile_id,scope,key,value,value_type) VALUES('shared',?,?,?,'utf8')",new Object[]{scope,key,value.getBytes(StandardCharsets.UTF_8)});}
 static String setting(SQLiteDatabase db,String scope,String key){try(Cursor c=db.rawQuery("SELECT value FROM settings WHERE scope=? AND key=?",new String[]{scope,key})){return c.moveToFirst()?new String(c.getBlob(0),StandardCharsets.UTF_8):null;}}
 static long count(SQLiteDatabase db,String table){try(Cursor c=db.rawQuery("SELECT count(*) FROM "+table,null)){c.moveToFirst();return c.getLong(0);}}
 static void noLibraryAndAuthorization()throws Exception {
  File root=scenario();Environment.allowed=false;Environment.forbidRoot=true;int opens=SQLiteDatabase.opens;
  Rm64ClassicLibrary.ClassicSettingsSnapshot s=Rm64ClassicLibrary.readSettingsSnapshot();
  check(!s.initialized&&s.root==null&&s.libraryId.isEmpty()&&s.speed==4&&s.roleId==0&&s.judgeOffsetMs==0,"no-auth defaults");
  check(Rm64ClassicLibrary.playerHeaderProfile()==null,"no wallet header without storage permission");
  check(Rm64ClassicLibrary.catalog(4).length()==0&&Rm64PapaLibrary.catalog().length()==0,"no-auth empty catalogs");
  check(SQLiteDatabase.opens==opens,"no local database opened on unauthorized read");
  check(Rm64LibraryLocation.onlineRoot(activity).equals(new File(activity.files.getCanonicalFile(),"RM64/online")),"private online cache works without local permission");
  fails("storage_permission_required",()->Rm64LibraryLocation.resolve(activity));
  Environment.forbidRoot=false;
  JSONObject overview=new JSONObject(Rm64LibraryOverview.summary());check(overview.getString("status").equals("empty")&&overview.getBoolean("storagePermissionRequired"),"first-screen no-permission DTO");
  Environment.allowed=true;s=Rm64ClassicLibrary.readSettingsSnapshot();check(!s.initialized&&s.root.equals(root)&&!root.exists(),"authorized missing DB reads do not initialize");
  File expectedRoot=new File(Environment.external.getCanonicalFile(),"RM64/local-v5");
  overview=new JSONObject(Rm64LibraryOverview.summary());
  check(root.equals(expectedRoot)&&expectedRoot.getPath().equals(overview.getString("path"))
      &&expectedRoot.getPath().equals(overview.getString("defaultPath")),"runtime, default and settings agree on RM64/local-v5");
  check(Rm64LibraryLocation.onlineRoot(activity).equals(new File(expectedRoot.getParentFile(),"online")),"shared online play cache is RM64/online");
  check(!new JSONObject(Rm64LibraryOverview.summary()).has("migrationSource"),"no legacy scan in overview");
  // Old private and shared stores are left byte-for-byte untouched, never auto-selected.
  File old=new File(Environment.external,"BlueCat3/RM64/local/RM-library.sqlite");Files.createDirectories(old.getParentFile().toPath());byte[] original={1,2,3,4};Files.write(old.toPath(),original);
  File privateOld=new File(activity.files,"library/RM-library.sqlite");Files.createDirectories(privateOld.getParentFile().toPath());Files.write(privateOld.toPath(),original);
  File formerV5=new File(Environment.external,"BlueCat3/RM64/local-v5");
  try(SQLiteDatabase db=create(formerV5,"old-v5")) {}
  check(!Rm64LibraryLocation.initialized()&&!Rm64ClassicLibrary.readSettingsSnapshot().initialized,"former shared v5 path is not a runtime fallback");
  check(Rm64LibraryLocation.resolve(activity).equals(root)&&!root.exists(),"no old-root fallback");
  check(Arrays.equals(original,Files.readAllBytes(old.toPath()))&&Arrays.equals(original,Files.readAllBytes(privateOld.toPath())),"old roots unchanged");
  Rm64LibraryImport.pick();check(Rm64LibraryImport.status().startsWith("picking"),"authorized empty import admitted");
  for(String removed:new String[]{"migrateLegacy"}){try{Rm64LibraryImport.class.getDeclaredMethod(removed);throw new AssertionError("legacy API remains");}catch(NoSuchMethodException expected){checks++;}}
  try{Rm64LibraryOverview.class.getDeclaredMethod("selectShared",boolean.class);throw new AssertionError("old switch API remains");}catch(NoSuchMethodException expected){checks++;}
 }
 static void mediaMarkers()throws Exception {
  File root=scenario();
  try(SQLiteDatabase db=create(root,"no-scan")) {}
  Path database=new File(root,"RM-library.sqlite").toPath();
  byte[] dbBefore=Files.readAllBytes(database);
  Path song=Files.createDirectories(root.toPath().resolve("res/song")).resolve("untouched.png");
  Files.write(song,new byte[]{8,9});
  Path sharedOnline=Files.createDirectory(root.toPath().getParent().resolve("online"));
  Path cached=sharedOnline.resolve("media.bin");Files.write(cached,new byte[]{10,11});
  File privateOnline=new File(activity.files,"RM64/online");
  Files.createDirectories(privateOnline.toPath());
  Files.deleteIfExists(new File(privateOnline,".nomedia").toPath());
  Rm64LibraryLocation.initializeMediaMarkers(activity);
  Path localMarker=root.toPath().resolve(".nomedia");
  check(Files.isRegularFile(localMarker)&&Files.size(localMarker)==0,"existing local root marked");
  check(Files.size(sharedOnline.resolve(".nomedia"))==0,"existing shared online root marked");
  check(Files.size(privateOnline.toPath().resolve(".nomedia"))==0,"existing private online root marked");
  check(Files.size(Rm64LibraryLocation.coverCacheRoot(activity).toPath().resolve(".nomedia"))==0,"cover root marked");
  check(Arrays.equals(dbBefore,Files.readAllBytes(database))&&Arrays.equals(Files.readAllBytes(song),new byte[]{8,9})
       &&Arrays.equals(Files.readAllBytes(cached),new byte[]{10,11}),"markers leave database, song and cache unchanged");
  Files.write(localMarker,new byte[]{7});
  Rm64LibraryLocation.initializeMediaMarkers(activity);
  check(Arrays.equals(Files.readAllBytes(localMarker),new byte[]{7}),"existing marker not rewritten");
  File empty=scenario();Environment.allowed=false;Environment.forbidRoot=true;
  Rm64LibraryLocation.initializeMediaMarkers(activity);
  check(!empty.exists()&&Files.isRegularFile(new File(Rm64LibraryLocation.onlineRoot(activity),".nomedia").toPath()),
       "no storage permission leaves shared root alone");
  Environment.allowed=true;Environment.forbidRoot=false;
  Rm64LibraryLocation.initializeMediaMarkers(activity);
  check(!empty.exists()&&Files.size(new File(Rm64LibraryLocation.onlineRoot(activity),".nomedia").toPath())==0,
       "fresh online directory marked without reserving the local import target");
 }
 static void explicitRoot()throws Exception {
  File root=scenario();
  try(SQLiteDatabase db=create(root,"explicit-root")){}
  Environment.forbidRoot=true;
  try(SQLiteDatabase db=Rm64LibrarySchema.open(root,false)){
   check("explicit-root".equals(Rm64LibrarySchema.libraryId(db)),"explicit root does not reselect active storage");
  }finally{Environment.forbidRoot=false;}
 }
 static void headersAndErrors()throws Exception {
  for(String mutation:new String[]{"PRAGMA application_id=0","PRAGMA user_version=4","CREATE TABLE alien(x)","UPDATE metadata SET storage_state='VALIDATING'","DELETE FROM profiles"}) {
   File root=scenario();try(SQLiteDatabase db=create(root,"L")){db.execSQL(mutation);}
   String code=mutation.contains("PRAGMA")?"library_v5_required":mutation.contains("CREATE")?"library_schema_mismatch":mutation.contains("storage_state")?"library_not_ready":"library_profile_missing";
   byte[] before=Files.readAllBytes(new File(root,"RM-library.sqlite").toPath());
   fails(code,()->Rm64ClassicLibrary.readSettingsSnapshot());
   JSONObject overview=new JSONObject(Rm64LibraryOverview.summary());check(overview.getString("status").equals("error")&&overview.getString("errorCode").equals(code),"precise error DTO "+code);
   check(Arrays.equals(before,Files.readAllBytes(new File(root,"RM-library.sqlite").toPath())),"invalid DB never upgraded or repaired");
   ioFailure(()->Rm64ClassicLibrary.playerHeaderProfile());
  }
  File root=scenario();Files.createDirectories(root.toPath());try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(new File(root,"RM-library.sqlite"),null,null)) {
   db.execSQL("PRAGMA user_version=2");db.execSQL("CREATE TABLE old_payload(x BLOB)");db.execSQL("INSERT INTO old_payload VALUES(x'00ff')");
  }
  byte[] old=Files.readAllBytes(new File(root,"RM-library.sqlite").toPath());fails("library_v5_required",()->Rm64ClassicLibrary.readSettingsSnapshot());check(Arrays.equals(old,Files.readAllBytes(new File(root,"RM-library.sqlite").toPath())),"legacy DB in v5 path explicitly rejected intact");
 }
 static void roomHeaderProfile()throws Exception {
  File root=scenario();
  try(SQLiteDatabase db=create(root,"PK-PROFILE")) {
   db.execSQL("UPDATE profiles SET nickname='房间玩家' WHERE profile_id='shared'");
  }
  JSONObject profile=Rm64ClassicLibrary.playerHeaderProfile();
  check(profile.getString("name").equals("房间玩家")&&!profile.has("pkPoints"),"missing wallet has no made-up score");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
   db.execSQL("INSERT INTO wallets (profile_id,stamina,coins,diamonds,pk_points) VALUES ('shared',95,230,17,42)");
  }
  Path database=root.toPath().resolve("RM-library.sqlite");
  byte[] before=Files.readAllBytes(database);
  profile=Rm64ClassicLibrary.playerHeaderProfile();
  check(profile.getLong("energy")==95&&profile.getLong("coin")==230&&profile.getLong("diamond")==17
      &&profile.getLong("pkPoints")==42,"header projects the actual v5 wallet");
  check(Arrays.equals(before,Files.readAllBytes(database)),"room header is read-only");
 }
 static void standaloneSpeed()throws Exception {
  File root=scenario();int opens=SQLiteDatabase.opens;
  Rm64ClassicProbe.testingSpeed=true;
  try {
   Environment.allowed=false;Environment.forbidRoot=true;
   Rm64ClassicLibrary.setClassicSpeed(2);
   check(Rm64ClassicLibrary.classicSpeed()==2&&Rm64ClassicLibrary.readSettingsSnapshot().speed==2,"no permission: online preset used on entry");
   Environment.allowed=true;Environment.forbidRoot=false;
   check(Rm64ClassicLibrary.classicSpeed()==2,"missing database shares standalone speed");
   Rm64ClassicLibrary.setClassicSpeed(3);
   check(Rm64ClassicLibrary.classicSpeed()==3&&!root.exists()&&SQLiteDatabase.opens==opens,"preset never creates a library");
   try{Rm64ClassicLibrary.setClassicSpeed(5);throw new AssertionError("invalid speed saved");}
   catch(IllegalArgumentException expected){check(Rm64ClassicLibrary.classicSpeed()==3,"invalid preset leaves speed intact");}
   try(SQLiteDatabase db=create(root,"SPEED")){check(Rm64ClassicLibrary.classicSpeed()==4,"mounted library owns default");}
   Rm64ClassicLibrary.setClassicSpeed(1);
   check(Rm64ClassicLibrary.readSettingsSnapshot().speed==1,"mounted library saves own preset");
   Environment.allowed=false;Environment.forbidRoot=true;
   check(Rm64ClassicLibrary.classicSpeed()==3,"standalone preset retained independently");
   Environment.allowed=true;Environment.forbidRoot=false;
   check(Rm64ClassicLibrary.classicSpeed()==1,"library preset restored");
  } finally { Rm64ClassicProbe.testingSpeed=false; }
 }
 static void atomicSettings()throws Exception {
  File root=scenario();try(SQLiteDatabase db=create(root,"A")) {
   db.execSQL("INSERT INTO settings(profile_id,scope,key,value,value_type) VALUES('shared','rm64.classic','unrelated',x'ff','blob')");
   Rm64ClassicLibrary.ClassicSettingsSnapshot defaults=Rm64ClassicLibrary.readSettingsSnapshot();
   check(defaults.initialized&&defaults.libraryId.equals("A")&&defaults.speed==Rm64ClassicLibrary.DEFAULT_SPEED&&defaults.roleId==0,
         "library without matching settings retains identity and defaults");
   put(db,"rm64.classic","scroll-speed","2");put(db,"rm64.classic","judge-offset-ms","15");put(db,"rm64.classic","entry-role","1002");put(db,"rm64.papa","entry-role","1017");
   put(db,"rm64.classic","play-options","{\"superTime\":1,\"gameEffect\":2,\"mirror\":true}");put(db,"rm64.classic","play-panel","{\"widthPercent\":80,\"verticalOffsetPercent\":2,\"skin\":\"role\"}");
   try(Cursor c=db.rawQuery("PRAGMA journal_mode=WAL",null)){c.moveToFirst();}
  }
  check(Rm64ClassicLibrary.readSettingsSnapshot().roleId==1002&&Rm64PapaLibrary.selectedRole().id==1017,"converted Classic and PaPa roles can remain distinct before explicit selection");
  try(SQLiteDatabase reader=Rm64LibrarySchema.open(root,false)){
   for(Action begin:new Action[]{()->reader.execSQL("BEGIN DEFERRED TRANSACTION"),reader::beginTransactionNonExclusive}){
    try{begin.run();throw new AssertionError("read-only transaction accepted");}
    catch(SQLiteException expected){check("read-only BEGIN".equals(expected.getMessage()),"read-only transaction guard");}
   }
  }
  SQLiteDatabase.afterSettingRead=()->{try(SQLiteDatabase writer=SQLiteDatabase.openDatabase(new File(root,"RM-library.sqlite").getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
   writer.beginTransaction();writer.execSQL("UPDATE metadata SET library_id='B'");put(writer,"rm64.classic","scroll-speed","4");put(writer,"rm64.classic","judge-offset-ms","-25");put(writer,"rm64.classic","entry-role","1017");writer.setTransactionSuccessful();writer.endTransaction();
  }};
  Rm64ClassicLibrary.ClassicSettingsSnapshot s=Rm64ClassicLibrary.readSettingsSnapshot();
  check(SQLiteDatabase.afterSettingRead==null,"concurrent writer ran during snapshot query");
  check(s.initialized&&s.libraryId.equals("A")&&s.speed==2&&s.judgeOffsetMs==15&&s.roleId==1002,"all settings and metadata retain same statement snapshot under concurrent write");
  check(s.options.superTime==1&&s.options.gameEffect==2&&s.options.mirror&&s.panel.widthPercent==80,"snapshot contains effects and panel");
  s=Rm64ClassicLibrary.readSettingsSnapshot();check(s.libraryId.equals("B")&&s.speed==4&&s.judgeOffsetMs==-25&&s.roleId==1017,"next snapshot sees committed generation");
  check(Rm64PapaLibrary.selectedRole().id==1017,"v5 can retain deliberately different converted role values");
  Rm64ClassicLibrary.setClassicEntryRole(1002);
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){check(setting(db,"rm64.classic","entry-role").equals("1002")&&setting(db,"rm64.papa","entry-role").equals("1002"),"explicit selection synchronizes both modes");}
  Rm64PapaLibrary.saveOffsetMs(-35);
  check(Rm64PapaLibrary.loadOffsetMs()==-35,"PaPa uses the canonical UTF-8 offset");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false)){check(setting(db,"rm64.papa","judge-offset-ms").equals("-35"),"PaPa offset uses the shared settings store");}
  SQLiteDatabase.failSettingScope="rm64.papa";
  try{Rm64ClassicLibrary.setClassicEntryRole(1017);throw new AssertionError("missing injected failure");}catch(SQLiteException expected){checks++;}
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){check(setting(db,"rm64.classic","entry-role").equals("1002")&&setting(db,"rm64.papa","entry-role").equals("1002"),"both-mode write rolls back together");put(db,"rm64.classic","scroll-speed","9");}
  ioFailure(()->Rm64ClassicLibrary.readSettingsSnapshot());
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("UPDATE settings SET value=x'ff' WHERE scope='rm64.classic' AND key='scroll-speed'");}
  ioFailure(()->Rm64ClassicLibrary.readSettingsSnapshot());
  try(SQLiteDatabase db=Rm64LibrarySchema.open(root,true)){db.execSQL("UPDATE settings SET value=x'32',value_type='blob' WHERE scope='rm64.classic' AND key='scroll-speed'");}
  ioFailure(()->Rm64ClassicLibrary.readSettingsSnapshot());
 }
 static String hash(String id) {return Rm64ClassicLibrary.hex(Rm64ClassicLibrary.digest().digest(id.getBytes(StandardCharsets.UTF_8)));}
 static void chartAndHistory()throws Exception {
  File root=scenario();String sha=String.join("",Collections.nCopies(64,"a"));
  try(SQLiteDatabase db=create(root,"LIB-CHART")) {
   db.execSQL("INSERT INTO songs(song_id,storage_key,title,audio,audio_digest) VALUES('s','key','stable','res/audio.mp3','"+sha+"')");
   for(String[] row:new String[][]{{"c","4k/ez","imd"},{"p","papa/ez","mde"}}) {
    db.execSQL("INSERT INTO charts(chart_id,song_id,file,digest,slot,format,rating) VALUES(?,'s',?,?,?,?,1)",new Object[]{row[0],"res/"+row[0],sha,row[1],row[2]});
    db.execSQL("INSERT INTO chart_revisions(chart_id,digest,file) VALUES(?,?,?)",new Object[]{row[0],sha,"res/"+row[0]});
    db.execSQL("INSERT INTO default_charts VALUES('s',?,?)",new Object[]{row[1],row[0]});
    db.execSQL("INSERT INTO media_refs(media_id,song_id,chart_id,relative_path,digest,kind) VALUES(?,'s',?,?,?,'chart')",new Object[]{row[0],row[0],"res/"+row[0],sha});
   }
   db.execSQL("INSERT INTO media_refs(media_id,song_id,relative_path,digest,kind) VALUES('a','s','res/audio.mp3',?,'audio')",new Object[]{sha});
   db.execSQL("INSERT INTO song_attributes VALUES('s','rm64.display.title','display')");db.execSQL("INSERT INTO song_attributes VALUES('s','artist','artist')");
   db.execSQL("INSERT INTO runs(run_id,profile_id,song_id,chart_id,chart_revision,title,legacy_path,play_mode,keys,difficulty,engine_id,role_id,role_level,role_name,started_at,played_at,score,outcome,payload_hash,original_payload,run_identity_hash,song_identity_hash,chart_identity_hash) VALUES('r','shared','old-song','old-chart','old-rev','title','old/path',0,4,0,1,0,0,'none',1,2,777,0,'hash',x'00ff',?,?,?)",new Object[]{hash("r"),hash("old-song"),hash("old-chart")});
   db.execSQL("INSERT INTO identity_aliases(run_id,original_scope,resolved_scope,original_payload) VALUES('r','original',?,x'00ff')",new Object[]{"s\nc\n"+sha+"\n0/4/0"});
  }
  Rm64ClassicLibrary.Chart chart=Rm64ClassicLibrary.chart("c");Rm64PapaLibrary.Chart papa=Rm64PapaLibrary.chart("p");
  check(chart.audioRoot.equals(root)&&chart.libraryId.equals("LIB-CHART")&&papa.audioRoot.equals(root)&&papa.libraryId.equals("LIB-CHART"),"catalog SELECT freezes root and metadata identity for both modes");
  check(chart.startDelayMs==0,"missing song preroll uses immediate transport");
  for(String value:new String[]{"2500","30000","30001","-1","2.5","nonnumeric"}) {
   try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
    db.execSQL("INSERT OR REPLACE INTO song_attributes VALUES('s','play.startDelayMs',?)",new Object[]{value});
   }
   int expected=value.equals("2500")?2500:value.equals("30000")?30000:0;
   check(Rm64ClassicLibrary.chart("c").startDelayMs==expected,"song preroll attribute "+value);
  }
  Rm64ClassicLibrary.Chart delayed;
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
   db.execSQL("UPDATE song_attributes SET value='2500' WHERE song_id='s' AND key='play.startDelayMs'");
  }
  delayed=Rm64ClassicLibrary.chart("c");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
   db.execSQL("DELETE FROM song_attributes WHERE song_id='s' AND key='play.startDelayMs'");
  }
  check(delayed.startDelayMs==2500&&Rm64ClassicLibrary.chart("c").startDelayMs==0,"open round snapshot survives attribute deletion");
  check(Rm64ClassicLibrary.backgroundVideo(chart)==null,"no registered video uses the static background");
  Files.createDirectories(root.toPath().resolve("res"));
  Files.write(root.toPath().resolve("res/legacy.MP4"),new byte[]{1});
  Files.write(root.toPath().resolve("res/named.mp4"),new byte[]{1,2});
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
   db.execSQL("INSERT INTO media_refs(media_id,song_id,chart_id,relative_path,kind) VALUES('old','s','','res/legacy.MP4','attachment')");
  }
  check("res/legacy.MP4".equals(Rm64ClassicLibrary.backgroundVideo(chart)),"song-scoped migrated MP4 is accepted");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
   db.execSQL("INSERT INTO media_refs(media_id,song_id,relative_path,byte_length,kind) VALUES('named','s','res/named.mp4',2,'video')");
  }
  check("res/named.mp4".equals(Rm64ClassicLibrary.backgroundVideo(chart)),"verified named video wins over attachment");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
   db.execSQL("UPDATE media_refs SET byte_length=9 WHERE media_id='named'");
  }
  check("res/legacy.MP4".equals(Rm64ClassicLibrary.backgroundVideo(chart)),"bad length is rejected");
  check(chart.title.equals("display")&&chart.artist.equals("artist"),"normalized attributes consumed without title compatibility table");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("INSERT INTO playlists(playlist_id,name) VALUES('favorites','favorite')");db.execSQL("INSERT INTO playlist_members VALUES('favorites','s',7)");}
  JSONArray filters=Rm64ClassicLibrary.catalogFilters(4).getJSONArray("filters");boolean favorite=false;
  for(int n=0;n<filters.length();n++){JSONObject f=filters.getJSONObject(n);if(f.getString("id").equals("favorites"))favorite=f.getJSONArray("songIds").getString(0).equals("s");}
  check(favorite,"normalized playlist_members consumed without legacy table");
  check(Rm64ClassicLibrary.history(chart).getLong("runs")==1,"alias included before tombstone");
  String oldHash=Rm64ClassicLibrary.hex(Rm64ClassicLibrary.digest().digest("old-chart".getBytes(StandardCharsets.UTF_8)));
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("INSERT INTO deletions(deletion_id,entity_kind,identity_hash,permanent,deleted_at) VALUES('d','chart',?,1,3)",new Object[]{oldHash});}
  check(Rm64ClassicLibrary.history(chart).getLong("runs")==0,"original hash-only alias tombstone still honored");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("UPDATE deletions SET entity_id='old-chart',identity_hash='' ");}
  check(Rm64ClassicLibrary.history(chart).getLong("runs")==0,"original explicit alias identity tombstone honored");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("UPDATE deletions SET entity_id=NULL,identity_hash=?",new Object[]{oldHash});}
  check(Rm64ClassicLibrary.historyPage(chart,sha,"time",0).getLong("total")==0,"history page preserves same tombstone bindings");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("UPDATE deletions SET profile_id='other'");}
  check(Rm64ClassicLibrary.history(chart).getLong("runs")==1,"foreign-profile tombstone isolated");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("UPDATE deletions SET profile_id=NULL,entity_id='c',identity_hash='' ");}
  check(Rm64ClassicLibrary.history(chart).getLong("runs")==0,"resolved chart deletion honored");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true);Cursor r=db.rawQuery("SELECT original_payload,legacy_path FROM runs",null)){r.moveToFirst();check(Arrays.equals(r.getBlob(0),new byte[]{0,(byte)255})&&r.getString(1).equals("old/path"),"history queries preserve original bytes and provenance");}
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)) {
   db.execSQL("DELETE FROM deletions");
   db.execSQL("INSERT INTO runs(run_id,profile_id,song_id,chart_id,chart_revision,title,legacy_path,play_mode,keys,difficulty,engine_id,role_id,role_level,role_name,started_at,played_at,score,outcome,payload_hash,original_payload,run_identity_hash,song_identity_hash,chart_identity_hash) SELECT 'rp',profile_id,song_id,chart_id,chart_revision,title,legacy_path,1,0,difficulty,engine_id,role_id,role_level,role_name,started_at,played_at,score,outcome,payload_hash,original_payload,?,song_identity_hash,chart_identity_hash FROM runs WHERE run_id='r'",new Object[]{hash("rp")});
   db.execSQL("INSERT INTO identity_aliases(run_id,original_scope,resolved_scope,original_payload) VALUES('rp','original',?,x'00ff')",new Object[]{"s\np\n"+sha+"\n1/0/0"});
  }
  check(Rm64PapaLibrary.history(papa).getLong("runs")==1,"PaPa alias included");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("INSERT INTO deletions(deletion_id,entity_kind,identity_hash,permanent,deleted_at) VALUES('d','chart',?,1,3)",new Object[]{oldHash});}
  check(Rm64PapaLibrary.history(papa).getLong("runs")==0,"PaPa original hash-only tombstone honored");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("UPDATE deletions SET profile_id='other'");}
  check(Rm64PapaLibrary.history(papa).getLong("runs")==1,"PaPa profile isolation retained");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("UPDATE deletions SET profile_id=NULL,entity_id='p',identity_hash=''");}
  check(Rm64PapaLibrary.history(papa).getLong("runs")==0,"PaPa target tombstone honored");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), true)){db.execSQL("UPDATE deletions SET entity_kind='run',entity_id=NULL,identity_hash=?",new Object[]{hash("rp")});}
  check(Rm64PapaLibrary.history(papa).getLong("runs")==0&&Rm64ClassicLibrary.history(chart).getLong("runs")==1,"hash-only run deletion is scoped to one immutable run");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(root,true)){db.execSQL("UPDATE metadata SET library_id='OTHER'");}
  ioFailure(()->Rm64ClassicLibrary.historyPage(chart,sha,"time",0));
  for(Action read:new Action[]{()->Rm64ClassicLibrary.history(chart),()->Rm64PapaLibrary.history(papa)}){
   try{read.run();throw new AssertionError("accepted stale chart identity");}
   catch(JSONException expected){check(expected.getCause() instanceof IOException,"reject foreign history");}
  }
  Environment.external=new File(work,"different-root");
  check(chart.audioRoot.equals(root)&&chart.libraryId.equals("LIB-CHART"),"chart identity does not follow later location changes");
 }
 static void importAndMedia()throws Exception {
  File root=scenario();Path stage=Files.createDirectory(new File(work,"media-stage").toPath());
  byte[] audioBytes={1,2,3};byte[] chartBytes={4,5,6};Path audio=stage.resolve("audio.mp3"),mde=stage.resolve("chart.mde");Files.write(audio,audioBytes);Files.write(mde,chartBytes);
  Class<?> type=Class.forName("com.cocos.game.Rm64LibraryImport$Media");Constructor<?> ctor=type.getDeclaredConstructor(Path.class,String.class,String.class,long.class);ctor.setAccessible(true);
  Object a=ctor.newInstance(audio,"audio.mp3",Rm64PapaLibrary.hex(Rm64PapaLibrary.digest().digest(audioBytes)),3L),chart=ctor.newInstance(mde,"track_Papa_Easy.mde",Rm64PapaLibrary.hex(Rm64PapaLibrary.digest().digest(chartBytes)),3L);
  Map<String,Object> media=new LinkedHashMap<>();media.put("audio",a);media.put("papa/ez",chart);
  Method write=Rm64LibraryImport.class.getDeclaredMethod("writeLibrary",Activity.class,Map.class,type);write.setAccessible(true);
  write.invoke(null,activity,media,a);check(new File(root,"RM-library.sqlite").isFile(),"empty import initializes canonical v5");
  check(Files.size(root.toPath().resolve(".nomedia"))==0,"single-song import publishes a marked v5 root");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false)){check(db.getVersion()==5&&count(db,"songs")==1&&count(db,"charts")==1,"actual import persists v5 current rows");}
  write.invoke(null,activity,media,a);
  try(SQLiteDatabase db=Rm64LibrarySchema.open(Rm64LibraryLocation.root(), false)){check(count(db,"songs")==1&&count(db,"charts")==1,"same package import idempotent");}
  File zip=stage.resolve("sdk.zip").toFile();
  try(java.util.zip.ZipOutputStream out=new java.util.zip.ZipOutputStream(Files.newOutputStream(zip.toPath()))){
   out.putNextEntry(new java.util.zip.ZipEntry("audio.mp3"));out.write(audioBytes);out.closeEntry();
   out.putNextEntry(new java.util.zip.ZipEntry("track_Papa_Easy.mde"));out.write(chartBytes);out.closeEntry();
  }
  try{Rm64LibraryImport.importStagedZip(activity,zip);throw new AssertionError("staged import stole the active picker");}
  catch(IOException busy){check(Rm64LibraryImport.busy(),"staged import respects active picker");}
  Rm64LibraryImport.onActivityResult(activity.lastRequest,0,null);
  Rm64LibraryImport.importStagedZip(activity,zip);
  check(Rm64LibraryImport.status().startsWith("ready"),"staged ZIP shares the import receipt");
  try(SQLiteDatabase db=Rm64LibrarySchema.open(root,false)){
   check(count(db,"songs")==1&&count(db,"charts")==1,"staged ZIP and picker share song identity");
  }
  Method publish=Rm64LibraryImport.class.getDeclaredMethod("publishMedia",Path.class,type);publish.setAccessible(true);Path broken=stage.resolve("broken.mp3");Files.write(broken,new byte[]{9});
  try{publish.invoke(null,broken,a);throw new AssertionError("corrupt existing media accepted");}catch(InvocationTargetException error){check(error.getCause() instanceof IOException,"media conflict observable");}
  check(Arrays.equals(Files.readAllBytes(broken),new byte[]{9}),"corrupt target preserved rather than silently overwritten");
  Environment.allowed=false;Rm64LibraryImport.onActivityResult(6402,0,null);Rm64LibraryImport.pick();check(Rm64LibraryImport.status().startsWith("failed"),"import still requires local storage permission");
 }
 public static void main(String[] args)throws Exception {
  work=new File(args[0]).getCanonicalFile();Files.createDirectories(work.toPath());activity=new Activity();activity.files=new File(work,"private");activity.cache=new File(work,"cache");Files.createDirectories(activity.files.toPath());Files.createDirectories(activity.cache.toPath());activity.assets.root=new File(args[1]);GlobalObject.activity=activity;
  noLibraryAndAuthorization();mediaMarkers();explicitRoot();headersAndErrors();roomHeaderProfile();atomicSettings();chartAndHistory();importAndMedia();standaloneSpeed();
  for (int i=2;i<args.length;i++) {
   File root=new File(args[i]).getCanonicalFile();
   try (SQLiteDatabase db=Rm64LibrarySchema.open(root,false)) {
    check(db.getVersion()==5&&count(db,"songs")>0&&count(db,"runs")>0,"converted sample passes production admission");
   }
  }
  System.out.println("PASS_V5_RUNTIME_HOST checks="+checks);
 }
}
