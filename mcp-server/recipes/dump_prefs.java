// dump_prefs.java — load with dx_load recipes/dump_prefs.java
// Dumps all SharedPreferences for the current process (keys + value sizes).

android.content.Context c = ctx;
StringBuilder sb = new StringBuilder();
java.io.File prefsDir = new java.io.File(c.getApplicationInfo().dataDir + "/shared_prefs");
sb.append("app=").append(c.getPackageName()).append("\n");
sb.append("prefsDir=").append(prefsDir).append(" exists=").append(prefsDir.exists()).append("\n\n");

java.io.File[] files = prefsDir.listFiles();
if (files == null || files.length == 0) {
    return sb.append("(no shared_prefs files)").toString();
}

for (java.io.File f : files) {
    String name = f.getName();
    if (!name.endsWith(".xml")) continue;
    String prefsName = name.substring(0, name.length() - 4);
    android.content.SharedPreferences p = c.getSharedPreferences(prefsName, 0);
    java.util.Map<String, ?> all = p.getAll();
    sb.append("=== ").append(prefsName).append(" (").append(all.size()).append(" entries, ")
      .append(f.length()).append(" bytes) ===\n");
    for (java.util.Map.Entry<String, ?> e : all.entrySet()) {
        Object v = e.getValue();
        String preview;
        if (v == null) {
            preview = "null";
        } else {
            String s = v.toString();
            preview = s.length() > 120 ? (s.substring(0, 120) + "…") : s;
        }
        sb.append("  ").append(e.getKey()).append(" (")
          .append(v == null ? "null" : v.getClass().getSimpleName())
          .append(") = ").append(preview).append("\n");
    }
    sb.append("\n");
}
return sb.toString();
