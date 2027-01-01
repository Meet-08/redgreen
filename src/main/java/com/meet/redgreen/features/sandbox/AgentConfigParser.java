package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.events.NodeEvent;

import java.io.StringReader;
import java.security.SecureRandom;
import java.util.*;
import java.util.regex.Pattern;

public class AgentConfigParser {
    private final RuntimeCatalog runtimes;

    public AgentConfigParser(RuntimeCatalog runtimes) {
        this.runtimes = runtimes;
    }

    static final int MAX_BYTES = 65536;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern REFERENCE = Pattern.compile("\\$\\{\\{\\s*generators\\.([a-zA-Z_][a-zA-Z_0-9]*)\\s*}}");
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

    // Parse once per run. Never propagate YAML exceptions containing source fragments.
    public AgentConfig parse(String document) {
        try {
            check(document != null && document.length() <= MAX_BYTES
                    && document.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_BYTES);
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(0);
            options.setNestingDepthLimit(12);
            var yaml = new Yaml(new SafeConstructor(options));
            for (var event : yaml.parse(new StringReader(document))) {
                if (event instanceof NodeEvent node) check(node.getAnchor() == null);
            }
            Map<String, Object> root = mapping(yaml.load(document), "version", "runtime", "workspace",
                    "generators", "services", "env", "commands", "permissions", "instructions");
            check(Integer.valueOf(1).equals(root.get("version")));
            String runtime = runtimes.resolve(string(mapping(root.get("runtime"), "image").get("image")));
            var workspace = mapping(root.get("workspace"), "source_root", "test_root");
            var generated = new HashMap<String, String>();
            var definitions = optional(root, "generators");
            check(definitions.size() <= 32);
            definitions.forEach((key, value) -> {
                check(key.matches("[a-zA-Z_][a-zA-Z_0-9]*"));
                generated.put(key, generate(value));
            });
            var services = new HashMap<String, AgentConfig.Service>();
            var declarations = optional(root, "services");
            check(declarations.size() <= 6);
            declarations.forEach((name, value) -> {
                check(name.matches("[a-z][a-z0-9-]{0,61}[a-z0-9]|[a-z]") && !name.equals("localhost"));
                var service = mapping(value, "image", "env");
                var alias = string(service.get("image"));
                var env = environment(service, generated, alias);
                check(env.keySet().containsAll(SandboxCatalog.service(alias).required()));
                services.put(name, new AgentConfig.Service(alias, env));
            });
            var commands = new HashMap<String, String>();
            mapping(root.get("commands"), "setup", "build", "test", "test_single")
                    .forEach((name, value) -> commands.put(name, string(value)));
            var permissions = optional(root, "permissions");
            check(permissions.isEmpty() || permissions.equals(Map.of("write", false)));
            String instructions = root.containsKey("instructions") ? string(root.get("instructions")) : "";
            check(instructions.length() <= 4096);
            return new AgentConfig(runtime, path(workspace.get("source_root")), path(workspace.get("test_root")),
                    Map.copyOf(services), environment(root, generated, null), ManifestPolicy.commands(commands),
                    Map.copyOf(permissions), instructions);
        } catch (AppException.BadRequest ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new AppException.BadRequest("Invalid red-green.agent.yml");
        }
    }

    private static Map<String, String> environment(Map<String, Object> parent, Map<String, String> generated, String service) {
        var env = new HashMap<String, String>();
        var entries = optional(parent, "env");
        check(entries.size() <= 64);
        entries.forEach((key, value) -> {
            check(key.matches("[a-zA-Z_][a-zA-Z_0-9]{0,127}"));
            ManifestPolicy.environment(service, key, string(value));
            String resolved = REFERENCE.matcher(string(value)).replaceAll(match -> {
                var secret = generated.get(match.group(1));
                check(secret != null);
                return secret;
            });
            check(!resolved.contains("${{") && !resolved.contains("\n") && !resolved.contains("\r")
                    && resolved.length() <= 8192 && resolved.chars().noneMatch(Character::isISOControl));
            env.put(key, resolved);
        });
        return Map.copyOf(env);
    }

    private static String generate(Object definition) {
        var spec = mapping(definition, "type", "length", "bytes");
        boolean random = "random".equals(spec.get("type"));
        check(spec.size() == 2 && (random || "base64".equals(spec.get("type"))));
        int size = (Integer) spec.get(random ? "length" : "bytes");
        check(size >= 16 && size <= 1024);
        if (random) {
            var result = new StringBuilder(size);
            for (int i = 0; i < size; i++) result.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            return result.toString();
        }
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String path(Object value) {
        String path = string(value);
        check(path.equals(".") || path.matches("[a-zA-Z0-9_.-]+(/[a-zA-Z0-9_.-]+)*"));
        check(path.length() <= 512);
        if (!path.equals(".")) {
            for (String part : path.split("/")) {
                check(!Set.of(".", "..", ".git", ".github", ".docker-data", ".env").contains(part.toLowerCase(Locale.ROOT)));
            }
        }
        return path;
    }

    private static String string(Object value) {
        check(value instanceof String s && !s.isBlank() && !s.contains("\0"));
        return (String) value;
    }

    private static Map<String, Object> optional(Map<String, Object> parent, String field) {
        return mapping(parent.getOrDefault(field, Map.of()));
    }

    private static Map<String, Object> mapping(Object value, String... fields) {
        var result = new HashMap<String, Object>();
        ((Map<?, ?>) value).forEach((key, item) -> {
            String name = string(key);
            check(fields.length == 0 || Arrays.asList(fields).contains(name));
            result.put(name, item);
        });
        return result;
    }

    private static void check(boolean valid) {
        if (!valid) throw new AppException.BadRequest("Invalid red-green.agent.yml");
    }
}
