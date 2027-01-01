package com.meet.redgreen.features.sandbox;

import com.meet.redgreen.error.AppException;

import java.util.Map;
import java.util.regex.Pattern;

public class RuntimeCatalog {
    private static final Map<String, String> BUILTINS = Map.ofEntries(
            Map.entry("swift:6.1", "swift@sha256:2f011429ef0f255f22fab7f0860c613a669b7d770ac69d2477c8d76df724288e"),
            Map.entry("r:4.5", "r-base@sha256:fa1972f31def171b83e0911e947ab8b57db143f0fc8a67af4c0d5ac329041646"),
            Map.entry("java:25", "eclipse-temurin@sha256:589ff4cc3f71aab462e7048a47a0d10edf57fbccde3fceea2281e610bf5880b4"),
            Map.entry("java:21", "eclipse-temurin@sha256:94b1944cddd1829ecf6adec6f7b0dd9eb8727320d91309cf053ee9429baf5630"),
            Map.entry("java:17", "eclipse-temurin@sha256:e1023fefc4dc08fe5d48911edd23a43534c131cd06565857761a6485c59066c4"),
            Map.entry("maven:3.9", "maven@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320"),
            Map.entry("gradle:9", "gradle@sha256:19299915aea1616dbc8d366516f60ca5f7c0d6f150b36146c9ba00bb801e2ed2"),
            Map.entry("node:24", "node@sha256:94e2ee3f505eff24c7ce2b866a6df9285f9652c42c9beefd1070ec3effc13e1f"),
            Map.entry("node:22", "node@sha256:9e8b1147e80ab337b0f2f41bfac690fea276ca07260da6131096cee403152d63"),
            Map.entry("python:3.14", "python@sha256:e49d39abd1c4bea92dcd5ef3fc2d7af4428bddae392507ab0e9fcca47dbe50d4"),
            Map.entry("python:3.13", "python@sha256:13fd93ea124518ab0c504b2eabd13e11d22706a958c82c0091b0399f22c2f82f"),
            Map.entry("python:3.12", "python@sha256:1881c05f01b230414fa4b1fc23f0ac4890a34d1ebdfddbf8e06324dc0bf02ff3"),
            Map.entry("go:1.26", "golang@sha256:d82c8c8dab5c865232fec0667bc1d1e7796800739ec1cac0c9ba88dd744adeb0"),
            Map.entry("go:1.25", "golang@sha256:3b4a11519ad929d1e1d261a12cff056f0c85b735253d7d861346b9c6f8b36437"),
            Map.entry("rust:1", "rust@sha256:2c873f08f668851095c2df73442a1a3097ba696d5a3ad46b05b52b69cf6b2e19"),
            Map.entry("ruby:3.4", "ruby@sha256:be3c89fc9dc7303d785963dee26b0ce14a871bd5e935b97574e7c28e0cdc69b8"),
            Map.entry("php:8.4", "php@sha256:eec8e51a94704052a2f2bee0eac0338b2b7c232428c0a6cc5f7d3374165de4bf"),
            Map.entry("dotnet:10", "mcr.microsoft.com/dotnet/sdk@sha256:20ea3ff66cb468380b277c332b64cf816a385e44179a11f43fbd9385de4b0f60"),
            Map.entry("dotnet:8", "mcr.microsoft.com/dotnet/sdk@sha256:1b955f179b02df4f0eb5fadedaa898cbe44d620a64aab52eec72c8e91d1355b5"),
            Map.entry("gcc:15", "gcc@sha256:3a120d6c620cdd4d7d7a1e431383f78b33ceba3750b181343309219504f12bab"),
            Map.entry("elixir:1.18", "elixir@sha256:655f4e816c97653eba05f9f87b66c004ea55819854d4924c86bfc5236199cb5e"),
            Map.entry("dart:3", "dart@sha256:c2fab5fa611722bc911f4efb2f9d10d2460cd9ce78c47d3a84039833ddd258ef"),
            Map.entry("bun:1", "oven/bun@sha256:5093ee12bc622d7a9bff71ead39a6f248e68d4161646ed6a208daa9464464709"),
            Map.entry("deno:2", "denoland/deno@sha256:3ea71953ff50e3ff15c377ead1a8521f624e2f43d27713675a8bed7b33f166aa"),
            Map.entry("perl:5", "perl@sha256:d68f4532bfa2c4aa1fe36f8fb5fc7d03dcfa1f35f76aa9b704c1e6df7d457577"),
            Map.entry("haskell:9", "haskell@sha256:05069d994a5fcaff20070c0fac919fafa9be9a85b0128f68845c7401346c14f3"),
            Map.entry("scala:3", "sbtscala/scala-sbt@sha256:660e294c4c6229297284e0e575ebe947ee5bea979465f15426a7278655073418"),
            Map.entry("python:3.13-slim", "python@sha256:e7eb637a371cde6969075753238611dfda78dc9eeea4b5790708ebf4f1addee7"),
            Map.entry("node:22-slim", "node@sha256:c88745c2d38bc82ba20d2bdfdb18423b1d2b8968dbcfc6dbae140044ed14b31e")
    );

    private static final Pattern IMAGE = Pattern.compile(
            "[a-z0-9][a-z0-9._-]*(?::[0-9]+)?(?:/[a-z0-9][a-z0-9._-]*)*@sha256:[0-9a-f]{64}");
    private Map<String, String> runtimes = Map.of();

    public void setRuntimes(Map<String, String> runtimes) {
        runtimes.forEach((alias, image) -> {
            if (!alias.matches("[a-z0-9][a-z0-9._-]*(:[a-z0-9._-]+)?") || !IMAGE.matcher(image).matches()) {
                throw new AppException.BadRequest("Invalid sandbox runtime alias or image digest");
            }
        });
        this.runtimes = Map.copyOf(runtimes);
    }

    String resolve(String alias) {
        String image = runtimes.getOrDefault(alias, BUILTINS.get(alias));
        if (image == null) throw new AppException.BadRequest("Unsupported runtime image");
        return image;
    }
}
