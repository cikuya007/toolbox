package com.cikuya.toolbox;

public class AppEntry {
    public final String name;
    public final String repo;
    public final String assetName;
    public final String packageName;
    public final int iconRes;
    public final boolean isIme;
    public final boolean isLauncher;

    public String latestTag;
    public String downloadUrl;
    public long assetSize;

    public boolean installed;
    public String installedVersion;
    public boolean busy;
    public int progress;
    public String progressText;

    public AppEntry(String name, String repo, String assetName, String packageName,
                    String defaultTag, long defaultSize, int iconRes, boolean isIme) {
        this(name, repo, assetName, packageName, defaultTag, defaultSize, iconRes, isIme, false);
    }

    public AppEntry(String name, String repo, String assetName, String packageName,
                    String defaultTag, long defaultSize, int iconRes, boolean isIme, boolean isLauncher) {
        this.name = name;
        this.repo = repo;
        this.assetName = assetName;
        this.packageName = packageName;
        this.latestTag = defaultTag;
        this.assetSize = defaultSize;
        this.downloadUrl = "https://github.com/" + repo + "/releases/latest/download/" + assetName;
        this.iconRes = iconRes;
        this.isIme = isIme;
        this.isLauncher = isLauncher;
    }

    public String getCleanLatestVersion() {
        return HttpHelper.stripV(latestTag);
    }

    public boolean hasUpdate() {
        if (!installed || installedVersion == null || latestTag == null) {
            return false;
        }
        return HttpHelper.compareVersions(latestTag, installedVersion) > 0;
    }

    public String getFormattedSize() {
        if (assetSize <= 0) return "";
        if (assetSize < 1024) return assetSize + " B";
        if (assetSize < 1024 * 1024) return (assetSize / 1024) + " KB";
        return String.format(java.util.Locale.US, "%.1f MB", assetSize / (1024.0 * 1024.0));
    }
}
