package com.cocos.game;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

public final class LocalRunsHost {
    interface Work { void run() throws Exception; }
    static void fail(Work work) throws Exception {
        try { work.run(); } catch (IOException | IllegalStateException expected) { return; }
        throw new AssertionError("expected rejection");
    }
    static void eq(Object a, Object b) { if (!a.equals(b)) throw new AssertionError(a + " != " + b); }
    static Rm64LocalRun record(int n, int mode, int keys) throws IOException {
        return new Rm64LocalRun("library-A", String.format(Locale.ROOT,"%032x", n),
            "song" + n, "chart" + n, "rev", "曲名\u0000𝄞", "梦游少女",
            mode, keys, n % 3, 1017, 999, 100 + n, n % 3, 100, 200);
    }
    static SQLiteDatabase db(File root) { return SQLiteDatabase.openDatabase(new File(root,"RM-library.sqlite").getPath(),null,0); }
    public static void main(String[] args) throws Exception {
        Context context = new Context(new File(args[0],"private"));
        File root = new File(args[0],"A"), other = new File(args[0],"B");
        if (args[1].equals("recover-foreign")) {
            System.setProperty("rm64.localRoot", other.getPath());
            fail(() -> Rm64LocalRunOwner.recover(context));
            System.out.println("PASS_LOCAL_RUNS_recover-foreign");
            return;
        }
        if (args[1].equals("recover-moved")) {
            System.setProperty("rm64.localRoot", new File(args[0],"relocated").getPath());
            Rm64LocalRunOwner.recover(context);
            Rm64LocalRunOwner.recover(context);
            System.out.println("PASS_LOCAL_RUNS_recover-moved");
            return;
        }
        System.setProperty("rm64.localRoot", root.getPath());
        Rm64LocalRunOwner.Target target = Rm64LocalRunOwner.freeze(root, "library-A");
        Rm64LocalRunQueue queue = Rm64LocalRunOwner.queue(context, target);
        switch(args[1]) {
            case "enqueue":
                for(int n=1;n<=4;n++) {
                    Rm64LocalRun r=record(n,n==4?1:0,n==4?0:n+3);
                    queue.enqueue(r); queue.enqueue(r);
                }
                // Commit succeeds but the process never sees its receipt. File must remain.
                fail(() -> queue.deliver(record(4,1,0), r -> {
                    try(SQLiteDatabase db=db(root)) { Rm64LocalRunSql.commit(db,r); }
                    throw new IOException("lost ACK");
                }));
                // Legacy directory is deliberately opaque to new recovery.
                File old = new File(context.getNoBackupFilesDir(),"rm64-papa-records-v1/old/old.run");
                old.getParentFile().mkdirs(); Files.write(old.toPath(),new byte[]{1,2,3});
                break;
            case "recover":
                Rm64LocalRunOwner.recover(context); Rm64LocalRunOwner.recover(context);
                eq(Rm64LocalRunOwner.save(context,target,record(1,0,4)),"saved");
                break;
            case "pending":
            case "papa_restart":
                try(SQLiteDatabase db=db(root)) {
                    db.execSQL("CREATE TRIGGER unavailable BEFORE INSERT ON runs BEGIN SELECT RAISE(ABORT,'disk unavailable'); END");
                }
                Rm64LocalRun exiting = args[1].equals("papa_restart") ? record(2,1,0) : record(1,0,4);
                eq(Rm64LocalRunOwner.save(context,target,exiting),"pending");
                break;
            case "identity":
                fail(() -> Rm64LocalRunOwner.freeze(root,"library-B"));
                // An active-library switch cannot redirect this previously frozen Target.
                fail(() -> Rm64LocalRunOwner.freeze(other,"library-B"));
                eq(Rm64LocalRunOwner.save(context,target,record(1,0,4)),"saved");
                try(SQLiteDatabase db=db(root)) { db.execSQL("UPDATE metadata SET library_id='replaced'"); }
                eq(Rm64LocalRunOwner.save(context,target,record(2,0,5)),"pending");
                fail(() -> Rm64LocalRunOwner.recover(context));
                break;
            case "permission":
                Rm64LocalRun protectedRun = record(2,1,0);
                queue.enqueue(protectedRun);
                System.setProperty("rm64.storageDenied","true");
                int before = SQLiteDatabase.opens;
                fail(() -> Rm64LocalRunOwner.recover(context));
                eq(SQLiteDatabase.opens,before);
                eq(Rm64LocalRunQueue.files(queue.directory).length,1);
                System.clearProperty("rm64.storageDenied");
                Rm64LocalRunOwner.recover(context);
                break;
            case "journal":
                File blocked = new File(context.getNoBackupFilesDir(),Rm64LocalRunOwner.DIRECTORY);
                Files.write(blocked.toPath(),new byte[]{1});
                fail(() -> Rm64LocalRunOwner.save(context,target,record(2,1,0)));
                Files.delete(blocked.toPath());
                Rm64LocalRunOwner.recover(context);
                Rm64LocalRunOwner.recover(context);
                break;
            case "tombstones":
                for(int n=1;n<=6;n++) {
                    String kind=n<=2?"run":n<=4?"song":"chart";
                    Rm64LocalRun r=record(n,n%2,n%2==1?0:4);
                    String identity=kind.equals("run")?r.id:kind.equals("song")?r.song:r.chart;
                    String column=n%2==0?"identity_hash":"entity_id";
                    String value=n%2==0?Rm64LocalRun.identityHash(identity):identity;
                    queue.enqueue(r);
                    try(SQLiteDatabase db=db(root)) {
                        db.execSQL("INSERT INTO deletions(deletion_id,profile_id,entity_kind,"+column+",permanent,deleted_at) VALUES('d"+n+"',"+(n%2==0?"'shared'":"NULL")+",'"+kind+"','"+value+"',1,1)");
                    }
                }
                Rm64LocalRunOwner.recover(context);
                // A tombstone belonging only to another profile must not block shared writes.
                try(SQLiteDatabase db=db(root)) {
                    db.execSQL("INSERT INTO deletions(deletion_id,profile_id,entity_kind,entity_id,permanent,deleted_at) VALUES('other','other','song','song7',1,1)");
                }
                eq(Rm64LocalRunOwner.save(context,target,record(7,1,0)),"saved");
                // Also check tombstones before ACK confirmation of an already committed row.
                try(SQLiteDatabase db=db(root)) {
                    db.execSQL("INSERT INTO deletions(deletion_id,entity_kind,entity_id,permanent,deleted_at) VALUES('after','run','"+record(7,1,0).id+"',1,1)");
                }
                eq(Rm64LocalRunOwner.save(context,target,record(7,1,0)),"deleted");
                break;
            case "conflicts":
                eq(Rm64LocalRunOwner.save(context,target,record(1,0,4)),"saved");
                eq(Rm64LocalRunOwner.save(context,target,record(1,1,0)),"pending");
                fail(() -> queue.enqueue(record(1,0,4)));
                // A corrupt earlier entry cannot prevent another valid pending run being delivered.
                File corrupt=new File(queue.directory,"00000000000000000000000000000000.run");
                Files.write(corrupt.toPath(),new byte[]{1,2,3});
                queue.enqueue(record(2,0,5));
                fail(() -> Rm64LocalRunOwner.recover(context));
                break;
            case "papa":
                for(int role=1001;role<=1017;role++) for(int outcome=0;outcome<=2;outcome++) {
                    String id=String.format(Locale.ROOT,"%032x",role*3+outcome);
                    Rm64LocalRun now=new Rm64LocalRun("library-A",id,"song","chart","rev","曲名\u0000𝄞","角色",1,0,2,role,999,-5,outcome,100,200);
                    if(!Arrays.equals(Rm64LocalRun.readPayload("library-A",now.payload()).payload(),now.payload())) throw new AssertionError("PaPa payload decoding drift");
                }
                eq(Rm64LocalRunOwner.save(context,target,record(9,1,0)),"saved");
                break;
            case "classic":
                for(int keys=4;keys<=6;keys++) for(int role=1000;role<=1017;role++) for(int score:new int[]{0,Integer.MAX_VALUE}) {
                    Rm64LocalRun r=new Rm64LocalRun("library-A",String.format(Locale.ROOT,"%032x",role),
                        "song","chart","rev","曲名\u0000𝄞","角色",0,keys,keys-4,
                        role==1000?0:role,999,score,0,100,Long.MAX_VALUE);
                    byte[] bytes=r.payload();
                    if(!Arrays.equals(bytes,Rm64LocalRun.readPayload("library-A",bytes).payload())) throw new AssertionError("Classic payload decoding drift");
                    bytes[0]=0x52;
                    fail(() -> Rm64LocalRun.readPayload("library-A",bytes));
                }
                break;
            case "version":
                try(SQLiteDatabase db=db(root)) { db.execSQL("PRAGMA user_version=4"); }
                fail(() -> Rm64LocalRunOwner.freeze(root,"library-A"));
                eq(Rm64LocalRunOwner.save(context,target,record(1,0,4)),"pending");
                break;
            default: throw new AssertionError(args[1]);
        }
        System.out.println("PASS_LOCAL_RUNS_"+args[1]);
    }
}
