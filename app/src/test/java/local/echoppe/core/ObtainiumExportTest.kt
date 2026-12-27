package local.echoppe.core

import kotlinx.serialization.json.JsonPrimitive
import local.echoppe.core.ObtainiumExport.FromRepo
import local.echoppe.core.ObtainiumExport.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObtainiumExportTest {
    private fun app(id: String, url: String, settings: String = "{}", source: String = "null", installed: String = "null") =
        """{"id":"$id","url":"$url","author":"me","name":"App","installedVersion":$installed,"latestVersion":"9","apkUrls":"[]","preferredApkIndex":0,"additionalSettings":${JsonPrimitive(settings)},"overrideSource":$source}"""

    private fun read(vararg apps: String) = ObtainiumExport.read("""{"schemaVersion":2,"apps":[${apps.joinToString(",")}],"settings":{"theme":1}}""")!!

    @Test
    fun gitHub() {
        val read = read(app("local.escale.android", "https://github.com/CommanderSouza/escale", """{"includePrereleases":true,"apkFilterRegEx":"arm64","invertAPKFilter":false,"appName":"Escale"}""", installed = "\"0.24.0\""))
        assertEquals(LinkApp("https://github.com/CommanderSouza/escale", Site.GitHub, "local.escale.android", "Escale", "me", early = true, files = "arm64"), read.links.single())
        assertEquals(mapOf("https://github.com/CommanderSouza/escale" to "0.24.0"), read.releases)
    }

    @Test
    fun filtersTurnedAround() {
        val files = read(app("a.b", "https://codeberg.org/a/b", """{"apkFilterRegEx":"foss|debug","invertAPKFilter":true}""")).links.single().files
        assertEquals(listOf(true, false, false), listOf("app-full.apk", "app-foss.apk", "debug.apk").map { regex(files).containsMatchIn(it) })
    }

    @Test
    fun pagesAndServersOfOnesOwn() {
        val read = read(
            app("a.b", "https://example.org/downloads", """{"customLinkFilterRegex":"android","intermediateLink":[{"customLinkFilterRegex":"v[0-9]+/$"}],"reverseSort":true,"versionExtractionRegEx":"v([0-9.]+)"}"""),
            app("c.d", "https://git.example.org/c/d", source = "\"Codeberg\""),
            app("123456", "https://example.org/app.apk"),
        )
        assertEquals(LinkApp("https://example.org/downloads", Site.Page, "a.b", "App", "me", files = "android", steps = listOf("v[0-9]+/$"), pick = Pick.First, version = "v([0-9.]+)"), read.links[0])
        assertEquals(Site.Forgejo to "https://git.example.org/c/d", read.links[1].run { site to url })
        assertEquals(Site.File to "", read.links[2].run { site to packageName }) // Obtainium's own number is no package
    }

    @Test
    fun appsOfRepositories() {
        val read = read(
            app("org.a", "https://f-droid.org/packages/org.a"), app("org.b", "https://apt.izzysoft.de/fdroid/index/apk/org.b"),
            app("org.c", "https://example.org/fdroid/repo?appId=org.c", source = "\"FDroidRepo\""),
        )
        assertEquals(
            listOf(FromRepo("org.a", "https://f-droid.org/repo"), FromRepo("org.b", "https://apt.izzysoft.de/fdroid/repo"), FromRepo("org.c", "https://example.org/fdroid/repo")),
            read.fromRepos,
        )
    }

    @Test
    fun saysWhatItLeaves() {
        val read = read(
            app("a.b", "https://www.apkmirror.com/apk/a/b"), app("c.d", "https://apkpure.net/c/d", source = "\"HTML\""), app("e.f", "https://github.com/e/f", """{"trackOnly":true}"""),
            app("g.h", "https://github.com/e"), app("i.j", "https://sourceforge.net/projects/i", source = "\"SourceForge\""),
        )
        assertEquals(listOf(Reason.Site, Reason.Site, Reason.Watched, Reason.Address, Reason.Site), read.left.map { it.reason })
        assertEquals(emptyList<LinkApp>(), read.links)
    }

    @Test
    fun otherFiles() {
        assertNull(ObtainiumExport.read("hello"))
        assertNull(ObtainiumExport.read("""{"feeds":[]}"""))
        assertNull(ObtainiumExport.read("""[{"title":"no app"}]"""))
        assertEquals(1, ObtainiumExport.read("[" + app("a.b", "https://github.com/a/b") + "]")!!.links.size) // before there were settings in it
    }
}
