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

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.graphics.drawable.DrawableCompat;
import androidx.core.view.ViewCompat;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.RecyclerView;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AdapterLog extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    private static String TAG = "NetGuard.Log";

    private static final int TYPE_LOG = 0;
    private static final int TYPE_GROUP = 1;

    public interface Listener {
        void onLogClicked(int rawPosition);

        void onGroupClicked(int uid);
    }

    private final Context context;
    private final Listener listener;
    private final Set<Integer> expanded = new HashSet<>();
    private final List<Row> rows = new ArrayList<>();

    private boolean resolve;
    private boolean organization;
    private boolean grouped;
    private Cursor rawCursor;

    private int colorOn;
    private int colorOff;
    private int iconSize;
    private InetAddress dns1 = null;
    private InetAddress dns2 = null;
    private InetAddress vpn4 = null;
    private InetAddress vpn6 = null;

    public AdapterLog(Context context, Cursor cursor, boolean resolve, boolean organization, boolean grouped, Listener listener) {
        this.context = context;
        this.resolve = resolve;
        this.organization = organization;
        this.grouped = grouped;
        this.listener = listener;

        TypedValue tv = new TypedValue();
        context.getTheme().resolveAttribute(R.attr.colorOn, tv, true);
        colorOn = tv.data;
        context.getTheme().resolveAttribute(R.attr.colorOff, tv, true);
        colorOff = tv.data;

        iconSize = Util.dips2pixels(24, context);

        try {
            List<InetAddress> lstDns = ServiceSinkhole.getDns(context);
            dns1 = (lstDns.size() > 0 ? lstDns.get(0) : null);
            dns2 = (lstDns.size() > 1 ? lstDns.get(1) : null);
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
            String v4 = prefs.getString("vpn4", "10.1.10.1");
            String v6 = prefs.getString("vpn6", "fd00:1:fd00:1:fd00:1:fd00:1");
            vpn4 = InetAddress.getByName(Util.isNumericAddress(v4) ? v4 : "10.1.10.1");
            vpn6 = InetAddress.getByName(Util.isNumericAddress(v6) ? v6 : "fd00:1:fd00:1:fd00:1:fd00:1");
        } catch (UnknownHostException ex) {
            Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
        }

        setHasStableIds(true);
        this.rawCursor = cursor;
        rebuildRows();
    }

    public void setResolve(boolean resolve) {
        this.resolve = resolve;
        notifyDataSetChanged();
    }

    public void setOrganization(boolean organization) {
        this.organization = organization;
        notifyDataSetChanged();
    }

    public void setGrouped(boolean grouped) {
        if (this.grouped == grouped)
            return;
        this.grouped = grouped;
        expanded.clear();
        rebuildRows();
        notifyDataSetChanged();
    }

    public void setRawCursor(Cursor cursor) {
        Cursor old = this.rawCursor;
        this.rawCursor = cursor;
        if (old != null && old != cursor)
            old.close();
        rebuildRows();
        notifyDataSetChanged();
    }

    public Cursor getRawCursor() {
        return rawCursor;
    }

    public void toggleGroup(int uid) {
        if (rawCursor == null)
            return;

        int headerPosition = findGroupPosition(uid);
        int oldChildren = 0;
        if (headerPosition >= 0)
            for (int pos = headerPosition + 1; pos < rows.size() && !rows.get(pos).isGroup(); pos++)
                oldChildren++;

        boolean expand = !expanded.contains(uid);
        if (expand)
            expanded.add(uid);
        else
            expanded.remove(uid);

        rebuildRows();

        int newHeader = findGroupPosition(uid);
        if (headerPosition < 0 || newHeader < 0) {
            notifyDataSetChanged();
            return;
        }

        int newChildren = 0;
        for (int pos = newHeader + 1; pos < rows.size() && !rows.get(pos).isGroup(); pos++)
            newChildren++;

        if (expand && newChildren > 0)
            notifyItemRangeInserted(newHeader + 1, newChildren);
        else if (!expand && oldChildren > 0)
            notifyItemRangeRemoved(headerPosition + 1, oldChildren);
        else
            notifyDataSetChanged();
    }

    private int findGroupPosition(int uid) {
        for (int pos = 0; pos < rows.size(); pos++) {
            Row row = rows.get(pos);
            if (row.isGroup() && row.group.uid == uid)
                return pos;
        }
        return -1;
    }

    private void rebuildRows() {
        rows.clear();
        if (rawCursor == null)
            return;

        if (!grouped) {
            int count = rawCursor.getCount();
            for (int pos = 0; pos < count; pos++)
                rows.add(new Row(pos));
            return;
        }

        int uidIndex = rawCursor.getColumnIndex("uid");
        int allowedIndex = rawCursor.getColumnIndex("allowed");
        int timeIndex = rawCursor.getColumnIndex("time");

        Map<Integer, Group> groups = new LinkedHashMap<>();
        int count = rawCursor.getCount();
        for (int pos = 0; pos < count; pos++) {
            if (!rawCursor.moveToPosition(pos))
                continue;

            int uid = (uidIndex < 0 || rawCursor.isNull(uidIndex) ? -1 : rawCursor.getInt(uidIndex));
            long time = (timeIndex < 0 || rawCursor.isNull(timeIndex) ? 0 : rawCursor.getLong(timeIndex));
            int allowed = (allowedIndex < 0 || rawCursor.isNull(allowedIndex) ? -1 : rawCursor.getInt(allowedIndex));

            Group group = groups.get(uid);
            if (group == null) {
                group = new Group(uid);
                groups.put(uid, group);
            }
            if (time > group.time)
                group.time = time;
            if (allowed > 0)
                group.allowed++;
            else
                group.blocked++;
            group.positions.add(pos);
        }

        List<Group> list = new ArrayList<>(groups.values());
        Collections.sort(list, new Comparator<Group>() {
            @Override
            public int compare(Group lhs, Group rhs) {
                int compared = Long.compare(rhs.time, lhs.time);
                if (compared != 0)
                    return compared;
                return Integer.compare(lhs.uid, rhs.uid);
            }
        });

        for (Group group : list) {
            rows.add(new Row(group));
            if (expanded.contains(group.uid))
                for (int pos : group.positions)
                    rows.add(new Row(pos));
        }
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    @Override
    public int getItemViewType(int position) {
        return (rows.get(position).isGroup() ? TYPE_GROUP : TYPE_LOG);
    }

    @Override
    public long getItemId(int position) {
        Row row = rows.get(position);
        if (row.isGroup())
            return (Long.MIN_VALUE + (row.group.uid & 0xFFFFFFFFL));
        if (rawCursor != null && rawCursor.moveToPosition(row.rawPosition)) {
            int colId = rawCursor.getColumnIndex("_id");
            if (colId >= 0)
                return rawCursor.getLong(colId);
        }
        return position;
    }

    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(context);
        if (viewType == TYPE_GROUP) {
            View view = inflater.inflate(R.layout.log_group, parent, false);
            return new GroupViewHolder(view);
        } else {
            View view = inflater.inflate(R.layout.log, parent, false);
            return new LogViewHolder(view);
        }
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        Row row = rows.get(position);
        if (row.isGroup()) {
            bindGroup((GroupViewHolder) holder, row.group);
        } else {
            final int rawPosition = row.rawPosition;
            LogViewHolder logHolder = (LogViewHolder) holder;
            bindLog(logHolder, rawPosition);
            logHolder.itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (listener != null)
                        listener.onLogClicked(rawPosition);
                }
            });
        }
    }

    private void bindGroup(GroupViewHolder holder, final Group group) {
        final Context context = holder.itemView.getContext();

        holder.tvTime.setText(new SimpleDateFormat("HH:mm:ss").format(group.time));

        List<String> names = Util.getApplicationNames(group.uid, context);
        if (!names.isEmpty())
            holder.tvName.setText(TextUtils.join(", ", names));
        else if (group.uid < 0)
            holder.tvName.setText(R.string.title_unknown);
        else
            holder.tvName.setText("UID " + (group.uid % 100000));

        bindIcon(holder.ivIcon, context, group.uid);

        int total = group.allowed + group.blocked;
        holder.tvSummary.setText(context.getString(R.string.msg_log_group_summary, total, group.allowed, group.blocked));

        holder.itemView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (listener != null)
                    listener.onGroupClicked(group.uid);
            }
        });
    }

    private void bindLog(final LogViewHolder holder, int rawPosition) {
        if (rawCursor == null || !rawCursor.moveToPosition(rawPosition))
            return;

        final Context context = holder.itemView.getContext();
        Cursor cursor = rawCursor;

        int colTime = cursor.getColumnIndex("time");
        int colVersion = cursor.getColumnIndex("version");
        int colProtocol = cursor.getColumnIndex("protocol");
        int colFlags = cursor.getColumnIndex("flags");
        int colSAddr = cursor.getColumnIndex("saddr");
        int colSPort = cursor.getColumnIndex("sport");
        int colDAddr = cursor.getColumnIndex("daddr");
        int colDPort = cursor.getColumnIndex("dport");
        int colDName = cursor.getColumnIndex("dname");
        int colUid = cursor.getColumnIndex("uid");
        int colData = cursor.getColumnIndex("data");
        int colAllowed = cursor.getColumnIndex("allowed");
        int colConnection = cursor.getColumnIndex("connection");
        int colInteractive = cursor.getColumnIndex("interactive");

        // Get values
        long time = cursor.getLong(colTime);
        int version = (cursor.isNull(colVersion) ? -1 : cursor.getInt(colVersion));
        int protocol = (cursor.isNull(colProtocol) ? -1 : cursor.getInt(colProtocol));
        String flags = cursor.getString(colFlags);
        String saddr = cursor.getString(colSAddr);
        int sport = (cursor.isNull(colSPort) ? -1 : cursor.getInt(colSPort));
        String daddr = cursor.getString(colDAddr);
        int dport = (cursor.isNull(colDPort) ? -1 : cursor.getInt(colDPort));
        String dname = (cursor.isNull(colDName) ? null : cursor.getString(colDName));
        int uid = (cursor.isNull(colUid) ? -1 : cursor.getInt(colUid));
        String data = cursor.getString(colData);
        int allowed = (cursor.isNull(colAllowed) ? -1 : cursor.getInt(colAllowed));
        int connection = (cursor.isNull(colConnection) ? -1 : cursor.getInt(colConnection));
        int interactive = (cursor.isNull(colInteractive) ? -1 : cursor.getInt(colInteractive));

        // Indent detail rows when grouped
        holder.itemView.setPadding(grouped ? Util.dips2pixels(16, context) : 0, 0, 0, 0);

        // Show time
        holder.tvTime.setText(new SimpleDateFormat("HH:mm:ss").format(time));

        // Show connection type
        if (connection <= 0)
            holder.ivConnection.setImageResource(allowed > 0 ? R.drawable.host_allowed : R.drawable.host_blocked);
        else {
            if (allowed > 0)
                holder.ivConnection.setImageResource(connection == 1 ? R.drawable.wifi_on : R.drawable.other_on);
            else
                holder.ivConnection.setImageResource(connection == 1 ? R.drawable.wifi_off : R.drawable.other_off);
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            Drawable wrap = DrawableCompat.wrap(holder.ivConnection.getDrawable());
            DrawableCompat.setTint(wrap, allowed > 0 ? colorOn : colorOff);
        }

        // Show if screen on
        if (interactive <= 0)
            holder.ivInteractive.setImageDrawable(null);
        else {
            holder.ivInteractive.setImageResource(R.drawable.screen_on);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                Drawable wrap = DrawableCompat.wrap(holder.ivInteractive.getDrawable());
                DrawableCompat.setTint(wrap, colorOn);
            }
        }

        // Show protocol name
        holder.tvProtocol.setText(Util.getProtocolName(protocol, version, false));

        // Show TCP flags
        holder.tvFlags.setText(flags);
        holder.tvFlags.setVisibility(TextUtils.isEmpty(flags) ? View.GONE : View.VISIBLE);

        // Show source and destination port
        if (protocol == 6 || protocol == 17) {
            holder.tvSPort.setText(sport < 0 ? "" : getKnownPort(sport));
            holder.tvDPort.setText(dport < 0 ? "" : getKnownPort(dport));
        } else {
            holder.tvSPort.setText(sport < 0 ? "" : Integer.toString(sport));
            holder.tvDPort.setText(dport < 0 ? "" : Integer.toString(dport));
        }

        // Application icon
        bindIcon(holder.ivIcon, context, uid);

        boolean we = (android.os.Process.myUid() == uid);

        // https://android.googlesource.com/platform/system/core/+/master/include/private/android_filesystem_config.h
        int displayUid = uid % 100000; // strip off user ID
        if (displayUid == -1)
            holder.tvUid.setText("");
        else if (displayUid == 0)
            holder.tvUid.setText(context.getString(R.string.title_root));
        else if (displayUid == 9999)
            holder.tvUid.setText("-"); // nobody
        else
            holder.tvUid.setText(Integer.toString(displayUid));

        // Show source address
        holder.tvSAddr.setText(getKnownAddress(saddr));

        // Show destination address
        final TextView tvDaddr = holder.tvDAddr;
        if (!we && resolve && !isKnownAddress(daddr))
            if (dname == null) {
                tvDaddr.setText(daddr);
                new AsyncTask<String, Object, String>() {
                    @Override
                    protected void onPreExecute() {
                        ViewCompat.setHasTransientState(tvDaddr, true);
                    }

                    @Override
                    protected String doInBackground(String... args) {
                        return args[0];
                    }

                    @Override
                    protected void onPostExecute(String name) {
                        tvDaddr.setText(">" + name);
                        ViewCompat.setHasTransientState(tvDaddr, false);
                    }
                }.execute(daddr);
            } else
                tvDaddr.setText(dname);
        else
            tvDaddr.setText(getKnownAddress(daddr));

        // Show organization
        final TextView tvOrganization = holder.tvOrganization;
        tvOrganization.setVisibility(View.GONE);
        if (!we && organization) {
            if (!isKnownAddress(daddr))
                new AsyncTask<String, Object, String>() {
                    @Override
                    protected void onPreExecute() {
                        ViewCompat.setHasTransientState(tvOrganization, true);
                    }

                    @Override
                    protected String doInBackground(String... args) {
                        try {
                            return Util.getOrganization(args[0]);
                        } catch (Throwable ex) {
                            Log.w(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                            return null;
                        }
                    }

                    @Override
                    protected void onPostExecute(String organization) {
                        if (organization != null) {
                            tvOrganization.setText(organization);
                            tvOrganization.setVisibility(View.VISIBLE);
                        }
                        ViewCompat.setHasTransientState(tvOrganization, false);
                    }
                }.execute(daddr);
        }

        // Show extra data
        if (TextUtils.isEmpty(data)) {
            holder.tvData.setText("");
            holder.tvData.setVisibility(View.GONE);
        } else {
            holder.tvData.setText(data);
            holder.tvData.setVisibility(View.VISIBLE);
        }
    }

    private void bindIcon(ImageView ivIcon, Context context, int uid) {
        ApplicationInfo info = null;
        PackageManager pm = context.getPackageManager();
        String[] pkg = null;

        if (uid >= 0) {
            try {
                pkg = pm.getPackagesForUid(uid);
            } catch (SecurityException ignored) {
            }
        }

        if (pkg != null && pkg.length > 0)
            try {
                info = pm.getApplicationInfo(pkg[0], 0);
            } catch (PackageManager.NameNotFoundException ignored) {
            }

        if (info == null)
            ivIcon.setImageDrawable(null);
        else {
            if (info.icon <= 0)
                ivIcon.setImageResource(android.R.drawable.sym_def_app_icon);
            else {
                Uri uri = Uri.parse("android.resource://" + info.packageName + "/" + info.icon);
                GlideApp.with(context)
                        .load(uri)
                        .override(iconSize, iconSize)
                        .into(ivIcon);
            }
        }
    }

    private static class Row {
        private final int rawPosition;
        private final Group group;

        private Row(int rawPosition) {
            this.rawPosition = rawPosition;
            this.group = null;
        }

        private Row(Group group) {
            this.rawPosition = -1;
            this.group = group;
        }

        private boolean isGroup() {
            return group != null;
        }
    }

    private static class Group {
        private final int uid;
        private long time = 0;
        private int allowed = 0;
        private int blocked = 0;
        private final List<Integer> positions = new ArrayList<>();

        private Group(int uid) {
            this.uid = uid;
        }
    }

    private static class LogViewHolder extends RecyclerView.ViewHolder {
        private final TextView tvTime;
        private final TextView tvProtocol;
        private final TextView tvFlags;
        private final TextView tvSAddr;
        private final TextView tvSPort;
        private final TextView tvDAddr;
        private final TextView tvDPort;
        private final TextView tvOrganization;
        private final ImageView ivIcon;
        private final TextView tvUid;
        private final TextView tvData;
        private final ImageView ivConnection;
        private final ImageView ivInteractive;

        private LogViewHolder(View view) {
            super(view);
            tvTime = view.findViewById(R.id.tvTime);
            tvProtocol = view.findViewById(R.id.tvProtocol);
            tvFlags = view.findViewById(R.id.tvFlags);
            tvSAddr = view.findViewById(R.id.tvSAddr);
            tvSPort = view.findViewById(R.id.tvSPort);
            tvDAddr = view.findViewById(R.id.tvDAddr);
            tvDPort = view.findViewById(R.id.tvDPort);
            tvOrganization = view.findViewById(R.id.tvOrganization);
            ivIcon = view.findViewById(R.id.ivIcon);
            tvUid = view.findViewById(R.id.tvUid);
            tvData = view.findViewById(R.id.tvData);
            ivConnection = view.findViewById(R.id.ivConnection);
            ivInteractive = view.findViewById(R.id.ivInteractive);
        }
    }

    private static class GroupViewHolder extends RecyclerView.ViewHolder {
        private final TextView tvTime;
        private final ImageView ivIcon;
        private final TextView tvName;
        private final TextView tvSummary;

        private GroupViewHolder(View view) {
            super(view);
            tvTime = view.findViewById(R.id.tvGroupTime);
            ivIcon = view.findViewById(R.id.ivGroupIcon);
            tvName = view.findViewById(R.id.tvGroupName);
            tvSummary = view.findViewById(R.id.tvGroupSummary);
        }
    }

    public boolean isKnownAddress(String addr) {
        try {
            InetAddress a = InetAddress.getByName(addr);
            if (a.equals(dns1) || a.equals(dns2) || a.equals(vpn4) || a.equals(vpn6))
                return true;
        } catch (UnknownHostException ignored) {
        }
        return false;
    }

    private String getKnownAddress(String addr) {
        try {
            InetAddress a = InetAddress.getByName(addr);
            if (a.equals(dns1))
                return "dns1";
            if (a.equals(dns2))
                return "dns2";
            if (a.equals(vpn4) || a.equals(vpn6))
                return "vpn";
        } catch (UnknownHostException ignored) {
        }
        return addr;
    }

    private String getKnownPort(int port) {
        // https://en.wikipedia.org/wiki/List_of_TCP_and_UDP_port_numbers#Well-known_ports
        switch (port) {
            case 7:
                return "echo";
            case 25:
                return "smtp";
            case 53:
                return "dns";
            case 80:
                return "http";
            case 110:
                return "pop3";
            case 143:
                return "imap";
            case 443:
                return "https";
            case 465:
                return "smtps";
            case 993:
                return "imaps";
            case 995:
                return "pop3s";
            default:
                return Integer.toString(port);
        }
    }
}
