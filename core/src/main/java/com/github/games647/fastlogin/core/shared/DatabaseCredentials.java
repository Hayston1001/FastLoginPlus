/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

import com.zaxxer.hikari.HikariConfig;
import net.md_5.bungee.config.Configuration;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;

final class DatabaseCredentials {

    static final String SOURCE = "credentials-source";
    private static final String FILE = "credentials.yml";

    private DatabaseCredentials() {
    }

    // Refreshing a missing or malformed field could turn it into a valid template credential.
    static boolean canRefresh(Configuration config) {
        Object source = config.get(SOURCE, null);
        if (!(source instanceof String)) {
            return false;
        }
        boolean required = "config".equals(source) && !config.getString("driver").contains("sqlite");
        return canRefreshField(config, "username", required) && canRefreshField(config, "password", required);
    }

    private static boolean canRefreshField(Configuration config, String key, boolean required) {
        return config.get(key, null) instanceof String || (!required && !config.getKeys().contains(key));
    }

    static void apply(Configuration config, Path folder, HikariConfig pool) {
        apply(config, folder, pool, System::getenv);
    }

    static void apply(Configuration config, Path folder, HikariConfig pool, Function<String, String> environment) {
        Object source = config.get(SOURCE, null);
        if ("config".equals(source)) {
            setPair(pool, "config.yml", config.get("username", null), config.get("password", null));
        } else if ("file".equals(source)) {
            Map<?, ?> values = readFile(folder.resolve(FILE));
            setPair(pool, FILE, values.get("username"), values.get("password"));
        } else if ("env".equals(source)) {
            String username = readVariable(environment, "FLP_DB_USERNAME", false);
            String password = readVariable(environment, "FLP_DB_PASSWORD", true);
            pool.setUsername(username);
            pool.setPassword(password);
        } else {
            throw new IllegalArgumentException("Invalid credentials-source in config.yml: "
                    + "use 'config', 'file' or 'env'.");
        }
    }

    private static String readVariable(Function<String, String> environment, String name, boolean allowEmpty) {
        String value;
        try {
            value = environment.apply(name);
        } catch (SecurityException denied) {
            throw new IllegalArgumentException("Cannot access environment variable " + name + ".");
        }
        if (value == null || (!allowEmpty && value.isEmpty())) {
            throw new IllegalArgumentException("Missing or invalid environment variable " + name + ".");
        }
        return value;
    }

    private static Map<?, ?> readFile(Path path) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        try (Reader reader = Files.newBufferedReader(path)) {
            DumperOptions dump = new DumperOptions();
            Yaml yaml = new Yaml(new SafeConstructor(options), new Representer(dump), dump, options);
            Object data = yaml.load(reader);
            if (data instanceof Map) {
                return (Map<?, ?>) data;
            }
        } catch (IOException | RuntimeException ignored) {
            // YAML exceptions may include the complete password line.
            throw new IllegalArgumentException("Cannot read credentials.yml. Check file permissions and YAML syntax.");
        }
        throw new IllegalArgumentException("Expected username and password in credentials.yml.");
    }

    private static void setPair(HikariConfig pool, String file, Object username, Object password) {
        if (!(username instanceof String) || ((String) username).isEmpty()) {
            throw new IllegalArgumentException("Missing or invalid username in " + file + ". Use a nonempty string.");
        }
        if (!(password instanceof String)) {
            throw new IllegalArgumentException("Missing or invalid password in " + file + ". Use a quoted string.");
        }
        pool.setUsername((String) username);
        pool.setPassword((String) password);
    }
}
