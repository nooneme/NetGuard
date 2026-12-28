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
import android.util.Log;

import java.util.HashMap;
import java.util.Map;

class HostsStats {
    private static final String TAG = "NetGuard.HostsStats";
    private static final String TEST_DOMAIN = "test.netguard.me";

    private static final Object LOCK = new Object();
    private static final Object WRITE_LOCK = new Object();
    private static final Map<String, Stat> totals = new HashMap<>();
    private static final Map<String, Stat> pending = new HashMap<>();
    private static boolean loaded = false;

    static class Stat {
        long blocked;
        long last;

        Stat(long blocked, long last) {
            this.blocked = blocked;
            this.last = last;
        }
    }

    static void load(Context context) {
        synchronized (LOCK) {
            if (loaded)
                return;
            try {
                Map<String, long[]> stored = DatabaseHelper.getInstance(context.getApplicationContext()).getHostsStats();
                for (Map.Entry<String, long[]> entry : stored.entrySet()) {
                    String qname = HostsFile.normalize(entry.getKey());
                    if (qname.length() == 0 || TEST_DOMAIN.equals(qname))
                        continue;
                    merge(totals, qname, entry.getValue()[0], entry.getValue()[1]);
                }
                loaded = true;
            } catch (Throwable ex) {
                Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
            }
        }
    }

    // Called from the native tunnel thread, only on an actual block
    static void recordBlocked(String qname) {
        if (qname == null || qname.length() == 0 || TEST_DOMAIN.equals(qname))
            return;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            merge(totals, qname, 1, now);
            merge(pending, qname, 1, now);
        }
    }

    static Map<String, Stat> snapshot() {
        synchronized (LOCK) {
            Map<String, Stat> copy = new HashMap<>();
            for (Map.Entry<String, Stat> entry : totals.entrySet())
                copy.put(entry.getKey(), new Stat(entry.getValue().blocked, entry.getValue().last));
            return copy;
        }
    }

    static void flush(Context context) {
        synchronized (WRITE_LOCK) {
            load(context);
            Map<String, long[]> batch = new HashMap<>();
            synchronized (LOCK) {
                if (pending.isEmpty())
                    return;
                for (Map.Entry<String, Stat> entry : pending.entrySet())
                    batch.put(entry.getKey(), new long[]{entry.getValue().blocked, entry.getValue().last});
                pending.clear();
            }

            try {
                DatabaseHelper.getInstance(context.getApplicationContext()).addHostsStats(batch);
            } catch (Throwable ex) {
                Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                synchronized (LOCK) {
                    for (Map.Entry<String, long[]> entry : batch.entrySet())
                        merge(pending, entry.getKey(), entry.getValue()[0], entry.getValue()[1]);
                }
            }
        }
    }

    static void resetAll(Context context) {
        synchronized (WRITE_LOCK) {
            synchronized (LOCK) {
                totals.clear();
                pending.clear();
            }
            try {
                DatabaseHelper.getInstance(context.getApplicationContext()).clearHostsStats();
            } catch (Throwable ex) {
                Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
            }
        }
    }

    static void forgetDomain(Context context, String domain) {
        String qname = HostsFile.normalize(domain);
        if (qname.length() == 0)
            return;
        synchronized (WRITE_LOCK) {
            synchronized (LOCK) {
                totals.remove(qname);
                pending.remove(qname);
            }
            try {
                DatabaseHelper.getInstance(context.getApplicationContext()).clearHostsStat(qname);
            } catch (Throwable ex) {
                Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
            }
        }
    }

    private static void merge(Map<String, Stat> map, String qname, long add, long last) {
        if (add <= 0 && last <= 0)
            return;
        Stat stat = map.get(qname);
        if (stat == null)
            map.put(qname, new Stat(add, last));
        else {
            stat.blocked += add;
            if (last > stat.last)
                stat.last = last;
        }
    }
}
