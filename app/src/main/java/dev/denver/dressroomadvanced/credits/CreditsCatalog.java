package dev.denver.dressroomadvanced;

import android.content.Context;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Offline, reviewable credits. Opening this page never waits for a network request. */
final class CreditsCatalog {
    record Link(String title, String url) { }
    record Section(String title, String description, List<Link> links) { }
    record Entry(String name, String initials, String description, String url, int commits,
            List<Link> links, List<Section> sections) {
        Entry(String name, String initials, String description, String url, int commits) {
            this(name, initials, description, url, commits, List.of(), List.of());
        }
        Entry(String name, String initials, String description, String url, int commits, List<Link> links) {
            this(name, initials, description, url, commits, links, List.of());
        }
    }
    private static final String REPO = "https://github.com/BlueOutside/Dressroom-Advanced";
    private static Link link(Context context, int label, String url) {
        return new Link(context.getString(label), url);
    }
    static List<Entry> read(Context context) {
        ArrayList<Entry> entries = new ArrayList<>();
        entries.add(new Entry(context.getString(R.string.credits_project), "DA",
                context.getString(R.string.credits_project_body),
                REPO, 0, List.of(
                        link(context, R.string.credits_source_link, REPO),
                        link(context, R.string.credits_releases_link, REPO + "/releases"),
                        link(context, R.string.credits_report_link, REPO + "/issues"),
                        link(context, R.string.credits_license_link, REPO + "/blob/dev/LICENSE")),
                List.of(new Section(context.getString(R.string.credits_dependencies_title),
                        context.getString(R.string.credits_dependencies_body), List.of(
                                new Link("libxposed", "https://github.com/libxposed/api"),
                                new Link("SnakeYAML", "https://bitbucket.org/snakeyaml/snakeyaml"),
                                new Link("LRCLIB", "https://lrclib.net"),
                                new Link("lyrics.ovh", "https://lyrics.ovh"))),
                        new Section(context.getString(R.string.credits_research_title),
                                context.getString(R.string.credits_research_body), List.of(
                                        new Link("JADX", "https://github.com/skylot/jadx"))))));
        try (var stream = context.getResources().openRawResource(R.raw.credits_contributors)) {
            var root = new JSONObject(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            var contributors = root.getJSONArray("contributors");
            for (int i = 0; i < contributors.length(); i++) {
                var author = contributors.getJSONObject(i);
                String name = author.getString("name");
                String[] words = name.split("\\s+");
                String initials = words[0].substring(0, 1);
                if (words.length > 1) initials += words[words.length - 1].substring(0, 1);
                int commits = Math.max(0, author.getInt("commits"));
                String bodyKey = author.optString("body", "credits_contributor_body");
                int bodyId = bodyKey.startsWith("credits_") ? context.getResources().getIdentifier(
                        bodyKey, "string", context.getPackageName()) : 0;
                String description = context.getString(bodyId != 0 ? bodyId : R.string.credits_contributor_body);
                if (commits > 0) description += "\n\n" + context.getResources().getQuantityString(
                        R.plurals.credits_commit_count, commits, commits);
                ArrayList<Link> links = new ArrayList<>();
                links.add(link(context, R.string.credits_profile_link, author.getString("url")));
                var prs = author.optJSONArray("prs");
                if (prs != null) for (int j = 0; j < prs.length(); j++) {
                    int number = prs.getInt(j);
                    links.add(new Link(context.getString(R.string.credits_pr_link, number), REPO + "/pull/" + number));
                }
                entries.add(new Entry(name, author.optString("initials", "").isEmpty() ? initials : author.getString("initials"),
                        description, author.getString("url"), commits, List.copyOf(links)));

            }
        } catch (java.io.IOException | org.json.JSONException error) {
            // A malformed optional snapshot must not prevent opening the credits page.
            entries.add(new Entry(context.getString(R.string.credits_contributors), "C",
                    context.getString(R.string.credits_contributors_body),
                    "https://github.com/BlueOutside/Dressroom-Advanced/graphs/contributors", 0));
        }
        entries.add(new Entry(context.getString(R.string.credits_testers), "T",
                context.getString(R.string.credits_testers_body), "https://t.me/dressr0om", 0, List.of(
                        link(context, R.string.credits_community_link, "https://t.me/dressr0om"),
                        link(context, R.string.credits_testing_guide_link, REPO + "/blob/dev/CONTRIBUTING.md"))));
        entries.add(new Entry(context.getString(R.string.credits_translations), "Aa",
                context.getString(R.string.credits_translations_body), "https://crowdin.com/project/dressroom", 0, List.of(
                        link(context, R.string.credits_translation_link, "https://crowdin.com/project/dressroom"),
                        link(context, R.string.credits_translation_guide_link, REPO + "/blob/dev/docs/LOCALIZATION.md"))));
        return List.copyOf(entries);
    }
    static float diameter(int commits, int maximum) {
        // Area follows contribution count, with a readable floor and a capped spread.
        if (commits <= 0) return 64;
        return 64 + 40 * (float) Math.sqrt(commits / (double) Math.max(1, maximum));
    }
}
