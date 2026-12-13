package com.killflash;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class KillFlashConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("killflash.json");

    public boolean enabled = true;
    public int durationMs = 350;
    public int maxOpacityPercent = 70;
    public String colorHex = "FFFFFF";
    public boolean playersOnly = true;

    public static KillFlashConfig load() {
        if (Files.exists(CONFIG_PATH)) {
            try {
                String json = Files.readString(CONFIG_PATH);
                KillFlashConfig loaded = GSON.fromJson(json, KillFlashConfig.class);
                if (loaded != null) {
                    loaded.clamp();
                    return loaded;
                }
            } catch (Exception ignored) {
            }
        }
        KillFlashConfig cfg = new KillFlashConfig();
        cfg.save();
        return cfg;
    }

    public void save() {
        clamp();
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(this));
        } catch (IOException ignored) {
        }
    }

    public void clamp() {
        if (durationMs < 50) durationMs = 50;
        if (durationMs > 3000) durationMs = 3000;
        if (maxOpacityPercent < 5) maxOpacityPercent = 5;
        if (maxOpacityPercent > 100) maxOpacityPercent = 100;
        if (colorHex == null || !colorHex.matches("(?i)[0-9a-f]{6}")) {
            colorHex = "FFFFFF";
        } else {
            colorHex = colorHex.toUpperCase();
        }
    }

    public int getRgbInt() {
        try {
            return Integer.parseInt(colorHex, 16) & 0x00FFFFFF;
        } catch (NumberFormatException e) {
            return 0xFFFFFF;
        }
    }
}
