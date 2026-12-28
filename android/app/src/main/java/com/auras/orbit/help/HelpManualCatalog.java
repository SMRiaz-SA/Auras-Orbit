package com.auras.orbit.help;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Searchable, bundled Android help articles. The catalog has no network or app-state access. */
public final class HelpManualCatalog {
    private static final List<Article> ARTICLES = Collections.unmodifiableList(Arrays.asList(
            new Article("profiles_data", "Profiles and saved data", "Profiles",
                    "Profiles keep personal lists and provider choices separate on this device.",
                    new String[] {"account", "profile", "local", "device", "data", "settings"},
                    new String[] {
                            "Choose a profile before using its Home feed and personal Library.",
                            "Saved titles, watch status, and favorites are stored locally for the selected profile.",
                            "Changing devices does not automatically move local profile data."
                    },
                    new String[] {"Provider availability and app preferences are managed from Settings."},
                    "If the expected list is missing, check that the same profile is active."),
            new Article("tv_home_posters", "TV remote and Home posters", "Android TV",
                    "Open a title with Select. Hold Select to save it to a personal list.",
                    new String[] {"remote", "poster", "plus", "hold select", "save & organize",
                            "view all", "accessibility", "screen reader"},
                    new String[] {
                            "Move focus to a Home poster and press Select to open its title page.",
                            "Hold Select on an eligible poster to open Save & organize. The save icon on the poster is a visual cue; it is not a separate remote control stop.",
                            "The same controls work in the expanded View all grid. Cancel or save returns focus to the poster.",
                            "Screen readers can announce the hold-Select hint and invoke Save & organize from the poster's accessibility actions."
                    },
                    new String[] {"The TV navigation rail has Help & Manual above Settings."},
                    "If a poster does not open the save dialog, check that it is an eligible provider title and try holding Select again."),
            new Article("provider_search", "Search installed providers", "Search",
                    "Find a title in the providers enabled for the current profile.",
                    new String[] {"search", "providers", "plugin", "query", "results", "scope"},
                    new String[] {
                            "Open Search from the app navigation, enter a title, and choose the provider scope you want to search.",
                            "Only installed and enabled providers for the active profile can return results.",
                            "A provider can return no results even when the title exists elsewhere."
                    },
                    new String[] {"Search results identify the provider that supplied each title."},
                    "If search has no matches, clear the search and type a shorter title."),
            new Article("library_lists", "Library and personal lists", "Library",
                    "Review saved titles, favorites, and watch status for the active profile.",
                    new String[] {"my list", "favorite", "watching", "completed", "saved", "status"},
                    new String[] {
                            "Use Save & organize to save an eligible provider title, choose a watch status, or mark it as a favorite.",
                            "Open Library to review saved titles and lists for the current profile.",
                            "Removing a title from a list does not remove the provider or its source."
                    },
                    new String[] {"Your local lists are separate from provider catalogs."},
                    "If a title is not visible, confirm the active profile and the selected list."),
            new Article("title_episode_playback", "Title pages and episodes", "Playback",
                    "Review title details and choose an available episode or playback link.",
                    new String[] {"title", "details", "episode", "play", "links", "source"},
                    new String[] {
                            "Open a provider title from Home or Search to view the information and actions supplied by that provider.",
                            "For a series, choose an available season and episode before starting playback.",
                            "Playback links depend on the selected provider and the item it returns."
                    },
                    new String[] {"The player provides its own Back and playback controls."},
                    "If an episode has no links, return to the title page and check whether the provider offers another episode or source."),
            new Article("downloads", "Downloads and offline items", "Downloads",
                    "Review download activity and the files Orbit has saved on this device.",
                    new String[] {"download", "offline", "storage", "queue", "device"},
                    new String[] {
                            "Open Downloads to review active, waiting, and completed items.",
                            "Downloads use the storage location selected in Settings.",
                            "Keep enough free device storage for the item and temporary work files."
                    },
                    new String[] {"Provider support and available download actions can vary by item."},
                    "If a download cannot start, check the queue and available device storage."),
            new Article("navigation_accessibility", "Navigation and accessibility", "Navigation",
                    "Use the app navigation with a remote, keyboard, touch, or screen reader.",
                    new String[] {"remote", "focus", "keyboard", "screen reader", "talkback", "select"},
                    new String[] {
                            "On Android TV, use the directional controls to move focus and Select to activate the focused control.",
                            "On a phone, use the bottom navigation to open Home, Search, Library, Downloads, or Settings.",
                            "Screen readers announce focused controls and available accessibility actions."
                    },
                    new String[] {"Help & Manual is available from the TV navigation rail and the phone Settings overview."},
                    "If focus is lost within a dialog or nested page, press Back to close that surface, then reopen the page from navigation."),
            new Article("troubleshooting", "Troubleshooting provider results", "Troubleshooting",
                    "Check provider status and search scope when a title or action is unavailable.",
                    new String[] {"error", "warning", "plugin", "provider", "missing", "retry"},
                    new String[] {
                            "Open Settings and confirm the provider is installed and enabled for the active profile.",
                            "Return to Search or Home and retry after provider loading finishes.",
                            "Some titles or playback actions may not be supplied by every provider."
                    },
                    new String[] {"Orbit displays the result and status reported by each installed provider."},
                    "If the provider continues to fail, note its displayed status and try another enabled provider."),
            new Article("phone_help", "Help on phones", "Android phone",
                    "Find this manual from the Settings overview on a phone or tablet.",
                    new String[] {"phone", "settings", "tablet", "manual"},
                    new String[] {
                            "Open Settings from the bottom navigation and choose Help & Manual.",
                            "Use the search field to filter the offline help articles.",
                            "Back returns from an article to its search results, then returns to Settings."
                    },
                    new String[] {"Help & Manual is not a phone bottom-navigation destination."},
                    "If Help is not visible, open Settings and return to its overview."))
    );

    private HelpManualCatalog() { }

    public static List<Article> all() {
        return ARTICLES;
    }

    /** Matches every query word against article content, without network access. */
    public static List<Article> search(String query) {
        String normalized = normalize(query);
        if (normalized.isEmpty()) return all();
        String[] terms = normalized.split("\\s+");
        ArrayList<Article> matches = new ArrayList<>();
        for (Article article : ARTICLES) {
            boolean matchesAllTerms = true;
            for (String term : terms) {
                if (!article.searchableText.contains(term)) {
                    matchesAllTerms = false;
                    break;
                }
            }
            if (matchesAllTerms) matches.add(article);
        }
        return Collections.unmodifiableList(matches);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    public static final class Article {
        private final String id;
        private final String title;
        private final String section;
        private final String summary;
        private final List<String> keywords;
        private final List<String> steps;
        private final List<String> notes;
        private final String recovery;
        private final String searchableText;

        private Article(String id, String title, String section, String summary,
                String[] keywords, String[] steps, String[] notes, String recovery) {
            this.id = id;
            this.title = title;
            this.section = section;
            this.summary = summary;
            this.keywords = immutableCopy(keywords);
            this.steps = immutableCopy(steps);
            this.notes = immutableCopy(notes);
            this.recovery = recovery;
            StringBuilder indexed = new StringBuilder(title).append(' ').append(section)
                    .append(' ').append(summary).append(' ').append(recovery);
            append(indexed, this.keywords);
            append(indexed, this.steps);
            append(indexed, this.notes);
            searchableText = normalize(indexed.toString());
        }

        private static List<String> immutableCopy(String[] values) {
            return Collections.unmodifiableList(Arrays.asList(values.clone()));
        }

        private static void append(StringBuilder target, List<String> values) {
            for (String value : values) target.append(' ').append(value);
        }

        public String getId() { return id; }
        public String getTitle() { return title; }
        public String getSection() { return section; }
        public String getSummary() { return summary; }
        public List<String> getKeywords() { return keywords; }
        public List<String> getSteps() { return steps; }
        public List<String> getNotes() { return notes; }
        public String getRecovery() { return recovery; }
    }
}
