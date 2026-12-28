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

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.util.Locale;

class HostsFile {
    private static final String TAG = "NetGuard.Hosts";
    private static final String FILE_NAME = "hosts.txt";
    private static final String BLOCK_ADDRESS = "0.0.0.0";
    static final Object LOCK = new Object();

    static File getFile(Context context) {
        return new File(context.getFilesDir(), FILE_NAME);
    }

    static boolean contains(Context context, String domain) {
        synchronized (LOCK) {
            try {
                return contains(read(getFile(context)), normalize(domain));
            } catch (IOException ex) {
                Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                return false;
            }
        }
    }

    static void add(Context context, String domain) throws IOException {
        synchronized (LOCK) {
            File file = getFile(context);
            String content = read(file);
            String name = normalize(domain);
            if (contains(content, name))
                return;
            StringBuilder sb = new StringBuilder(content);
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n')
                sb.append('\n');
            sb.append(BLOCK_ADDRESS).append(' ').append(name).append('\n');
            write(file, sb.toString());
        }
    }

    static void remove(Context context, String domain) throws IOException {
        synchronized (LOCK) {
            File file = getFile(context);
            String content = read(file);
            String name = normalize(domain);
            if (!contains(content, name))
                return;
            write(file, remove(content, name));
        }
    }

    static String normalize(String domain) {
        if (domain == null)
            return "";
        String name = domain.trim();
        while (name.endsWith("."))
            name = name.substring(0, name.length() - 1);
        return name.toLowerCase(Locale.US);
    }

    private static boolean contains(String content, String name) {
        int start = 0;
        while (start < content.length()) {
            int end = content.indexOf('\n', start);
            int lineEnd = (end < 0 ? content.length() : end);
            String line = content.substring(start, lineEnd);
            if (line.endsWith("\r"))
                line = line.substring(0, line.length() - 1);
            if (isBlockedLine(line, name))
                return true;
            if (end < 0)
                break;
            start = end + 1;
        }
        return false;
    }

    private static boolean isBlockedLine(String line, String name) {
        int hash = line.indexOf('#');
        if (hash >= 0)
            line = line.substring(0, hash);
        line = line.trim();
        if (line.length() == 0)
            return false;
        // Same format accepted by ServiceSinkhole.prepareHostsBlocked()
        String[] words = line.split("\\s+");
        return (words.length == 2 && normalize(words[1]).equals(name));
    }

    private static String remove(String content, String name) {
        StringBuilder sb = new StringBuilder();
        int start = 0;
        while (start < content.length()) {
            int end = content.indexOf('\n', start);
            int lineEnd = (end < 0 ? content.length() : end);
            String raw = content.substring(start, lineEnd);
            String line = (raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw);
            if (!isBlockedLine(line, name)) {
                sb.append(raw);
                if (end >= 0)
                    sb.append('\n');
            }
            if (end < 0)
                break;
            start = end + 1;
        }
        return sb.toString();
    }

    static String read(File file) throws IOException {
        if (!file.exists() || !file.canRead())
            return "";
        Reader reader = null;
        try {
            reader = new InputStreamReader(new FileInputStream(file), "UTF-8");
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
                } catch (IOException ignored) {
                }
        }
    }

    static void write(File file, String content) throws IOException {
        File tmp = new File(file.getParentFile(), "hosts_tmp");
        Writer writer = null;
        try {
            writer = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            writer.write(content);
            writer.close();
            writer = null;

            if (!tmp.renameTo(file)) {
                InputStream in = null;
                OutputStream out = null;
                try {
                    in = new FileInputStream(tmp);
                    out = new FileOutputStream(file);
                    byte[] buf = new byte[4096];
                    int len;
                    while ((len = in.read(buf)) > 0)
                        out.write(buf, 0, len);
                } finally {
                    if (in != null)
                        try {
                            in.close();
                        } catch (IOException ignored) {
                        }
                    if (out != null)
                        try {
                            out.close();
                        } catch (IOException ignored) {
                        }
                }
                if (!tmp.delete())
                    Log.w(TAG, "Delete temp hosts failed");
            }
        } finally {
            if (writer != null)
                try {
                    writer.close();
                } catch (IOException ignored) {
                }
        }
    }
}
