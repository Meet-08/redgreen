package com.meet.redgreen.features.sandbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledIfEnvironmentVariable(named = "REDGREEN_DOCKER_TEST", matches = "true")
class DockerSmokeTest {
    @Test
    void runsPythonUnittestAndNodeTestWithSelectors(@TempDir Path checkout) throws Exception {
        Files.writeString(checkout.resolve("test_example.py"), """
                import unittest
                class Example(unittest.TestCase):
                    def test_value(self):
                        self.assertEqual(2 + 2, 4)
                """);
        Files.writeString(checkout.resolve("example's test.js"), """
                const test = require('node:test');
                test('addition', () => require('node:assert').strictEqual(2 + 2, 4));
                """);
        var sandbox = new DockerSandbox(new DockerCli());
        var parser = new AgentConfigParser(new RuntimeCatalog());
        String manifest = """
                version: 1
                runtime: {image: '%s'}
                workspace: {source_root: ., test_root: .}
                commands:
                  test: '%s'
                  test_single: '%s'
                """;
        var python = parser.parse(manifest.formatted("python:3.13-slim", "python -m unittest",
                "python -m unittest {test}"));
        var node = parser.parse(manifest.formatted("node:22-slim", "node --test", "node --test \"{test}\""));
        assertEquals(0, sandbox.test(python, checkout, "test_example.Example.test_value"));
        assertEquals(0, sandbox.test(node, checkout, "example's test.js"));
    }

    @Test
    void startsExampleDependencies(@TempDir Path checkout) throws Exception {
        Files.writeString(checkout.resolve("fixture"), "hello");
        var wrapper = checkout.resolve("gradlew");
        Files.writeString(wrapper, "#!/bin/sh\ntest -s fixture && test \"${#PASSWORD}\" = 24 && java -version\n");
        org.junit.jupiter.api.Assertions.assertTrue(wrapper.toFile().setExecutable(true));
        var config = new AgentConfigParser(new RuntimeCatalog()).parse("""
                version: 1
                runtime: {image: 'java:25'}
                workspace: {source_root: src, test_root: test}
                generators:
                  password: {type: random, length: 24}
                services:
                  db:
                    image: postgres:16
                    env:
                      POSTGRES_PASSWORD: ${{ generators.password }}
                  mail: {image: mailpit}
                  storage:
                    image: minio
                    env:
                      MINIO_ROOT_USER: testuser
                      MINIO_ROOT_PASSWORD: ${{ generators.password }}
                env:
                  PASSWORD: ${{ generators.password }}
                commands:
                  test: './gradlew test'
                  test_single: './gradlew test --tests {test}'
                """);
        assertEquals(0, new DockerSandbox(new DockerCli()).test(config, checkout, null));
    }
}
