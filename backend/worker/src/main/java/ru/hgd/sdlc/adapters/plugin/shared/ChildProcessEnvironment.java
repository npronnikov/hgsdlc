package ru.hgd.sdlc.adapters.plugin.shared;

import java.io.File;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Host settings permitted before a job adds its own variables. */
public final class ChildProcessEnvironment {
    static final String SUPERVISOR_NONCE = "HGSDLC_SUPERVISOR_NONCE";
    private static final String IMAGE_PATH = "/opt/java/openjdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";

    private ChildProcessEnvironment() {}

    public static Map<String, String> base() {
        return base(System.getenv());
    }

    public static Map<String, String> base(Map<String, String> host) {
        var result = new HashMap<String, String>();
        for (String key : List.of("LANG", "LC_CTYPE", "LC_ALL", "TZ")) {
            String value = host.get(key);
            if (value != null && !value.isBlank()) result.put(key, value);
        }
        for (String key : List.of("HOME", "TMPDIR", "JAVA_HOME", "SystemRoot", "TEMP", "TMP", "USERPROFILE")) {
            copyDirectory(host, result, key);
        }
        String path = Arrays.stream(host.getOrDefault("PATH", "").split(Pattern.quote(File.pathSeparator)))
                .filter(ChildProcessEnvironment::absolute)
                .distinct()
                .collect(Collectors.joining(File.pathSeparator));
        if ("true".equals(host.get("HGSDLC_IMAGE_RUNTIME"))) {
            path = IMAGE_PATH;
        } else if (path.isEmpty()) {
            path = File.pathSeparatorChar == ';' ? "C:\\Windows\\System32" : "/usr/local/bin:/usr/bin:/bin";
        }
        result.put("PATH", path);
        return result;
    }

    public static void copyDirectory(Map<String, String> host, Map<String, String> target, String key) {
        String value = host.get(key);
        if (absolute(value)) target.put(key, value);
    }

    private static boolean absolute(String value) {
        try {
            return value != null && Path.of(value).isAbsolute();
        } catch (InvalidPathException invalid) {
            return false;
        }
    }

    public static void install(ProcessBuilder builder, Map<String, String> prepared) {
        var values = Map.copyOf(prepared);
        var target = builder.environment();
        target.clear();
        target.putAll(values);
    }
}
