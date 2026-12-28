package com.viprejoin.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Puts the signal script into Delta's auto execute folder. */
final class ScriptInstaller {
    static final String NAME = "VipRejoin";

    private ScriptInstaller() {}

    /** Returns the folders it was saved in. Empty means Delta's folder wasn't found. */
    static List<File> install(File storage, String robloxApp, String script) throws IOException {
        List<File> saved = new ArrayList<>();
        for (File folder : findFolders(storage, robloxApp)) {
            for (String ending : endings(folder)) write(new File(folder, NAME + ending), script);
            saved.add(folder);
        }
        return saved;
    }

    private static Set<File> findFolders(File storage, String robloxApp) throws IOException {
        Set<File> found = new LinkedHashSet<>();
        File appFiles = new File(storage, "Android/data/" + robloxApp + "/files");
        for (File root : new File[]{new File(storage, "Delta"), appFiles}) search(root, 4, found);
        if (found.isEmpty()) {
            File delta = new File(storage, "Delta");
            File folder = new File(delta, "Autoexecute");
            if (delta.isDirectory() && folder.mkdirs()) found.add(folder); // Delta is there, just not this folder yet
        }
        return found;
    }

    private static void search(File folder, int depth, Set<File> found) throws IOException {
        File[] children = folder.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (!child.isDirectory()) continue;
            String name = child.getName().toLowerCase(Locale.US).replaceAll("[^a-z]", "");
            if (name.equals("autoexecute") || name.equals("autoexec")) found.add(child.getCanonicalFile());
            else if (depth > 1) search(child, depth - 1, found);
        }
    }

    /** Uses the same file ending as your other scripts. If there are none, saves both kinds;
     *  the script itself makes sure only one copy keeps running. */
    private static List<String> endings(File folder) {
        int lua = 0, txt = 0;
        for (File place : new File[]{folder, new File(folder.getParentFile(), "Scripts")}) {
            String[] names = place.list();
            if (names == null) continue;
            for (String name : names) {
                if (name.startsWith(NAME + ".")) continue;
                if (name.toLowerCase(Locale.US).endsWith(".lua")) lua++;
                if (name.toLowerCase(Locale.US).endsWith(".txt")) txt++;
            }
        }
        List<String> out = new ArrayList<>();
        if (lua > 0 || txt == 0) out.add(".lua");
        if (txt > 0 || lua == 0) out.add(".txt");
        return out;
    }

    private static void write(File file, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) { out.write(text.getBytes("UTF-8")); }
    }
}
