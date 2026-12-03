package com.galleryai.film

internal enum class FilmProject(
    val title: String,
    val author: String,
    val repositoryUrl: String,
    val engineUsage: String,
) {
    ANYCAM(
        title = "AnyCam",
        author = "benbaobaoshigemi",
        repositoryUrl = "https://github.com/benbaobaoshigemi/AnyCam",
        engineUsage = "富士 X100VI、徕卡 Typ 240、M10-R 和 M9",
    ),
    JTL(
        title = "Jiangtherapee-to-Leica",
        author = "y-g-jiang",
        repositoryUrl = "https://github.com/y-g-jiang/Jiangtherapee-To-Leica",
        engineUsage = FilmEngines.JTL.displayName,
    ),
}
