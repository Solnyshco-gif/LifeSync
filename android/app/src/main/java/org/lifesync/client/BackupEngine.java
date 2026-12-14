package org.lifesync.client;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

final class BackupEngine {
    static final long MAX = 512L * 1024 * 1024;
    private final Context context;
    private final Settings settings;
    private final ContentResolver resolver;
    private final SharedPreferences history;
    private final BooleanSupplier stopped;
    private final String endpoint, token;
    private int sent, skipped, failed;
    private final Set<String> visited = new HashSet<>();
    private static final String[] META = {
        DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    BackupEngine(Context context, BooleanSupplier stopped) throws Exception {
        this.context = context; this.settings = new Settings(context); this.resolver = context.getContentResolver();
        this.history = context.getSharedPreferences("history", Context.MODE_PRIVATE);
        this.stopped = stopped;
        this.endpoint = Endpoint.validate(settings.endpoint(), settings.insecure());
        this.token = settings.token();
    }

    private void checkStop() throws InterruptedIOException {
        if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Stopped");
        if (!endpoint.equals(settings.endpoint())) throw new InterruptedIOException("Server changed");
    }

    boolean run(boolean includeFolder) throws Exception {
        checkStop();
        ping(); // Refuse to scan before server key is verified.
        for (String raw : settings.queue()) {
            checkStop();
            Uri uri = Uri.parse(raw);
            try {
                upload(uri, displayName(uri));
                settings.remove(raw);
                // Manual files are one-shot grants. A tree grant is separate.
                try { resolver.releasePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                catch (SecurityException ignored) { }
                sent++;
            } catch (InterruptedIOException e) { throw e; }
              catch (PermanentFileException | SecurityException e) {
                  settings.remove(raw);
                  try { resolver.releasePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                  catch (SecurityException ignored) { }
                  failed++;
              } catch (IOException e) { failed++; }
        }
        if (includeFolder && !settings.folder().isEmpty()) {
            Uri tree = Uri.parse(settings.folder());
            walk(tree, DocumentsContract.getTreeDocumentId(tree), 0);
        }
        settings.status("Backup: " + sent + " saved, " + skipped + " already backed up, " + failed + " failed.");
        return failed == 0;
    }

    private void walk(Uri tree, String id, int depth) throws Exception {
        checkStop();
        if (depth > 64 || !visited.add(id)) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
        try (Cursor cursor = resolver.query(children, META, null, null, null)) {
            if (cursor == null) throw new IOException("Cannot open selected folder");
            while (cursor.moveToNext()) {
                checkStop();
                String child = cursor.getString(0), name = cursor.getString(1), mime = cursor.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    walk(tree, child, depth+1);
                    continue;
                }
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, child);
                long size = cursor.isNull(3) ? -1 : cursor.getLong(3);
                long modified = cursor.isNull(4) ? -1 : cursor.getLong(4);
                String fingerprint = sha(endpoint+"\n"+uri+"\n"+name+"\n"+size+"\n"+modified);
                if (size >= 0 && modified > 0 && history.getBoolean(fingerprint, false)) {
                    skipped++;
                    continue;
                }
                try {
                    upload(uri, name);
                    if (size >= 0 && modified > 0) history.edit().putBoolean(fingerprint,true).apply();
                    sent++;
                } catch (InterruptedIOException e) { throw e; }
                  catch (IOException | SecurityException e) { failed++; }
            }
        }
    }

    private String displayName(Uri uri) throws IOException {
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        }
        throw new PermanentFileException("Cannot read filename");
    }

    private void upload(Uri uri, String name) throws Exception {
        checkStop();
        if (name == null || name.isEmpty() || name.getBytes(StandardCharsets.UTF_8).length > 255
                || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")
                || name.codePoints().anyMatch(c->c<32 || c==127))
            throw new PermanentFileException("Invalid filename");
        File tmp = File.createTempFile("backup-", ".tmp", context.getCacheDir());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (InputStream in = resolver.openInputStream(uri); OutputStream out = new FileOutputStream(tmp)) {
                if (in == null) throw new PermanentFileException("File inaccessible");
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) {
                    checkStop(); size += n;
                    if (size > MAX) throw new PermanentFileException("File exceeds 512 MiB");
                    digest.update(buf,0,n); out.write(buf,0,n);
                }
            }
            HttpURLConnection conn = open("/api/files?name="+URLEncoder.encode(name,"UTF-8"));
            try {
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(size);
                conn.setRequestProperty("Content-Type","application/octet-stream");
                try (OutputStream out = conn.getOutputStream(); InputStream in = new FileInputStream(tmp)) {
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) != -1) { checkStop(); out.write(buf,0,n); }
                }
                int code = conn.getResponseCode();
                if (code == 401) throw new IOException("Access key expired or wrong");
                if (code == 413 || code == 400) throw new PermanentFileException("Server rejected file");
                if (code != 200 && code != 201) throw new IOException("Server error "+code);
                String response;
                try (InputStream in = conn.getInputStream()) { response = readResponse(in); }
                JSONObject result = new JSONObject(response);
                if (!hex(digest.digest()).equals(result.optString("sha256"))) throw new IOException("Checksum mismatch");
            } finally { conn.disconnect(); }
        } finally { if (!tmp.delete()) tmp.deleteOnExit(); }
    }

    private void ping() throws IOException {
        HttpURLConnection c = open("/api/files");
        try {
            int result = c.getResponseCode();
            if (result != 200) throw new IOException(result == 401 ? "Access key expired or wrong" : "Server error "+result);
        } finally { c.disconnect(); }
    }

    private HttpURLConnection open(String path) throws IOException {
        checkStop();
        HttpURLConnection c = (HttpURLConnection) new URL(endpoint+path).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(30000); c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Authorization","Bearer "+token);
        c.setUseCaches(false);
        return c;
    }

    private static String readResponse(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096]; int n;
        while ((n=in.read(buf))!=-1) { if (b.size()+n>65536) throw new IOException("Invalid response"); b.write(buf,0,n); }
        return b.toString("UTF-8");
    }
    static String sha(String input) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
    }
    static String hex(byte[] bytes) {
        StringBuilder b = new StringBuilder();
        for (byte v : bytes) b.append(String.format(java.util.Locale.ROOT,"%02x",v & 255));
        return b.toString();
    }
    private static final class PermanentFileException extends IOException {
        PermanentFileException(String message) { super(message); }
    }
}
