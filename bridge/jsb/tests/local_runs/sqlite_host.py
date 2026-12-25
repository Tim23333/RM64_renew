"""Line-based SQLite host for Android Java storage tests."""
import base64
from contextlib import closing
import sqlite3
import sys

def token(value):
    if value is None:
        return "-"
    if isinstance(value, int):
        return "i" + str(value)
    kind = "b" if isinstance(value, bytes) else "s"
    return kind + base64.b64encode(value if kind == "b" else value.encode()).decode()

def untoken(token):
    if token == "-":
        return None
    if token[0] == "i":
        return int(token[1:])
    data = base64.b64decode(token[1:])
    return data if token[0] == "b" else data.decode()

def serve(path):
    with closing(sqlite3.connect(path, isolation_level=None)) as db:
        for line in sys.stdin:
            sql, *args = map(untoken, line.rstrip("\n").split("\t"))
            try:
                cursor = db.execute(sql, args)
                columns = [column[0] for column in cursor.description or []]
                rows = cursor.fetchall() if columns else []
                print("OK", len(rows), *map(token, columns), sep="\t")
                for row in rows:
                    print("\t".join(map(token, row)))
            except sqlite3.Error as error:
                print("ERROR", token(str(error)), sep="\t")
            sys.stdout.flush()

STUBS = {
    "android/content/ContentValues.java": """package android.content;
public class ContentValues extends java.util.LinkedHashMap<String,Object> {}""",
    "android/database/Cursor.java": """package android.database;
import java.util.*;
public class Cursor implements AutoCloseable {
    private final List<String> columns;
    private final List<Object[]> rows;
    public Cursor(List<String> columns, List<Object[]> rows) { this.columns=columns; this.rows=rows; }
    public boolean moveToFirst() { return !rows.isEmpty(); }
    public boolean isNull(int i) { return rows.get(0)[i]==null; }
    public String getString(int i) { return (String) rows.get(0)[i]; }
    public long getLong(int i) { return ((Number) rows.get(0)[i]).longValue(); }
    public int getInt(int i) { return (int) getLong(i); }
    public byte[] getBlob(int i) { return (byte[]) rows.get(0)[i]; }
    public int getColumnIndexOrThrow(String name) {
        int i=columns.indexOf(name); if(i<0) throw new IllegalArgumentException(name); return i;
    }
    public void close() {}
}""",
    "android/database/sqlite/SQLiteDatabase.java": """package android.database.sqlite;
import android.content.ContentValues;
import android.database.Cursor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class SQLiteDatabase implements AutoCloseable {
    private final Process process;
    private final BufferedReader input;
    private final BufferedWriter output;
    private boolean commit;
    public SQLiteDatabase(String path) throws IOException {
        process = new ProcessBuilder(System.getProperty("python"), "-B", System.getProperty("backend"), "--serve", path)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        input = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        output = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
    }
    private static String encode(Object o) {
        if(o==null) return "-";
        if(o instanceof Number) return "i"+o;
        if(o instanceof byte[]) return "b"+Base64.getEncoder().encodeToString((byte[])o);
        return "s"+Base64.getEncoder().encodeToString(o.toString().getBytes(StandardCharsets.UTF_8));
    }
    private static Object decode(String s) {
        if(s.equals("-"))return null;
        if(s.startsWith("i"))return Long.parseLong(s.substring(1));
        byte[] bytes=Base64.getDecoder().decode(s.substring(1));
        return s.startsWith("b") ? bytes : new String(bytes, StandardCharsets.UTF_8);
    }
    private Cursor query(String sql, Object[] args) {
        try {
            output.write(encode(sql));
            if(args!=null) for(Object value:args) { output.write('\t'); output.write(encode(value)); }
            output.newLine(); output.flush();
            String[] header=input.readLine().split("\\t", -1);
            if(header[0].equals("ERROR")) throw new IllegalStateException((String)decode(header[1]));
            List<String> columns=new ArrayList<>();
            for (int i=2;i<header.length;i++) columns.add((String)decode(header[i]));
            List<Object[]> rows=new ArrayList<>();
            for(int i=0;i<Integer.parseInt(header[1]);i++) {
                String[] values=input.readLine().split("\\t",-1);
                Object[] row=new Object[values.length];
                for(int j=0;j<row.length;j++) row[j]=decode(values[j]);
                rows.add(row);
            }
            return new Cursor(columns,rows);
        } catch(IOException error) { throw new IllegalStateException(error); }
    }
    public Cursor rawQuery(String sql,String[] args) { return query(sql,args); }
    public void execSQL(String sql) { query(sql,null).close(); }
    public void setForeignKeyConstraintsEnabled(boolean enabled) { execSQL("PRAGMA foreign_keys="+(enabled?"ON":"OFF")); }
    public void beginTransaction() { commit=false; execSQL("BEGIN IMMEDIATE"); }
    public void setTransactionSuccessful() { commit=true; }
    public void endTransaction() { execSQL(commit?"COMMIT":"ROLLBACK"); }
    public long insertOrThrow(String table,String unused,ContentValues row) {
        query("INSERT INTO "+table+"("+String.join(",",row.keySet())+") VALUES("+
            String.join(",",Collections.nCopies(row.size(),"?"))+")",row.values().toArray()).close();
        return 1;
    }
    public void close() throws Exception { output.close(); input.close(); if(process.waitFor()!=0) throw new IOException("backend failed"); }
}""",
}

if __name__ == "__main__":
    serve(sys.argv[2])
