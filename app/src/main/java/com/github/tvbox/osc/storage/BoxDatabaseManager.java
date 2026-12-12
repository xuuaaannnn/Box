package com.github.tvbox.osc.storage;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.github.tvbox.osc.storage.db.BoxDatabase;
import com.github.tvbox.osc.util.FileUtils;

import java.io.File;
import java.io.IOException;

/**
 * Owns the single {@link BoxDatabase} lifecycle (with PRAGMA foreign_keys enabled)
 * and portable backup/restore file operations.
 */
public final class BoxDatabaseManager {
    public static final String DB_NAME = "box.db";

    private final Context appContext;
    private volatile BoxDatabase database;

    public BoxDatabaseManager(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public BoxDatabase db() {
        BoxDatabase current = database;
        if (current != null && current.isOpen()) {
            return current;
        }
        synchronized (this) {
            if (database == null || !database.isOpen()) {
                database = Room.databaseBuilder(appContext, BoxDatabase.class, DB_NAME)
                        .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
                        .addCallback(new RoomDatabase.Callback() {
                            @Override
                            public void onOpen(@NonNull SupportSQLiteDatabase db) {
                                super.onOpen(db);
                                db.execSQL("PRAGMA foreign_keys=ON;");
                            }
                        })
                        .allowMainThreadQueries()
                        .build();
            }
            return database;
        }
    }

    public synchronized boolean backupTo(File target) throws IOException {
        if (database != null && database.isOpen()) {
            database.close();
            database = null;
        }
        File dbFile = appContext.getDatabasePath(DB_NAME);
        if (!dbFile.exists()) return false;
        FileUtils.copyFile(dbFile, target);
        return true;
    }

    public synchronized boolean restoreFrom(File source) throws IOException {
        if (source == null || !source.exists()) return false;
        if (database != null && database.isOpen()) {
            database.close();
            database = null;
        }
        File dbFile = appContext.getDatabasePath(DB_NAME);
        if (dbFile.exists()) {
            dbFile.delete();
        }
        File parent = dbFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        FileUtils.copyFile(source, dbFile);
        return true;
    }
}
