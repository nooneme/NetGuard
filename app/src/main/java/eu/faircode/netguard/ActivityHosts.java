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

import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.res.TypedArray;
import android.graphics.drawable.Drawable;
import android.os.AsyncTask;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SearchView;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class ActivityHosts extends AppCompatActivity {
    private static final String TAG = "NetGuard.Hosts";
    private static final String HOSTS_FILE = "hosts.txt";
    private static final Object FILE_LOCK = new Object();

    private final List<String> lines = new ArrayList<>();
    private final List<HostEntry> entries = new ArrayList<>();
    private final List<HostEntry> visible = new ArrayList<>();
    private String query = "";

    private File hostsFile;
    private RecyclerView rvHosts;
    private TextView tvEmpty;
    private TextView tvStatus;
    private HostsAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Util.setTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.hosts);

        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        getSupportActionBar().setTitle(R.string.title_hosts);

        hostsFile = new File(getFilesDir(), HOSTS_FILE);

        rvHosts = findViewById(R.id.rvHosts);
        rvHosts.setLayoutManager(new LinearLayoutManager(this));
        adapter = new HostsAdapter();
        rvHosts.setAdapter(adapter);

        tvEmpty = findViewById(R.id.tvEmptyHosts);
        tvStatus = findViewById(R.id.tvHostsStatus);

        loadHosts();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
    }

    private void loadHosts() {
        new AsyncTask<Void, Void, List<String>>() {
            @Override
            protected List<String> doInBackground(Void... args) {
                List<String> result = new ArrayList<>();
                if (!hostsFile.exists() || !hostsFile.canRead())
                    return result;
                BufferedReader br = null;
                try {
                    br = new BufferedReader(new InputStreamReader(new FileInputStream(hostsFile), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null)
                        result.add(line);
                } catch (Throwable ex) {
                    Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                } finally {
                    if (br != null)
                        try {
                            br.close();
                        } catch (Throwable ignored) {
                        }
                }
                return result;
            }

            @Override
            protected void onPostExecute(List<String> result) {
                if (isFinishing() || isDestroyed())
                    return;
                lines.clear();
                lines.addAll(result);
                rebuildEntries();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private void rebuildEntries() {
        entries.clear();
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            int hash = line.indexOf('#');
            if (hash >= 0)
                line = line.substring(0, hash);
            line = line.trim();
            if (line.length() == 0)
                continue;
            String[] words = line.split("\\s+");
            if (words.length == 2)
                entries.add(new HostEntry(words[0], words[1], index));
        }
        applyFilter();
        updateSubtitle();
        updateStatus();
    }

    private void applyFilter() {
        visible.clear();
        String find = (query == null ? "" : query.trim().toLowerCase(Locale.ROOT));
        for (HostEntry entry : entries)
            if (find.length() == 0 || entry.domain.toLowerCase(Locale.ROOT).contains(find))
                visible.add(entry);
        adapter.notifyDataSetChanged();

        if (tvEmpty != null) {
            if (visible.isEmpty()) {
                tvEmpty.setText(entries.isEmpty() ? R.string.hosts_empty : R.string.hosts_no_match);
                tvEmpty.setVisibility(View.VISIBLE);
            } else
                tvEmpty.setVisibility(View.GONE);
        }
    }

    private void updateSubtitle() {
        if (getSupportActionBar() != null)
            getSupportActionBar().setSubtitle(getString(R.string.hosts_count, entries.size()));
    }

    private void updateStatus() {
        if (tvStatus == null)
            return;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        boolean enabled = prefs.getBoolean("filter", false) && prefs.getBoolean("use_hosts", false);
        tvStatus.setVisibility(!enabled ? View.VISIBLE : View.GONE);
    }

    private void saveLines(final List<String> newLines) {
        new AsyncTask<Void, Void, Throwable>() {
            @Override
            protected Throwable doInBackground(Void... args) {
                synchronized (FILE_LOCK) {
                    return writeHosts(newLines);
                }
            }

            @Override
            protected void onPostExecute(Throwable ex) {
                if (isFinishing() || isDestroyed())
                    return;
                if (ex != null) {
                    Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                    Toast.makeText(ActivityHosts.this, ex.toString(), Toast.LENGTH_LONG).show();
                    loadHosts();
                    return;
                }
                lines.clear();
                lines.addAll(newLines);
                rebuildEntries();
                ServiceSinkhole.reload("hosts edit", ActivityHosts.this, false);
            }
        }.execute();
    }

    private Throwable writeHosts(List<String> content) {
        File tmp = new File(hostsFile.getParentFile(), "hosts_edit.tmp");
        BufferedWriter writer = null;
        try {
            writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8"));
            for (String line : content) {
                writer.write(line);
                writer.write("\n");
            }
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

    private static boolean isValidIp(String ip) {
        if (TextUtils.isEmpty(ip) || ip.contains("#") || ip.contains("/") || ip.matches(".*\\s.*"))
            return false;
        try {
            return Util.isNumericAddress(ip);
        } catch (Throwable ignored) {
            return ip.matches("[0-9a-fA-F:.]+");
        }
    }

    private static boolean isValidDomain(String domain) {
        if (TextUtils.isEmpty(domain) || domain.length() > 253)
            return false;
        if (domain.contains("#") || domain.contains("/") || domain.contains("\\") || domain.matches(".*\\s.*"))
            return false;
        return true;
    }

    private void showEditDialog(final HostEntry entry) {
        View view = getLayoutInflater().inflate(R.layout.host_edit, null, false);
        final EditText etIp = view.findViewById(R.id.etHostIp);
        final EditText etDomain = view.findViewById(R.id.etHostDomain);

        etIp.setText(entry == null ? "0.0.0.0" : entry.ip);
        etDomain.setText(entry == null ? "" : entry.domain);
        etDomain.requestFocus();

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(entry == null ? R.string.hosts_add : R.string.hosts_edit)
                .setView(view)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String ip = etIp.getText().toString().trim();
                if (ip.length() == 0)
                    ip = "0.0.0.0";
                String domain = etDomain.getText().toString().trim().toLowerCase(Locale.ROOT);

                if (!isValidIp(ip)) {
                    etIp.setError(getString(R.string.hosts_invalid_ip));
                    return;
                }
                if (!isValidDomain(domain)) {
                    etDomain.setError(getString(R.string.hosts_invalid_domain));
                    return;
                }
                for (HostEntry existing : entries)
                    if (existing != entry && existing.domain.equalsIgnoreCase(domain)) {
                        etDomain.setError(getString(R.string.hosts_duplicate));
                        return;
                    }

                dialog.dismiss();

                List<String> newLines = new ArrayList<>(lines);
                if (entry == null)
                    newLines.add(ip + " " + domain);
                else if (entry.lineIndex >= 0 && entry.lineIndex < newLines.size())
                    newLines.set(entry.lineIndex, ip + " " + domain);
                else {
                    Toast.makeText(ActivityHosts.this, R.string.hosts_invalid_domain, Toast.LENGTH_SHORT).show();
                    loadHosts();
                    return;
                }
                saveLines(newLines);
            }
        });
    }

    private void confirmDelete(final HostEntry entry) {
        Util.areYouSure(this, R.string.msg_delete_host, new Util.DoubtListener() {
            @Override
            public void onSure() {
                if (entry.lineIndex < 0 || entry.lineIndex >= lines.size()) {
                    loadHosts();
                    return;
                }
                List<String> newLines = new ArrayList<>(lines);
                newLines.remove(entry.lineIndex);
                saveLines(newLines);
            }
        });
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuInflater inflater = getMenuInflater();
        inflater.inflate(R.menu.hosts, menu);

        MenuItem menuSearch = menu.findItem(R.id.menu_hosts_search);
        SearchView searchView = (SearchView) menuSearch.getActionView();
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String text) {
                query = text;
                applyFilter();
                return true;
            }

            @Override
            public boolean onQueryTextChange(String text) {
                query = text;
                applyFilter();
                return true;
            }
        });
        searchView.setOnCloseListener(new SearchView.OnCloseListener() {
            @Override
            public boolean onClose() {
                query = "";
                applyFilter();
                return true;
            }
        });

        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case android.R.id.home:
                finish();
                return true;

            case R.id.menu_hosts_add:
                showEditDialog(null);
                return true;

            default:
                return super.onOptionsItemSelected(item);
        }
    }

    private static class HostEntry {
        private final String ip;
        private final String domain;
        private final int lineIndex;

        private HostEntry(String ip, String domain, int lineIndex) {
            this.ip = ip;
            this.domain = domain;
            this.lineIndex = lineIndex;
        }
    }

    private class HostsAdapter extends RecyclerView.Adapter<HostsAdapter.Holder> {
        private class Holder extends RecyclerView.ViewHolder {
            private final TextView tvDomain;
            private final TextView tvIp;
            private final ImageView ivDelete;

            private Holder(View view) {
                super(view);
                tvDomain = view.findViewById(R.id.tvHostDomain);
                tvIp = view.findViewById(R.id.tvHostIp);
                ivDelete = view.findViewById(R.id.ivHostDelete);

                TypedValue tv = new TypedValue();
                view.getContext().getTheme().resolveAttribute(R.attr.colorOff, tv, true);
                if (tv.resourceId != 0)
                    ivDelete.setImageResource(tv.resourceId);
                else if (tv.data != 0) {
                    Drawable drawable = DrawableCompat.wrap(ivDelete.getDrawable());
                    DrawableCompat.setTint(drawable, tv.data);
                    ivDelete.setImageDrawable(drawable);
                }
            }

            private void bind(final HostEntry entry) {
                tvDomain.setText(entry.domain);
                tvIp.setText(entry.ip);

                itemView.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        showEditDialog(entry);
                    }
                });
                ivDelete.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        confirmDelete(entry);
                    }
                });
            }
        }

        @Override
        public Holder onCreateViewHolder(ViewGroup parent, int viewType) {
            View view = getLayoutInflater().inflate(R.layout.host_item, parent, false);
            return new Holder(view);
        }

        @Override
        public void onBindViewHolder(Holder holder, int position) {
            holder.bind(visible.get(position));
        }

        @Override
        public int getItemCount() {
            return visible.size();
        }
    }
}
