package eu.faircode.netguard;

/*
    This file is part of NetGuard.

    NetGuard is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    NetGuard is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with NetGuard.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2015-2026 by Marcel Bokhorst (M66B)
*/

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.AsyncTask;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;

public class ActivityHosts extends AppCompatActivity {
    private static final String TAG = "NetGuard.Hosts";
    private static final String HOSTS_FILE = "hosts.txt";

    private File hostsFile;
    private EditText etHosts;
    private TextView tvStatus;
    private String original = "";
    private boolean dirty = false;
    private boolean loading = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Util.setTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.hosts);

        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        getSupportActionBar().setTitle(R.string.title_hosts);

        hostsFile = new File(getFilesDir(), HOSTS_FILE);

        etHosts = findViewById(R.id.etHosts);
        tvStatus = findViewById(R.id.tvHostsStatus);

        etHosts.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!loading)
                    dirty = true;
            }
        });

        loadHosts();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
    }

    @Override
    public void onBackPressed() {
        if (dirty)
            Util.areYouSure(this, R.string.msg_hosts_discard, new Util.DoubtListener() {
                @Override
                public void onSure() {
                    ActivityHosts.super.onBackPressed();
                }
            });
        else
            super.onBackPressed();
    }

    private void loadHosts() {
        new AsyncTask<Void, Void, Object>() {
            @Override
            protected Object doInBackground(Void... args) {
                synchronized (HostsFile.LOCK) {
                    try {
                        return readHosts();
                    } catch (Throwable ex) {
                        return ex;
                    }
                }
            }

            @Override
            protected void onPostExecute(Object result) {
                if (isFinishing() || isDestroyed())
                    return;
                if (result instanceof Throwable) {
                    Log.e(TAG, result.toString());
                    Toast.makeText(ActivityHosts.this, result.toString(), Toast.LENGTH_LONG).show();
                    return;
                }
                original = (String) result;
                loading = true;
                etHosts.setText(original);
                loading = false;
                dirty = false;
                updateStatus();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private String readHosts() throws Throwable {
        if (!hostsFile.exists() || !hostsFile.canRead())
            return "";

        Reader reader = null;
        try {
            reader = new InputStreamReader(new FileInputStream(hostsFile), "UTF-8");
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int len;
            while ((len = reader.read(buf)) > 0)
                sb.append(buf, 0, len);
            return sb.toString();
        } finally {
            if (reader != null)
                try {
                    reader.close();
                } catch (Throwable ignored) {
                }
        }
    }

    private void saveHosts() {
        final String content = etHosts.getText().toString();
        if (content.equals(original)) {
            Toast.makeText(this, R.string.hosts_saved, Toast.LENGTH_SHORT).show();
            dirty = false;
            return;
        }

        new AsyncTask<Void, Void, Throwable>() {
            @Override
            protected Throwable doInBackground(Void... args) {
                synchronized (HostsFile.LOCK) {
                    return writeHosts(content);
                }
            }

            @Override
            protected void onPostExecute(Throwable ex) {
                if (isFinishing() || isDestroyed())
                    return;
                if (ex != null) {
                    Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                    Toast.makeText(ActivityHosts.this, ex.toString(), Toast.LENGTH_LONG).show();
                    return;
                }
                original = content;
                dirty = false;
                Toast.makeText(ActivityHosts.this, R.string.hosts_saved, Toast.LENGTH_SHORT).show();
                ServiceSinkhole.reload("hosts edit", ActivityHosts.this, false);
            }
        }.execute();
    }

    private Throwable writeHosts(String content) {
        File tmp = new File(hostsFile.getParentFile(), "hosts_edit.tmp");
        Writer writer = null;
        try {
            writer = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            writer.write(content);
            writer.close();
            writer = null;

            if (!tmp.renameTo(hostsFile)) {
                InputStream in = null;
                OutputStream out = null;
                try {
                    in = new FileInputStream(tmp);
                    out = new FileOutputStream(hostsFile);
                    byte[] buf = new byte[4096];
                    int len;
                    while ((len = in.read(buf)) > 0)
                        out.write(buf, 0, len);
                } finally {
                    if (in != null)
                        try {
                            in.close();
                        } catch (Throwable ignored) {
                        }
                    if (out != null)
                        try {
                            out.close();
                        } catch (Throwable ignored) {
                        }
                }
                if (!tmp.delete())
                    Log.w(TAG, "Delete temp hosts failed");
            }
            return null;
        } catch (Throwable ex) {
            return ex;
        } finally {
            if (writer != null)
                try {
                    writer.close();
                } catch (Throwable ignored) {
                }
        }
    }

    private void updateStatus() {
        if (tvStatus == null)
            return;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        boolean enabled = prefs.getBoolean("filter", false) && prefs.getBoolean("use_hosts", false);
        tvStatus.setVisibility(!enabled ? View.VISIBLE : View.GONE);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuInflater inflater = getMenuInflater();
        inflater.inflate(R.menu.hosts, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case android.R.id.home:
                onBackPressed();
                return true;

            case R.id.menu_hosts_save:
                saveHosts();
                return true;

            case R.id.menu_hosts_reload:
                if (dirty)
                    Util.areYouSure(this, R.string.msg_hosts_discard, new Util.DoubtListener() {
                        @Override
                        public void onSure() {
                            loadHosts();
                        }
                    });
                else
                    loadHosts();
                return true;

            case R.id.menu_hosts_manage:
                if (dirty)
                    Util.areYouSure(this, R.string.msg_hosts_discard, new Util.DoubtListener() {
                        @Override
                        public void onSure() {
                            dirty = false;
                            startActivity(new Intent(ActivityHosts.this, ActivityHostsManage.class));
                            finish();
                        }
                    });
                else {
                    startActivity(new Intent(ActivityHosts.this, ActivityHostsManage.class));
                    finish();
                }
                return true;

            default:
                return super.onOptionsItemSelected(item);
        }
    }
}
