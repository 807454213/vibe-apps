package app.qingping.android;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class StatsStore extends SQLiteOpenHelper {
    enum Action { SKIP, RETURN }

    static final class Row {
        final String packageName;
        final long skips;
        final long returns;

        Row(String packageName, long skips, long returns) {
            this.packageName = packageName;
            this.skips = skips;
            this.returns = returns;
        }

        long total() {
            return skips + returns;
        }
    }

    interface Reader {
        void onRead(List<Row> rows);
    }

    private static StatsStore instance;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    static synchronized StatsStore get(Context context) {
        if (instance == null) {
            instance = new StatsStore(context.getApplicationContext());
        }
        return instance;
    }

    private StatsStore(Context context) {
        super(context, "counts.db", null, 1);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE counts (package TEXT PRIMARY KEY NOT NULL, "
                + "skips INTEGER NOT NULL DEFAULT 0, returns INTEGER NOT NULL DEFAULT 0)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Missing statistics database migration");
    }

    void record(String packageName, Action action) {
        worker.execute(() -> {
            try {
                SQLiteDatabase db = getWritableDatabase();
                db.beginTransaction();
                try {
                    ContentValues row = new ContentValues();
                    row.put("package", packageName);
                    db.insertWithOnConflict("counts", null, row, SQLiteDatabase.CONFLICT_IGNORE);
                    String sql = action == Action.SKIP
                            ? "UPDATE counts SET skips = skips + 1 WHERE package = ?"
                            : "UPDATE counts SET returns = returns + 1 WHERE package = ?";
                    db.execSQL(sql, new Object[]{packageName});
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } catch (SQLiteException error) {
                Log.w("Qingping", "Could not save an interception count");
            }
        });
    }

    void read(Reader reader) {
        worker.execute(() -> {
            List<Row> rows = new ArrayList<>();
            try (Cursor cursor = getReadableDatabase().rawQuery(
                    "SELECT package, skips, returns FROM counts ORDER BY (skips + returns) DESC, package", null)) {
                while (cursor.moveToNext()) {
                    rows.add(new Row(cursor.getString(0), cursor.getLong(1), cursor.getLong(2)));
                }
                main.post(() -> reader.onRead(rows));
            } catch (SQLiteException error) {
                main.post(() -> reader.onRead(null));
            }
        });
    }
}
