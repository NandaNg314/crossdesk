package cn.crossdesk.mobile;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

record AppUpdatePackage(String version, String url, long size, String sha256) {
    private static final String RELEASE_BASE =
            "https://github.com/NandaNg314/crossdesk/releases/download/v";
    private static final long MAX_BYTES = 256L * 1024 * 1024;
    private static final Pattern VERSION = Pattern.compile("[0-9]+(?:\\.[0-9]+){1,3}(?:-[0-9]+){0,2}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    static AppUpdatePackage fromManifest(byte[] data, String version) {
        try {
            JSONObject entry = new JSONObject(new String(data, StandardCharsets.UTF_8))
                    .getJSONObject("downloads").getJSONObject("android-arm64");
            String artifactVersion = entry.optString("version");
            if (artifactVersion.length() > 63 || !VERSION.matcher(artifactVersion).matches()) return null;
            String filename = "CrossDesk-Android-v" + artifactVersion + "-release-signed.apk";
            if (filename.indexOf('/') >= 0 || filename.indexOf('\\') >= 0
                    || filename.contains("..") || !filename.equals(entry.opt("filename"))) return null;
            String url = RELEASE_BASE + artifactVersion + "/" + filename;
            if (!url.equals(entry.opt("url"))) return null;
            Object value = entry.opt("size");
            if (!(value instanceof Integer || value instanceof Long)) return null;
            long size = ((Number) value).longValue();
            String hash = entry.optString("sha256");
            if (size <= 0 || size > MAX_BYTES || !SHA256.matcher(hash).matches()) return null;
            return new AppUpdatePackage(version, url, size, hash);
        } catch (JSONException error) {
            return null;
        }
    }

    boolean matchesDigest(byte[] digest) {
        byte[] expected = new byte[digest.length];
        for (int i = 0; i < expected.length; ++i) {
            expected[i] = (byte) (Character.digit(sha256.charAt(i * 2), 16) * 16
                    + Character.digit(sha256.charAt(i * 2 + 1), 16));
        }
        return java.security.MessageDigest.isEqual(expected, digest);
    }
}
