package com.meet.redgreen.features.ui;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Single source of truth for UI themes.
 * <p>
 * To add a new switchable theme:
 * 1. Add a matching {@code [data-theme="<id>"]} token block in {@code static/css/themes.css}.
 * 2. Append a {@link ThemeOption} entry to {@link #ALL} below.
 * <p>
 * The head bootstrap script, theme switcher control, and localStorage persistence pick it up automatically.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class UiThemes {

    public static final String DEFAULT_THEME_ID = "snow";

    public static final List<ThemeOption> ALL = List.of(
            new ThemeOption("snow", "Snow White", "light", "#ffffff", "#18181b"),
            new ThemeOption("crimson-moon", "Crimson Moon", "dark", "#171016", "#e11d48")
    );

    public static final String ALLOWED_IDS_CSV = ALL.stream()
            .map(ThemeOption::id)
            .collect(Collectors.joining(","));

    public record ThemeOption(
            String id,
            String label,
            String colorScheme,
            String surfaceSwatch,
            String accentSwatch
    ) {
    }
}
