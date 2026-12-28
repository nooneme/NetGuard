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
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.TypedArray;
import android.graphics.drawable.Drawable;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class ActivityHostsManage extends AppCompatActivity {
    private static final String TAG = "NetGuard.HostsManage";
    private static final String PREF_SORT = "hosts_sort_mode";
    private static final long REFRESH_INTERVAL = 2000L;

    private static final int SORT_COUNT_DESC = 0;
    private static final int SORT_COUNT_ASC = 1;
    private static final int SORT_DOMAIN = 2;
    private static final int SORT_FILE = 3;

    private final List<String> lines = new ArrayList<>();
    private final List<HostEntry> entries = new ArrayList<>();
    private final List<HostEntry> visible = new ArrayList<>();
    private String query = "";
    private int sortMode = SORT_COUNT_DESC;

    private File hostsFile;
    private RecyclerView rvHosts;
    private TextView tvEmpty;
    private TextView tvStatus;
    private TextView tvSummary;
    private HostsAdapter adapter;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refreshCounts();
            handler.postDelayed(this, REFRESH_INTERVAL);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Util.setTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.hosts_manage);

        getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        getSupportActionBar().setTitle(R.string.title_hosts_manage);

        hostsFile = HostsFile.getFile(this);
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        sortMode = prefs.getInt(PREF_SORT, SORT_COUNT_DESC);

        rvHosts = findViewById(R.id.rvHosts);
        rvHosts.setLayoutManager(new LinearLayoutManager(this));
        adapter = new HostsAdapter();
        rvHosts.setAdapter(adapter);

        tvEmpty = findViewById(R.id.tvEmptyHosts);
        tvStatus = findViewById(R.id.tvHostsStatus);
        tvSummary = findViewById(R.id.tvHostsSummary);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateStatus();
        loadHosts();
        handler.postDelayed(refresher, REFRESH_INTERVAL);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(refresher);
    }

    private void loadHosts() {
        new AsyncTask<Void, Void, Object>() {
            @Override
            protected Object doInBackground(Void... args) {
                HostsStats.load(ActivityHostsManage.this);
                synchronized (HostsFile.LOCK) {
                    try {
                        return splitLines(HostsFile.read(hostsFile));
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
                    Log.e(TAG, result.toString() + "\n" + Log.getStackTraceString((Throwable) result));
                    Toast.makeText(ActivityHostsManage.this, result.toString(), Toast.LENGTH_LONG).show();
                    return;
                }
                lines.clear();
                @SuppressWarnings("unchecked")
                List<String> loaded = (List<String>) result;
                lines.addAll(loaded);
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
            if (words.length == 2) {
                String domain = words[1].trim();
                String qname = HostsFile.normalize(domain);
                if (qname.length() > 0)
                    entries.add(new HostEntry(words[0].trim(), domain, qname, index));
            }
        }
        updateCounts(HostsStats.snapshot());
        applyFilter();
    }

    private boolean updateCounts(Map<String, HostsStats.Stat> snapshot) {
        boolean changed = false;
        for (HostEntry entry : entries) {
            HostsStats.Stat stat = snapshot.get(entry.qname);
            long blocked = (stat == null ? 0 : stat.blocked);
            long last = (stat == null ? 0 : stat.last);
            if (entry.blocked != blocked || entry.last != last) {
                entry.blocked = blocked;
                entry.last = last;
                changed = true;
            }
        }
        return changed;
    }

    private void refreshCounts() {
        if (updateCounts(HostsStats.snapshot()))
            applyFilter();
    }

    private void applyFilter() {
        visible.clear();
        String find = (query == null ? "" : query.trim().toLowerCase(Locale.ROOT));
        for (HostEntry entry : entries)
            if (find.length() == 0 ||
                    entry.qname.contains(find) ||
                    entry.ip.toLowerCase(Locale.ROOT).contains(find))
                visible.add(entry);

        Collections.sort(visible, new Comparator<HostEntry>() {
            @Override
            public int compare(HostEntry a, HostEntry b) {
                int c = 0;
                if (sortMode == SORT_COUNT_DESC)
                    c = (a.blocked < b.blocked ? 1 : (a.blocked > b.blocked ? -1 : 0));
                else if (sortMode == SORT_COUNT_ASC)
                    c = (a.blocked < b.blocked ? -1 : (a.blocked > b.blocked ? 1 : 0));
                else if (sortMode == SORT_DOMAIN)
                    c = a.domain.compareToIgnoreCase(b.domain);
                else if (sortMode == SORT_FILE)
                    c = (a.lineIndex < b.lineIndex ? -1 : (a.lineIndex > b.lineIndex ? 1 : 0));

                if (c == 0 && sortMode != SORT_DOMAIN && sortMode != SORT_FILE)
                    c = a.domain.compareToIgnoreCase(b.domain);
                if (c == 0)
                    c = (a.lineIndex < b.lineIndex ? -1 : (a.lineIndex > b.lineIndex ? 1 : 0));
                return c;
            }
        });

        adapter.notifyDataSetChanged();
        updateSummary();

        if (tvEmpty != null) {
            if (visible.isEmpty()) {
                tvEmpty.setText(entries.isEmpty() ? R.string.hosts_empty : R.string.hosts_no_match);
                tvEmpty.setVisibility(View.VISIBLE);
            } else
                tvEmpty.setVisibility(View.GONE);
        }
    }

    private void updateSummary() {
        if (tvSummary == null)
            return;
        Set<String> seen = new HashSet<>();
        long total = 0;
        for (HostEntry entry : entries)
            if (seen.add(entry.qname))
                total += entry.blocked;
        tvSummary.setText(getString(R.string.hosts_manage_summary, entries.size(), total));
    }

    private void updateStatus() {
        if (tvStatus == null)
            return;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        boolean enabled = prefs.getBoolean("filter", false) && prefs.getBoolean("use_hosts", false);
        tvStatus.setVisibility(!enabled ? View.VISIBLE : View.GONE);
    }

    private void saveLines(final List<String> newLines, final String forgetDomain) {
        new AsyncTask<Void, Void, Throwable>() {
            @Override
            protected Throwable doInBackground(Void... args) {
                try {
                    synchronized (HostsFile.LOCK) {
                        HostsFile.write(hostsFile, joinLines(newLines));
                    }
                    if (forgetDomain != null)
                        HostsStats.forgetDomain(ActivityHostsManage.this, forgetDomain);
                    return null;
                } catch (Throwable ex) {
                    return ex;
                }
            }

            @Override
            protected void onPostExecute(Throwable ex) {
                if (isFinishing() || isDestroyed())
                    return;
                if (ex != null) {
                    Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                    Toast.makeText(ActivityHostsManage.this, ex.toString(), Toast.LENGTH_LONG).show();
                    loadHosts();
                    return;
                }
                lines.clear();
                lines.addAll(newLines);
                rebuildEntries();
                ServiceSinkhole.reload("hosts edit", ActivityHostsManage.this, false);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private static List<String> splitLines(String content) {
        List<String> result = new ArrayList<>();
        if (content == null || content.length() == 0)
            return result;
        int start = 0;
        for (int i = 0; i < content.length(); i++) {
            if (content.charAt(i) == '\n') {
                int end = i;
                if (end > start && content.charAt(end - 1) == '\r')
                    end--;
                result.add(content.substring(start, end));
                start = i + 1;
            }
        }
        if (start < content.length()) {
            int end = content.length();
            if (end > start && content.charAt(end - 1) == '\r')
                end--;
            result.add(content.substring(start, end));
        }
        return result;
    }

    private static String joinLines(List<String> lines) {
        if (lines.isEmpty())
            return "";
        StringBuilder sb = new StringBuilder();
        for (String line : lines)
            sb.append(line).append('\n');
        return sb.toString();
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
                String domain = HostsFile.normalize(etDomain.getText().toString());

                if (!isValidIp(ip)) {
                    etIp.setError(getString(R.string.hosts_invalid_ip));
                    return;
                }
                if (!isValidDomain(domain)) {
                    etDomain.setError(getString(R.string.hosts_invalid_domain));
                    return;
                }
                for (HostEntry existing : entries)
                    if (existing != entry && existing.qname.equals(domain)) {
                        etDomain.setError(getString(R.string.hosts_duplicate));
                        return;
                    }

                dialog.dismiss();

                List<String> newLines = new ArrayList<>(lines);
                String forget = null;
                if (entry == null)
                    newLines.add(ip + " " + domain);
                else if (entry.lineIndex >= 0 && entry.lineIndex < newLines.size()) {
                    newLines.set(entry.lineIndex, ip + " " + domain);
                    if (!entry.qname.equals(domain))
                        forget = entry.qname;
                } else {
                    Toast.makeText(ActivityHostsManage.this, R.string.hosts_invalid_domain, Toast.LENGTH_SHORT).show();
                    loadHosts();
                    return;
                }
                saveLines(newLines, forget);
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
                saveLines(newLines, entry.qname);
            }
        });
    }

    private void clearStats() {
        new AsyncTask<Void, Void, Void>() {
            @Override
            protected Void doInBackground(Void... args) {
                HostsStats.resetAll(ActivityHostsManage.this);
                return null;
            }

            @Override
            protected void onPostExecute(Void result) {
                if (isFinishing() || isDestroyed())
                    return;
                Toast.makeText(ActivityHostsManage.this, R.string.msg_stats_cleared, Toast.LENGTH_SHORT).show();
                refreshCounts();
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    private int sortLabel(int mode) {
        switch (mode) {
            case SORT_COUNT_ASC:
                return R.string.hosts_sort_count_asc;
            case SORT_DOMAIN:
                return R.string.hosts_sort_domain;
            case SORT_FILE:
                return R.string.hosts_sort_file;
            case SORT_COUNT_DESC:
            default:
                return R.string.hosts_sort_count_desc;
        }
    }

    private void showSortDialog() {
        final String[] options = new String[]{
                getString(R.string.hosts_sort_count_desc),
                getString(R.string.hosts_sort_count_asc),
                getString(R.string.hosts_sort_domain),
                getString(R.string.hosts_sort_file)
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.hosts_sort)
                .setSingleChoiceItems(options, sortMode, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        sortMode = which;
                        PreferenceManager.getDefaultSharedPreferences(ActivityHostsManage.this)
                                .edit().putInt(PREF_SORT, sortMode).apply();
                        dialog.dismiss();
                        invalidateOptionsMenu();
                        applyFilter();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        MenuInflater inflater = getMenuInflater();
        inflater.inflate(R.menu.hosts_manage, menu);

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
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem menuSort = menu.findItem(R.id.menu_hosts_sort);
        if (menuSort != null)
            menuSort.setTitle(getString(R.string.hosts_sort) + ": " + getString(sortLabel(sortMode)));
        return super.onPrepareOptionsMenu(menu);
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

            case R.id.menu_hosts_sort:
                showSortDialog();
                return true;

            case R.id.menu_hosts_edit_raw:
                startActivity(new Intent(ActivityHostsManage.this, ActivityHosts.class));
                return true;

            case R.id.menu_hosts_clear_stats:
                Util.areYouSure(this, R.string.msg_clear_stats, new Util.DoubtListener() {
                    @Override
                    public void onSure() {
                        clearStats();
                    }
                });
                return true;

            default:
                return super.onOptionsItemSelected(item);
        }
    }

    private static class HostEntry {
        private final String ip;
        private final String domain;
        private final String qname;
        private final int lineIndex;
        private long blocked;
        private long last;

        private HostEntry(String ip, String domain, String qname, int lineIndex) {
            this.ip = ip;
            this.domain = domain;
            this.qname = qname;
            this.lineIndex = lineIndex;
        }
    }

    private class HostsAdapter extends RecyclerView.Adapter<HostsAdapter.Holder> {
        private class Holder extends RecyclerView.ViewHolder {
            private final TextView tvDomain;
            private final TextView tvIp;
            private final TextView tvCount;
            private final ImageView ivDelete;

            private Holder(View view) {
                super(view);
                tvDomain = view.findViewById(R.id.tvHostDomain);
                tvIp = view.findViewById(R.id.tvHostIp);
                tvCount = view.findViewById(R.id.tvHostCount);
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
                tvCount.setText(getString(R.string.hosts_hits, entry.blocked));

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
