package com.gateway.llm_gateway.testutil;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Resolves shared repository-root files (docs/, deploy/, .github/, server/Dockerfile)
 * whether Maven tests execute from the monorepo root or from server/.
 */
public final class RepoPaths {

    private RepoPaths() {}

    public static Path resolve(String relativeFromRepoRoot) {
        Path direct = Path.of(relativeFromRepoRoot);
        if (Files.exists(direct)) {
            return direct;
        }
        Path parent = Path.of("..", relativeFromRepoRoot);
        if (Files.exists(parent)) {
            return parent;
        }
        return direct;
    }
}
