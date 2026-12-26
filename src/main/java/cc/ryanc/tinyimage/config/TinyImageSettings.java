package cc.ryanc.tinyimage.config;

import lombok.Data;

@Data
public class TinyImageSettings {

    private String provider = "tinypng";

    private String apiKeySecretName;

    private boolean autoCompress = true;

    private int maxConcurrency = 2;

    public static TinyImageSettings failClosedDefaults() {
        var settings = new TinyImageSettings();
        settings.setAutoCompress(false);
        settings.setMaxConcurrency(2);
        return settings;
    }
}
