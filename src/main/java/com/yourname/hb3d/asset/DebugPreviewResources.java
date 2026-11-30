package com.yourname.hb3d.asset;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

final class DebugPreviewResources {
    private DebugPreviewResources() {
    }

    static Path directory() {
        String directory = System.getProperty("hb3d.debugPreviewResources");
        return directory != null && FabricLoader.getInstance().isDevelopmentEnvironment()
                ? Path.of(directory).toAbsolutePath().normalize()
                : null;
    }

    static InputStream open(String resource) throws IOException {
        Path directory = directory();
        if (directory == null) return null;
        Path path = directory.resolve(resource).normalize();
        return path.startsWith(directory) && Files.isRegularFile(path) ? Files.newInputStream(path) : null;
    }
}
