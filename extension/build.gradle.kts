import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "InkShelf"
    versionCode = 10
    contentWarning = ContentWarning.SAFE

    source {
        name = "InkShelf"
        lang = "zh"
        baseUrl = "https://127.0.0.1:14777"
        id = 8239174612390517362L
    }
}
