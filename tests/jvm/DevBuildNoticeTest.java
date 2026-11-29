package dev.denver.dressroomadvanced;

public final class DevBuildNoticeTest {
    private static int checks;

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(DevBuildNoticeStore.isDevBuild("3.0.0-dev.5"), "dev build detected");
        check(DevBuildNoticeStore.isDevBuild("v3.0.0-dev.1"), "prefixed dev build detected");
        check(DevBuildNoticeStore.isDevBuild("3.0.0-dev"), "dev channel without a number detected");
        check(
                DevBuildNoticeStore.isDevBuild("3.0.0-dev.5+build.7"),
                "build metadata ignored before the channel check");
        check(!DevBuildNoticeStore.isDevBuild("3.0.0"), "stable build is not a dev build");
        check(!DevBuildNoticeStore.isDevBuild("3.0.0-rc.1"), "release candidate is not a dev build");
        check(
                !DevBuildNoticeStore.isDevBuild("3.0.0-development.4"),
                "longer channel name is not a dev build");
        check(!DevBuildNoticeStore.isDevBuild("3.0.0-"), "empty suffix is not a dev build");
        check(!DevBuildNoticeStore.isDevBuild(""), "empty version is not a dev build");
        check(!DevBuildNoticeStore.isDevBuild(null), "null version is not a dev build");

        check(
                DevBuildNoticeStore.shouldWarn("3.0.0-dev.5", "", false),
                "first run of a dev build warns");
        check(
                !DevBuildNoticeStore.shouldWarn("3.0.0-dev.5", "3.0.0-dev.5", false),
                "acknowledged version stays quiet");
        check(
                DevBuildNoticeStore.shouldWarn("3.0.0-dev.6", "3.0.0-dev.5", false),
                "the next dev build warns again");
        check(
                !DevBuildNoticeStore.shouldWarn("3.0.0-dev.6", "3.0.0-dev.5", true),
                "muted dev build never warns");
        check(
                !DevBuildNoticeStore.shouldWarn("3.0.0-dev.6", "", true),
                "mute wins over an unacknowledged version");
        check(!DevBuildNoticeStore.shouldWarn("3.0.0", "", false), "stable build never warns");
        check(
                !DevBuildNoticeStore.shouldWarn("3.0.0-rc.2", "3.0.0-rc.1", false),
                "release candidates never warn");
        check(!DevBuildNoticeStore.shouldWarn("", "", false), "unreadable version never warns");

        check(DevBuildNoticeStore.JOKE_CHANCE >= 2, "joke odds leave the normal wording reachable");
        check(DevBuildNoticeStore.isJoke(0), "the joke roll is the one in a thousand");
        check(!DevBuildNoticeStore.isJoke(1), "the next roll keeps the real warning");
        check(
                !DevBuildNoticeStore.isJoke(DevBuildNoticeStore.JOKE_CHANCE - 1),
                "the highest roll keeps the real warning");
        check(!DevBuildNoticeStore.isJoke(-1), "an out-of-range roll is not a joke");

        System.out.println("Dev build notice: " + checks + " checks passed");
    }
}
