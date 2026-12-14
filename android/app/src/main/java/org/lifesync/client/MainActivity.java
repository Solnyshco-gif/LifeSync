package org.lifesync.client;

import android.app.Activity;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.util.HashSet;
import java.util.Set;

public final class MainActivity extends Activity {
    private Settings settings;
    private EditText address,key;
    private CheckBox http,automatic;
    private TextView folder,status;
    private static final int FILES=10,FOLDER=11;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (p,k)->{
        if ("status".equals(k) || "queue".equals(k) || "folder".equals(k)) runOnUiThread(this::refresh);
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        settings = new Settings(this);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24),dp(30),dp(24),dp(24));
        root.setBackgroundColor(Color.rgb(16,24,32));
        scroll.setOnApplyWindowInsetsListener((v,insets)->{
            v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        scroll.addView(root);
        setContentView(scroll);
        TextView title = label("LifeSync",34);
        title.setTypeface(null,Typeface.BOLD); root.addView(title);
        root.addView(label("Private backup. Your files stay yours.",16));
        root.addView(section("Home server"));
        address = new EditText(this); address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("https://192.168.1.10:8765"); address.setText(settings.endpoint());
        root.addView(address);
        key = new EditText(this); key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setHint("Access key (leave blank to keep saved key)");
        root.addView(key);
        http = new CheckBox(this);
        http.setText("Allow unencrypted HTTP on private IPv4 (test only)");
        http.setChecked(settings.insecure()); root.addView(http);
        root.addView(button("Save server settings",v->save()));
        root.addView(section("Backups"));
        root.addView(button("Select files or photos",v->choose(false)));
        root.addView(button("Choose folder to back up",v->choose(true)));
        folder=label("",14); root.addView(folder);
        automatic = new CheckBox(this);
        automatic.setText("Automatic backup (hourly, unmetered network)");
        automatic.setChecked(settings.automatic());
        automatic.setOnCheckedChangeListener((b,checked)->{
            if (checked && (settings.folder().isEmpty() || settings.endpoint().isEmpty())) {
                b.setChecked(false); toast("Save server settings and choose a folder first."); return;
            }
            try {
                BackupJob.schedule(this,checked);
                settings.prefs.edit().putBoolean("automatic",checked).apply();
            } catch (RuntimeException e) { b.setChecked(false); toast("Could not update schedule"); }
        });
        root.addView(automatic);
        root.addView(button("Back up now",v->{ if (configured()) queueNow(true); }));
        root.addView(button("Rescan all selected folder files",v->{
            if (!configured()) return;
            new android.app.AlertDialog.Builder(this).setTitle("Rescan folder?")
                .setMessage("Files will be checked and uploaded again. The server avoids duplicate stored content.")
                .setPositiveButton("Rescan",(d,w)->{getSharedPreferences("history",MODE_PRIVATE).edit().clear().apply();queueNow(true);})
                .setNegativeButton("Cancel",null).show();
        }));
        root.addView(section("Status"));
        status = label("",16); root.addView(status);
        root.addView(label("Only files and folders you explicitly select are accessible to LifeSync. No cloud service is used.",14));
        refresh();
    }

    private void save() {
        try {
            settings.save(address.getText().toString(),key.getText().toString().trim(),http.isChecked());
            key.setText(""); address.setText(settings.endpoint()); toast("Settings saved.");
        } catch (Exception e) { toast(e instanceof IllegalArgumentException ? e.getMessage() : "Could not save access key."); }
    }

    private boolean configured() {
        try { Endpoint.validate(settings.endpoint(),settings.insecure()); settings.token(); return true; }
        catch (Exception e) { toast("Save valid server settings first."); return false; }
    }

    private void choose(boolean tree) {
        if (!configured()) return;
        Intent i = new Intent(tree?Intent.ACTION_OPEN_DOCUMENT_TREE:Intent.ACTION_OPEN_DOCUMENT);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (!tree) { i.addCategory(Intent.CATEGORY_OPENABLE); i.setType("*/*"); i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true); }
        try { startActivityForResult(i,tree?FOLDER:FILES); }
        catch (ActivityNotFoundException e) { toast("No document picker installed."); }
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (result!=RESULT_OK || data==null) return;
        if (request==FOLDER && data.getData()!=null) {
            Uri uri=data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
                String prior=settings.folder();
                settings.prefs.edit().putString("folder",uri.toString()).apply();
                if (!prior.isEmpty() && !prior.equals(uri.toString())) {
                    try { getContentResolver().releasePersistableUriPermission(Uri.parse(prior),Intent.FLAG_GRANT_READ_URI_PERMISSION); }
                    catch (SecurityException ignored) { }
                }
                refresh(); toast("Folder selected.");
            } catch (SecurityException e) { toast("Folder access could not be retained."); }
        } else if (request==FILES) {
            Set<String> accepted=new HashSet<>();
            if (data.getClipData()!=null) {
                for (int n=0;n<data.getClipData().getItemCount();n++) retain(data.getClipData().getItemAt(n).getUri(),accepted);
            } else if (data.getData()!=null) retain(data.getData(),accepted);
            if (accepted.isEmpty()) { toast("No persistent file access granted."); return; }
            settings.add(accepted); queueNow(false);
        }
    }

    private void retain(Uri uri,Set<String> accepted) {
        if (uri==null) return;
        try {
            getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
            accepted.add(uri.toString());
        } catch (SecurityException ignored) { }
    }

    private void queueNow(boolean includeFolder) {
        try {
            BackupJob.now(this,includeFolder);
            settings.status("Backup queued. Waiting for an unmetered network and available storage.");
        } catch (RuntimeException e) { settings.status("Could not schedule backup."); }
        refresh();
    }

    private void refresh() {
        if (folder==null || status==null) return;
        folder.setText(settings.folder().isEmpty() ? "No folder selected." : "Folder selected: "+Uri.parse(settings.folder()).getLastPathSegment());
        status.setText(settings.prefs.getString("status","Ready.")+"\nQueued files: "+settings.queue().size());
    }

    @Override protected void onStart() { super.onStart(); settings.prefs.registerOnSharedPreferenceChangeListener(listener); refresh(); }
    @Override protected void onStop() { settings.prefs.unregisterOnSharedPreferenceChangeListener(listener); super.onStop(); }

    private int dp(int n) { return (int)(getResources().getDisplayMetrics().density*n+0.5f); }
    private TextView label(String s,int size) { TextView t=new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(Color.rgb(213,233,234)); t.setPadding(0,dp(6),0,dp(6)); return t; }
    private TextView section(String s) { TextView t=label(s,20); t.setTypeface(null,Typeface.BOLD); t.setPadding(0,dp(24),0,dp(8)); return t; }
    private Button button(String s,View.OnClickListener click) { Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setOnClickListener(click); return b; }
    private void toast(String s) { Toast.makeText(this,s,Toast.LENGTH_LONG).show(); }
}
