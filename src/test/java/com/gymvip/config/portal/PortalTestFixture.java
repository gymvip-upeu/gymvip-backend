package com.gymvip.config.portal;
import java.nio.file.*;

/** Handwritten fixture files, copied into the package layout only in the test temporary directory. */
final class PortalTestFixture {
    static Path copy(Path folder) throws Exception {
        Path source = Path.of("src/test/resources/portal-fixture");
        Files.createDirectories(folder.resolve("dist"));
        try (var files = Files.walk(source)) {
            for (Path file : files.toList()) {
                Path relative = source.relativize(file);
                Path target = relative.toString().equals("portal-manifest.json")
                    ? folder.resolve(relative) : folder.resolve("dist").resolve(relative);
                if (Files.isDirectory(file)) Files.createDirectories(target); else Files.copy(file, target);
            }
        }
        return folder;
    }
}
