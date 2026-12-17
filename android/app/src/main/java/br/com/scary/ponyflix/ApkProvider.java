package br.com.scary.ponyflix;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

// Entrega o APK baixado (cache interno) ao instalador do Android, só leitura e
// só com a permissão concedida pelo Updater. Substitui o FileProvider (androidx).
public class ApkProvider extends ContentProvider {

    static final String AUTHORITY = "br.com.scary.ponyflix.apk";
    private static final String TYPE = "application/vnd.android.package-archive";

    private File apk() {
        return new File(getContext().getCacheDir(), Updater.APK_NAME);
    }

    @Override public boolean onCreate() { return true; }

    @Override public String getType(Uri uri) { return TYPE; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        return ParcelFileDescriptor.open(apk(), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    // Nome e tamanho (o instalador pergunta).
    @Override
    public Cursor query(Uri uri, String[] projection, String sel, String[] args, String sort) {
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{Updater.APK_NAME, apk().length()});
        return c;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String sel, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String sel, String[] args) { return 0; }
}
